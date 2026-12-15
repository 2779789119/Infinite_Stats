package com.infinitestats.network.packet.bag;

import com.infinitestats.bag.BagCodec;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.CHANNEL;
import static com.infinitestats.network.NetworkHandler.sendStatsSnapshot;
import java.util.*;

// ========== 无尽背包 ==========

/**
 * 客户端 → 服务器：请求背包内容 / 取出某件物品 / 把身上物品全部收进背包。
 * <p>
 * 取出时传的是「模板」：只比对物品与 NBT，数量由 {@link #amount} 决定 ——
 * 否则客户端手里的计数与服务端一有偏差就会取错东西。
 */
public final class ItemBagActionPacket {
    public static final int REQUEST = 0;
    public static final int WITHDRAW = 1;
    public static final int DEPOSIT_ALL = 2;
    /** 请求「存储网络」标签页的内容（RS / AE2 / BD / 汤姆 / 背包模组）。 */
    public static final int REQUEST_NETWORK = 3;
    /** 从「存储网络」里取出物品。 */
    public static final int WITHDRAW_NETWORK = 4;
    /** 把无尽背包里的物品存进外部存储网络。 */
    public static final int DEPOSIT_NETWORK = 5;
    /** 切换原版工作台 / 背包 2×2 的自动补料开关。 */
    public static final int TOGGLE_GRID_REFILL = 6;
    /** 切换「打开容器时自动把容器里的物品收进无尽背包」开关。 */
    public static final int TOGGLE_CONTAINER_AUTO_DEPOSIT = 7;
    /** 把鼠标光标上拿着的那一摞收进无尽背包（对着网格点击时用）。 */
    public static final int DEPOSIT_CARRIED = 8;
    /**
     * 光标上已经拿着同种物品时，对着网格再点一下 —— 像原版容器那样继续拿，把光标这摞补满。
     * 和 {@link #WITHDRAW} 的区别：这里只取「光标还装得下」的数量，且一定挂在光标上，
     * 不会落到物品栏里。
     */
    public static final int WITHDRAW_CURSOR = 9;
    /** {@link #WITHDRAW_CURSOR} 的「存储网络」版。 */
    public static final int WITHDRAW_CURSOR_NETWORK = 10;
    /** 请求背包里收容的液体列表。 */
    public static final int REQUEST_FLUID = 11;
    /** 从背包液体账本取出液体：灌入光标容器；空手时变成对应流体桶。 */
    public static final int WITHDRAW_FLUID = 12;
    /** 把光标上流体容器里的液体吸进背包（容器变成空容器）。 */
    public static final int DRAIN_CARRIED_FLUID = 13;
    /** 切换「自动吸取玩家周围液体」开关。 */
    public static final int TOGGLE_FLUID_AUTO_SUCK = 14;

    private final int action;
    private final ItemStack template;
    private final int amount;
    /** 网络标签页的搜索词（过滤在服务端做，见 ItemBagActions#syncNetwork）。 */
    private final String query;
    /** 网络标签页的排序模式。 */
    private final int sortMode;
    /** 流体动作用的模板（只看流体种类与 NBT，不看数量）。 */
    private final FluidStack fluidTemplate;

    public ItemBagActionPacket(int action, ItemStack template, int amount) {
        this(action, template, amount, "", com.infinitestats.bag.ItemBagActions.SORT_NAME_ASC);
    }

    public ItemBagActionPacket(int action, ItemStack template, int amount,
                               String query, int sortMode) {
        this(action, template, amount, query, sortMode, FluidStack.EMPTY);
    }

    public ItemBagActionPacket(int action, FluidStack fluidTemplate, int amount) {
        this(action, ItemStack.EMPTY, amount,
                "", com.infinitestats.bag.ItemBagActions.SORT_NAME_ASC, fluidTemplate);
    }

    private ItemBagActionPacket(int action, ItemStack template, int amount,
                                String query, int sortMode, FluidStack fluidTemplate) {
        this.action = action;
        this.template = template == null ? ItemStack.EMPTY : template;
        this.amount = amount;
        this.query = query == null ? "" : query;
        this.sortMode = sortMode;
        this.fluidTemplate = fluidTemplate == null ? FluidStack.EMPTY : fluidTemplate;
    }

    /** 打开界面时请求一次全量内容。 */
    public static ItemBagActionPacket request() {
        return new ItemBagActionPacket(REQUEST, ItemStack.EMPTY, 0);
    }

    /** 切到「存储网络」标签页 / 改变搜索词与排序时请求一次网络内容。 */
    public static ItemBagActionPacket requestNetwork(String query, int sortMode) {
        return new ItemBagActionPacket(REQUEST_NETWORK, ItemStack.EMPTY, 0, query, sortMode);
    }

    public static void encode(ItemBagActionPacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.action);
        // template 只是原型：数量单独用 amount 字段传。
        // 数量归 1 并走完整 NBT（含 ForgeCaps），模组特殊物品的模板才能与服务端原型精确匹配。
        BagCodec.writeStack(buf, msg.template.isEmpty() ? ItemStack.EMPTY : msg.template.copyWithCount(1));
        buf.writeVarInt(msg.amount);
        buf.writeUtf(msg.query);
        buf.writeVarInt(msg.sortMode);
        BagCodec.writeFluid(buf, msg.fluidTemplate);
    }

    public static ItemBagActionPacket decode(FriendlyByteBuf buf) {
        int action = buf.readVarInt();
        ItemStack template = BagCodec.readStack(buf);
        int amount = buf.readVarInt();
        String query = buf.readUtf();
        int sortMode = buf.readVarInt();
        FluidStack fluid = BagCodec.readFluid(buf);
        return new ItemBagActionPacket(action, template, amount, query, sortMode, fluid);
    }

    public static void handle(ItemBagActionPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (!com.infinitestats.bag.ItemBagActions.unlocked(player)) {
                player.displayClientMessage(
                        Component.translatable("message.infinitestats.bag.locked"), true);
                CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                        new SyncItemBagPacket(
                                com.infinitestats.bag.ItemBagProvider.SOURCE_BAG,
                                List.of(), true, true, 0));
                return;
            }
            switch (msg.action) {
                case WITHDRAW ->
                        com.infinitestats.bag.ItemBagActions.withdraw(player, msg.template, msg.amount);
                case REQUEST_NETWORK -> com.infinitestats.bag.ItemBagActions.syncNetwork(
                        player, msg.query, msg.sortMode);
                case WITHDRAW_NETWORK ->
                        com.infinitestats.bag.ItemBagActions.withdrawNetwork(
                                player, msg.template, msg.amount);
                case DEPOSIT_ALL -> {
                    int moved = com.infinitestats.bag.ItemBagActions.depositAll(player);
                    player.displayClientMessage(moved > 0
                            ? Component.translatable("message.infinitestats.bag.deposited", moved)
                            : Component.translatable("message.infinitestats.bag.nothing_to_deposit"),
                            true);
                }
                case DEPOSIT_NETWORK -> {
                    long moved = com.infinitestats.bag.ItemBagActions.depositToNetwork(player);
                    if (moved == com.infinitestats.bag.ItemBagActions.NO_EXTERNAL_NETWORK) {
                        player.displayClientMessage(Component.translatable(
                                "message.infinitestats.bag.no_external_network"), true);
                    } else {
                        player.displayClientMessage(moved > 0
                                ? Component.translatable("message.infinitestats.bag.stored_to_network", moved)
                                : Component.translatable("message.infinitestats.bag.nothing_to_store"), true);
                    }
                }
                case TOGGLE_GRID_REFILL -> {
                    PlayerStats stats = player.getCapability(PlayerStatsProvider.PLAYER_STATS).orElse(null);
                    if (stats != null) {
                        boolean enabled = !stats.isGridAutoRefillEnabled();
                        stats.setGridAutoRefillEnabled(enabled);
                        // 开关在属性快照里，回同步一次让界面按钮与服务端保持一致
                        sendStatsSnapshot(player);
                        player.displayClientMessage(Component.translatable(enabled
                                ? "message.infinitestats.bag.refill_on"
                                : "message.infinitestats.bag.refill_off"), true);
                    }
                }
                case TOGGLE_CONTAINER_AUTO_DEPOSIT -> {
                    PlayerStats stats = player.getCapability(PlayerStatsProvider.PLAYER_STATS).orElse(null);
                    if (stats != null) {
                        boolean enabled = !stats.isContainerAutoDepositEnabled();
                        stats.setContainerAutoDepositEnabled(enabled);
                        // 开关在属性快照里，回同步一次让界面按钮与服务端保持一致
                        sendStatsSnapshot(player);
                        player.displayClientMessage(Component.translatable(enabled
                                ? "message.infinitestats.bag.container_auto_on"
                                : "message.infinitestats.bag.container_auto_off"), true);
                    }
                }
                case DEPOSIT_CARRIED ->
                        com.infinitestats.bag.ItemBagActions.depositCarried(player);
                case WITHDRAW_CURSOR ->
                        com.infinitestats.bag.ItemBagActions.withdrawToCursor(player, msg.template);
                case WITHDRAW_CURSOR_NETWORK ->
                        com.infinitestats.bag.ItemBagActions.withdrawNetworkToCursor(player, msg.template);
                case REQUEST_FLUID ->
                        com.infinitestats.bag.ItemBagActions.syncFluids(player);
                case WITHDRAW_FLUID ->
                        com.infinitestats.bag.ItemBagActions.withdrawFluid(player, msg.fluidTemplate, msg.amount);
                case DRAIN_CARRIED_FLUID ->
                        com.infinitestats.bag.ItemBagActions.drainCarriedFluid(player);
                case TOGGLE_FLUID_AUTO_SUCK -> {
                    PlayerStats stats = player.getCapability(PlayerStatsProvider.PLAYER_STATS).orElse(null);
                    if (stats != null) {
                        boolean enabled = !stats.isFluidAutoSuckEnabled();
                        stats.setFluidAutoSuckEnabled(enabled);
                        // 开关在属性快照里，回同步一次让界面按钮与服务端保持一致
                        sendStatsSnapshot(player);
                        player.displayClientMessage(Component.translatable(enabled
                                ? "message.infinitestats.bag.fluid_auto_on"
                                : "message.infinitestats.bag.fluid_auto_off"), true);
                    }
                }
                default -> com.infinitestats.bag.ItemBagActions.sync(player);
            }
        });
        ctx.get().setPacketHandled(true);
    }
}
