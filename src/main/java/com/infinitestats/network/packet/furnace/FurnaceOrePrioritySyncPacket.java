package com.infinitestats.network.packet.furnace;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import java.util.*;

/** 服务器将矿石优先顺序、可加入矿石与待炼仓矿石同步到客户端（服务器 → 客户端）。 */
public final class FurnaceOrePrioritySyncPacket {
    public static class SyncData {
        public final List<String> available;
        public final List<String> priority;
        public final List<String> reserveIds;
        public final List<Long> reserveAmounts;

        public SyncData(List<String> available, List<String> priority,
                        List<String> reserveIds, List<Long> reserveAmounts) {
            this.available = available;
            this.priority = priority;
            this.reserveIds = reserveIds;
            this.reserveAmounts = reserveAmounts;
        }
    }

    /** 最近一次同步的数据，供界面读取（仅单玩家单界面，使用静态字段足够）。 */
    public static volatile SyncData latest;
    /** 每次同步自增，界面据此判断是否需要重建控件。 */
    public static int version = 0;

    public final List<String> available;
    public final List<String> priority;
    public final List<String> reserveIds;
    public final List<Long> reserveAmounts;

    public FurnaceOrePrioritySyncPacket(List<String> available, List<String> priority,
                                        List<String> reserveIds, List<Long> reserveAmounts) {
        this.available = available;
        this.priority = priority;
        this.reserveIds = reserveIds;
        this.reserveAmounts = reserveAmounts;
    }

    public static void encode(FurnaceOrePrioritySyncPacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.priority.size());
        for (String id : msg.priority) buf.writeUtf(id);
        buf.writeVarInt(msg.available.size());
        for (String id : msg.available) buf.writeUtf(id);
        buf.writeVarInt(msg.reserveIds.size());
        for (int i = 0; i < msg.reserveIds.size(); i++) {
            buf.writeUtf(msg.reserveIds.get(i));
            buf.writeVarLong(msg.reserveAmounts.get(i));
        }
    }

    public static FurnaceOrePrioritySyncPacket decode(FriendlyByteBuf buf) {
        int n = buf.readVarInt();
        List<String> priority = new ArrayList<>();
        for (int i = 0; i < n; i++) priority.add(buf.readUtf());
        int m = buf.readVarInt();
        List<String> available = new ArrayList<>();
        for (int i = 0; i < m; i++) available.add(buf.readUtf());
        int k = buf.readVarInt();
        List<String> reserveIds = new ArrayList<>();
        List<Long> reserveAmounts = new ArrayList<>();
        for (int i = 0; i < k; i++) {
            reserveIds.add(buf.readUtf());
            reserveAmounts.add(buf.readVarLong());
        }
        return new FurnaceOrePrioritySyncPacket(available, priority, reserveIds, reserveAmounts);
    }

    public static void handle(FurnaceOrePrioritySyncPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            latest = new SyncData(msg.available, msg.priority, msg.reserveIds, msg.reserveAmounts);
            version++;
        });
        ctx.get().setPacketHandled(true);
    }
}
