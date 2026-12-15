package com.infinitestats.client.ui;

import com.infinitestats.network.NetworkHandler;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.StatType;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;
import com.infinitestats.client.screen.BagStationScreen;
import com.infinitestats.network.packet.crafting.AnvilOpenPacket;
import com.infinitestats.network.packet.crafting.CraftingOpenPacket;
import com.infinitestats.network.packet.crafting.EnderChestOpenPacket;
import com.infinitestats.network.packet.crafting.PortableToolOpenPacket;
import com.infinitestats.network.packet.furnace.FurnaceOpenPacket;
import com.infinitestats.network.packet.stats.ModifyStatPacket;

/**
 * 无尽背包界面右侧工具条用的随身站点清单与操作。
 * <p>
 * 与 {@link PortableToolsScreen} 共用同一套语义：
 * <ul>
 *   <li><b>左键</b>：未解锁 → 花点数解锁；已解锁 → 在背包界面内嵌打开；</li>
 *   <li><b>右键</b>：关闭该工具并退还投入的点数。</li>
 * </ul>
 * 解锁 / 退还都复用属性面板的 {@code ModifyStatPacket}，点数结算全在服务端。
 * <p>
 * 这里只放「清单 + 小动作」，绘制与命中交给调用方，背包界面和合并界面共用一份。
 */
public final class BagTools {

    private BagTools() {}

    /** 工具条里能出现的随身工具（背包自己排除）。顺序即格子顺序。 */
    public static final List<String> IDS = List.of(
            "portable_crafting",
            "portable_furnace",
            "portable_anvil",
            "portable_smithing",
            "portable_ender_chest",
            "portable_enchanting",
            "portable_stonecutter",
            "portable_loom",
            "portable_cartography",
            "portable_grindstone",
            "portable_brewing",
            "portable_salvage");

    /** 工具格子里画的图标（都取原版方块物品）。 */
    public static ItemStack icon(String id) {
        return switch (id) {
            case "portable_crafting" -> new ItemStack(Items.CRAFTING_TABLE);
            case "portable_furnace" -> new ItemStack(Items.FURNACE);
            case "portable_anvil" -> new ItemStack(Items.ANVIL);
            case "portable_smithing" -> new ItemStack(Items.SMITHING_TABLE);
            case "portable_ender_chest" -> new ItemStack(Items.ENDER_CHEST);
            case "portable_enchanting" -> new ItemStack(Items.ENCHANTING_TABLE);
            case "portable_stonecutter" -> new ItemStack(Items.STONECUTTER);
            case "portable_loom" -> new ItemStack(Items.LOOM);
            case "portable_cartography" -> new ItemStack(Items.CARTOGRAPHY_TABLE);
            case "portable_grindstone" -> new ItemStack(Items.GRINDSTONE);
            case "portable_brewing" -> new ItemStack(Items.BREWING_STAND);
            case "portable_salvage" -> new ItemStack(Items.BLAST_FURNACE);
            default -> ItemStack.EMPTY;
        };
    }

    /** 工具是否可用：有效等级 &gt; 0，天然尊重「功能开关」把整条关掉的情况。 */
    public static boolean unlocked(PlayerStats stats, String id) {
        return stats != null && stats.getEffectiveStatLevel(id) > 0;
    }

    /** 解锁还差多少点（按开关型属性的可投入点数算，至少 1）。 */
    public static long unlockCost(PlayerStats stats, String id) {
        StatType stat = StatType.fromId(id);
        if (stat == null || stats == null) return 1;
        long level = stats.getStatLevel(stat);
        return Math.max(1, stat.getMaxLevel() - level);
    }

    /** 左键解锁：本地先校验，成功才发服务端（服务端会再结算一次）。 */
    public static void requestUnlock(PlayerStats stats, String id) {
        StatType stat = StatType.fromId(id);
        if (stat == null || stats == null) return;
        if (stats.getStatLevel(stat) >= stat.getMaxLevel()) {
            message(Component.translatable("message.infinitestats.tools_feature_disabled"));
            return;
        }
        long needed = unlockCost(stats, id);
        if (stats.getAvailablePoints() < needed) {
            message(Component.translatable("message.infinitestats.not_enough_points"));
            return;
        }
        if (!stats.addPoints(stat, needed)) {
            message(Component.translatable("message.infinitestats.not_enough_points"));
            return;
        }
        NetworkHandler.CHANNEL.sendToServer(new ModifyStatPacket(id, needed));
    }

    /** 右键关闭：把投进去的点数原样退回来。 */
    public static void refund(PlayerStats stats, String id) {
        StatType stat = StatType.fromId(id);
        if (stat == null || stats == null) return;
        long level = stats.getStatLevel(stat);
        if (level <= 0) return;
        if (!stats.removePoints(stat, level)) return;
        NetworkHandler.CHANNEL.sendToServer(new ModifyStatPacket(id, -level));
    }

    /** 点击已解锁的工具：请求服务端开菜单，客户端在开屏事件里换成合并界面。 */
    public static void open(String id) {
        BagStationScreen.setPendingTool(id);
        switch (id) {
            case "portable_crafting" ->
                    NetworkHandler.CHANNEL.sendToServer(new CraftingOpenPacket());
            case "portable_furnace" ->
                    NetworkHandler.CHANNEL.sendToServer(new FurnaceOpenPacket());
            case "portable_anvil" ->
                    NetworkHandler.CHANNEL.sendToServer(new AnvilOpenPacket());
            case "portable_ender_chest" ->
                    NetworkHandler.CHANNEL.sendToServer(new EnderChestOpenPacket());
            default ->
                    NetworkHandler.CHANNEL.sendToServer(new PortableToolOpenPacket(id));
        }
    }

    private static void message(Component text) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.displayClientMessage(text, true);
    }

    /** 工具显示名（属性面板同一个键）。 */
    public static Component name(String id) {
        return Component.translatable("stat.infinitestats." + id).withStyle(ChatFormatting.RESET);
    }
}
