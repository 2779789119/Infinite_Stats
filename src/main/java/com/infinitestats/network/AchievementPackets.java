package com.infinitestats.network;

import com.infinitestats.Config;
import net.minecraft.advancements.Advancement;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;

/** 成就管理专属网络包与服务端处理逻辑。 */
@SuppressWarnings("null")
public final class AchievementPackets {
    private AchievementPackets() {}

    /** 请求成就列表数据包（客户端 → 服务器）。 */
    public static final class RequestAdvancementsPacket {
        public RequestAdvancementsPacket() {}

        public static void encode(RequestAdvancementsPacket msg, FriendlyByteBuf buf) {}

        public static RequestAdvancementsPacket decode(FriendlyByteBuf buf) {
            return new RequestAdvancementsPacket();
        }

        public static void handle(RequestAdvancementsPacket msg, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer player = ctx.get().getSender();
                if (player == null) return;
                syncAdvancementsToClient(player);
            });
            ctx.get().setPacketHandled(true);
        }
    }

    /** 同步成就列表数据包（服务器 → 客户端）。 */
    public static final class SyncAdvancementsPacket {
        final List<AchievementInfo> achievements;
        final boolean canEdit;
        final int skipped;

        public SyncAdvancementsPacket(List<AchievementInfo> achievements, boolean canEdit, int skipped) {
            this.achievements = achievements;
            this.canEdit = canEdit;
            this.skipped = skipped;
        }

        public static void encode(SyncAdvancementsPacket msg, FriendlyByteBuf buf) {
            buf.writeVarInt(msg.achievements.size());
            for (AchievementInfo info : msg.achievements) AchievementInfo.encode(info, buf);
            buf.writeBoolean(msg.canEdit);
            buf.writeVarInt(msg.skipped);
        }

        public static SyncAdvancementsPacket decode(FriendlyByteBuf buf) {
            int count = buf.readVarInt();
            List<AchievementInfo> list = new ArrayList<>(count);
            for (int i = 0; i < count; i++) list.add(AchievementInfo.decode(buf));
            return new SyncAdvancementsPacket(list, buf.readBoolean(), buf.readVarInt());
        }

        public static void handle(SyncAdvancementsPacket msg, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                NetworkHandler.pendingAdvancements = msg.achievements;
                NetworkHandler.pendingAdvancementsCanEdit = msg.canEdit;
                NetworkHandler.pendingAdvancementsSkipped = msg.skipped;
                NetworkHandler.advancementsVersion++;
            });
            ctx.get().setPacketHandled(true);
        }
    }

    /** 切换成就状态数据包（客户端 → 服务器）。 */
    public static final class ToggleAdvancementPacket {
        final String advancementId;
        final boolean grant;

        public ToggleAdvancementPacket(String advancementId, boolean grant) {
            this.advancementId = advancementId;
            this.grant = grant;
        }

        public static void encode(ToggleAdvancementPacket msg, FriendlyByteBuf buf) {
            buf.writeUtf(msg.advancementId);
            buf.writeBoolean(msg.grant);
        }

        public static ToggleAdvancementPacket decode(FriendlyByteBuf buf) {
            return new ToggleAdvancementPacket(buf.readUtf(), buf.readBoolean());
        }

        public static void handle(ToggleAdvancementPacket msg, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer player = ctx.get().getSender();
                if (player == null) return;
                MinecraftServer server = player.getServer();
                if (server == null) return;
                if (!canEditAdvancements(player)) {
                    denyEdit(player);
                    return;
                }
                ResourceLocation advId = ResourceLocation.tryParse(msg.advancementId);
                if (advId == null) return;
                Advancement advancement = server.getAdvancements().getAdvancement(advId);
                if (advancement == null) return;
                applyAdvancementState(player, advancement, msg.grant);
                syncAdvancementsToClient(player);
            });
            ctx.get().setPacketHandled(true);
        }
    }

    /** 批量授予 / 撤销数据包（客户端 → 服务器）。 */
    public static final class BatchAdvancementPacket {
        private static final int MAX_IDS = 4096;
        final List<String> advancementIds;
        final boolean grant;

        public BatchAdvancementPacket(List<String> advancementIds, boolean grant) {
            this.advancementIds = advancementIds;
            this.grant = grant;
        }

        public static void encode(BatchAdvancementPacket msg, FriendlyByteBuf buf) {
            int size = Math.min(msg.advancementIds.size(), MAX_IDS);
            buf.writeVarInt(size);
            for (int i = 0; i < size; i++) buf.writeUtf(msg.advancementIds.get(i));
            buf.writeBoolean(msg.grant);
        }

        public static BatchAdvancementPacket decode(FriendlyByteBuf buf) {
            int size = Math.min(buf.readVarInt(), MAX_IDS);
            List<String> ids = new ArrayList<>(size);
            for (int i = 0; i < size; i++) ids.add(buf.readUtf());
            return new BatchAdvancementPacket(ids, buf.readBoolean());
        }

        public static void handle(BatchAdvancementPacket msg, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer player = ctx.get().getSender();
                if (player == null) return;
                MinecraftServer server = player.getServer();
                if (server == null) return;
                if (!canEditAdvancements(player)) {
                    denyEdit(player);
                    return;
                }
                for (String rawId : msg.advancementIds) {
                    ResourceLocation advId = ResourceLocation.tryParse(rawId);
                    if (advId == null) continue;
                    Advancement advancement = server.getAdvancements().getAdvancement(advId);
                    if (advancement == null) continue;
                    applyAdvancementState(player, advancement, msg.grant);
                }
                syncAdvancementsToClient(player);
            });
            ctx.get().setPacketHandled(true);
        }
    }

    private static boolean canEditAdvancements(ServerPlayer player) {
        return !Config.ACHIEVEMENT_MANAGER_REQUIRE_OP.get() || player.hasPermissions(2);
    }

    private static void denyEdit(ServerPlayer player) {
        player.displayClientMessage(
                net.minecraft.network.chat.Component.translatable("screen.infinitestats.achievements.no_permission"), true);
    }

    private static void applyAdvancementState(ServerPlayer player, Advancement advancement, boolean grant) {
        var playerAdvancements = player.getAdvancements();
        if (grant) {
            for (String criterion : advancement.getCriteria().keySet()) playerAdvancements.award(advancement, criterion);
        } else {
            revokeWithChildren(playerAdvancements, advancement);
        }
    }

    private static void revokeWithChildren(
            net.minecraft.server.PlayerAdvancements playerAdvancements, Advancement advancement) {
        for (String criterion : advancement.getCriteria().keySet()) playerAdvancements.revoke(advancement, criterion);
        for (Advancement child : advancement.getChildren()) revokeWithChildren(playerAdvancements, child);
    }

    /** 构建成就信息列表并同步到客户端。 */
    public static void syncAdvancementsToClient(ServerPlayer player) {
        MinecraftServer server = player.getServer();
        if (server == null) return;

        List<Advancement> all = new ArrayList<>(server.getAdvancements().getAllAdvancements());
        all.sort(Comparator
                .comparing((Advancement a) -> a.getId().getNamespace())
                .thenComparingInt(AchievementPackets::advancementDepth)
                .thenComparing(AchievementPackets::advancementTitle, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(a -> a.getId().toString()));

        var playerAdvancements = player.getAdvancements();
        List<AchievementInfo> list = new ArrayList<>(all.size());
        int skipped = 0;
        for (Advancement adv : all) {
            var display = adv.getDisplay();
            if (display == null) {
                skipped++;
                continue;
            }
            String id = adv.getId().toString();
            String name = display.getTitle().getString();
            String desc = display.getDescription().getString();
            String iconId = ForgeRegistries.ITEMS.getKey(display.getIcon().getItem()).toString();
            var progress = playerAdvancements.getOrStartProgress(adv);
            boolean completed = progress.isDone();
            int criteriaTotal = adv.getCriteria().size();
            int criteriaDone = 0;
            for (String criterion : adv.getCriteria().keySet()) {
                var criterionProgress = progress.getCriterion(criterion);
                if (criterionProgress != null && criterionProgress.isDone()) criteriaDone++;
            }
            int percent = completed ? 100 : Math.round(progress.getPercent() * 100f);
            Advancement parent = adv.getParent();
            String parentId = parent != null ? parent.getId().toString() : "";
            list.add(new AchievementInfo(id, name, desc, iconId,
                    completed, percent, criteriaDone, criteriaTotal,
                    display.getFrame().ordinal(),
                    id.contains(":") ? id.substring(0, id.indexOf(':')) : "minecraft",
                    parentId,
                    display.isHidden()));
        }
        NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new SyncAdvancementsPacket(list, canEditAdvancements(player), skipped));
    }

    private static int advancementDepth(Advancement advancement) {
        int depth = 0;
        Advancement parent = advancement.getParent();
        while (parent != null && depth < 64) {
            depth++;
            parent = parent.getParent();
        }
        return depth;
    }

    private static String advancementTitle(Advancement advancement) {
        var display = advancement.getDisplay();
        return display == null ? "" : display.getTitle().getString();
    }
}
