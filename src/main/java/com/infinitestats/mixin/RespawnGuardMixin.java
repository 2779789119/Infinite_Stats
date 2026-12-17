package com.infinitestats.mixin;

import com.infinitestats.handler.DefenseHandler;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 复活请求放行：原版 {@code handleClientCommand} 在 {@code PERFORM_RESPAWN} 分支上有一道
 * {@code if (this.player.getHealth() > 0.0F) return;} —— 服务端血量只要不是 0，点复活就完全没反应。
 * <p>
 * 这个判断的本意是防止「活着的人用复活包瞬移回出生点」。但客户端只会在死亡界面点击「重生」时
 * 发出 {@code PERFORM_RESPAWN}；一旦死亡界面已经弹给客户端、服务端又被任何一方（处决类模组的
 * 阶梯处决 / 其它模组的复活效果 / 无敌补血 / 本模组零血兜底）把血量拉回正数，玩家就会永久卡在
 * 死亡界面上：界面关不掉，点复活也无效，只能退出重连。
 * <p>
 * 因此这里把玩家主动发来的重生请求一律放行（假装血量为 0，让原版走正常复活流程：新建实体 /
 * 传送重生点 / 下发 Respawn 包），同时打上线程标记让 {@code PlayerListRespawnMixin} 不再把这次
 * 重生当成外部「强制干预」否决。上方线程标记只覆盖本次 {@code handleClientCommand} 调用，
 * 第三方模组直接调用的 {@code PlayerList#respawn} 仍按原规则受免死保护否决。
 */
@Mixin(ServerGamePacketListenerImpl.class)
@SuppressWarnings("null")
public abstract class RespawnGuardMixin {

    private static final boolean DEBUG_DEATH = Boolean.getBoolean("infinitestats.debugDeath");

    @Redirect(
            method = "handleClientCommand(Lnet/minecraft/network/protocol/game/ServerboundClientCommandPacket;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;getHealth()F")
    )
    private float infinitestats$allowRespawnAfterDeath(ServerPlayer player) {
        DefenseHandler.markClientRespawnRequest(player);
        float health = player.getHealth();
        if (health > 0.0F) {
            if (DEBUG_DEATH) {
                System.out.println("[infinitestats] allow client respawn request for dead-screen player: "
                        + player.getName().getString() + " health=" + health);
            }
            // 假装血量是 0，让原版走正常复活流程（新建实体 / 传送重生点 / 下发 Respawn 包）
            return 0.0F;
        }
        return health;
    }

    @Inject(
            method = "handleClientCommand(Lnet/minecraft/network/protocol/game/ServerboundClientCommandPacket;)V",
            at = @At("RETURN")
    )
    private void infinitestats$clearRespawnRequest(ServerboundClientCommandPacket packet, CallbackInfo ci) {
        DefenseHandler.clearClientRespawnRequest();
    }
}
