package com.infinitestats.bag;

import com.infinitestats.stats.PlayerStatsProvider;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.attachment.IAttachmentHolder;
import net.neoforged.neoforge.attachment.IAttachmentSerializer;
import net.neoforged.neoforge.registries.DeferredHolder;

/**
 * 「无尽背包」的 Data Attachment 提供者。
 * <p>
 * 数据只挂在玩家身上并由 NeoForge 随 playerdata 一起落盘；客户端也有一份（恒为空），
 * 因为它从不参与同步 —— 界面内容走 {@code SyncItemBagPacket}，客户端拿到的是只读列表。
 * <p>
 * 1.21.1 用 Data Attachment 取代了 1.20.1 的 Forge Capability：读取从
 * {@code player.getCapability(...).orElse(null)} 变成 {@code player.getData(ITEM_BAG)}，
 * 默认值由 {@code ItemBag::new} 提供，因此永远拿得到实例、不需要判空。
 */
public final class ItemBagProvider {

    /** 同步包来源：背包本身。 */
    public static final byte SOURCE_BAG = 0;
    /** 同步包来源：已连接的其它存储（RS / AE2 / BD / 汤姆 / 背包模组）。 */
    public static final byte SOURCE_NETWORK = 1;

    private static final IAttachmentSerializer<CompoundTag, ItemBag> SERIALIZER =
            new IAttachmentSerializer<>() {
                @Override
                public ItemBag read(IAttachmentHolder holder, CompoundTag tag, HolderLookup.Provider provider) {
                    ItemBag bag = new ItemBag();
                    bag.load(tag, provider);
                    return bag;
                }

                @Override
                public CompoundTag write(ItemBag attachment, HolderLookup.Provider provider) {
                    return attachment.save(provider);
                }
            };

    /**
     * 挂在玩家身上；{@code copyOnDeath()} 让死亡重生 / 换维度时 NeoForge 自己把背包搬到新实体上。
     * 复用 {@link PlayerStatsProvider#ATTACHMENT_TYPES} 这一个 DeferredRegister，
     * 因为它在模组入口已经注册到 MOD 总线了。
     */
    public static final DeferredHolder<AttachmentType<?>, AttachmentType<ItemBag>> ITEM_BAG =
            PlayerStatsProvider.ATTACHMENT_TYPES.register("item_bag",
                    () -> AttachmentType.builder(ItemBag::new)
                            .serialize(SERIALIZER)
                            .copyOnDeath()
                            .build());

    private ItemBagProvider() {
    }

    /** 取玩家的背包（客户端拿到的是恒为空的本地副本）。 */
    public static ItemBag get(Player player) {
        if (player == null) return new ItemBag();
        return player.getData(ITEM_BAG);
    }

    /** 死亡重生 / 换维度时把背包数据搬到新玩家实体上（{@code copyOnDeath()} 之外的兜底）。 */
    public static void copy(Player from, Player to) {
        if (from == null || to == null) return;
        to.getData(ITEM_BAG).copyFrom(from.getData(ITEM_BAG));
    }
}
