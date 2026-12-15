package com.infinitestats.network.packet.world;

import com.infinitestats.Config;
import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import java.util.*;

/**
 * 天气切换（客户端 → 服务器）：把**主世界**天气直接设成指定档位。
 * <p>
 * 档位 id：{@code clear} 晴 / {@code rain} 下雨 / {@code thunder} 雷暴；
 * 传空串或认不出的值时退回旧行为（按 晴 → 雨 → 雷 → 晴 循环），
 * 这样天气面板与旧的「一键循环」入口可以共用同一个包。
 * <p>
 * 天气本身是维度级的：玩家在下界 / 末地时切换的仍是主世界天气，这样入口在任何维度都有意义。
 */
public final class WeatherControlPacket {

    /** 「晴天」档位 id。 */
    public static final String CLEAR = "clear";
    /** 「下雨」档位 id。 */
    public static final String RAIN = "rain";
    /** 「雷暴」档位 id。 */
    public static final String THUNDER = "thunder";

    /** 目标档位 id；空串 = 切下一档。 */
    private final String weather;

    public WeatherControlPacket() {
        this("");
    }

    public WeatherControlPacket(String weather) {
        this.weather = weather == null ? "" : weather;
    }

    public static void encode(WeatherControlPacket msg, FriendlyByteBuf buf) {
        buf.writeUtf(msg.weather);
    }

    public static WeatherControlPacket decode(FriendlyByteBuf buf) {
        return new WeatherControlPacket(buf.readUtf());
    }

    public static void handle(WeatherControlPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
                if (!stats.isToggleActive("weather_control")) {
                    player.sendSystemMessage(
                            Component.translatable("message.infinitestats.weather_locked"));
                    return;
                }
                ServerLevel level = player.server.getLevel(Level.OVERWORLD);
                if (level == null) level = player.serverLevel();
                int duration = Config.WEATHER_CYCLE_DURATION.get();

                String id = msg.weather.trim().toLowerCase(Locale.ROOT);
                if (id.isEmpty()) {
                    // 认不出目标档位：按旧行为循环一档
                    id = level.isThundering() ? CLEAR : level.isRaining() ? THUNDER : RAIN;
                }

                Component result = switch (id) {
                    case CLEAR -> {
                        level.setWeatherParameters(duration, 0, false, false);
                        yield Component.translatable("message.infinitestats.weather.clear");
                    }
                    case RAIN -> {
                        level.setWeatherParameters(0, duration, true, false);
                        yield Component.translatable("message.infinitestats.weather.rain");
                    }
                    default -> {
                        level.setWeatherParameters(0, duration, true, true);
                        yield Component.translatable("message.infinitestats.weather.thunder");
                    }
                };
                player.sendSystemMessage(
                        Component.translatable("message.infinitestats.weather_set", result));
            });
        });
        ctx.get().setPacketHandled(true);
    }
}
