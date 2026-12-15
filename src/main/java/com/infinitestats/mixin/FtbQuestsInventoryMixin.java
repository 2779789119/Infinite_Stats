package com.infinitestats.mixin;

import com.infinitestats.compat.FtbQuestsCompat;
import dev.ftb.mods.ftbquests.util.FTBQuestsInventoryListener;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collection;

/**
 * 让 FTB Quests 的「物品检测」任务看见本模组的无尽背包。
 * <p>
 * FTB 统计玩家物品只有两个出口（都在 {@code FTBQuestsInventoryListener} 里）：
 * 按物品类型取、取全部非空栈。任务的正处于这里读它们，所以在这两个方法返回时把
 * 无尽背包的条目追加进去就够了 —— 任务自己的累加 / 截断逻辑完全不用碰。
 * <p>
 * 另外在 {@code detect} 入口记下「这次扫的是哪个玩家」：那两个取值方法没有玩家参数，
 * 而背包是挂在玩家身上的。
 * <p>
 * 目标类在 FTB Quests 里，模组没装时由 {@code InfiniteStatsMixinPlugin} 直接跳过；
 * 方法名对不上时注入失败也不会崩（{@code defaultRequire: 0}），最坏情况就是本联动不生效。
 * <p>
 * 注意：这两个取值方法<b>从 FTB Quests 2001.4.14 才有</b>。更早的 2001.x 里任务自己遍历
 * {@code player.getInventory().items}，没有可追加的出口，那部分由 {@code FtbTaskCompat}
 * 在 {@code submitTask} 结束后补算（见 {@link FtbQuestsCompat#hasInventorySummaryApi()}）。
 */
@Mixin(value = FTBQuestsInventoryListener.class, remap = false)
public class FtbQuestsInventoryMixin {

    /**
     * {@code detect(ServerPlayer, ItemStack, long)} 是 FTB 每次重扫的唯一入口，
     * 先在这里记下玩家，后面追加背包条目时才有据可查。
     */
    @Inject(method = "detect", at = @At("HEAD"))
    private static void infinitestats$rememberPlayer(ServerPlayer player, ItemStack craftedItem,
                                                     long sourceTask, CallbackInfo ci) {
        FtbQuestsCompat.beginScan(player);
    }

    /** 任务指定了具体物品：返回「物品栏里的 + 背包里的」。 */
    @Inject(method = "getStacksForPlayerOfType", at = @At("RETURN"), cancellable = true)
    private static void infinitestats$addBagItems(Item item,
                                                  CallbackInfoReturnable<Collection<ItemStack>> cir) {
        cir.setReturnValue(FtbQuestsCompat.appendForItem(cir.getReturnValue(), item));
    }

    /** 任务用的是物品过滤器：要求全量清单，同样把背包条目并进去。 */
    @Inject(method = "getAllNonEmptyStacksForPlayer", at = @At("RETURN"), cancellable = true)
    private static void infinitestats$addBagItemsAll(
            CallbackInfoReturnable<Collection<ItemStack>> cir) {
        cir.setReturnValue(FtbQuestsCompat.appendAll(cir.getReturnValue()));
    }
}
