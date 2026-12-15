package com.infinitestats.network.packet.world;

import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.util.TeleportUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.resources.ResourceKey;
import net.minecraftforge.network.NetworkEvent;
import java.lang.reflect.Method;
import java.util.function.Supplier;
import java.util.*;

/** 客户端请求跨维度传送（需已开启 cross_dimension_teleport 开关）。 */
public final class CrossDimRequestPacket {
    private final String dimension;

    public CrossDimRequestPacket(String dimension) {
        this.dimension = dimension;
    }

    public static void encode(CrossDimRequestPacket msg, FriendlyByteBuf buf) {
        buf.writeUtf(msg.dimension == null ? "" : msg.dimension);
    }

    public static CrossDimRequestPacket decode(FriendlyByteBuf buf) {
        return new CrossDimRequestPacket(buf.readUtf());
    }

    public static void handle(CrossDimRequestPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            // 兼容别名（overworld / nether / end）与完整注册名（modid:dimension）
            String dimArg = msg.dimension.trim().toLowerCase(Locale.ROOT);
            ResourceLocation rl = switch (dimArg) {
                case "overworld" -> Level.OVERWORLD.location();
                case "nether" -> Level.NETHER.location();
                case "end" -> Level.END.location();
                default -> dimArg.indexOf(':') < 0
                        ? new ResourceLocation("minecraft", dimArg)
                        : new ResourceLocation(dimArg);
            };
            ResourceKey<Level> targetKey = ResourceKey.create(Registries.DIMENSION, rl);
            PlayerStats stats = player.getCapability(PlayerStatsProvider.PLAYER_STATS).orElse(null);
            if (stats == null || !stats.isToggleActive("cross_dimension_teleport")) {
                player.sendSystemMessage(Component.literal("未激活『跨维度传送』属性，无法跨维度传送"));
                return;
            }
            if (player.level().dimension() == targetKey) {
                player.sendSystemMessage(Component.literal("你已经在该维度"));
                return;
            }
            ServerLevel target = getOrLoadLevel(player.getServer(), targetKey);
            if (target == null) {
                player.sendSystemMessage(Component.literal("未知或无法加载的维度: " + rl + "（可用命令 /infstats crossdim 查看）"));
                return;
            }
            // 强制跨维度传送：绕过外部「维度进入权限」（不触发可取消的 EntityTravelToDimensionEvent）
            // 跨维度沿用原坐标容易落进岩浆湖 / 虚空 / 方块里，先换算成目标维度的安全落点
            BlockPos landing = TeleportUtil.findSafeLanding(target,
                    player.getX(), player.getY(), player.getZ());
            TeleportUtil.forceTeleportTo(player, target, landing.getX() + 0.5, landing.getY(), landing.getZ() + 0.5,
                    player.getYRot(), player.getXRot());
            player.sendSystemMessage(Component.literal("§a已跨维度传送到 §f" + rl));
        });
        ctx.get().setPacketHandled(true);
    }

    /**
     * 获取指定维度；若维度已注册（存在于 levelKeys）但当前尚未加载到内存，
     * 则通过反射调用 MinecraftServer#loadLevel() 按需加载（该方法仅补充缺失维度，
     * 不会重复加载已加载的维度），之后再尝试获取。
     */
    private static ServerLevel getOrLoadLevel(MinecraftServer server, ResourceKey<Level> key) {
        ServerLevel level = server.getLevel(key);
        if (level != null) return level;
        if (server.levelKeys().contains(key)) {
            try {
                Method loadLevel = MinecraftServer.class.getDeclaredMethod("loadLevel");
                loadLevel.setAccessible(true);
                loadLevel.invoke(server);
            } catch (Throwable ignored) {
                // 加载失败则下方再次获取，仍可能为 null，由调用方给出提示
            }
            level = server.getLevel(key);
        }
        return level;
    }
}
