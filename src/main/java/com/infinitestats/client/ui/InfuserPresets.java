package com.infinitestats.client.ui;

import net.minecraftforge.registries.ForgeRegistries;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.enchantment.Enchantment;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 随身「进阶高级附魔台」的附魔预设（客户端保存）。
 * <p>
 * 按<b>物品注册名</b>分组：每件物品（钻石剑 / 镐 / 书…）各自最多 {@link #MAX_PER_ITEM} 套，
 * 一套就是「附魔 id → 等级」的完整目标配置。套用时只取该物品当前可选、且不超过等级上限的那些条目，
 * 所以同一套预设可以安全地套到同类物品上。
 * <p>
 * 存盘位置：{@code config/infinite_stats-infuser-presets.json}，纯客户端、不进存档、多人服也能用
 * （价格与结算依旧由服务端重算，预设只是帮玩家把选择填好）。
 */
public final class InfuserPresets {

    /** 每件物品最多保存几套预设（界面右侧一列正好放得下）。 */
    public static final int MAX_PER_ITEM = 5;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** 一条预设：附魔注册名 → 等级。 */
    public static final class Preset {
        public Map<String, Integer> levels = new LinkedHashMap<>();
    }

    /** 存档根：物品注册名 → 预设列表。 */
    private static final class Data {
        Map<String, List<Preset>> items = new LinkedHashMap<>();
    }

    private static Data data;
    private static boolean loaded;

    private InfuserPresets() {}

    // ========== 持久化 ==========

    private static Path path() {
        return Minecraft.getInstance().gameDirectory.toPath()
                .resolve("config").resolve("infinite_stats-infuser-presets.json");
    }

    private static void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        data = new Data();
        Path file = path();
        if (!Files.exists(file)) return;
        try (Reader reader = Files.newBufferedReader(file)) {
            Data read = GSON.fromJson(reader, Data.class);
            if (read != null && read.items != null) data = read;
        } catch (Exception ignored) {
            // 文件损坏就当没有预设，不能让界面打不开
        }
    }

    private static void flush() {
        try {
            Path file = path();
            Files.createDirectories(file.getParent());
            try (Writer writer = Files.newBufferedWriter(file)) {
                GSON.toJson(data, writer);
            }
        } catch (Exception ignored) {
            // 写盘失败不影响本次会话里已经保存的预设
        }
    }

    // ========== 查询 / 修改 ==========

    /** 该物品的预设列表（只读，界面直接遍历；没有时返回空表）。 */
    public static List<Preset> forItem(String itemId) {
        if (itemId == null || itemId.isEmpty()) return List.of();
        ensureLoaded();
        List<Preset> list = data.items.get(itemId);
        return list == null ? List.of() : list;
    }

    /**
     * 把当前选择存成一套新预设（只存等级 &gt; 0 的条目）。
     *
     * @return 结果：0 = 已保存，1 = 已经是上限，2 = 没有可保存的条目
     */
    public static int save(String itemId, Map<Enchantment, Integer> selection) {
        if (itemId == null || itemId.isEmpty()) return 2;
        ensureLoaded();
        List<Preset> list = data.items.computeIfAbsent(itemId, k -> new ArrayList<>());
        if (list.size() >= MAX_PER_ITEM) return 1;

        Preset preset = new Preset();
        for (Map.Entry<Enchantment, Integer> entry : selection.entrySet()) {
            if (entry.getValue() == null || entry.getValue() <= 0) continue;
            ResourceLocation id = ForgeRegistries.ENCHANTMENTS.getKey(entry.getKey());
            if (id == null) continue;
            preset.levels.put(id.toString(), entry.getValue());
        }
        if (preset.levels.isEmpty()) return 2;
        list.add(preset);
        flush();
        return 0;
    }

    /** 删除某件物品的第 index 套预设。 */
    public static void remove(String itemId, int index) {
        ensureLoaded();
        List<Preset> list = data.items.get(itemId);
        if (list == null || index < 0 || index >= list.size()) return;
        list.remove(index);
        if (list.isEmpty()) data.items.remove(itemId);
        flush();
    }

    /** 把预设里的附魔 id 还原成附魔对象，找不到（模组被卸载）时返回 null。 */
    public static Enchantment resolve(String enchantmentId) {
        try {
            ResourceLocation id = ResourceLocation.tryParse(enchantmentId);
            return id == null ? null : ForgeRegistries.ENCHANTMENTS.getValue(id);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 该预设套到当前物品上时的等级（已被 {@code capOf} 夹过）。 */
    public static Map<Enchantment, Integer> resolved(Preset preset,
                                                     java.util.function.ToIntFunction<Enchantment> capOf) {
        Map<Enchantment, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : preset.levels.entrySet()) {
            Enchantment enchantment = resolve(entry.getKey());
            if (enchantment == null) continue;
            int level = Math.max(0, entry.getValue());
            int cap = capOf.applyAsInt(enchantment);
            out.put(enchantment, Math.min(level, cap));
        }
        return out;
    }

    /** 预设内容摘要（提示框用）。 */
    public static List<String> describe(Preset preset) {
        List<String> lines = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : preset.levels.entrySet()) {
            Enchantment enchantment = resolve(entry.getKey());
            String name = enchantment == null
                    ? entry.getKey()
                    : enchantment.getFullname(1).getString();
            lines.add("§f" + name + " " + entry.getValue());
        }
        return lines;
    }
}
