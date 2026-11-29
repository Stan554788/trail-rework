package com.trailrework;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * 0.8.4：音爆云调节页面（右键调整器打开）。
 *
 * <p>只有一块小面板、**不压暗世界**（{@link #renderBackground} 是空的）、**不暂停游戏**，因为「预览」要能看见外面的锥：
 * <ul>
 *   <li>音爆云大小：在全局算出来的半径上乘 0.25…4.00（步长 0.05）；</li>
 *   <li>音爆云前移：−32…+32 格（步长 0.5），沿锥尖方向；</li>
 *   <li><b>音爆云高度</b>（0.18.0）：−32…+32 格（步长 0.5），沿**世界 Y** 抬/降；</li>
 *   <li>锥度：0.00…1.00（步长 0.05）。**0 = 锥长归零、塌成一张垂直于朝向的圆面；0.5 = 出厂外形；1 = 细长到像一根针**。
 *       锥口半径不动，改的只是锥长；</li>
 *   <li>浓度：0.25…6.00（步长 0.05）。**0.18.0 起出厂值从 1.0 翻到 2.0**（用户要求「默认浓度 ×2」），
 *       滑条上限同步从 3.0 提到 6.0；</li>
 *   <li>预览音爆云 + 锥尖朝向（东/南/西/北）：勾上就每帧把当前参数喂给 {@link SonicCone#preview}，
 *       拖动滑块立刻变形；朝向只影响预览，真实音爆永远朝速度方向；</li>
 *   <li>重置：回到全局配置的值；完成：关掉页面。</li>
 * </ul>
 *
 * <h2>0.18.0：整个面板缩到 0.5 倍、贴到屏幕右侧</h2>
 *
 * <p>做法是**不重排控件**：逻辑布局仍然是 {@value #PANEL_WIDTH}×{@value #PANEL_HEIGHT} 的居中面板，
 * 渲染时在 pose 上做一次「平移到右侧 + 整体 0.5 倍」，所有控件（含文字）一起缩小；输入坐标反着换算
 * （{@link #toLogicalX}/{@link #toLogicalY}）之后再交给 {@link Screen}，所以点哪中哪、悬停也对得上。
 *
 * <p>代价：原版控件的 tooltip 是在屏幕渲染之后用「控件收到的鼠标坐标」统一画的，缩放状态下它会落在
 * 逻辑坐标那一套位置上（看起来在屏幕中间）。所以这一版**去掉 tooltip**，把说明直接画进面板底部两行
 * ——信息不丢，也不用跟原版 tooltip 的坐标系打架。
 *
 * <p>改动即时写进 {@link SonicProfiles}（下一次音爆就用新值），落盘在 {@link SonicProfiles#flushIfDirty()}。
 * 页面不暂停游戏（{@link #isPauseScreen} = false），所以在天上边飞边调也行 —— 预览跟着机体动。
 */
final class SonicAdjustScreen extends Screen {
   private static final int PANEL_WIDTH = 300;
   private static final int PANEL_HEIGHT = 250;
   /** 0.18.0：面板整体缩放（用户要求「界面缩小到原本的 0.5 倍」）。 */
   private static final float UI_SCALE = 0.5F;
   /** 缩放后面板右边缘离屏幕右边的距离（屏幕像素）。 */
   private static final int UI_MARGIN = 16;
   private static final int TEXT_MAIN = 0xFFEAF6FF;
   private static final int TEXT_DIM = 0xFF9FC7DE;
   private static final int TEXT_HINT = 0xFF5E7C8C;
   private static final int BORDER = 0xFF3FA9F5;
   private static final int PANEL = 0xF0101316;

   private final UUID body;
   private final List<UUID> members;
   private final String clusterKey;
   /** 结构指纹（0.10.0）：按形状留一份参数，蓝图/复制粘贴之后还能接上。 */
   private final String designKey;
   private double size;
   private double forward;
   /** 0.18.0：音爆云高度（世界 Y 偏移，格）。字段名**不能**叫 height —— 那是 {@link Screen} 的屏幕高度。 */
   private double cloudHeight;
   private double taper;
   private double density;
   private int apex;
   private boolean preview = true;
   private SizeSlider sizeSlider;
   private ForwardSlider forwardSlider;
   private HeightSlider heightSlider;
   private TaperSlider taperSlider;
   private DensitySlider densitySlider;
   private Button apexButton;

   SonicAdjustScreen(UUID body, List<UUID> members, String clusterKey, String designKey) {
      super(Component.literal("音爆效果调整器"));
      this.body = body;
      this.members = members;
      this.clusterKey = clusterKey;
      this.designKey = designKey;

      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      SonicProfiles.Profile profile = SonicProfiles.get(clusterKey);
      this.size = profile == null ? 1.0 : profile.size;
      this.forward = profile == null ? SonicProfiles.FORWARD_DEFAULT : profile.forward;
      this.cloudHeight = profile == null ? settings.heightOffset : profile.height;
      this.taper = profile == null ? SonicProfiles.TAPER_DEFAULT : profile.taper;
      this.density = profile == null ? SonicProfiles.DENSITY_DEFAULT : profile.density;
      this.apex = profile == null ? SonicProfiles.APEX_DEFAULT : profile.apex;
   }

   @Override
   protected void init() {
      int x = panelX();
      int y = panelY();
      int inner = PANEL_WIDTH - 36;
      this.sizeSlider = new SizeSlider(x + 18, y + 54, inner, 20, sliderOfSize(this.size));
      this.addRenderableWidget(this.sizeSlider);
      this.forwardSlider = new ForwardSlider(x + 18, y + 78, inner, 20, sliderOfForward(this.forward));
      this.addRenderableWidget(this.forwardSlider);
      this.heightSlider = new HeightSlider(x + 18, y + 102, inner, 20, sliderOfHeight(this.cloudHeight));
      this.addRenderableWidget(this.heightSlider);
      this.taperSlider = new TaperSlider(x + 18, y + 126, inner, 20, sliderOfTaper(this.taper));
      this.addRenderableWidget(this.taperSlider);
      this.densitySlider = new DensitySlider(x + 18, y + 150, inner, 20, sliderOfDensity(this.density));
      this.addRenderableWidget(this.densitySlider);
      this.addRenderableWidget(
         Checkbox.builder(Component.literal("预览音爆云"), this.font)
            .pos(x + 18, y + 176)
            .selected(this.preview)
            .onValueChange((checkbox, value) -> this.preview = value)
            .build()
      );
      this.apexButton = new ApexButton(x + 110, y + 176, 172, 20, apexLabel(this.apex));
      this.addRenderableWidget(this.apexButton);
      this.addRenderableWidget(
         Button.builder(Component.literal("重置"), button -> this.reset()).bounds(x + 18, y + 204, 84, 20).build()
      );
      this.addRenderableWidget(
         Button.builder(Component.literal("完成"), button -> this.onClose()).bounds(x + PANEL_WIDTH - 102, y + 204, 84, 20).build()
      );
   }

   @Override
   public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
      this.feedPreview();

      // 0.18.0：整块面板（含文字、控件）一起缩到 0.5 倍并贴到屏幕右侧。逻辑布局不变，
      // 所以 init() 里的控件坐标一个都不用动；鼠标坐标在下面反着换算回去。
      PoseStack pose = graphics.pose();
      pose.pushPose();
      pose.translate(uiOffsetX(), uiOffsetY(), 0.0F);
      pose.scale(UI_SCALE, UI_SCALE, 1.0F);

      int x = panelX();
      int y = panelY();
      graphics.fill(x - 1, y - 1, x + PANEL_WIDTH + 1, y + PANEL_HEIGHT + 1, BORDER);
      graphics.fill(x, y, x + PANEL_WIDTH, y + PANEL_HEIGHT, PANEL);
      graphics.drawCenteredString(this.font, this.title, x + PANEL_WIDTH / 2, y + 10, TEXT_MAIN);
      graphics.drawString(this.font, SonicCluster.describe(this.members), x + 18, y + 26, TEXT_DIM, false);
      graphics.drawString(this.font, SonicAdjuster.summary(this.body), x + 18, y + 38, TEXT_DIM, false);
      super.render(graphics, (int)toLogicalX(mouseX), (int)toLogicalY(mouseY), partialTick);
      graphics.drawString(
         this.font, "锥度 0=圆面 · 0.5=出厂 · 1=针   浓度出厂 ×2", x + 18, y + PANEL_HEIGHT - 26, TEXT_HINT, false
      );
      graphics.drawString(
         this.font, "拖动即生效 · 关闭自动保存 · 不暂停游戏", x + 18, y + PANEL_HEIGHT - 14, TEXT_HINT, false
      );

      pose.popPose();
   }

   /** 面板是半透明的，世界要看得见（预览就画在那边）。 */
   @Override
   public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
   }

   @Override
   public boolean isPauseScreen() {
      return false;
   }

   // ------------------------------------------------------------------------------------------
   // 0.18.0：缩放 + 右半屏（屏幕坐标 ↔ 逻辑坐标）
   // ------------------------------------------------------------------------------------------

   /** 缩放后左上角在屏幕上的 X（贴右边，留 {@link #UI_MARGIN}）。 */
   private float uiLeft() {
      return this.width - PANEL_WIDTH * UI_SCALE - UI_MARGIN;
   }

   /** 缩放后左上角在屏幕上的 Y（垂直居中）。 */
   private float uiTop() {
      return (this.height - PANEL_HEIGHT * UI_SCALE) * 0.5F;
   }

   private float uiOffsetX() {
      return uiLeft() - panelX() * UI_SCALE;
   }

   private float uiOffsetY() {
      return uiTop() - panelY() * UI_SCALE;
   }

   static double toLogical(double screenCoordinate, float offset) {
      return (screenCoordinate - offset) / UI_SCALE;
   }

   private double toLogicalX(double screenX) {
      return toLogical(screenX, uiOffsetX());
   }

   private double toLogicalY(double screenY) {
      return toLogical(screenY, uiOffsetY());
   }

   // 输入：先把屏幕坐标换回逻辑坐标，再交给原版控件分发（这样点哪中哪、拖动也跟手）
   @Override
   public boolean mouseClicked(double mouseX, double mouseY, int button) {
      return super.mouseClicked(toLogicalX(mouseX), toLogicalY(mouseY), button);
   }

   @Override
   public boolean mouseReleased(double mouseX, double mouseY, int button) {
      return super.mouseReleased(toLogicalX(mouseX), toLogicalY(mouseY), button);
   }

   @Override
   public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
      return super.mouseDragged(toLogicalX(mouseX), toLogicalY(mouseY), button, dragX / UI_SCALE, dragY / UI_SCALE);
   }

   @Override
   public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
      return super.mouseScrolled(toLogicalX(mouseX), toLogicalY(mouseY), scrollX, scrollY);
   }

   @Override
   public void mouseMoved(double mouseX, double mouseY) {
      super.mouseMoved(toLogicalX(mouseX), toLogicalY(mouseY));
   }

   @Override
   public void onClose() {
      this.finish();
      super.onClose();
   }

   @Override
   public void removed() {
      this.finish();
      super.removed();
   }

   /** 关页面：写内存表 + 立刻落盘 + 撤掉预览。 */
   private void finish() {
      this.persist();
      SonicProfiles.flush();
      SonicCone.clearPreview();
   }

   // ------------------------------------------------------------------------------------------
   // 数据流
   // ------------------------------------------------------------------------------------------

   private void cycleApex(int step) {
      this.apex = SonicProfiles.cycleApex(this.apex, step);
      if (this.apexButton != null) {
         this.apexButton.setMessage(apexLabel(this.apex));
      }

      this.persist();
   }

   private void reset() {
      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      this.size = 1.0;
      this.forward = SonicProfiles.FORWARD_DEFAULT;
      this.cloudHeight = settings.heightOffset;
      this.taper = SonicProfiles.TAPER_DEFAULT;
      this.density = SonicProfiles.DENSITY_DEFAULT;
      this.apex = SonicProfiles.APEX_DEFAULT;
      this.sizeSlider.refresh(sliderOfSize(this.size));
      this.forwardSlider.refresh(sliderOfForward(this.forward));
      this.heightSlider.refresh(sliderOfHeight(this.cloudHeight));
      this.taperSlider.refresh(sliderOfTaper(this.taper));
      this.densitySlider.refresh(sliderOfDensity(this.density));
      if (this.apexButton != null) {
         this.apexButton.setMessage(apexLabel(this.apex));
      }

      this.persist();
   }

   /** 滑块一动就写进内存表（下一次音爆立刻用新值），落盘交给每 tick 的节流 flush。 */
   private void persist() {
      if (this.clusterKey == null) {
         return;
      }

      SonicProfiles.put(
         this.clusterKey, this.designKey, this.size, this.forward, this.cloudHeight, this.taper, this.apex, this.density
      );
   }

   /** 把当前参数喂给渲染层；没勾预览就撤掉。 */
   private void feedPreview() {
      if (!this.preview) {
         SonicCone.clearPreview();
         return;
      }

      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      double base = SonicBoom.radiusFor(SonicBoom.largestOf(this.body), settings);
      double radius = base * SonicProfiles.clamp(this.size, SonicProfiles.SIZE_MIN, SonicProfiles.SIZE_MAX);
      double length = SonicBoom.lengthFor(radius, settings) * SonicProfiles.shapeFromTaper(this.taper);
      double[] direction = SonicProfiles.APEX_VECTORS[SonicProfiles.clampApex(this.apex)];
      SonicCone.preview(
         this.body, radius, length, this.forward, this.cloudHeight, direction[0], direction[1], direction[2], this.density
      );
   }

   private static Component apexLabel(int apex) {
      return Component.literal("锥尖朝向  " + SonicProfiles.apexName(apex) + "  ▸");
   }

   private int panelX() {
      return (this.width - PANEL_WIDTH) / 2;
   }

   private int panelY() {
      return (this.height - PANEL_HEIGHT) / 2;
   }

   // ------------------------------------------------------------------------------------------
   // 纯映射：滑块位置 0..1 ↔ 实际值（无头测试直接调）
   // ------------------------------------------------------------------------------------------

   static double sizeOfSlider(double t) {
      return quantize(SonicProfiles.SIZE_MIN + (SonicProfiles.SIZE_MAX - SonicProfiles.SIZE_MIN) * clamp01(t), 0.05);
   }

   static double sliderOfSize(double size) {
      double span = SonicProfiles.SIZE_MAX - SonicProfiles.SIZE_MIN;
      return span <= 0.0 ? 0.0 : clamp01((size - SonicProfiles.SIZE_MIN) / span);
   }

   static double forwardOfSlider(double t) {
      return quantize(SonicProfiles.FORWARD_MIN + (SonicProfiles.FORWARD_MAX - SonicProfiles.FORWARD_MIN) * clamp01(t), 0.5);
   }

   static double sliderOfForward(double forward) {
      double span = SonicProfiles.FORWARD_MAX - SonicProfiles.FORWARD_MIN;
      return span <= 0.0 ? 0.0 : clamp01((forward - SonicProfiles.FORWARD_MIN) / span);
   }

   /** 高度滑块（0.18.0）：−32…+32 格，按 0.5 吸附。 */
   static double heightOfSlider(double t) {
      return quantize(SonicProfiles.HEIGHT_MIN + (SonicProfiles.HEIGHT_MAX - SonicProfiles.HEIGHT_MIN) * clamp01(t), SonicProfiles.HEIGHT_STEP);
   }

   static double sliderOfHeight(double height) {
      double span = SonicProfiles.HEIGHT_MAX - SonicProfiles.HEIGHT_MIN;
      return span <= 0.0 ? 0.0 : clamp01((height - SonicProfiles.HEIGHT_MIN) / span);
   }

   /** 锥度滑块：位置 0..1 就是锥度 0..1，按 0.05 吸附。 */
   static double taperOfSlider(double t) {
      return quantize(SonicProfiles.TAPER_MIN
         + (SonicProfiles.TAPER_MAX - SonicProfiles.TAPER_MIN) * clamp01(t), SonicProfiles.TAPER_STEP);
   }

   static double sliderOfTaper(double taper) {
      double span = SonicProfiles.TAPER_MAX - SonicProfiles.TAPER_MIN;
      return span <= 0.0 ? 0.0 : clamp01((taper - SonicProfiles.TAPER_MIN) / span);
   }

   /** 浓度滑块：0.25…6.00，按 0.05 吸附（0.18.0 起点从 3.0 提到 6.0）。 */
   static double densityOfSlider(double t) {
      return quantize(SonicProfiles.DENSITY_MIN
         + (SonicProfiles.DENSITY_MAX - SonicProfiles.DENSITY_MIN) * clamp01(t), SonicProfiles.DENSITY_STEP);
   }

   static double sliderOfDensity(double density) {
      double span = SonicProfiles.DENSITY_MAX - SonicProfiles.DENSITY_MIN;
      return span <= 0.0 ? 0.0 : clamp01((density - SonicProfiles.DENSITY_MIN) / span);
   }

   static double quantize(double value, double step) {
      if (step <= 0.0) {
         return value;
      }

      double snapped = Math.round(value / step) * step;
      // 0.05 这种二进制不精确的步长会把 0.75 变成 0.7500000000000001，四舍五入到 3 位小数消掉
      return Math.round(snapped * 1000.0) / 1000.0;
   }

   static double clamp01(double value) {
      return value < 0.0 ? 0.0 : Math.min(value, 1.0);
   }

   // ------------------------------------------------------------------------------------------
   // 滑块 / 朝向按钮
   // ------------------------------------------------------------------------------------------

   /**
    * 朝向按钮：左键下一个（东→西→南→北→东…），右键上一个。
    *
    * <p>不用 {@code Button.builder} 是因为原版按钮只认左键（{@code isValidClickButton} 只放行 0 号键），
    * 这里把 1 号键也接上，反向循环走同一条取模路径，所以两个方向都不会越界。
    */
   private final class ApexButton extends Button {
      ApexButton(int x, int y, int width, int height, Component message) {
         super(x, y, width, height, message, button -> SonicAdjustScreen.this.cycleApex(1), Button.DEFAULT_NARRATION);
      }

      @Override
      public boolean mouseClicked(double mouseX, double mouseY, int button) {
         if (button == 1 && this.active && this.visible && this.clicked(mouseX, mouseY)) {
            this.playDownSound(net.minecraft.client.Minecraft.getInstance().getSoundManager());
            SonicAdjustScreen.this.cycleApex(-1);
            return true;
         }

         return super.mouseClicked(mouseX, mouseY, button);
      }
   }

   /** 0.12.0：AbstractSliderButton 的构造器不会调 updateMessage()，标题要等第一次拖动才出现，
    *  所以每个滑块都在构造器末尾主动调一次（这就是「字体不显示、拖一下才出来」）。 */
   private final class SizeSlider extends AbstractSliderButton {
      SizeSlider(int x, int y, int width, int height, double value) {
         super(x, y, width, height, Component.empty(), value);
         this.updateMessage();
      }

      @Override
      protected void updateMessage() {
         this.setMessage(Component.literal(String.format(Locale.ROOT, "音爆云大小  ×%.2f", sizeOfSlider(this.value))));
      }

      @Override
      protected void applyValue() {
         SonicAdjustScreen.this.size = sizeOfSlider(this.value);
         SonicAdjustScreen.this.persist();
      }

      void refresh(double value) {
         this.value = clamp01(value);
         this.updateMessage();
      }
   }

   private final class ForwardSlider extends AbstractSliderButton {
      ForwardSlider(int x, int y, int width, int height, double value) {
         super(x, y, width, height, Component.empty(), value);
         this.updateMessage();
      }

      @Override
      protected void updateMessage() {
         this.setMessage(Component.literal(String.format(Locale.ROOT, "音爆云前移  %+.1f 格", forwardOfSlider(this.value))));
      }

      @Override
      protected void applyValue() {
         SonicAdjustScreen.this.forward = forwardOfSlider(this.value);
         SonicAdjustScreen.this.persist();
      }

      void refresh(double value) {
         this.value = clamp01(value);
         this.updateMessage();
      }
   }

   /** 0.18.0：音爆云高度（世界 Y 偏移）。 */
   private final class HeightSlider extends AbstractSliderButton {
      HeightSlider(int x, int y, int width, int height, double value) {
         super(x, y, width, height, Component.empty(), value);
         this.updateMessage();
      }

      @Override
      protected void updateMessage() {
         this.setMessage(Component.literal(String.format(Locale.ROOT, "音爆云高度  %+.1f 格", heightOfSlider(this.value))));
      }

      @Override
      protected void applyValue() {
         SonicAdjustScreen.this.cloudHeight = heightOfSlider(this.value);
         SonicAdjustScreen.this.persist();
      }

      void refresh(double value) {
         this.value = clamp01(value);
         this.updateMessage();
      }
   }

   private final class DensitySlider extends AbstractSliderButton {
      DensitySlider(int x, int y, int width, int height, double value) {
         super(x, y, width, height, Component.empty(), value);
         this.updateMessage();
      }

      @Override
      protected void updateMessage() {
         this.setMessage(Component.literal(String.format(Locale.ROOT, "浓度  ×%.2f", densityOfSlider(this.value))));
      }

      @Override
      protected void applyValue() {
         SonicAdjustScreen.this.density = densityOfSlider(this.value);
         SonicAdjustScreen.this.persist();
      }

      void refresh(double value) {
         this.value = clamp01(value);
         this.updateMessage();
      }
   }

   private final class TaperSlider extends AbstractSliderButton {
      TaperSlider(int x, int y, int width, int height, double value) {
         super(x, y, width, height, Component.empty(), value);
         this.updateMessage();
      }

      @Override
      protected void updateMessage() {
         this.setMessage(Component.literal(String.format(Locale.ROOT, "锥度  %.2f（0 圆面 · 1 针）", taperOfSlider(this.value))));
      }

      @Override
      protected void applyValue() {
         SonicAdjustScreen.this.taper = taperOfSlider(this.value);
         SonicAdjustScreen.this.persist();
      }

      void refresh(double value) {
         this.value = clamp01(value);
         this.updateMessage();
      }
   }
}
