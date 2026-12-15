package com.infinitestats.util;

import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.Optional;

/**
 * CompoundTag 的类型化读写工具。
 * <p>
 * 原版 {@link CompoundTag} 的读接口一律带默认值（{@code tag.getInt("x")} 缺键返回 0），
 * 所以「这个键到底存不存在」必须自己先 {@code contains(key, Tag.TAG_INT)}，写出来是一长串
 * if/else 样板，而且类型写错了（用 TAG_INT 判 TAG_LONG）编译器不会提醒。
 * <p>
 * 这里把两件事收在一起：
 * <ul>
 *   <li>{@code containsXxx} —— 带正确类型常量的存在性判断；</li>
 *   <li>{@code getOptionalXxx} —— 不存在时返回 {@link Optional#empty()}，让调用方显式处理
 *       「没存过」和「存的是默认值」这两种情况。</li>
 * </ul>
 * 所有方法对 {@code null} tag 一律安全（返回空 / 不存在）。
 */
public final class CompoundTagUtils {

    private CompoundTagUtils() {}

    // ======================== 存在性判断 ========================

    public static boolean containsByte(CompoundTag tag, String key) {
        return tag != null && tag.contains(key, Tag.TAG_BYTE);
    }

    public static boolean containsShort(CompoundTag tag, String key) {
        return tag != null && tag.contains(key, Tag.TAG_SHORT);
    }

    public static boolean containsInt(CompoundTag tag, String key) {
        return tag != null && tag.contains(key, Tag.TAG_INT);
    }

    public static boolean containsLong(CompoundTag tag, String key) {
        return tag != null && tag.contains(key, Tag.TAG_LONG);
    }

    public static boolean containsFloat(CompoundTag tag, String key) {
        return tag != null && tag.contains(key, Tag.TAG_FLOAT);
    }

    public static boolean containsDouble(CompoundTag tag, String key) {
        return tag != null && tag.contains(key, Tag.TAG_DOUBLE);
    }

    public static boolean containsString(CompoundTag tag, String key) {
        return tag != null && tag.contains(key, Tag.TAG_STRING);
    }

    public static boolean containsCompound(CompoundTag tag, String key) {
        return tag != null && tag.contains(key, Tag.TAG_COMPOUND);
    }

    public static boolean containsList(CompoundTag tag, String key) {
        return tag != null && tag.contains(key, Tag.TAG_LIST);
    }

    public static boolean containsBoolean(CompoundTag tag, String key) {
        return containsByte(tag, key);
    }

    // ======================== 可选读取 ========================

    public static Optional<Boolean> getOptionalBoolean(CompoundTag tag, String key) {
        return containsBoolean(tag, key) ? Optional.of(tag.getBoolean(key)) : Optional.empty();
    }

    public static Optional<Integer> getOptionalInt(CompoundTag tag, String key) {
        return containsInt(tag, key) ? Optional.of(tag.getInt(key)) : Optional.empty();
    }

    public static Optional<Long> getOptionalLong(CompoundTag tag, String key) {
        return containsLong(tag, key) ? Optional.of(tag.getLong(key)) : Optional.empty();
    }

    public static Optional<Float> getOptionalFloat(CompoundTag tag, String key) {
        return containsFloat(tag, key) ? Optional.of(tag.getFloat(key)) : Optional.empty();
    }

    public static Optional<Double> getOptionalDouble(CompoundTag tag, String key) {
        return containsDouble(tag, key) ? Optional.of(tag.getDouble(key)) : Optional.empty();
    }

    public static Optional<String> getOptionalString(CompoundTag tag, String key) {
        return containsString(tag, key) ? Optional.of(tag.getString(key)) : Optional.empty();
    }

    /** 读取子标签；键不存在或类型不对都返回 {@code null}。 */
    @Nullable
    public static CompoundTag getCompoundOrNull(CompoundTag tag, String key) {
        return containsCompound(tag, key) ? tag.getCompound(key) : null;
    }

    // ======================== 枚举 ========================

    /** 以枚举名存盘（不用 ordinal：以后在枚举中间插一项不会让所有旧存档错位）。 */
    public static <T extends Enum<T>> void putEnum(CompoundTag tag, String key, T value) {
        if (value == null) {
            tag.remove(key);
        } else {
            tag.putString(key, value.name());
        }
    }

    /** 读取枚举名；键不存在、名字拼错、枚举已删除都返回 {@code fallback}。 */
    public static <T extends Enum<T>> T getEnum(CompoundTag tag, String key, Class<T> type, T fallback) {
        Optional<String> name = getOptionalString(tag, key);
        if (name.isEmpty()) return fallback;
        try {
            return Enum.valueOf(type, name.get());
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }

    // ======================== 常用结构 ========================

    public static void putBlockPos(CompoundTag tag, String key, BlockPos pos) {
        tag.putLong(key, pos.asLong());
    }

    public static Optional<BlockPos> getOptionalBlockPos(CompoundTag tag, String key) {
        return containsLong(tag, key) ? Optional.of(BlockPos.of(tag.getLong(key))) : Optional.empty();
    }

    public static void putGlobalPos(CompoundTag tag, String key, GlobalPos pos) {
        CompoundTag child = new CompoundTag();
        child.putString("dimension", pos.dimension().location().toString());
        child.putLong("pos", pos.pos().asLong());
        tag.put(key, child);
    }

    public static Optional<GlobalPos> getOptionalGlobalPos(CompoundTag tag, String key) {
        CompoundTag child = getCompoundOrNull(tag, key);
        if (child == null) return Optional.empty();
        ResourceLocation dim = ResourceLocation.tryParse(child.getString("dimension"));
        if (dim == null) return Optional.empty();
        return Optional.of(GlobalPos.of(
                net.minecraft.resources.ResourceKey.create(
                        net.minecraft.core.registries.Registries.DIMENSION, dim),
                BlockPos.of(child.getLong("pos"))));
    }

    public static void putVec3(CompoundTag tag, String key, Vec3 vec) {
        CompoundTag child = new CompoundTag();
        child.putDouble("x", vec.x);
        child.putDouble("y", vec.y);
        child.putDouble("z", vec.z);
        tag.put(key, child);
    }

    public static Optional<Vec3> getOptionalVec3(CompoundTag tag, String key) {
        CompoundTag child = getCompoundOrNull(tag, key);
        if (child == null) return Optional.empty();
        return Optional.of(new Vec3(child.getDouble("x"), child.getDouble("y"), child.getDouble("z")));
    }

    public static void putAABB(CompoundTag tag, String key, AABB box) {
        CompoundTag child = new CompoundTag();
        child.putDouble("minX", box.minX);
        child.putDouble("minY", box.minY);
        child.putDouble("minZ", box.minZ);
        child.putDouble("maxX", box.maxX);
        child.putDouble("maxY", box.maxY);
        child.putDouble("maxZ", box.maxZ);
        tag.put(key, child);
    }

    public static Optional<AABB> getOptionalAABB(CompoundTag tag, String key) {
        CompoundTag child = getCompoundOrNull(tag, key);
        if (child == null) return Optional.empty();
        return Optional.of(new AABB(
                child.getDouble("minX"), child.getDouble("minY"), child.getDouble("minZ"),
                child.getDouble("maxX"), child.getDouble("maxY"), child.getDouble("maxZ")));
    }

    // ======================== 物品 / 文本 ========================

    /**
     * 写入物品；空栈时删掉键（而不是存一个空 CompoundTag），
     * 这样 {@code containsCompound(tag, key)} 就能直接当「这一格有没有东西」用。
     */
    public static void putItemStack(CompoundTag tag, String key, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            tag.remove(key);
        } else {
            tag.put(key, stack.save(new CompoundTag()));
        }
    }

    public static ItemStack getItemStack(CompoundTag tag, String key) {
        CompoundTag child = getCompoundOrNull(tag, key);
        if (child == null) return ItemStack.EMPTY;
        return ItemStack.of(child);
    }

    /** 原版把文本按 JSON 存；空文本同样删键。 */
    public static void putComponent(CompoundTag tag, String key, @Nullable Component component) {
        if (component == null) {
            tag.remove(key);
        } else {
            tag.putString(key, Component.Serializer.toJson(component));
        }
    }

    @Nullable
    public static Component getComponent(CompoundTag tag, String key) {
        Optional<String> json = getOptionalString(tag, key);
        if (json.isEmpty()) return null;
        return Component.Serializer.fromJson(json.get());
    }

    public static void putResourceLocation(CompoundTag tag, String key, ResourceLocation id) {
        tag.putString(key, id.toString());
    }

    @Nullable
    public static ResourceLocation getResourceLocation(CompoundTag tag, String key) {
        Optional<String> raw = getOptionalString(tag, key);
        return raw.map(ResourceLocation::tryParse).orElse(null);
    }
}
