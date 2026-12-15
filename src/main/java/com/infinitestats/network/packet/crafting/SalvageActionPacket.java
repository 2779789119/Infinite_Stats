package com.infinitestats.network.packet.crafting;

import com.infinitestats.crafting.PortableGuis;
import com.infinitestats.crafting.PortableSalvage;
import com.infinitestats.crafting.PortableSalvageMenu;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import java.util.*;

/**
 * 随身装备回收台的回收包（客户端 → 服务器）：把槽里的装备拆成材料与附魔书。
 * <p>
 * 三道闸门与附魔台一致：
 * <ol>
 *   <li>必须正开着回收台菜单（{@link PortableSalvageMenu}）；</li>
 *   <li>「随身回收台」开关必须激活（被「功能开关」关掉时同样拦住）；</li>
 *   <li>产出由服务端按客户端选中的那条合成配方重新算（{@link PortableSalvage}），
 *       客户端的预览只是展示；配方 id 对不上（双端配方集合不同）时退回默认配方。</li>
 * </ol>
 * 先扣装备再发材料，且材料走 {@code placeItemBackInInventory}（背包满就掉在脚下），
 * 不会出现「物品没了、材料也没拿到」的情况。附魔在扣装备之前就读出来了，
 * 每条附魔做成一本独立的附魔书一起返还。
 */
public final class SalvageActionPacket {

    /** 客户端选中的合成配方 id：同一件物品有多种合成方式时由玩家切换，服务端按它结账。 */
    private final ResourceLocation recipeId;

    public SalvageActionPacket(ResourceLocation recipeId) {
        this.recipeId = recipeId;
    }

    public static void encode(SalvageActionPacket msg, FriendlyByteBuf buf) {
        // 拆哪件物品由服务端读菜单槽位决定，这里只带「用哪条配方」
        buf.writeResourceLocation(msg.recipeId);
    }

    public static SalvageActionPacket decode(FriendlyByteBuf buf) {
        return new SalvageActionPacket(buf.readResourceLocation());
    }

    public static void handle(SalvageActionPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            // 闸门一：必须是随身回收台菜单
            if (!(player.containerMenu instanceof PortableSalvageMenu menu)) return;

            PlayerStats stats = player.getCapability(PlayerStatsProvider.PLAYER_STATS).orElse(null);
            // 闸门二：开关属性必须激活
            if (stats == null || !stats.isToggleActive(PortableGuis.STAT_SALVAGE)) {
                player.displayClientMessage(Component.translatable(
                        "message.infinitestats.tool_locked",
                        Component.translatable("stat.infinitestats." + PortableGuis.STAT_SALVAGE)), true);
                return;
            }

            ItemStack input = menu.getInput().getItem(0);
            if (input.isEmpty()) {
                player.displayClientMessage(
                        Component.translatable("message.infinitestats.salvage.no_item"), true);
                return;
            }
            List<ItemStack> results = PortableSalvage.results(input, player.level(), msg.recipeId);
            if (results.isEmpty()) {
                player.displayClientMessage(
                        Component.translatable("message.infinitestats.salvage.unsupported"), true);
                return;
            }
            Component name = input.getHoverName().copy();

            // 闸门三：先扣装备再发材料。每次只拆一件（装备本身不可堆叠）
            menu.getInput().removeItem(0, 1);
            for (ItemStack out : results) {
                player.getInventory().placeItemBackInInventory(out);
            }

            player.displayClientMessage(
                    Component.translatable("message.infinitestats.salvage.done", name), true);
            player.level().playSound(null, player.getX(), player.getY(), player.getZ(),
                    net.minecraft.sounds.SoundEvents.GRINDSTONE_USE,
                    net.minecraft.sounds.SoundSource.PLAYERS, 0.7F, 1.0F);
            menu.broadcastChanges();
        });
        ctx.get().setPacketHandled(true);
    }
}
