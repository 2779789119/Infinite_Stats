package com.infinitestats.client;

import com.infinitestats.InfiniteStats;
import com.infinitestats.Config;
import com.infinitestats.menu.ModMenuTypes;
import com.infinitestats.crafting.PortableCraftingMenu;
import com.infinitestats.event.StatEventHandler;
import com.infinitestats.furnace.PortableFurnaceMenu;
import com.infinitestats.furnace.FurnaceFuelBufferMenu;
import com.infinitestats.furnace.FurnaceOrePriorityMenu;
import com.infinitestats.client.screen.PortableFurnaceScreen;
import com.infinitestats.client.screen.FurnaceOrePriorityScreen;
import com.infinitestats.handler.CooldownHandler;
import com.infinitestats.handler.MobilityHandler;
import com.infinitestats.handler.UtilityHandler;
import com.infinitestats.network.NetworkHandler;
import com.infinitestats.stats.PlayerStats;
import com.infinitestats.stats.PlayerStatsProvider;
import com.infinitestats.stats.StatType;
import com.infinitestats.entitypanel.EntityPanelWand;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.BrushItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.TridentItem;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingEntityUseItemEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.registries.ForgeRegistries;
import com.infinitestats.client.screen.EntityPickerScreen;
import com.infinitestats.client.screen.StatsScreen;
import com.infinitestats.client.screen.FurnaceFuelBufferScreen;
import com.infinitestats.client.screen.PortableSalvageScreen;
import com.infinitestats.client.screen.WaypointScreen;
import com.infinitestats.client.overlay.StatsHudOverlay;
import com.infinitestats.client.screen.PortableInfuserScreen;
import com.infinitestats.client.screen.BagStationScreen;
import com.infinitestats.client.screen.ItemEditorScreen;
import com.infinitestats.client.screen.AchievementManagerScreen;
import com.infinitestats.client.screen.PortableToolsScreen;
import com.infinitestats.client.screen.ItemBagScreen;
import com.infinitestats.client.screen.FurnaceProductBufferScreen;
import com.infinitestats.client.screen.PortableCraftingScreen;
import com.infinitestats.network.packet.bag.DepositContainerPacket;
import com.infinitestats.network.packet.bag.ItemBagActionPacket;

/**
 * 客户端事件处理器 — 处理按键输入和 GUI 覆盖层注册
 */
@Mod.EventBusSubscriber(modid = InfiniteStats.MODID, value = Dist.CLIENT)
public final class ClientEventHandler {

    // ========== 生物观察杖：右键空气打开「附近生物列表」 ==========

    /**
     * 手持生物观察杖右键空气 → 打开附近生物列表。
     * <p>
     * 右键空气只有客户端能感知（原版不发服务端包），所以界面上直接本地开；
     * 列表里的实体也是客户端已有的追踪数据。点选之后才由
     * {@code EntityPanelRequestPacket} 走服务端校验并下发权威的开关状态。
     */
    @SubscribeEvent
    public static void onRightClickEmpty(PlayerInteractEvent.RightClickEmpty event) {
        if (event.getHand() != InteractionHand.MAIN_HAND) return;
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || event.getEntity() != player) return;
        if (mc.screen != null) return;
        if (!EntityPanelWand.isWand(event.getItemStack())) return;

        boolean active = player.getCapability(PlayerStatsProvider.PLAYER_STATS)
                .map(stats -> stats.isToggleActive(EntityPanelWand.STAT_ID))
                .orElse(false);
        if (!active) return;
        mc.setScreen(new EntityPickerScreen());
    }

    // ========== 使用速度加速（客户端动画同步） ==========

    /**
     * 客户端侧同步，否则 eating/drinking 动画不会加速
     */
    @SubscribeEvent
    public static void onItemUseTick(LivingEntityUseItemEvent.Tick event) {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        if (event.getEntity() != player) return;
        if (event.getDuration() <= 0) return;

        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            boolean isBow = event.getItem().getItem() instanceof BowItem
                    || event.getItem().getItem() instanceof CrossbowItem
                    || event.getItem().getItem() instanceof TridentItem;

            // 刷子不参与加速（理由见服务端 StatEventHandler#onItemUseTick）：它的「刷」只发生在
            // onUseTick 的特定节拍上，跳步会把这些节拍整段跳过，表现为右键刷不动。
            if (event.getItem().getItem() instanceof BrushItem) return;

            float totalSpeed = 0;
            if (!isBow) {
                totalSpeed = stats.getStatValue(StatType.fromId("use_speed"));
            } else {
                totalSpeed = stats.getStatValue(StatType.fromId("bow_draw_speed"));
            }

            if (totalSpeed > 0) {
                int extraReduction = Math.max(1, (int) (totalSpeed * 100));
                // 与服务端保持一致：至少留 1 tick，别把这次使用压到 0
                event.setDuration(Math.max(1, event.getDuration() - extraReduction));
            }
        });
    }

    // ========== 冷却缩减（客户端同步） ==========

    /**
     * 客户端也持有自己的一份物品冷却（{@link LocalPlayer}），服务端那侧的加速不会同步过来。
     * 这里若不同步推进，客户端会认为物品仍在冷却而拦住使用，表现为"右键点了没反应"。
     * 算法与服务端 {@link CooldownHandler} 完全一致，保证两端步调相同、不会错位。
     */
    private static void accelerateCooldowns(LocalPlayer player) {
        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            float cap = CooldownHandler.maxReduction();
            float reduction = stats.getStatValue(StatType.fromId("cooldown_reduction"));
            if (reduction > cap) reduction = cap;
            // 与服务端共用同一套逻辑（含满额时的清除路径），避免两边算法漂移
            CooldownHandler.apply(player, stats, reduction);
        });
    }

    // ========== 界面 ==========

    /**
     * 从背包工具条点开随身工具时，把服务端开出来的原界面换成「背包 + 工具」的合并界面。
     * <p>
     * 只有刚点过工具（{@link BagStationScreen#setPendingTool(String)}）才会替换；
     * 其它任何容器界面照常打开。
     */
    @SubscribeEvent
    public static void onScreenOpening(net.minecraftforge.client.event.ScreenEvent.Opening event) {
        net.minecraft.client.gui.screens.Screen replacement =
                BagStationScreen.wrapOpening(event.getNewScreen());
        if (replacement != null) event.setNewScreen(replacement);
    }

    // ========== 按键处理 ==========

    @SubscribeEvent
    public static void onKeyInput(InputEvent.Key event) {
        var mc = Minecraft.getInstance();
        if (mc.player == null) return;

        // 打开属性面板
        while (ClientSetup.OPEN_STATS_KEY.consumeClick()) {
            mc.setScreen(new StatsScreen());
        }

        // 快速加点 — 直接打开属性面板（与 P 键相同效果）
        while (ClientSetup.QUICK_ADD_KEY.consumeClick()) {
            mc.setScreen(new StatsScreen());
        }

        // 开关 HUD 显示（不在 GUI 界面中触发，避免与 StatsScreen 的 Ctrl+H 冲突）
        while (ClientSetup.HUD_TOGGLE_KEY.consumeClick()) {
            if (mc.screen != null) break;
            ClientSettings.hudVisible = !ClientSettings.hudVisible;
            ClientSettings.save();
            if (mc.player != null) {
                String msg = ClientSettings.hudVisible
                        ? Component.translatable("message.infinitestats.hud_on").getString()
                        : Component.translatable("message.infinitestats.hud_off").getString();
                mc.player.displayClientMessage(Component.literal(msg), true);
            }
        }

        // 打开物品编辑器
        while (ClientSetup.OPEN_ITEM_EDITOR_KEY.consumeClick()) {
            if (mc.screen != null) break;
            if (!panelAvailable(mc, "item_editor")) break;
            mc.setScreen(new ItemEditorScreen());
        }

        // 打开成就管理器
        while (ClientSetup.OPEN_ACHIEVEMENTS_KEY.consumeClick()) {
            if (mc.screen != null) break;
            if (!panelAvailable(mc, "achievements")) break;
            mc.setScreen(new AchievementManagerScreen());
        }

        // 打开传送点面板
        while (ClientSetup.OPEN_WAYPOINT_KEY.consumeClick()) {
            if (mc.screen != null) break;
            if (!panelAvailable(mc, "waypoint")) break;
            mc.setScreen(new WaypointScreen());
        }

        // 打开随身工具面板
        while (ClientSetup.OPEN_TOOLS_KEY.consumeClick()) {
            if (mc.screen != null) break;
            if (!panelAvailable(mc, "tools")) break;
            mc.setScreen(new PortableToolsScreen());
        }

        // 打开「无尽背包」
        while (ClientSetup.OPEN_BAG_KEY.consumeClick()) {
            if (mc.screen != null) break;
            if (!bagUnlocked(mc)) {
                mc.player.displayClientMessage(
                        Component.translatable("message.infinitestats.bag.locked"), true);
                break;
            }
            ItemBagScreen.requestOpen(com.infinitestats.menu.ItemBagMenu.PARENT_NONE);
        }
    }

    /**
     * 退出世界时清掉背包缓存：否则换存档 / 换服务器后，打开界面的头几帧会先闪出
     * 上一个存档的物品，看起来像数据串了。
     */
    @SubscribeEvent
    public static void onLoggingOut(net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingOut event) {
        ClientItemBag.reset();
        ClientFluidBag.reset();
    }

    /** 玩家是否已解锁「无尽背包」（受「功能开关」影响）。 */
    static boolean bagUnlocked(Minecraft mc) {
        return mc.player != null && mc.player.getCapability(PlayerStatsProvider.PLAYER_STATS)
                .map(stats -> stats.isToggleActive("item_bag"))
                .orElse(false);
    }

    // ========== 原版物品栏里的「背包」按钮 ==========

    /** 当前物品栏界的背包按钮（拖动时改它的坐标）。 */
    private static net.minecraft.client.gui.components.Button inventoryBagButton;
    /** 右键按住拖动中。 */
    private static boolean draggingBagButton;
    private static double bagDragGrabX;
    private static double bagDragGrabY;

    private static final int BAG_BTN_W = 22;
    private static final int BAG_BTN_H = 18;

    /**
     * 给各种容器界面加一个「一键存入无尽背包」按钮。
     * <p>
     * 覆盖所有原版容器界面（箱子 / 熔炉 / 漏斗 / 工作台 / 各种模组机器……），
     * 点击把<b>容器自己的槽位</b>收进无尽背包，玩家背包不动。
     * <p>
     * 排除玩家背包界面：那里已经有「打开无尽背包」的按钮，而且它的槽位是盔甲 / 副手 /
     * 2×2 合成格，一键收会把身上的装备扒下来。创造模式物品栏同样排除 ——
     * 那里列的是「所有物品」，收一次等于把创造栏整页抄进背包。Curios 的饰品栏界面同理
     * 排除，见 {@link #isCuriosScreen}。
     */
    @SubscribeEvent
    public static void onContainerScreenInit(net.minecraftforge.client.event.ScreenEvent.Init.Post event) {
        if (!(event.getScreen() instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?> screen)) {
            return;
        }
        if (screen instanceof net.minecraft.client.gui.screens.inventory.InventoryScreen) return;
        if (screen instanceof net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen) return;
        if (isCuriosScreen(screen)) return;
        Minecraft mc = Minecraft.getInstance();
        if (!bagUnlocked(mc)) return;

        int x = screen.getGuiLeft() - 26;
        if (x < 2) x = screen.getGuiLeft() + screen.getXSize() + 4;
        x = net.minecraft.util.Mth.clamp(x, 0, screen.width - 24);
        int y = net.minecraft.util.Mth.clamp(screen.getGuiTop(), 0, screen.height - 20);

        net.minecraft.client.gui.components.Button button =
                net.minecraft.client.gui.components.Button.builder(
                                Component.translatable("gui.infinitestats.bag.deposit_short"),
                                b -> NetworkHandler.CHANNEL.sendToServer(
                                        new DepositContainerPacket()))
                        .bounds(x, y, 24, 20)
                        .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                                Component.translatable("gui.infinitestats.bag.deposit_tip")))
                        .build();
        event.addListener(button);

        // 「存」按钮下面的「自动存入」开关：只出现在纯存储容器上（箱子 / 木桶 / 潜影盒 /
        // 漏斗 / 发射器）。工作台、熔炉这类容器里放的是还要用的材料，自动清空会把配方一起收走，
        // 所以那里不挂这个开关，想收就手动点一次「存」。
        if (!com.infinitestats.bag.ContainerAutoDeposit.isStorageContainer(screen.getMenu())) return;

        int toggleY = y + 22;
        // 容器贴着屏幕底边时放到「存」按钮上面，避免被裁掉
        if (toggleY + 20 > screen.height) toggleY = y - 22;
        toggleY = net.minecraft.util.Mth.clamp(toggleY, 0, screen.height - 20);

        net.minecraft.client.gui.components.Button autoToggle =
                net.minecraft.client.gui.components.Button.builder(
                                autoDepositLabel(containerAutoDepositOn()),
                                b -> {
                                    NetworkHandler.CHANNEL.sendToServer(
                                            new ItemBagActionPacket(
                                                    ItemBagActionPacket.TOGGLE_CONTAINER_AUTO_DEPOSIT,
                                                    net.minecraft.world.item.ItemStack.EMPTY, 0));
                                    // 服务端快照回来前先在本地翻一下，按钮立刻有反馈
                                    LocalPlayer player = Minecraft.getInstance().player;
                                    if (player != null) {
                                        player.getCapability(PlayerStatsProvider.PLAYER_STATS)
                                                .ifPresent(stats -> stats.setContainerAutoDepositEnabled(
                                                        !stats.isContainerAutoDepositEnabled()));
                                    }
                                    b.setMessage(autoDepositLabel(containerAutoDepositOn()));
                                })
                        .bounds(x, toggleY, 24, 20)
                        .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                                Component.translatable("gui.infinitestats.bag.auto_deposit_tip")))
                        .build();
        event.addListener(autoToggle);
    }

    /** 容器界面「自动存入」开关是否开着（客户端属性数据未到时按关闭显示）。 */
    private static boolean containerAutoDepositOn() {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) return false;
        return player.getCapability(PlayerStatsProvider.PLAYER_STATS)
                .map(PlayerStats::isContainerAutoDepositEnabled)
                .orElse(false);
    }

    /** 「自动存入」开关的文字：开着绿、关着灰。 */
    private static Component autoDepositLabel(boolean on) {
        return Component.translatable(on
                ? "gui.infinitestats.bag.auto_deposit_on"
                : "gui.infinitestats.bag.auto_deposit_off");
    }

    /**
     * 是否是 Curios 的饰品栏界面（按类名反射判断，避免编译期依赖）。
     * <p>
     * 那里除了玩家背包就是佩戴中的饰品/装备槽，一键收会把身上的东西扒下来；而且这个界面
     * 几乎占满屏幕宽度，左右两侧都没有外部空间，按钮只能被挤到右上角、正好压住
     * 「饰品 / 背包」切换页签，所以整个界面都不挂这个按钮。
     */
    private static boolean isCuriosScreen(Object screen) {
        for (Class<?> type = screen.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getName().startsWith("top.theillusivec4.curios.")) return true;
        }
        return false;
    }

    /**
     * 在原版物品栏界面里挂一个「背包」入口 —— 玩家最自然的动作是打开 E 键物品栏，
     * 而不是记一个快捷键。
     *
     * <h2>位置</h2>
     * 位置是「相对物品栏窗口左上角的偏移」，存在 {@link ClientSettings#bagButtonX/Y}：
     * 换分辨率 / 改 GUI 缩放 / 拉开配方书时窗口整体移动，按钮跟着走而不是飘到屏幕角落。
     * 默认落在窗口内部右上方（2×2 结果格下方、配方书按钮同一排偏右），
     * 玩家可以<b>右键按住拖动</b>到任意位置（见 {@link #onBagButtonPress}）。
     *
     * <p>为什么不用 {@code Screen.mouseDragged} 转发：原版 {@code Screen} 只在
     * {@code button == 0} 时才把拖动事件交给 focused 控件，右键拖动根本到不了控件里，
     * 只能走 Forge 的 {@code ScreenEvent} 自己接管。
     */
    @SubscribeEvent
    public static void onInventoryScreenInit(net.minecraftforge.client.event.ScreenEvent.Init.Post event) {
        if (!(event.getScreen() instanceof net.minecraft.client.gui.screens.inventory.InventoryScreen screen)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        inventoryBagButton = null;
        draggingBagButton = false;
        if (!bagUnlocked(mc)) return;

        int x = net.minecraft.util.Mth.clamp(
                screen.getGuiLeft() + ClientSettings.bagButtonX, 0, screen.width - BAG_BTN_W);
        int y = net.minecraft.util.Mth.clamp(
                screen.getGuiTop() + ClientSettings.bagButtonY, 0, screen.height - BAG_BTN_H);

        net.minecraft.client.gui.components.Button button =
                net.minecraft.client.gui.components.Button.builder(
                                Component.translatable("gui.infinitestats.bag.button_short"),
                                b -> ItemBagScreen.requestOpen(
                                        com.infinitestats.menu.ItemBagMenu.PARENT_INVENTORY))
                        .bounds(x, y, BAG_BTN_W, BAG_BTN_H)
                        .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                                Component.translatable("gui.infinitestats.bag.button_tip")))
                        .build();
        inventoryBagButton = button;
        event.addListener(button);
    }

    /** 左键打开背包；右键按住进入拖动。 */
    @SubscribeEvent
    public static void onBagButtonPress(net.minecraftforge.client.event.ScreenEvent.MouseButtonPressed.Pre event) {
        if (!(event.getScreen() instanceof net.minecraft.client.gui.screens.inventory.InventoryScreen)) return;
        if (inventoryBagButton == null) return;
        if (!insideBagButton(event.getMouseX(), event.getMouseY())) return;

        if (event.getButton() == 0) {
            ItemBagScreen.requestOpen(com.infinitestats.menu.ItemBagMenu.PARENT_INVENTORY);
            event.setCanceled(true);
        } else if (event.getButton() == 1) {
            draggingBagButton = true;
            bagDragGrabX = event.getMouseX() - inventoryBagButton.getX();
            bagDragGrabY = event.getMouseY() - inventoryBagButton.getY();
            // 吞掉这次右键，否则物品栏会把它当成「分堆 / 丢弃」的开始
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onBagButtonDrag(net.minecraftforge.client.event.ScreenEvent.MouseDragged.Pre event) {
        if (!draggingBagButton || inventoryBagButton == null) return;
        if (!(event.getScreen() instanceof net.minecraft.client.gui.screens.inventory.InventoryScreen screen)) {
            return;
        }
        int x = (int) Math.round(event.getMouseX() - bagDragGrabX);
        int y = (int) Math.round(event.getMouseY() - bagDragGrabY);
        inventoryBagButton.setX(net.minecraft.util.Mth.clamp(x, 0, screen.width - BAG_BTN_W));
        inventoryBagButton.setY(net.minecraft.util.Mth.clamp(y, 0, screen.height - BAG_BTN_H));
        event.setCanceled(true);
    }

    /** 松开右键：把按钮位置按「相对窗口」的偏移存下来。 */
    @SubscribeEvent
    public static void onBagButtonRelease(net.minecraftforge.client.event.ScreenEvent.MouseButtonReleased.Pre event) {
        if (!draggingBagButton || inventoryBagButton == null) return;
        if (!(event.getScreen() instanceof net.minecraft.client.gui.screens.inventory.InventoryScreen screen)) {
            return;
        }
        draggingBagButton = false;
        ClientSettings.bagButtonX = inventoryBagButton.getX() - screen.getGuiLeft();
        ClientSettings.bagButtonY = inventoryBagButton.getY() - screen.getGuiTop();
        ClientSettings.save();
        event.setCanceled(true);
    }

    private static boolean insideBagButton(double mouseX, double mouseY) {
        if (inventoryBagButton == null) return false;
        int x = inventoryBagButton.getX();
        int y = inventoryBagButton.getY();
        return mouseX >= x && mouseX < x + BAG_BTN_W && mouseY >= y && mouseY < y + BAG_BTN_H;
    }

    /**
     * 面板被整合包作者在配置里隐藏时提示一句并返回 false。
     * <p>
     * 快捷键按了完全没反应最容易让人以为是模组坏了，所以这里留一条动作栏提示。
     */
    static boolean panelAvailable(Minecraft mc, String panelId) {
        if (!Config.isPanelHidden(panelId)) return true;
        if (mc.player != null) {
            mc.player.displayClientMessage(
                    Component.translatable("message.infinitestats.panel_hidden"), true);
        }
        return false;
    }

    // ========== 客户端强制维持夜视（彻底绕过任何模组拦截） ==========

    /**
     * 在客户端本地（渲染前最后一刻）把夜视效果直接写回本地玩家效果表。
     * 直接操作 activeEffects 地图，绕过：
     *   1) 其他模组在 MobEffectEvent.Applicable 中对夜视的 DENY 拦截；
     *   2) 其他模组在各自 tick 中直接 removeEffect(NIGHT_VISION) 导致服务端最终无夜视、
     *      客户端又收到 remove 包而丢失的问题。
     * 由于渲染读取的是本地 activeEffects，服务端来回的 add/remove 包不再影响最终画面。
     * 同时清除本地的 DARKNESS（黑暗）效果，避免它对夜视视觉的压制，使夜视真正"强力"。
     * toggle 关闭时仅移除我们写入的无限夜视，避免误删其他模组的有限夜视。
     */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        var mc = Minecraft.getInstance();
        var player = mc.player;
        if (player == null) return;

        // 死亡界面兜底：服务端已经把人救回来了（客户端血量已恢复），但死亡包先一步到、
        // DeathScreen 已经挂在屏幕上 —— 不收掉就是「角色活着、界面卡死、怪物继续围殴」。
        // 真死时客户端血量恒为 0，这里不会误关；正常重生由原版 Respawn 包收尾。
        if (mc.screen instanceof DeathScreen && !player.isDeadOrDying()) {
            mc.setScreen(null);
            // 顺带把死亡动画的计时清掉，否则尸体会在原地保持倒地姿势直到 20 tick
            player.deathTime = 0;
        }

        accelerateCooldowns(player);

        // 清掉客户端的「到期尸体」。
        // Forge 1.20.1 的 LivingEntity#tickEffects 只在 !isClientSide 分支里真正移除到期效果
        // （原版是无条件 iterator.remove），所以本地 duration 归零后客户端自己永远不会删，
        // 只能等服务端发 ClientboundRemoveMobEffectPacket。任何「不发包就删效果」的路径
        // （别的模组直接改效果表、服务端在别处强删）都会在客户端留下一个永远停在 0:00、
        // 永远显示「生效中」的死实例 —— 此时服务端早已没有它，/effect clear 也无从下手。
        // duration 恰好为 0 即已到期；无限时长是 -1，不会被误删。服务端若其实还有，
        // 后续 update / add 包会自动把它补回来。
        player.getActiveEffectsMap().values()
                .removeIf(inst -> inst != null && inst.getDuration() == 0);

        player.getCapability(PlayerStatsProvider.PLAYER_STATS).ifPresent(stats -> {
            var map = player.getActiveEffectsMap();

            // 客户端本地清扫「效果过滤」黑名单（与服务端清扫互补，见 sweepBlockedEffects 注释）
            sweepBlockedEffects(player, stats);

            // 白名单（保护）模式的客户端一半：受保护效果被本地删掉时按快照写回
            applyClientProtectedEffects(player, stats);

            if (stats.isToggleActive("night_vision")) {
                // 只有「当前那条不是我们放的无限夜视」时才写：稳态下每 tick 不再新建实例
                if (!UtilityHandler.isOurInfiniteEffect(map.get(MobEffects.NIGHT_VISION))) {
                    map.put(MobEffects.NIGHT_VISION, new MobEffectInstance(
                            MobEffects.NIGHT_VISION,
                            MobEffectInstance.INFINITE_DURATION, 0, false, false, true));
                }
                // 移除黑暗效果，防止其压制夜视视觉。
                // 例外：玩家在「效果过滤」里把黑暗列为保护时让位 —— 保护的意义就是不被外力清除，
                // 否则服务端每 tick 补回、这里每 tick 删掉，界面显示「保护中」却毫无效果。
                if (!stats.isProtectedEffect("minecraft:darkness")) {
                    map.remove(MobEffects.DARKNESS);
                }
            } else {
                // 关闭时只移除我们写入的无限夜视，避免误删其他模组的有限夜视
                MobEffectInstance cur = player.getEffect(MobEffects.NIGHT_VISION);
                if (cur != null && cur.getDuration() == MobEffectInstance.INFINITE_DURATION) {
                    map.remove(MobEffects.NIGHT_VISION);
                }
            }

            // 自动跨越：客户端本地同步 maxUpStep
            syncStepHeight(player, stats);
            // 飞行速度：飞行时读的是本地 abilities.flyingSpeed，服务端能力包不可靠
            syncFlySpeed(player, stats);
            // 跳跃高度：起跳速度必须本地放大，服务端改的会被客户端运动包覆盖
            applyJumpBoost(player, stats);
            // N 段跳 / 爬梯加速：移动是客户端权威的，必须本地改速度
            applyMovementExtras(player, stats);
            // 鞘翅速度：被动提高滑翔时的巡航速度
            applyElytraSpeed(player, stats);
            // 鞘翅加速：滑翔时按住快捷键，沿视线方向持续推进
            applyElytraBoost(player, stats);
        });
    }

    // ========== 效果过滤：客户端本地清扫 ==========
    /**
     * 在客户端本地清扫「效果过滤」黑名单效果。
     * <p>
     * 服务端的清扫（{@code DefenseHandler#applyDebuffImmunity}）只能动服务端那张效果表。只要效果
     * 不是由服务端加进来的、或者服务端删掉之后又被补回客户端本地表（别的模组在客户端写效果、
     * 客户端侧的额外施加、丢掉 remove 包留下的鬼影），服务端清多少次客户端都还挂着 ——
     * 界面上「当前生效中：∞」读的正是本地这张表，于是表现为「名单里明明勾了，就是清不掉」。
     * <p>
     * 把清除写在 {@code MobEffect#applyEffectTick} 里的写法（双端执行）之所以看起来更灵，就是因为
     * 客户端也有一份清扫。这里补上这一半：<b>只删本地效果表，不发包、不动服务端数据</b>，
     * 服务端仍由自己的清扫与 {@code hardRemoveEffect} 兜底，两端各管各的，不会互相打架。
     * <p>
     * 前置条件与服务端完全一致（开关 + 黑名单非空 + 条目命中），因此白名单（保护）模式下
     * {@code shouldBlockEffect} 恒为 false，不会误删受保护的效果。
     */
    private static void sweepBlockedEffects(LocalPlayer player, PlayerStats stats) {
        if (!stats.isToggleActive("debuff_immunity") || !stats.hasBlockingEffects()) return;

        var map = player.getActiveEffectsMap();
        if (map.isEmpty()) return;

        // 遍历副本再删：直接边遍历边改会踩 ConcurrentModificationException
        for (MobEffect effect : new java.util.ArrayList<>(map.keySet())) {
            if (effect == null) continue;
            ResourceLocation key = ForgeRegistries.MOB_EFFECTS.getKey(effect);
            if (key == null) continue;
            String id = key.toString();

            // 本模组自己维持的 Utility 效果（夜视 / 隐身 / 幸运）不参与过滤：
            // 名单里写 `*` 时也不该把上面刚写进本地表的无限夜视顺手删掉
            if (StatEventHandler.isOwnUtilityEffect(stats, id)) continue;
            if (!stats.shouldBlockEffect(id)) continue;

            if (player.removeEffect(effect)) continue;
            // 被 MobEffectEvent.Remove 驳回（与服务端 hardRemoveEffect 同理）：直接删本地表。
            // 客户端不涉及发包，但属性修饰符与两个显示标志要手工补回。
            MobEffectInstance removed = player.removeEffectNoUpdate(effect);
            if (removed == null) continue;
            effect.removeAttributeModifiers(player, player.getAttributes(), removed.getAmplifier());
            player.setInvisible(player.hasEffect(MobEffects.INVISIBILITY));
            player.setGlowingTag(player.hasEffect(MobEffects.GLOWING));
        }
    }

    // ========== 效果过滤：白名单（保护）的客户端一半 ==========

    /**
     * 客户端侧的保护快照：效果 ID → 最后一次观察到的实例状态与剩余时长。
     * <p>
     * 与服务端 {@code PlayerStats#protectedSnapshots} 各自独立 —— 服务端那份是权威（时长以服务端实例为准），
     * 这一份只负责「本地被删掉时不让它消失」。两边的剩余时长各自递减，服务端每
     * {@code PROTECTED_RESEND_INTERVAL} tick 会重发一次真实状态把偏差拉回来。
     */
    private static final java.util.Map<String, PlayerStats.ProtectedEffect> CLIENT_PROTECTED =
            new java.util.HashMap<>();

    /** 上面这份快照属于哪个客户端实体；换维度 / 重生会换实体，此时必须整体作废。 */
    private static int protectedSnapshotOwner = -1;

    /**
     * 白名单（保护）模式的客户端清扫：受保护效果在本地被删掉时，按快照写回本地效果表。
     * <p>
     * 服务端 {@code DefenseHandler#applyProtectedEffects} 的补回只看服务端那张表：
     * 服务端还在、客户端没了（别的模组在客户端本地删表、remove / update 包丢失）时
     * {@code player.hasEffect(...)} 仍为 true，服务端不会补也不会发包，客户端会一直缺着。
     * 这里补上这一半，让「保护」在两端都成立。
     * <p>
     * 安全边界：
     * <ul>
     *   <li>只在白名单模式且名单非空时运行，黑名单模式直接清空快照退出；</li>
     *   <li>客户端实体变了（换维度 / 重生）立即作废快照，避免把旧实体的效果写回新实体；</li>
     *   <li>死亡时不写回；剩余时长递减到 0 视为自然结束，放手不再补；</li>
     *   <li>用 {@code forceAddEffect} 写回，绕过 {@code MobEffectEvent.Applicable}：
     *       保护本来就是「拒绝外力干预」。</li>
     * </ul>
     */
    private static void applyClientProtectedEffects(LocalPlayer player, PlayerStats stats) {
        if (!stats.hasProtectedEffects()) {
            CLIENT_PROTECTED.clear();
            protectedSnapshotOwner = -1;
            return;
        }

        // 换维度 / 重生 → 本地实体换了，旧快照不能搬过去（服务端会重新下发这些效果）
        if (player.getId() != protectedSnapshotOwner) {
            CLIENT_PROTECTED.clear();
            protectedSnapshotOwner = player.getId();
        }
        if (player.isDeadOrDying()) return;

        // 1) 采样：还在身上的刷新快照（等级 / 粒子 / 剩余时长）
        for (MobEffectInstance inst : player.getActiveEffects()) {
            if (inst.getEffect() == null) continue;
            ResourceLocation key = ForgeRegistries.MOB_EFFECTS.getKey(inst.getEffect());
            if (key == null) continue;
            String id = key.toString();
            if (!stats.isProtectedEffect(id)) continue;
            CLIENT_PROTECTED.computeIfAbsent(id, k -> new PlayerStats.ProtectedEffect()).capture(inst);
        }

        // 2) 补回：快照里有、本地却没了 = 被外力从客户端表里删掉，按剩余时长写回
        java.util.Iterator<java.util.Map.Entry<String, PlayerStats.ProtectedEffect>> it =
                CLIENT_PROTECTED.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<String, PlayerStats.ProtectedEffect> entry = it.next();
            if (!stats.isProtectedEffect(entry.getKey())) {
                // 玩家已取消保护
                it.remove();
                continue;
            }
            MobEffect effect = effectById(entry.getKey());
            if (effect == null) {
                // 效果随模组卸载消失，补不回来
                it.remove();
                continue;
            }
            if (player.hasEffect(effect)) continue;
            if (!entry.getValue().tickDown()) {
                // 剩余时长耗尽 = 自然结束，放手
                it.remove();
                continue;
            }
            player.forceAddEffect(entry.getValue().toInstance(effect), player);
        }
    }

    /** 由效果 ID 反查效果；ID 非法或未注册时返回 {@code null}。 */
    private static MobEffect effectById(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        return rl == null ? null : ForgeRegistries.MOB_EFFECTS.getValue(rl);
    }

    // ========== N 段跳 / 爬梯加速 ==========

    /** 上一次客户端 tick 跳跃键是否按下（用于取"刚按下"的边沿）。 */
    private static boolean jumpKeyWasDown;
    /** 本次离地后已经用掉的空中跳跃次数。 */
    private static int airJumpsUsed;
    /** 最近一次站在地面上的 tick，用于排除"刚起跳那一下"。 */
    private static int lastGroundTick = -1000;

    /**
     * N 段跳与爬梯加速。
     * <p>
     * 必须放在客户端：玩家的移动是客户端权威的（服务端只做校验），
     * 所以"梯子上爬得更快""在空中再跳一次"这类改变速度的效果只有本地改才真的动得了人 ——
     * 与服务端属性类加成（会被同步到两端）不同，这里没有可用的属性通道。
     * <p>
     * 计数口径：站地 / 水中 / 梯子上时清零；离地不足 6 tick 的"起跳那一下"不消耗次数，
     * 因此"从地面起跳 + 空中再跳 N 次"正好等于面板上加出来的 N 段。
     */
    private static void applyMovementExtras(LocalPlayer player, PlayerStats stats) {
        var mc = Minecraft.getInstance();
        boolean onGround = player.onGround();
        boolean climbable = player.onClimbable();
        boolean inFluid = player.isInWater() || player.isInLava();

        // ---- 爬梯加速：原版爬梯的竖直速度写死为 0.2，这里按比例放大 ----
        float climbBonus = stats.getStatValue("climb_speed");
        if (climbable && climbBonus > 0) {
            Vec3 motion = player.getDeltaMovement();
            if (motion.y > 0.02 && motion.y <= 0.21) {
                player.setDeltaMovement(motion.x, motion.y * (1.0 + climbBonus), motion.z);
                player.hasImpulse = true;
            }
        }

        // ---- N 段跳 ----
        int maxAirJumps = (int) Math.round(stats.getStatValue("multi_jump"));
        boolean jumpDown = mc.options.keyJump.isDown() && mc.screen == null;
        boolean pressed = jumpDown && !jumpKeyWasDown;
        jumpKeyWasDown = jumpDown;

        if (onGround || climbable || inFluid) airJumpsUsed = 0;
        if (onGround) lastGroundTick = player.tickCount;

        if (maxAirJumps <= 0 || !pressed) return;
        if (onGround || climbable || inFluid) return;              // 第一段交给原版
        if (player.isPassenger()) return;
        if (player.getAbilities().flying || player.isFallFlying() || player.isSpectator()) return;
        if (player.tickCount - lastGroundTick < 6) return;         // 刚起跳那一下不算
        if (airJumpsUsed >= maxAirJumps) return;

        airJumpsUsed++;
        Vec3 motion = player.getDeltaMovement();
        player.setDeltaMovement(motion.x, 0.42, motion.z);
        player.hasImpulse = true;
        player.fallDistance = 0;
        player.playSound(SoundEvents.SLIME_JUMP_SMALL, 0.6F, 1.2F);
        for (int i = 0; i < 6; i++) {
            player.level().addParticle(ParticleTypes.CLOUD,
                    player.getX() + (player.getRandom().nextDouble() - 0.5D) * 0.6D,
                    player.getY() + 0.05D,
                    player.getZ() + (player.getRandom().nextDouble() - 0.5D) * 0.6D,
                    0.0D, 0.02D, 0.0D);
        }
    }

    // ========== 鞘翅速度（客户端） ==========

    /**
     * 鞘翅巡航速度的硬上限（格/tick）。
     * <p>
     * 原版俯冲本身就能到 3 格/tick 左右，这里只限制本属性额外推进到的速度，
     * 给多人服务器的移动校验留余量；属性再高也不会超过它。
     */
    private static final double ELYTRA_SPEED_HARD_CAP = 3.0D;
    /** 每 1.0 的加成、每 tick 沿水平速度方向补充的速度（与 1% 的滑翔阻力对应，稳态约 +1.0 格/tick）。 */
    private static final double ELYTRA_SPEED_ACCEL = 0.01D;

    /**
     * 鞘翅速度（被动）：按属性提高滑翔时的巡航水平速度。
     * <p>
     * 滑翔没有「输入加速度」可以放大，每 tick 的水平阻力又只有 1%，所以这里沿当前
     * 水平速度方向补一个很小的推进：推进量 ÷ 1% 阻力 ≈ 稳态额外速度，属性面板上
     * 「每点 +2%」直接体现为巡航速度逐步提高，而俯冲时原版本来就有的高速不会被削掉。
     * <p>
     * 只改水平分量，垂直方向仍完全交给原版滑翔物理；低于 0.05 格/tick（刚开伞、
     * 接近垂直下落）时方向不稳定，不推进。
     */
    private static void applyElytraSpeed(LocalPlayer player, PlayerStats stats) {
        if (!player.isFallFlying() || player.isSpectator() || player.getAbilities().flying) return;

        float bonus = stats.getStatValue("elytra_speed");
        if (bonus <= 0) return;

        Vec3 motion = player.getDeltaMovement();
        double horizontal = motion.horizontalDistance();
        if (horizontal < 0.05D || horizontal >= ELYTRA_SPEED_HARD_CAP) return;

        double add = Math.min(ELYTRA_SPEED_ACCEL * bonus, ELYTRA_SPEED_HARD_CAP - horizontal);
        double scale = (horizontal + add) / horizontal;
        player.setDeltaMovement(motion.x * scale, motion.y, motion.z * scale);
        player.hasImpulse = true;
    }

    // ========== 鞘翅加速（客户端） ==========

    /** 沿视线方向允许推进到的最高速度（格/tick）；原版烟花火箭大致是 1.5 左右。 */
    private static final double ELYTRA_BOOST_MAX_SPEED = 1.6D;
    /** 每 tick 沿视线方向补充的速度。 */
    private static final double ELYTRA_BOOST_ACCEL = 0.09D;

    /** 上一 tick 加速键是否按下（用于播放启动音效）。 */
    private static boolean elytraBoostWasDown;

    /**
     * 鞘翅加速：滑翔时按住快捷键，沿视线方向持续推进。
     * <p>
     * 推力必须加在 tick 末尾：原版 {@code LivingEntity#travel} 每 tick 会按视角重算滑翔速度，
     * 在这里补上的速度正好成为下一 tick 的初始速度。只补「沿视线方向还没到上限」的那部分，
     * 因此原先俯冲攒下的高速不会被人为削掉，朝上拉视角也能爬升。
     * <p>
     * 上限与推力都受「鞘翅速度」加成：点数越高，按住空格能冲到的速度越快，
     * 且加速上限本身不封顶（点数可以无限堆）。玩家移动是客户端权威的，推进直接在本地完成，
     * 不需要服务端参与，也不消耗任何耐久。
     */
    private static void applyElytraBoost(LocalPlayer player, PlayerStats stats) {
        var mc = Minecraft.getInstance();
        boolean down = ClientSetup.ELYTRA_BOOST_KEY.isDown() && mc.screen == null;
        boolean active = stats.isToggleActive("elytra_boost")
                && player.isFallFlying()
                && !player.isSpectator()
                && !player.getAbilities().flying;

        if (!down || !active) {
            elytraBoostWasDown = false;
            return;
        }

        // 「鞘翅速度」同时放大加速上限与推力；负向加点不会把上限压低
        float speedBonus = Math.max(0.0F, stats.getStatValue("elytra_speed"));
        double maxSpeed = ELYTRA_BOOST_MAX_SPEED * (1.0D + speedBonus);
        double accel = ELYTRA_BOOST_ACCEL * (1.0D + speedBonus);

        // 沿视线方向的当前速度：到上限就只保留原版物理，不再额外推进
        Vec3 look = player.getLookAngle();
        Vec3 motion = player.getDeltaMovement();
        double along = motion.dot(look);
        if (along < maxSpeed) {
            double add = Math.min(accel, maxSpeed - along);
            player.setDeltaMovement(motion.add(look.scale(add)));
            player.hasImpulse = true;
        }

        // 尾焰：固定在玩家身后，向视线反方向轻微散开
        Vec3 back = look.scale(-0.7D);
        double x = player.getX() + back.x + (player.getRandom().nextDouble() - 0.5D) * 0.35D;
        double y = player.getY() + 0.5D + back.y + (player.getRandom().nextDouble() - 0.5D) * 0.35D;
        double z = player.getZ() + back.z + (player.getRandom().nextDouble() - 0.5D) * 0.35D;
        player.level().addParticle(ParticleTypes.FIREWORK, x, y, z,
                -look.x * 0.15D, -look.y * 0.15D, -look.z * 0.15D);
        if (player.tickCount % 3 == 0) {
            player.level().addParticle(ParticleTypes.CLOUD, x, y, z, 0.0D, 0.0D, 0.0D);
        }

        if (!elytraBoostWasDown) {
            player.playSound(SoundEvents.FIREWORK_ROCKET_LAUNCH, 0.6F, 1.3F);
            elytraBoostWasDown = true;
        }
    }

    // ========== 飞行速度加成（客户端） ==========

    /** 原版飞行速度基准（{@code Abilities#flyingSpeed} 默认 0.05）。 */
    private static final float VANILLA_FLY_SPEED = 0.05f;
    /** 上一次由本模组写入的目标值，小于 0 表示当前没有接管。 */
    private static float lastAppliedFlySpeed = -1f;

    /**
     * 飞行速度加成（客户端本地）。
     * <p>
     * 飞行时移动速度取的是<b>本地</b> {@code abilities.flyingSpeed}
     * （{@code Player#getFlyingSpeed()} → {@code LivingEntity#getFrictionInfluencedSpeed()}），
     * 服务端发送的能力包在整合包环境下可能被其它模组覆盖或丢失，导致加点后完全看不到效果。
     * 与 N 段跳 / 爬梯加速 / 自动跨越同理，这里每 tick 本地校正一次，保证一定生效。
     * <p>
     * 退款（bonus ≤ 0）时只回收「本模组自己写进去的那个值」，不碰其它模组设置的速度。
     */
    private static void syncFlySpeed(LocalPlayer player, PlayerStats stats) {
        var abilities = player.getAbilities();
        float bonus = stats.getStatValue(StatType.fromId("fly_speed"));

        if (bonus <= 0) {
            if (lastAppliedFlySpeed > 0
                    && Math.abs(abilities.getFlyingSpeed() - lastAppliedFlySpeed) < 1e-4f) {
                abilities.setFlyingSpeed(VANILLA_FLY_SPEED);
            }
            lastAppliedFlySpeed = -1f;
            return;
        }

        float target = VANILLA_FLY_SPEED * (1.0f + bonus);
        if (Math.abs(abilities.getFlyingSpeed() - target) > 1e-4f) {
            abilities.setFlyingSpeed(target);
        }
        lastAppliedFlySpeed = target;
    }

    // ========== 跳跃高度加成（客户端） ==========

    /** 上一客户端 tick 是否在地面（用于客户端起跳检测）。 */
    private static boolean clientWasOnGround;

    /**
     * 跳跃高度加成（客户端本地）。
     * <p>
     * 玩家移动是客户端权威的：服务端 {@code StatEventHandler#handleJumpBoost} 改的
     * deltaMovement 会被客户端发来的运动包覆盖，面板上加的点完全看不到效果。
     * 与 N 段跳 / 爬梯加速同理，必须在 LocalPlayer 上本地放大起跳速度。
     * <p>
     * 检测口径与服务端一致：上一tick在地面、本tick离地且 Y 速度为正 → 起跳瞬间；
     * 并按服务端同样的方式用 setPos 补偿本 tick 已按原始速度跑完的位移。
     */
    private static void applyJumpBoost(LocalPlayer player, PlayerStats stats) {
        float multiplier = 1.0f + stats.getStatValue(StatType.fromId("jump_height"));
        if (multiplier <= 1.0f) return;

        boolean onGround = player.onGround();
        boolean was = clientWasOnGround;
        clientWasOnGround = onGround;

        if (was && !onGround && player.getDeltaMovement().y > 0) {
            Vec3 motion = player.getDeltaMovement();
            double boostedY = motion.y * multiplier;
            double extraY = boostedY - motion.y;

            // 补偿本tick已用原始速度跑完的运动（travel() 在 aiStep 中已经执行）
            if (extraY > 0.001) {
                player.setPos(player.getX(), player.getY() + extraY, player.getZ());
            }

            player.setDeltaMovement(motion.x, boostedY, motion.z);
            player.hasImpulse = true;
        }
    }

    // ========== 自动跨越高度（客户端同步） ==========

    /**
     * auto_step / step_height 的客户端同步。
     * <p>
     * 跨越高度参与客户端本地的移动预判（{@code Entity#collide} 里的 {@code getStepHeight()}：
     * 原版字段 + {@code forge:step_height_addition} 属性），只在服务端设置会导致
     * 客户端走不上台阶、被服务端拉回。这里直接复用服务端同一套实现
     * {@link MobilityHandler#applyStepHeight}，两端公式与写入通道完全一致。
     */
    private static void syncStepHeight(LocalPlayer player, PlayerStats stats) {
        MobilityHandler.applyStepHeight(player, stats);
    }

    /**
     * 注册 HUD 覆盖层（在 MOD 事件总线上）
     */
    @Mod.EventBusSubscriber(modid = InfiniteStats.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class ModBus {

        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event) {
            // 游戏启动时加载保存的 HUD 位置
            ClientSettings.load();

            // 注册随身容器屏幕（客户端侧 MenuType → Screen 映射）
            event.enqueueWork(() -> {
                MenuScreens.register(ModMenuTypes.PORTABLE_FURNACE_MENU.get(), PortableFurnaceScreen::new);
                MenuScreens.register(ModMenuTypes.FURNACE_FUEL_BUFFER_MENU.get(), FurnaceFuelBufferScreen::new);
                MenuScreens.register(ModMenuTypes.FURNACE_PRODUCT_BUFFER_MENU.get(), FurnaceProductBufferScreen::new);
                MenuScreens.register(ModMenuTypes.FURNACE_ORE_PRIORITY_MENU.get(), FurnaceOrePriorityScreen::new);
                MenuScreens.register(ModMenuTypes.PORTABLE_CRAFTING_MENU.get(), PortableCraftingScreen::new);
                // 随身铁砧沿用原版铁砧界面
                MenuScreens.register(ModMenuTypes.PORTABLE_ANVIL_MENU.get(), AnvilScreen::new);
                // 随身进阶高级附魔台：自选附魔 / 修复 / 回收的自建界面（不再复用原版附魔界面）
                MenuScreens.register(ModMenuTypes.PORTABLE_ENCHANTING_MENU.get(), PortableInfuserScreen::new);
                // 随身装备回收台：把装备拆回材料的自建界面
                MenuScreens.register(ModMenuTypes.PORTABLE_SALVAGE_MENU.get(), PortableSalvageScreen::new);
                // 无尽背包：界面仍是自绘 Screen（实现 MenuAccess），菜单只为下方 36 格原版槽位
                MenuScreens.register(ModMenuTypes.ITEM_BAG_MENU.get(), ItemBagScreen::new);
            });
        }

        @SubscribeEvent
        public static void onRegisterOverlays(RegisterGuiOverlaysEvent event) {
            event.registerAboveAll("infinitestats_hud",
                    (gui, graphics, partialTick, screenWidth, screenHeight) ->
                            StatsHudOverlay.render(graphics, partialTick));
        }
    }
}
