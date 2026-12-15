package com.infinitestats.bag;

import com.infinitestats.itemedit.ItemSort;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 本模组自带的「无尽背包」数据 —— 玩家随身的一本物品账，不占用原版 36 格。
 *
 * <h2>为什么不是一堆槽位</h2>
 * 拾取时「获得的东西直接进包」要求<b>永远不会因为空间不足而吞物品</b>，
 * 因此这里没有容量上限、也不做 64 个一格的堆叠：每种「物品 + NBT」只记一条
 * {@code (原型, 数量)}，数量用 {@code long}。原版容器那套 36 格 / 每种 64 个的约束
 * 在这里只会造成「背包满了掉一地」。
 *
 * <h2>匹配规则</h2>
 * 同物品同 NBT 才算同一条（{@link ItemStack#isSameItemSameTags}），与存储网络
 * 合并逻辑保持一致 —— 附魔 / 自定义名称不同的同名物品不会混在一起。
 *
 * <h2>并发</h2>
 * 只由服务端主线程读写（拾取事件、菜单动作、数据包处理都在主线程），因此不加锁。
 * 客户端不会拿到这个对象的实例（数据走 {@code SyncItemBagPacket}）。
 */
public final class ItemBag {

    /** 物品 id → 该物品的所有条目（同一物品不同 NBT 会有多条）。 */
    private final Map<ResourceLocation, List<Entry>> buckets = new LinkedHashMap<>();

    /** 条目总数（去重后的「种类数」）。 */
    private int kindCount;
    /** 所有条目的数量总和。 */
    private long totalCount;

    /** 流体 id（含 NBT）→ 该流体的账本条目。 */
    private final Map<FluidStack, FluidEntry> fluids = new LinkedHashMap<>();
    /** 流体种类数（去重后）。 */
    private int fluidKindCount;
    /** 全部流体的毫桶总量。 */
    private long totalFluidAmount;

    /**
     * 严格单调的时间戳序列：同一毫秒内连续存入/取出也要能分出先后，
     * 否则「全部存入」一次收 36 格会得到一堆相同时间，排序又退化成名称。
     */
    private long lastStamp;

    /** 一条记录：{@code proto} 的 count 恒为 1，真实数量在 {@link #count}。 */
    public static final class Entry {
        final ItemStack proto;
        long count;
        /** 首次进入背包的时间（毫秒），0 = 老存档没有记录。 */
        long insertedAt;
        /** 数量最后一次发生变化的时间（毫秒），0 = 老存档没有记录。 */
        long modifiedAt;

        Entry(ItemStack proto, long count, long insertedAt, long modifiedAt) {
            this.proto = proto;
            this.count = count;
            this.insertedAt = insertedAt;
            this.modifiedAt = modifiedAt;
        }

        public ItemStack prototype() {
            return proto;
        }

        public long count() {
            return count;
        }

        public long insertedAt() {
            return insertedAt;
        }

        public long modifiedAt() {
            return modifiedAt;
        }
    }

    /**
     * 一条流体记录：{@code proto} 只表示「哪种流体 + 哪份 NBT」，数量（mB）在 {@link #amount}，
     * 同样用 {@code long} 保存，不受原版单格上限约束。
     */
    public static final class FluidEntry {
        final FluidStack proto;
        long amount;
        long insertedAt;
        long modifiedAt;

        FluidEntry(FluidStack proto, long amount, long insertedAt, long modifiedAt) {
            this.proto = proto;
            this.amount = amount;
            this.insertedAt = insertedAt;
            this.modifiedAt = modifiedAt;
        }

        public FluidStack prototype() {
            return proto;
        }

        public long amount() {
            return amount;
        }

        public long insertedAt() {
            return insertedAt;
        }

        public long modifiedAt() {
            return modifiedAt;
        }
    }

    public int kindCount() {
        return kindCount;
    }

    public long totalCount() {
        return totalCount;
    }

    public boolean isEmpty() {
        return kindCount == 0;
    }

    public void clear() {
        buckets.clear();
        kindCount = 0;
        totalCount = 0;
        fluids.clear();
        fluidKindCount = 0;
        totalFluidAmount = 0;
    }

    // ======================== 流体账本 ========================

    public int fluidKindCount() {
        return fluidKindCount;
    }

    public long totalFluidAmount() {
        return totalFluidAmount;
    }

    public boolean hasFluids() {
        return fluidKindCount > 0;
    }

    /** 归一化流体键：只保留流体种类与 NBT，数量恒为 1（{@link FluidStack#equals} 本来就不看数量）。 */
    private static FluidStack fluidKey(FluidStack stack) {
        return stack == null || stack.isEmpty() ? FluidStack.EMPTY : new FluidStack(stack, 1);
    }

    /**
     * 存入流体。
     *
     * @param stack 要存入的流体（不会被修改；数量按 mB 计）
     * @return 没能存进去的数量（本实现无上限，正常恒为 0）
     */
    public long insertFluid(FluidStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        int amount = stack.getAmount();
        if (amount <= 0) return 0;

        FluidStack key = fluidKey(stack);
        if (key.isEmpty()) return amount;
        long now = nextStamp();
        FluidEntry e = fluids.get(key);
        if (e != null) {
            e.amount += amount;
            e.modifiedAt = now;
        } else {
            fluids.put(key, new FluidEntry(key.copy(), amount, now, now));
            fluidKindCount++;
        }
        totalFluidAmount += amount;
        return 0;
    }

    /** 某种流体当前存了多少（mB，只看流体与 NBT）。 */
    public long fluidCount(FluidStack template) {
        if (template == null || template.isEmpty()) return 0L;
        FluidEntry e = fluids.get(fluidKey(template));
        return e == null ? 0L : e.amount;
    }

    /**
     * 取出流体。
     *
     * @param template 模板（只看流体与 NBT，不看数量）
     * @param want     想要的数量（mB）
     * @return 实际取出的流体；取不到时为空（数量超过 {@link Integer#MAX_VALUE} 会被截断）
     */
    public FluidStack extractFluid(FluidStack template, long want) {
        if (template == null || template.isEmpty() || want <= 0) return FluidStack.EMPTY;
        FluidStack key = fluidKey(template);
        if (key.isEmpty()) return FluidStack.EMPTY;
        FluidEntry e = fluids.get(key);
        if (e == null || e.amount <= 0) return FluidStack.EMPTY;

        long taken = Math.min(want, e.amount);
        if (taken <= 0) return FluidStack.EMPTY;
        e.amount -= taken;
        e.modifiedAt = nextStamp();
        totalFluidAmount -= taken;
        if (e.amount <= 0) {
            fluids.remove(key);
            fluidKindCount--;
        }
        return new FluidStack(e.proto, (int) Math.min(taken, Integer.MAX_VALUE));
    }

    /** 流体条目快照（按首次收容顺序）。 */
    public List<FluidEntry> fluidEntries() {
        return new ArrayList<>(fluids.values());
    }

    /**
     * 存入物品。
     *
     * @param stack 要存入的物品（不会被修改）
     * @return 没能存进去的数量（本实现无上限，正常恒为 0）
     */
    public long insert(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        long amount = stack.getCount();
        if (amount <= 0) return 0;

        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (id == null) return amount;

        long now = nextStamp();
        List<Entry> list = buckets.get(id);
        if (list == null) {
            list = new ArrayList<>(1);
            buckets.put(id, list);
        }
        for (Entry e : list) {
            if (ItemStack.isSameItemSameTags(e.proto, stack)) {
                e.count += amount;
                e.modifiedAt = now;
                totalCount += amount;
                return 0;
            }
        }
        ItemStack proto = stack.copy();
        proto.setCount(1);
        list.add(new Entry(proto, amount, now, now));
        kindCount++;
        totalCount += amount;
        return 0;
    }

    /**
     * 某个条目当前有多少个（只看物品与 NBT）。
     * <p>
     * 供外部存储做「模拟提取」用：RS / BD 在预览或自动合成时会先问能取多少，
     * 不能真的扣。
     */
    public long count(ItemStack template) {
        if (template == null || template.isEmpty()) return 0L;
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(template.getItem());
        if (id == null) return 0L;
        List<Entry> list = buckets.get(id);
        if (list == null) return 0L;
        for (Entry e : list) {
            if (ItemStack.isSameItemSameTags(e.proto, template)) return e.count;
        }
        for (Entry e : list) {
            if (sameItemAndTag(e.proto, template)) return e.count;
        }
        return 0L;
    }

    /**
     * 取出物品。
     *
     * @param template 模板（只看物品与 NBT，不看数量）
     * @param want     想要的数量（调用方负责不要超过 {@link Integer#MAX_VALUE}）
     * @return 实际取出的物品；取不到时为空
     */
    public ItemStack extract(ItemStack template, long want) {
        if (template == null || template.isEmpty() || want <= 0) return ItemStack.EMPTY;
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(template.getItem());
        if (id == null) return ItemStack.EMPTY;
        List<Entry> list = buckets.get(id);
        if (list == null) return ItemStack.EMPTY;

        // 先按原版口径匹配（含 capabilities）。
        for (int i = 0; i < list.size(); i++) {
            Entry e = list.get(i);
            if (!ItemStack.isSameItemSameTags(e.proto, template)) continue;
            return take(list, i, id, want);
        }
        // 饰品类物品的 stack 可能带运行时 capability，而同步包走 Forge 的 share tag，
        // 客户端回传的模板没有它。isSameItemSameTags 会连 capabilities 一起比，
        // 于是玩家看到的就是「点了取不出来」。退一步只比物品与 NBT。
        for (int i = 0; i < list.size(); i++) {
            Entry e = list.get(i);
            if (!sameItemAndTag(e.proto, template)) continue;
            return take(list, i, id, want);
        }
        return ItemStack.EMPTY;
    }

    /**
     * 同一种物品只有一条记录时按 id 取出（最后兜底：share tag 也可能改写 NBT）。
     * 有多条时不做猜测，避免取错玩家真正想要的那条。
     */
    public ItemStack extractOnly(ItemStack template, long want) {
        if (template == null || template.isEmpty() || want <= 0) return ItemStack.EMPTY;
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(template.getItem());
        if (id == null) return ItemStack.EMPTY;
        List<Entry> list = buckets.get(id);
        if (list == null || list.size() != 1) return ItemStack.EMPTY;
        return take(list, 0, id, want);
    }

    private ItemStack take(List<Entry> list, int index, ResourceLocation id, long want) {
        Entry e = list.get(index);
        long taken = Math.min(want, e.count);
        if (taken <= 0) return ItemStack.EMPTY;
        e.count -= taken;
        e.modifiedAt = nextStamp();
        totalCount -= taken;
        if (e.count <= 0) {
            list.remove(index);
            kindCount--;
            if (list.isEmpty()) buckets.remove(id);
        }
        ItemStack out = e.proto.copy();
        out.setCount((int) Math.min(taken, Integer.MAX_VALUE));
        return out;
    }

    private static boolean sameItemAndTag(ItemStack a, ItemStack b) {
        return a.getItem() == b.getItem() && java.util.Objects.equals(a.getTag(), b.getTag());
    }

    /**
     * 取出某个条目的全部。
     *
     * @return 取出的物品；{@link ItemStack#getCount()} 超过 {@link Integer#MAX_VALUE} 时
     *         会被截断（实际不可能达到，仅作保护）
     */
    public ItemStack extractAll(ItemStack template) {
        return extract(template, Integer.MAX_VALUE);
    }

    /** 展示用快照：数量被夹到 int 范围内，保证 {@link ItemStack} 合法。 */
    public List<ItemStack> snapshot() {
        List<ItemStack> out = new ArrayList<>(kindCount);
        for (List<Entry> list : buckets.values()) {
            for (Entry e : list) {
                ItemStack copy = e.proto.copy();
                copy.setCount((int) Math.min(e.count, Integer.MAX_VALUE));
                out.add(copy);
            }
        }
        return out;
    }

    /** 与 {@link #snapshot()} 相同，但带真实 {@code long} 数量，供界面显示大数字。 */
    public List<Entry> entries() {
        List<Entry> out = new ArrayList<>(kindCount);
        for (List<Entry> list : buckets.values()) {
            out.addAll(list);
        }
        return out;
    }

    /**
     * 给排序用的时间来源：按「物品 + NBT」查条目上记录的存入 / 修改时间。
     * <p>
     * 这两个时间由账本自己维护并随玩家数据落盘，不是「本次会话第一次看到」，
     * 因此退出重进、换维度、死亡重生之后排序仍然成立。
     */
    public ItemSort.TimeSource timeSource() {
        return new ItemSort.TimeSource() {
            @Override
            public long inserted(ItemStack stack) {
                return timeOf(stack, true);
            }

            @Override
            public long modified(ItemStack stack) {
                return timeOf(stack, false);
            }
        };
    }

    private long timeOf(ItemStack stack, boolean inserted) {
        if (stack == null || stack.isEmpty()) return 0L;
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (id == null) return 0L;
        List<Entry> list = buckets.get(id);
        if (list == null) return 0L;
        for (Entry e : list) {
            if (ItemStack.isSameItemSameTags(e.proto, stack)) {
                return inserted ? e.insertedAt : e.modifiedAt;
            }
        }
        return 0L;
    }

    /** 取一个严格递增的时间戳：同一毫秒内的连续操作也不会并列。 */
    private long nextStamp() {
        long now = System.currentTimeMillis();
        if (now <= lastStamp) now = lastStamp + 1;
        lastStamp = now;
        return now;
    }

    public void copyFrom(ItemBag other) {
        clear();
        if (other == null) return;
        for (Map.Entry<ResourceLocation, List<Entry>> bucket : other.buckets.entrySet()) {
            List<Entry> copy = new ArrayList<>(bucket.getValue().size());
            for (Entry src : bucket.getValue()) {
                copy.add(new Entry(src.proto.copyWithCount(1), src.count,
                        src.insertedAt, src.modifiedAt));
            }
            buckets.put(bucket.getKey(), copy);
        }
        kindCount = other.kindCount;
        totalCount = other.totalCount;
        for (FluidEntry src : other.fluids.values()) {
            FluidStack proto = new FluidStack(src.proto, 1);
            fluids.put(proto, new FluidEntry(proto, src.amount, src.insertedAt, src.modifiedAt));
        }
        fluidKindCount = other.fluidKindCount;
        totalFluidAmount = other.totalFluidAmount;
        lastStamp = other.lastStamp;
    }

    // ======================== 序列化 ========================

    public CompoundTag save() {
        CompoundTag root = new CompoundTag();
        ListTag list = new ListTag();
        for (Entry e : entries()) {
            CompoundTag tag = new CompoundTag();
            tag.put("Item", e.proto.copyWithCount(1).save(new CompoundTag()));
            tag.putLong("Count", e.count);
            // 时间戳跟着存档走：存入 / 修改时间排序在重启后依然是真实顺序
            tag.putLong("Inserted", e.insertedAt);
            tag.putLong("Modified", e.modifiedAt);
            list.add(tag);
        }
        root.put("Entries", list);
        ListTag fluidList = new ListTag();
        for (FluidEntry e : fluids.values()) {
            CompoundTag tag = new CompoundTag();
            CompoundTag fluidTag = new CompoundTag();
            e.proto.writeToNBT(fluidTag);
            tag.put("Fluid", fluidTag);
            tag.putLong("Amount", e.amount);
            tag.putLong("Inserted", e.insertedAt);
            tag.putLong("Modified", e.modifiedAt);
            fluidList.add(tag);
        }
        root.put("Fluids", fluidList);
        root.putLong("LastStamp", lastStamp);
        return root;
    }

    public void load(CompoundTag root) {
        clear();
        if (root == null) return;
        ListTag list = root.getList("Entries", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag tag = list.getCompound(i);
            ItemStack proto = ItemStack.of(tag.getCompound("Item"));
            long count = tag.getLong("Count");
            if (proto.isEmpty() || count <= 0) continue;

            long insertedAt = tag.getLong("Inserted");
            long modifiedAt = tag.getLong("Modified");
            if (modifiedAt <= 0) modifiedAt = insertedAt;
            lastStamp = Math.max(lastStamp, Math.max(insertedAt, modifiedAt));

            ResourceLocation id = BuiltInRegistries.ITEM.getKey(proto.getItem());
            if (id == null) continue;
            List<Entry> existing = buckets.get(id);
            if (existing == null) {
                existing = new ArrayList<>(1);
                buckets.put(id, existing);
            }
            ItemStack one = proto.copyWithCount(1);
            boolean merged = false;
            for (Entry e : existing) {
                if (ItemStack.isSameItemSameTags(e.proto, one)) {
                    e.count += count;
                    e.insertedAt = earlier(e.insertedAt, insertedAt);
                    e.modifiedAt = Math.max(e.modifiedAt, modifiedAt);
                    totalCount += count;
                    merged = true;
                    break;
                }
            }
            if (!merged) {
                existing.add(new Entry(one, count, insertedAt, modifiedAt));
                kindCount++;
                totalCount += count;
            }
        }
        ListTag fluidList = root.getList("Fluids", Tag.TAG_COMPOUND);
        for (int i = 0; i < fluidList.size(); i++) {
            CompoundTag tag = fluidList.getCompound(i);
            FluidStack loaded = FluidStack.loadFluidStackFromNBT(tag.getCompound("Fluid"));
            long amount = tag.getLong("Amount");
            if (loaded.isEmpty() || amount <= 0) continue;

            long insertedAt = tag.getLong("Inserted");
            long modifiedAt = tag.getLong("Modified");
            if (modifiedAt <= 0) modifiedAt = insertedAt;
            lastStamp = Math.max(lastStamp, Math.max(insertedAt, modifiedAt));

            FluidStack key = new FluidStack(loaded, 1);
            FluidEntry existing = fluids.get(key);
            if (existing != null) {
                existing.amount += amount;
                existing.insertedAt = earlier(existing.insertedAt, insertedAt);
                existing.modifiedAt = Math.max(existing.modifiedAt, modifiedAt);
            } else {
                fluids.put(key, new FluidEntry(key.copy(), amount, insertedAt, modifiedAt));
                fluidKindCount++;
            }
            totalFluidAmount += amount;
        }
        lastStamp = Math.max(lastStamp, root.getLong("LastStamp"));
    }

    /** 合并重复条目时取更早的存入时间（0 视为「没有记录」）。 */
    private static long earlier(long a, long b) {
        if (a <= 0) return b;
        if (b <= 0) return a;
        return Math.min(a, b);
    }
}
