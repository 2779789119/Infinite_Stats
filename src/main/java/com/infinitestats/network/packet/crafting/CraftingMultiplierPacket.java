package com.infinitestats.network.packet.crafting;

import com.infinitestats.crafting.PortableCraftingMenu;
import com.infinitestats.Config;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.syncToClient;

/** 客户端向服务器请求增减随身工作台物品倍率（消耗/返还可分配点数）。 */
public final class CraftingMultiplierPacket {
    /** 单次请求最多调整的级数：客户端按住 Shift 即以此步长提交。 */
    private static final int MAX_STEP = 10;

    private final boolean increase; // true=提升倍率（消耗点数）；false=降低倍率（返点数）
    private final int amount;       // 本次请求调整的级数

    public CraftingMultiplierPacket(boolean increase) {
        this(increase, 1);
    }

    public CraftingMultiplierPacket(boolean increase, int amount) {
        this.increase = increase;
        this.amount = Math.max(1, Math.min(amount, MAX_STEP));
    }

    public static void encode(CraftingMultiplierPacket msg, FriendlyByteBuf buf) {
        buf.writeBoolean(msg.increase);
        buf.writeVarInt(msg.amount);
    }

    public static CraftingMultiplierPacket decode(FriendlyByteBuf buf) {
        return new CraftingMultiplierPacket(buf.readBoolean(), buf.readVarInt());
    }

    public static void handle(CraftingMultiplierPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;

            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                if (!stats.isToggleActive("portable_crafting")) return;

                int cost = Config.CRAFTING_MULTIPLIER_COST.get();
                long mult = stats.getCraftingMultiplier();

                if (msg.increase) {
                    // 倍率不设上限：点数够几级就升几级；一级都升不动时才提示
                    long affordable = Math.min(msg.amount, stats.getAvailablePoints() / cost);
                    if (affordable <= 0) {
                        player.sendSystemMessage(Component.literal(
                                "§c可分配点数不足，提升一级倍率需 " + cost + " 点"));
                        return;
                    }
                    long target = mult > Long.MAX_VALUE - affordable ? Long.MAX_VALUE : mult + affordable;
                    stats.setCraftingMultiplier(target);
                    stats.recalculateAvailablePoints();
                    player.sendSystemMessage(Component.literal(
                            "§a工作台倍率提升至 §f×" + stats.getCraftingMultiplier()
                                    + "§a（消耗 " + (long) cost * affordable + " 点）"));
                } else {
                    int step = (int) Math.min(msg.amount, mult - 1);
                    if (step <= 0) {
                        player.sendSystemMessage(Component.literal("§e随身工作台已处于基础倍率 ×1"));
                        return;
                    }
                    stats.setCraftingMultiplier(mult - step);
                    stats.recalculateAvailablePoints();
                    player.sendSystemMessage(Component.literal(
                            "§a工作台倍率降至 §f×" + stats.getCraftingMultiplier()
                                    + "§a（返还 " + (long) cost * step + " 点）"));
                }

                // 同步点数与倍率，并立即重算已摆放配方的产物。
                syncToClient(player);
                if (player.containerMenu instanceof PortableCraftingMenu menu) {
                    menu.refreshResult();
                    menu.broadcastChanges();
                }
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
