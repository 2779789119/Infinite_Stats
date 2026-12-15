package com.infinitestats.network.packet.bag;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkHooks;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.sendStatsSnapshot;

/**
 * 客户端 → 服务器：请求打开「无尽背包」的容器菜单。
 * <p>
 * 界面本身是自绘的，但下方 36 格物品栏需要真正的 {@code Slot} 才有原版手感
 * （拾取、分堆、Shift 整组、数字键、Q 丢弃、拖动分配全由原版菜单执行）。
 * 打开数据是一个字节：关闭后回到哪个界面（0 无 / 1 背包 / 2 属性 / 3 随身工具）。
 */
public final class OpenBagPacket {
    private final byte parentKind;

    public OpenBagPacket(byte parentKind) {
        this.parentKind = parentKind;
    }

    public static void encode(OpenBagPacket msg, FriendlyByteBuf buf) {
        buf.writeByte(msg.parentKind);
    }

    public static OpenBagPacket decode(FriendlyByteBuf buf) {
        return new OpenBagPacket(buf.readByte());
    }

    public static void handle(OpenBagPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (!com.infinitestats.bag.ItemBagActions.unlocked(player)) {
                player.displayClientMessage(
                        Component.translatable("message.infinitestats.bag.locked"), true);
                return;
            }
            net.minecraftforge.network.NetworkHooks.openScreen(player,
                    new net.minecraft.world.SimpleMenuProvider(
                            (id, inv, p) -> new com.infinitestats.menu.ItemBagMenu(
                                    id, inv, msg.parentKind),
                            Component.translatable("screen.infinitestats.bag.title")),
                    buf -> buf.writeByte(msg.parentKind));
            // 打开界面时同步一次属性数据：标题栏的「补料」开关要读到最新状态
            sendStatsSnapshot(player);
        });
        ctx.get().setPacketHandled(true);
    }
}
