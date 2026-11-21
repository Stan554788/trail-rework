package com.trailrework;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;
import org.lwjgl.glfw.GLFW;

/**
 * 0.8.4：「音爆效果调整器」—— 拿在手上右键一个物理体簇，打开那个簇的音爆云调节页面。
 *
 * <h2>它为什么不是「真物品」</h2>
 * 这个 mod 是<b>纯客户端</b>的（{@code dist = CLIENT}），而玩家在别人的服务器上玩，服务端没有这个 mod。
 * 真注册一个 {@code trail_rework:sonic_adjuster} 会往客户端物品表里多加一个 id：服务端不认识这个 id，
 * 从创造栏往外拖、或任何一次物品栏同步，轻则物品消失，重则因为「未知注册 id」直接掉线。
 * 所以这里用<b>原版铁锭 + 一个原版数据组件当记号</b>：
 * <pre>{@code minecraft:iron_ingot[custom_data={trail_rework_adjuster:1}]}</pre>
 * 图标就是铁锭（和用户要的一样），服务端把它当普通改名铁锭存着，怎么同步都不会出事；
 * 客户端靠 {@code custom_data} 里的记号认它（改名/附魔都去不掉这个记号）。
 *
 * <h2>它在飞控物品那一栏</h2>
 * {@link BuildCreativeModeTabContentsEvent} 在客户端创造界面打开时触发（{@code CreativeModeInventoryScreen}
 * 里会调 {@code CreativeModeTabs.tryRebuildTabContents}），所以只要往「命名空间是
 * {@code create_flight_control}」的那一栏里塞一个 {@link #create()}，它就会和飞控计算机、舵机摆在一起，
 * 而且这完全是本地界面行为，服务器一点都不知道。
 */
final class SonicAdjuster {
   /** {@code custom_data} 里的记号名。 */
   static final String TAG = "trail_rework_adjuster";
   /** 右键能点到多远（格）。 */
   private static final double REACH = 64.0;
   private static int tabEntries;
   private static String lastPick = "none";

   private SonicAdjuster() {
   }

   /** 调整器本体：原版铁锭 + 记号 + 名字。 */
   static ItemStack create() {
      ItemStack stack = new ItemStack(Items.IRON_INGOT);
      CompoundTag tag = new CompoundTag();
      tag.putInt(TAG, 1);
      stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
      stack.set(DataComponents.CUSTOM_NAME, name());
      stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
      return stack;
   }

   private static MutableComponent name() {
      return Component.literal("音爆效果调整器")
         .withStyle(ChatFormatting.AQUA)
         .withStyle(style -> style.withItalic(false));
   }

   /** 判断手上这个栈是不是我们的调整器（改名、附魔都不影响）。 */
   static boolean matches(ItemStack stack) {
      if (stack == null || stack.isEmpty() || !stack.is(Items.IRON_INGOT)) {
         return false;
      }

      CustomData data = stack.get(DataComponents.CUSTOM_DATA);
      return data != null && data.contains(TAG);
   }

   // ------------------------------------------------------------------------------------------
   // 创造栏
   // ------------------------------------------------------------------------------------------

   static void onBuildCreativeTab(BuildCreativeModeTabContentsEvent event) {
      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      if (settings == null || !settings.enabled) {
         return;
      }

      String namespace = settings.adjusterTab;
      if (namespace == null || namespace.isEmpty()) {
         return;
      }

      if (event.getTabKey() == null || !namespace.equals(event.getTabKey().location().getNamespace())) {
         return;
      }

      event.accept(create());
      tabEntries++;
   }

   static String status() {
      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      return "adjuster=iron_ingot[custom_data={"
         + TAG
         + ":1}]  tab="
         + (settings == null ? "?" : settings.adjusterTab)
         + "  added="
         + tabEntries
         + "  lastPick="
         + lastPick;
   }

   // ------------------------------------------------------------------------------------------
   // 右键
   // ------------------------------------------------------------------------------------------

   /**
    * 用鼠标事件而不是 {@code PlayerInteractEvent}：Sable 的物理体方块走的是它自己的交互通道，
    * 右键一个物理体上的方块不一定能收到方块交互事件；直接拦「按下右键」最稳，而且拦下来之后
    * 原版的 useItemOn 根本不会执行，不会顺手打开机体里的箱子/机器界面。
    */
   static void onMouseButton(InputEvent.MouseButton.Pre event) {
      if (event.getAction() != GLFW.GLFW_PRESS || event.getButton() != GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
         return;
      }

      Minecraft minecraft = Minecraft.getInstance();
      if (minecraft.screen != null || minecraft.player == null || minecraft.level == null) {
         return;
      }

      if (!matches(minecraft.player.getMainHandItem()) && !matches(minecraft.player.getOffhandItem())) {
         return;
      }

      if (openLookedAt(minecraft)) {
         event.setCanceled(true);
      }
   }

   /** 准星对着的物理体簇开调节页。@return 是否真的开了 */
   static boolean openLookedAt(Minecraft minecraft) {
      UUID body = pickBody(minecraft);
      if (body == null) {
         lastPick = "no body";
         return false;
      }

      List<UUID> members = SonicCluster.membersOf(body);
      String clusterKey = SonicProfiles.keyFor(members, body);
      String design = SonicCluster.designKey(members, SonicBoom.live().values());
      SonicProfiles.Profile profile = SonicProfiles.get(clusterKey);
      lastPick = SonicProfiles.shortId(clusterKey) + "/" + members.size();
      minecraft.setScreen(new SonicAdjustScreen(body, members, clusterKey, design));
      TrailRework.LOGGER.info(
         "[trail_rework] adjuster opened body={} cluster={} bodies={} profile={}",
         body,
         SonicProfiles.shortId(clusterKey),
         members.size(),
         profile == null ? "global" : profile.describe()
      );
      return true;
   }

   /**
    * 沿视线找最近的物理体包围盒。
    *
    * <p>只是「射线打到了哪个盒子」，**不做遮挡判定**：Sable 的方块命中点用的是它自己那套坐标
    * （物理体在独立的 plot 维度里），拿它跟世界坐标比谁近会误判；而误判的后果是「右键没反应」，
    * 比「隔着地面也打开了页面」难受得多。而且只有手上拿着调整器才会走到这里，最坏情况也只是弹个界面。
    *
    * <p>站在一个巨大物理体（例如飞艇甲板）上时射线起点就在盒子里，{@code clip} 会返回空，
    * 所以这种情况直接按距离 0 算。
    */
   static UUID pickBody(Minecraft minecraft) {
      LocalPlayer player = minecraft.player;
      if (player == null || minecraft.level == null || SonicBoom.live().isEmpty()) {
         return null;
      }

      Vec3 from = player.getEyePosition();
      Vec3 to = from.add(player.getViewVector(1.0F).scale(REACH));
      double bestDistance = Double.MAX_VALUE;
      UUID best = null;

      for (SableSubLevels.Body body : SonicBoom.live().values()) {
         AABB box = boxOf(body);
         double distance;
         if (box.contains(from)) {
            distance = 0.0;
         } else {
            Optional<Vec3> hit = box.clip(from, to);
            if (!hit.isPresent()) {
               continue;
            }

            distance = hit.get().distanceToSqr(from);
         }

         if (distance < bestDistance) {
            bestDistance = distance;
            best = body.id();
         }
      }

      return best;
   }

   static AABB boxOf(SableSubLevels.Body body) {
      return new AABB(
         body.cx() - body.sx() * 0.5,
         body.cy() - body.sy() * 0.5,
         body.cz() - body.sz() * 0.5,
         body.cx() + body.sx() * 0.5,
         body.cy() + body.sy() * 0.5,
         body.cz() + body.sz() * 0.5
      );
   }

   // ------------------------------------------------------------------------------------------
   // 提示 / 获取
   // ------------------------------------------------------------------------------------------

   static void onTooltip(ItemTooltipEvent event) {
      if (!matches(event.getItemStack())) {
         return;
      }

      List<Component> tooltip = event.getToolTip();
      tooltip.add(Component.literal("右键物理体簇：打开音爆效果调节页面").withStyle(ChatFormatting.GRAY));
      tooltip.add(Component.literal("可调：音爆云大小 / 前移格数 / 实时预览").withStyle(ChatFormatting.DARK_GRAY));
      tooltip.add(Component.literal("（纯客户端工具，服务器不需要装这个 mod）").withStyle(ChatFormatting.DARK_GRAY));
   }

   /**
    * {@code /trailrework adjuster}：创造模式直接塞进当前快捷栏格；否则把 {@code /give} 打出来。
    *
    * @return 是否已经把东西放到手上
    */
   static boolean give(Minecraft minecraft) {
      if (minecraft.player == null || minecraft.gameMode == null) {
         return false;
      }

      if (!minecraft.player.getAbilities().instabuild) {
         return false;
      }

      int slot = minecraft.player.getInventory().selected + 36;
      minecraft.gameMode.handleCreativeModeItemAdd(create(), slot);
      return true;
   }

   static String giveCommand() {
      return "/give @s minecraft:iron_ingot[custom_data={" + TAG + ":1}]";
   }

   /** 界面上「这一簇现在是什么参数」那一行。 */
   static String summary(UUID body) {
      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      double largest = SonicBoom.largestOf(body);
      double base = SonicBoom.radiusFor(largest, settings);
      return String.format(Locale.ROOT, "基准半径 %.2f 格 · 锥长 %.2f 格", base, SonicBoom.lengthFor(base, settings));
   }
}
