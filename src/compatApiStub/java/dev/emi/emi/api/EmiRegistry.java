package dev.emi.emi.api;

import dev.emi.emi.api.recipe.handler.EmiRecipeHandler;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;

/**
 * EMI 的编译期存根，<b>不进 jar</b>。
 * <p>
 * 只抄了注册配方处理器这一个方法。注意第二个参数是 {@link EmiRecipeHandler}（不是
 * {@code StandardRecipeHandler}）—— 与真实接口保持同一描述符，否则运行时找不到方法。
 */
public interface EmiRegistry {

    <T extends AbstractContainerMenu> void addRecipeHandler(MenuType<T> type,
                                                            EmiRecipeHandler<T> handler);
}
