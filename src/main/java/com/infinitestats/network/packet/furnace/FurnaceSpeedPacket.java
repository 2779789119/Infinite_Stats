package com.infinitestats.network.packet.furnace;

import com.infinitestats.Config;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.syncToClient;

/** 客户端向服务器请求增减随身熔炉速度（消耗/返还可分配点数）。 */
public final class FurnaceSpeedPacket {
    /** 单次请求最多调整的级数：客户端按住 Shift 即以此步长提交（与随身工作台一致）。 */
    private static final int MAX_STEP = 10;

    private final boolean increase; // true=加速（消耗点数）；false=减速（返点数）
    private final int amount;       // 本次请求调整的级数

    public FurnaceSpeedPacket(boolean increase) {
        this(increase, 1);
    }

    public FurnaceSpeedPacket(boolean increase, int amount) {
        this.increase = increase;
        this.amount = Math.max(1, Math.min(amount, MAX_STEP));
    }

    public static void encode(FurnaceSpeedPacket msg, FriendlyByteBuf buf) {
        buf.writeBoolean(msg.increase);
        buf.writeVarInt(msg.amount);
    }

    public static FurnaceSpeedPacket decode(FriendlyByteBuf buf) {
        return new FurnaceSpeedPacket(buf.readBoolean(), buf.readVarInt());
    }

    public static void handle(FurnaceSpeedPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;

            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                if (!stats.isToggleActive("portable_furnace")) return;

                var furnace = stats.getFurnaceData();
                int cost = Config.FURNACE_SPEED_COST.get();

                int level = furnace.getSpeedLevel();
                if (msg.increase) {
                    // 与随身工作台一致：点数够几级就升几级，一级都升不动时才提示
                    long affordable = Math.min(msg.amount, stats.getAvailablePoints() / cost);
                    int step = (int) Math.min(affordable, (Integer.MAX_VALUE - 1L) - level);
                    if (step <= 0) {
                        if (affordable <= 0) {
                            player.sendSystemMessage(Component.literal(
                                    "§c可分配点数不足，提升一级速度需 " + cost + " 点"));
                        }
                        return;
                    }
                    furnace.setSpeedLevel(level + step);
                    stats.recalculateAvailablePoints();
                    player.sendSystemMessage(Component.literal(
                            "§a熔炉加速至 §f×" + furnace.getSpeedMultiplier()
                                    + "§a（消耗 " + (long) cost * step + " 点）"));
                } else {
                    int step = Math.min(msg.amount, level);
                    if (step <= 0) {
                        player.sendSystemMessage(Component.literal("§e随身熔炉已处于普通速度"));
                        return;
                    }
                    furnace.setSpeedLevel(level - step);
                    stats.recalculateAvailablePoints();
                    player.sendSystemMessage(Component.literal(
                            "§a熔炉减速至 §f×" + furnace.getSpeedMultiplier()
                                    + "§a（返还 " + (long) cost * step + " 点）"));
                }

                // 同步点数变动到客户端
                syncToClient(player);
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
