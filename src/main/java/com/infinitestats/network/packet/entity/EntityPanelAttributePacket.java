package com.infinitestats.network.packet.entity;

import com.infinitestats.handler.AttributeLockHandler;
import com.infinitestats.util.AttributeValueMath;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.util.Mth;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import static com.infinitestats.network.NetworkHandler.canEditEntity;

/**
 * 生物面板：客户端 → 服务器，把某条属性的**最终值**设为指定数值。
 * <p>
 * 包里传的是<b>玩家想看到的那个最终值</b>，服务端按原版公式反算出基础值再写
 * （见 {@code AttributeValueMath#baseForFinal}）—— 因为只有基础值会被存档，
 * 而修饰符属于药水 / 装备 / 其它模组，不能去动。
 * <p>
 * 与开关同一条权限链（{@link #canEditEntity}）；目标值会先夹进属性自己的取值范围
 * （{@code RangedAttribute} 的 min / max），改「生命上限」后会把当前生命夹回上限之内。
 * 属性值的同步走原版机制（{@code ClientboundUpdateAttributesPacket}），不需要额外回包 ——
 * 客户端面板每 10 tick 重读一次本地实体，权威值会自动盖掉乐观更新。
 */
public final class EntityPanelAttributePacket {
    private final int entityId;
    private final String attributeId;
    /** 目标**最终值**（不是基础值）。 */
    private final double targetValue;

    public EntityPanelAttributePacket(int entityId, String attributeId, double targetValue) {
        this.entityId = entityId;
        this.attributeId = attributeId;
        this.targetValue = targetValue;
    }

    public static void encode(EntityPanelAttributePacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.entityId);
        buf.writeUtf(msg.attributeId);
        buf.writeDouble(msg.targetValue);
    }

    public static EntityPanelAttributePacket decode(FriendlyByteBuf buf) {
        return new EntityPanelAttributePacket(buf.readVarInt(), buf.readUtf(), buf.readDouble());
    }

    public static void handle(EntityPanelAttributePacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;

            Entity target = player.level().getEntity(msg.entityId);
            if (!(target instanceof LivingEntity living) || !canEditEntity(player, target)) return;

            ResourceLocation id = ResourceLocation.tryParse(msg.attributeId);
            net.minecraft.world.entity.ai.attributes.Attribute attribute =
                    id == null ? null : ForgeRegistries.ATTRIBUTES.getValue(id);
            if (attribute == null) return;

            AttributeInstance instance = living.getAttribute(attribute);
            if (instance == null) return;

            double wanted = msg.targetValue;
            if (!Double.isFinite(wanted)) return;
            // 取值范围：RangedAttribute 自带 min / max（没有范围的属性不夹）
            if (attribute instanceof net.minecraft.world.entity.ai.attributes.RangedAttribute ranged) {
                wanted = Mth.clamp(wanted, ranged.getMinValue(), ranged.getMaxValue());
            }
            // 反算基础值：最终值 = (base + Σ加法) × (1 + Σ乘基) × Π(1 + Σ乘总)
            double base = AttributeValueMath.baseForFinal(instance, wanted);
            if (Double.isNaN(base)) return;

            try {
                instance.setBaseValue(base);
            } catch (Throwable ignored) {
                return; // 个别属性在特殊状态下会拒绝写入（如 dirty 锁定），当作没改
            }
            // 生命上限被改小后，当前生命要跟着夹回来，否则会顶着一截超出上限的血
            if (attribute == net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH) {
                living.setHealth(Math.min(living.getHealth(), living.getMaxHealth()));
            }
            // 这条属性如果正被锁定，锁的目标要跟着改 —— 否则下一 tick 就被压回旧值
            try {
                AttributeLockHandler.onAttributeEdited(living, msg.attributeId, wanted, base);
            } catch (Throwable ignored) {
                // 锁定更新失败不影响这次写入本身
            }
        });
        ctx.get().setPacketHandled(true);
    }
}
