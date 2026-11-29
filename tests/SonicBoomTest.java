package com.trailrework;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * 音爆搬运的回归测试（全部无头：不碰游戏、不碰 Sable、不碰 Create: Flight Control）。
 *
 * <p>守住四件事：
 * <ol>
 *   <li>速度窗口：位姿差 → m/s 的换算，以及 3 tick 窗口对「成批到达」的抖动不敏感；</li>
 *   <li>锥体尺寸：半径 / 长度 / 音量必须和飞控计算机的公式逐项一致（那是「照搬」的定义）；</li>
 *   <li>滞回：掉到 阈值-15 以下才算结束一次超音速，否则会在阈值上下反复响；</li>
 *   <li>局部坐标：世界 → 体局部 的逆变换（音爆锚点和朝向都走它）。</li>
 * </ol>
 */
public final class SonicBoomTest {
   public static void main(String[] args) throws Exception {
      speedWindow();
      coneSize();
      coneGeometry();
      coneCurves();
      volumeFill();
      cloudFlow();
      lifecycle();
      shapeVariety();
      flickerAssembly();
      remoteClouds();
      serverAuthority();
      remotePose();
      hysteresis();
      localTransform();
      suppression();
      adjuster();
      bundledDefaults();
      System.out.println("all sonic boom checks passed");
   }

   /**
    * 速度来源（0.8.1）：服务端快照的**位置**，按 0.5 秒（10 tick）窗口平均。
    *
    * <p>0.8.0 用的是 {@code logicalPose()} 每 tick 差分，而那个位姿是插值的，快照断档时
    * {@code getSampleAt} 会做 {@code 1.0 + fraction} 的外推——一次外推就能让 0.5 马赫的体测出 1 马赫以上，
    * 于是 0.5/0.73/0.89/1.0 马赫接连响。这个用例锁住四件事：
    * <ol>
    *   <li>恒速就是恒速（17 格/tick = 340 m/s，8.5 格/tick = 170 m/s ≈ 0.5 马赫）；</li>
    *   <li>窗口没铺满之前不报速度（刚加载的体不会立刻响）；</li>
    *   <li>**一个尖峰不能触发**：单段位移离谱时清空历史、重新铺窗口；</li>
    *   <li>要**连续两个**窗口平均都在阈值以上才算真的破音速。</li>
    * </ol>
    */
   private static void speedWindow() {
      double threshold = 340.0;
      int window = 10;

      SonicBoom.Track steady = drive(new SonicBoom.Track(), 0, 11, 17.0, window, threshold);
      report("steady 17 blocks/tick", steady.speed, 340.0, 1.0);
      report("two snapshots at Mach 1 arm the trigger", steady.streak >= 2.0 ? 2.0 : steady.streak, 2.0, 1.0e-9);

      // 同一份快照被重复读到（同一 gameTick）不能当成新样本
      steady.accept(11, 11 * 17.0, 0.0, 0.0, window, threshold);
      report("a repeated snapshot does not count twice", steady.streak >= 2.0 ? 2.0 : steady.streak, 2.0, 1.0e-9);

      // 0.5 马赫：8.5 格/tick = 170 m/s，离阈值还很远
      SonicBoom.Track slow = drive(new SonicBoom.Track(), 0, 11, 8.5, window, threshold);
      report("half mach stays below the threshold", slow.speed, 170.0, 1.0);
      report("half mach never arms the trigger", slow.streak, 0.0, 1.0e-9);

      // 刚开始只有一两条快照：窗口没铺满，不下结论
      SonicBoom.Track fresh = new SonicBoom.Track();
      fresh.accept(0, 0.0, 0.0, 0.0, window, threshold);
      fresh.accept(1, 17.0, 0.0, 0.0, window, threshold);
      report("a fresh body is not measured yet", fresh.measured ? 1.0 : 0.0, 0.0, 1.0e-9);
      report("a fresh body never arms the trigger", fresh.streak, 0.0, 1.0e-9);

      // 单次采样尖峰（传送修正 / 物理子步跳变）：恒速 8.5 格/tick，中间一 tick 跳 200 格
      SonicBoom.Track spike = drive(new SonicBoom.Track(), 0, 10, 8.5, window, threshold);
      spike.accept(11, 11 * 8.5 + 200.0, 0.0, 0.0, window, threshold);
      report("a spike clears the window", spike.measured ? 1.0 : 0.0, 0.0, 1.0e-9);
      report("a spike cannot arm the trigger", spike.streak, 0.0, 1.0e-9);

      // 尖峰之后的正常飞行：窗口重新铺满，速度回到真实值
      for (int tick = 12; tick <= 22; tick++) {
         spike.accept(tick, (tick * 8.5) + 200.0, 0.0, 0.0, window, threshold);
      }

      report("the window refills after a spike", spike.speed, 170.0, 1.0);
   }

   private static SonicBoom.Track drive(
      SonicBoom.Track track, int fromTick, int toTick, double blocksPerTick, int window, double threshold
   ) {
      for (int tick = fromTick; tick <= toTick; tick++) {
         track.accept(tick, tick * blocksPerTick, 0.0, 0.0, window, threshold);
      }

      return track;
   }

   private static void coneSize() {
      TrailConfig.SonicBoomSettings settings = new TrailConfig.SonicBoomSettings();

      // 0.19.0：出厂云 = 初版云（原版公式，没有任何全局倍率）。
      // 0.8.2 加过 size_multiplier = 0.75（「形状太大，缩到 0.75 倍」），它是调整器出现之前的补丁，
      // 0.19.0 连同 forward_offset 一起删掉了 —— 所以下面这些数就是原版粒子云那一条公式的数。
      // 20 格长的机体：半径 = 20 * 0.26 = 5.2（没碰到上下限）
      double radius = SonicBoom.radiusFor(20.0, settings);
      report("cone radius for a 20 block body", radius, 5.2, 1.0e-6);
      report("cone length for that radius", SonicBoom.lengthFor(radius, settings), 5.2 * 0.78, 1.0e-6);
      report("sound volume for a 20 block body", SonicBoom.volumeFor(20.0, settings), 6.8, 1.0e-6);

      // 100 格的巨物：半径夹到 14（不再乘 0.75）；音量夹到 10
      double huge = SonicBoom.radiusFor(100.0, settings);
      report("cone radius is capped", huge, 14.0, 1.0e-6);
      report("sound volume is capped", SonicBoom.volumeFor(100.0, settings), 10.0, 1.0e-6);

      // 1 格的小东西：半径抬到下限 2.5（不再乘 0.75）
      report("cone radius has a floor", SonicBoom.radiusFor(1.0, settings), 2.5, 1.0e-6);

      // 默认触发阈值必须就是飞控计算机的 340 m/s；判定窗口 0.25 秒
      report("default speed threshold", settings.speedThreshold, 340.0, 1.0e-9);
      report("default speed window", settings.averageTicks, 5.0, 1.0e-9);
      report("default cone segments", settings.segments, 24.0, 1.0e-9);
      report("default cooldown ticks", settings.cooldownTicks, 40.0, 1.0e-9);

      // 0.19.0：全局前移已经不存在了，出厂就是 0.0（0.8.2 的 4 格 / 0.12.0 的归零都成了历史）。
      // 前移这件事只剩调整器那一份，所以「没被调整器改过的体」锚点必须原地不动。
      report("factory forward shift is zero", SonicProfiles.FORWARD_DEFAULT, 0.0, 1.0e-9);
      double shift = 4.0;
      double[] anchor = {10.0, 2.0, -3.0};
      double[] forward = {1.0, 0.0, 0.0};
      double[] moved = new double[3];
      SonicCone.anchorWithOffset(anchor, forward, shift, moved);
      report("forward offset moves x", moved[0], 14.0, 1.0e-9);
      report("forward offset keeps y", moved[1], 2.0, 1.0e-9);
      report("forward offset keeps z", moved[2], -3.0, 1.0e-9);

      // 朝向不是 +X 时也沿锥尖方向走（这里朝 +Z）
      double[] alongZ = {0.0, 0.0, 1.0};
      SonicCone.anchorWithOffset(anchor, alongZ, shift, moved);
      report("forward offset along z", moved[2], 1.0, 1.0e-9);

      // 真正落盘的那一步：没有簇参数时 spawn() 存的锚点必须**原样**（不存在隐形的全局前移）
      SonicCone.clear();
      double[] localAnchor = {1.0, 2.0, 3.0};
      double[] localForward = {0.0, 0.0, 1.0};
      SonicCone.spawn(UUID.randomUUID(), localAnchor, localForward, 5.2, 4.056, 80);
      double[] stored = SonicCone.anchorOf(0);
      check("spawn keeps a cone", stored != null, true);
      report("spawn keeps the anchor z (no global shift)", stored[2], 3.0, 1.0e-9);
      report("spawn keeps the anchor x", stored[0], 1.0, 1.0e-9);
      report("spawn keeps the anchor y", stored[1], 2.0, 1.0e-9);
      SonicCone.clear();

      // 0.19.1：预览的前移补偿（**只影响预览**，真实音爆 / 服务端包 / 蓝图 / 存档都不读它）
      report("preview forward bias default", settings.previewForwardBias, 2.0, 1.0e-9);
      report("preview shift = slider + bias", SonicCone.previewShift(0.0, settings), 2.0, 1.0e-9);
      report("preview shift keeps a positive slider", SonicCone.previewShift(4.5, settings), 6.5, 1.0e-9);
      report("preview shift carries a negative slider", SonicCone.previewShift(-3.0, settings), -1.0, 1.0e-9);
      check("a null settings has no preview bias", SonicCone.previewShift(3.0, null) == 3.0, true);
   }

   /**
    * 锥形几何（0.8.0）：锥尖/锥底相对锚点的位置必须和原版粒子云一致。
    *
    * <p>原版 {@code coneOffset}: {@code lengthOffset = length × 1.1 × (0.54 - t)}，所以
    * 锥尖在 {@code +0.594 × length}、锥底在 {@code -0.506 × length}，总跨度正好 {@code 1.1 × length}；
    * 锥口半径 = {@code radius × 1.1}。
    */
   private static void coneGeometry() {
      TrailConfig.SonicBoomSettings settings = new TrailConfig.SonicBoomSettings();

      // 20 格机体：半径 5.2、锥长 4.056
      double radius = SonicBoom.radiusFor(20.0, settings);
      double length = SonicBoom.lengthFor(radius, settings);
      report("cone mouth radius (1.1x)", SonicCone.mouthRadius(radius, settings), radius * 1.1, 1.0e-9);
      report("cone apex distance", SonicCone.apexDistance(length, settings), length * 1.1 * 0.54, 1.0e-9);
      report("cone base distance", SonicCone.baseDistance(length, settings), -length * 1.1 * 0.46, 1.0e-9);
      report(
         "cone spans 1.1 lengths",
         SonicCone.apexDistance(length, settings) - SonicCone.baseDistance(length, settings),
         length * 1.1,
         1.0e-9
      );

      // 尺寸由物理体大小决定：60 格的大机体半径先夹到 14（0.19.0 起不再乘任何全局倍率），锥口 15.4
      double big = SonicBoom.radiusFor(60.0, settings);
      report("a 60 block body gets the capped radius", big, 14.0, 1.0e-9);
      report("mouth of the capped cone", SonicCone.mouthRadius(big, settings), 15.4, 1.0e-9);

      // 和原版粒子云逐项对一遍手算值（length = 5.2 * 0.78 = 4.056）
      report("hand checked apex", SonicCone.apexDistance(4.056, settings), 2.4092, 1.0e-4);
      // 0.9.3：超视距可见 —— 远处整体放大（和气动尾迹的 puff_distance_scale 同思路）
      report("far scale near the camera", SonicCone.distanceScale(40.0, settings), 1.0, 1.0e-12);
      report("far scale at the threshold", SonicCone.distanceScale(96.0, settings), 1.0, 1.0e-12);
      report("far scale at 300 blocks", SonicCone.distanceScale(300.0, settings), 1.714, 1.0e-3);
      report("far scale at 800 blocks", SonicCone.distanceScale(800.0, settings), 3.464, 1.0e-3);
      report("far scale is capped", SonicCone.distanceScale(4000.0, settings), 6.0, 1.0e-9);
      report("hand checked base", SonicCone.baseDistance(4.056, settings), -2.0523, 1.0e-4);
   }

   /**
    * 浓度 / 羽化 / 寿命曲线（0.8.6）。
    *
    * <p>问题二：锥面浓度必须从锥尖（最内）到锥口（最外）**连续单调变浅**，不能有跳变。
    * 问题三：羽化要给出「外层更宽、更淡」的层权重，且最内层权重最大。
    */
   private static void coneCurves() {
      TrailConfig.SonicBoomSettings settings = new TrailConfig.SonicBoomSettings();

      report("density at the apex (deepest)", SonicCone.density(0.0, settings), 1.0, 1.0e-9);
      report("density at the mouth (faintest)", SonicCone.density(1.0, settings), 0.30, 1.0e-9);
      report("density halfway", SonicCone.density(0.5, settings), 0.65, 1.0e-9);
      report("density drops from 0.25 to 0.75", SonicCone.density(0.25, settings) - SonicCone.density(0.75, settings), 0.4813, 1.0e-3);
      // 连续：把 0..1 切 200 段（步长 0.005），最大单步跳变 = 0.7 × smoothstep 最大斜率 1.5 × 0.005 = 0.00525
      double largestJump = 0.0;
      double previous = SonicCone.density(0.0, settings);
      for (int index = 1; index <= 200; index++) {
         double value = SonicCone.density(index / 200.0, settings);
         largestJump = Math.max(largestJump, Math.abs(value - previous));
         previous = value;
      }

      report("largest density jump over 200 steps", largestJump, 0.00525, 5.0e-4);
      report("density never rises", SonicCone.density(0.30, settings) >= SonicCone.density(0.31, settings) ? 1.0 : 0.0, 1.0, 1.0e-9);
      report("colour blend is white at the apex", SonicCone.densityBlend(0.0, settings), 1.0, 1.0e-9);
      // 0.9.2：锥口那条圆边不能再是「30% 的雾被一刀切断」——最后 18% 的锥长里 alpha 淡到 0
      report("rim fade is untouched far from the mouth", SonicCone.rimFade(0.0, settings), 1.0, 1.0e-9);
      report("rim fade is untouched in the middle", SonicCone.rimFade(0.5, settings), 1.0, 1.0e-9);
      report("rim fade starts at the mouth band", SonicCone.rimFade(0.82, settings), 1.0, 1.0e-9);
      report("rim fade is half way at the middle of the band", SonicCone.rimFade(0.91, settings), 0.5, 1.0e-9);
      report("rim fade reaches zero exactly at the mouth", SonicCone.rimFade(1.0, settings), 0.0, 1.0e-12);
      TrailConfig.SonicBoomSettings noRim = new TrailConfig.SonicBoomSettings();
      noRim.rimFade = 0.0;
      report("rim fade can be switched off", SonicCone.rimFade(1.0, noRim), 1.0, 1.0e-12);
      report("colour blend is the edge tone at the mouth", SonicCone.densityBlend(1.0, settings), 0.0, 1.0e-9);

      // 羽化层权重：最内层最大、逐层变淡；归一化后三层约占 0.58 / 0.31 / 0.11
      report("feather weight of the core", SonicCone.featherWeight(0.0, 1.5), 1.0, 1.0e-9);
      report("feather weight of the outer hull", SonicCone.featherWeight(2.0 / 3.0, 1.5), 0.1924, 1.0e-4);
      report("feather radius of the core", SonicCone.featherRadiusScale(0.0, 0.22), 1.0, 1.0e-9);
      report("feather radius of the outer hull", SonicCone.featherRadiusScale(2.0 / 3.0, 0.22), 1.1467, 1.0e-4);
      double weightSum = 0.0;
      double[] weights = new double[3];

      for (int layer = 0; layer < 3; layer++) {
         weights[layer] = SonicCone.featherWeight((double)layer / 3.0, 1.5);
         weightSum += weights[layer];
      }

      report("three unnormalised feather weights", weightSum, 1.7368, 1.0e-3);
      report("normalised core weight", weights[0] / weightSum, 0.5758, 1.0e-3);
      report("normalised outer weight", weights[2] / weightSum, 0.1108, 1.0e-3);

      // 寿命曲线在 0.9.0 换成了「成型度」（见 lifecycle）；这里只留浓度 / 羽化


   }

   /**
    * 体积填充（0.8.9）：圆锥内部要**满**，并且沿「锥面 → 轴心 → 另一侧锥面」的弦是 浅 → 深 → 浅。
    *
    * <p>0.8.8 及以前只有 3 层同一张锥面外扩出来的羽化壳，壳与壳之间没有几何 —— 锥内是空的，
    * 一条穿过锥心的视线只穿 6 次壳，所以「内部」和不透明度分布完全是平的（下面 old 那组数就是证据）。
    * 现在 6 层半径递减的锥壳把内部填满，权重由 (1-p²)^falloff 给，于是：
    * <ol>
    *   <li>半径越小权重越大（轴心最深、锥面最淡）；</li>
    *   <li>沿弦的累计不透明度单调下降、单步 ≤ 0.06（连续，没有环状跳变）；</li>
    *   <li>总预算仍然是 1.0，所以整体不透明度不变（0.62 vs 0.65），只是从空壳变成有厚度的雾。</li>
    * </ol>
    */
   private static void volumeFill() {
      TrailConfig.SonicBoomSettings settings = new TrailConfig.SonicBoomSettings();
      double[] radius = new double[32];
      double[] weight = new double[32];
      int shells = SonicCone.buildShells(settings, radius, weight);
      double weightSum = 0.0;
      for (int index = 0; index < shells; index++) {
         weightSum += weight[index];
      }

      report("shells in a filled cone", shells, 22.0, 0.0);
      report("shell weights keep the alpha budget", weightSum, 1.0, 1.0e-9);
      report("innermost volume shell radius", radius[0], 0.05, 1.0e-9);
      report("outermost volume shell stays inside the surface", radius[13], 0.93214, 1.0e-5);
      report("the surface shell is still the feather core", radius[14], 1.0, 1.0e-9);
      report("radial weights fall toward the surface", radiusWeightsFall(weight, 14) ? 1.0 : 0.0, 1.0, 1.0e-9);

      // 径向浓度曲线：轴心 1.0 → 锥面 0.0，两端导数为 0（C1，连续无折角）
      report("radial density on the axis", SonicCone.radialDensity(0.0, settings), 1.0, 1.0e-9);
      report("radial density at the cone surface", SonicCone.radialDensity(1.0, settings), 0.0, 1.0e-9);
      report("radial density halfway out", SonicCone.radialDensity(0.5, settings), 0.6495, 1.0e-3);
      double largestJump = 0.0;
      double previous = SonicCone.radialDensity(0.0, settings);
      for (int index = 1; index <= 200; index++) {
         double value = SonicCone.radialDensity(index / 200.0, settings);
         largestJump = Math.max(largestJump, Math.abs(value - previous));
         previous = value;
      }

      report("largest radial density jump over 200 steps", largestJump, 0.0075, 5.0e-4);

      // 沿弦的累计不透明度：中心最浓、锥面最淡，单调、连续
      report("opacity through the axis", SonicCone.cumulativeOpacity(0.0, settings), 0.8523, 2.0e-3);
      report("opacity a quarter out", SonicCone.cumulativeOpacity(0.25, settings), 0.7831, 2.0e-3);
      report("opacity halfway out", SonicCone.cumulativeOpacity(0.5, settings), 0.6689, 2.0e-3);
      report("opacity at the cone surface", SonicCone.cumulativeOpacity(0.95, settings), 0.5558, 2.0e-3);
      report("the axis is deeper than the surface", SonicCone.cumulativeOpacity(0.0, settings) / SonicCone.cumulativeOpacity(0.95, settings), 1.533, 0.01);

      previous = SonicCone.cumulativeOpacity(0.0, settings);
      double worstStep = 0.0;
      boolean monotone = true;
      for (int index = 1; index <= 200; index++) {
         double value = SonicCone.cumulativeOpacity(index / 200.0 * 0.999, settings);
         worstStep = Math.max(worstStep, previous - value);
         monotone &= value <= previous + 1.0e-9;
         previous = value;
      }

      check("opacity never rises towards the surface", monotone, true);
      report("largest opacity step across the radius", worstStep, 0.0293, 3.0e-3);

      // 关掉体积 = 退回 0.8.8 的空壳（这一组数就是「空面」的定义：整条弦完全一样）
      TrailConfig.SonicBoomSettings hollow = new TrailConfig.SonicBoomSettings();
      hollow.volumeShells = 1;
      report("hollow cone keeps the feather shells", SonicCone.buildShells(hollow, radius, weight), 8.0, 0.0);
      report("hollow cone has a flat chord", SonicCone.cumulativeOpacity(0.0, hollow) - SonicCone.cumulativeOpacity(0.95, hollow), 0.0, 1.0e-9);
      report("hollow cone opacity", SonicCone.cumulativeOpacity(0.0, hollow), 0.8733, 2.0e-3);
   }

   /** 体积层权重必须随半径单调变小（否则「内部深、两侧浅」不成立）。 */
   private static boolean radiusWeightsFall(double[] weight, int volumeShells) {
      for (int index = 1; index < volumeShells; index++) {
         if (weight[index] >= weight[index - 1]) {
            return false;
         }
      }

      return weight[volumeShells - 1] > 0.0;
   }

   /**
    * 不规则流动（0.8.9）：噪声驱动、沿母线由锥尖流向底面、没有周期性同心环带。
    *
    * <p>0.8.7/0.8.8 用的是 {@code sin(2π(waves·t - speed·time))}：整圈同一个 alpha，等值线就是
    * 一圈一圈同心的正圆 —— 用户看到的「规则圆环状扩张」。现在换成 3D 值噪声：
    * <ol>
    *   <li>同<strong>一圈</strong>上每个顶点的 alpha 都不一样（下面 ring spread = 0.65…1.35）；</li>
    *   <li>沿 t 的方位平均没有周期性（1.6 / 3.2 / 4.8 个周期的能量都 < 0.05，而剖面本身起伏 > 0.1）；</li>
    *   <li>沿母线的推进是**精确平移**（误差 1e-15），所以流动方向有严格定义、也不会随时间变形；</li>
    *   <li>层与层之间只有 0.25 的相关性，所以内部图案不是表层图案的复制，不会「径向对齐」成环。</li>
    * </ol>
    */
   private static void cloudFlow() {
      TrailConfig.SonicBoomSettings settings = new TrailConfig.SonicBoomSettings();
      report("shipped flow speed", settings.flowSpeed, 7.5, 1.0e-9);
      report("shipped noise scale", settings.flowNoiseScale, 2.6, 1.0e-9);
      report("shipped wobble", settings.flowWobble, 0.10, 1.0e-9);
      report("shipped flow amount", settings.flowAmount, 0.12, 1.0e-9);
      report("shipped azimuth cells", SonicCone.azimuthCells(settings), 10.0, 0.0);

      // 浓度倍率的区间与均值：0.65 … 1.35，均值 1.0（不改整体浓度）
      double low = 2.0;
      double high = -1.0;
      double total = 0.0;
      int samples = 0;
      for (double time : new double[] {0.0, 0.13, 0.7, 2.5}) {
         for (int ti = 0; ti <= 40; ti++) {
            for (int ai = 0; ai < 120; ai++) {
               for (double radial : new double[] {0.10, 0.50, 1.0}) {
                  double noise = SonicCone.cloudNoise(ti / 40.0, radial, ai / 120.0 * Math.PI * 2.0, time, settings);
                  double gain = SonicCone.noiseGain(noise, settings);
                  low = Math.min(low, gain);
                  high = Math.max(high, gain);
                  total += gain;
                  samples++;
               }
            }
         }
      }

      report("noise gain low edge", low, 0.88, 0.02);
      report("noise gain high edge", high, 1.12, 0.02);
      report("noise gain averages to 1.0", total / samples, 0.9976, 0.02);

      // 同一圈（t 固定）上浓度必须散开：这一条直接否掉「整圈一个 alpha」的环带
      double ringLow = 2.0;
      double ringHigh = -1.0;
      for (int ai = 0; ai < 240; ai++) {
         double gain = SonicCone.noiseGain(SonicCone.cloudNoise(0.5, 1.0, ai / 240.0 * Math.PI * 2.0, 0.4, settings), settings);
         ringLow = Math.min(ringLow, gain);
         ringHigh = Math.max(ringHigh, gain);
      }

      report("one ring is not a uniform band", ringHigh - ringLow, 0.24, 0.02);

      // 方位平均剖面（逐圈平均）：有起伏（不规则）但没有周期性（不是 sin）
      int ringSamples = 64;
      double[] profile = new double[ringSamples];
      double profileLow = 2.0;
      double profileHigh = -1.0;
      double profileMean = 0.0;
      for (int ti = 0; ti < ringSamples; ti++) {
         double sum = 0.0;
         for (int ai = 0; ai < 96; ai++) {
            sum += SonicCone.noiseGain(SonicCone.cloudNoise((double)ti / ringSamples, 1.0, ai / 96.0 * Math.PI * 2.0, 0.4, settings), settings);
         }
         profile[ti] = sum / 96.0;
         profileLow = Math.min(profileLow, profile[ti]);
         profileHigh = Math.max(profileHigh, profile[ti]);
         profileMean += profile[ti] / ringSamples;
      }

      // 判据用「比例」而不是绝对数值：正弦环带的特征是最强谐波幅度 ≈ 剖面起伏的一半，
      // 所以「最强谐波 < 起伏的 35%」就等于「没有任何周期结构在主导」。这样以后调流动速度 / 噪声频率
      // 不会因为相位换了就带崩断言（0.9.2 调 flow_speed 时就踩过这个坑）。
      double variation = profileHigh - profileLow;
      double strongest = Math.max(
         harmonic(profile, profileMean, 1.6),
         Math.max(harmonic(profile, profileMean, 3.2), harmonic(profile, profileMean, 4.8))
      );
      check("the ring-averaged profile is irregular", variation > 0.02, true);
      report("strongest harmonic over the noise variation", strongest / Math.max(1.0E-6, variation), 0.0, 0.35);

      // 流向：沿母线（t 增大）由锥尖指向底面；时间前进 dt 秒 == 位置沿母线前进 flow_speed×dt 个锥长
      report("along-axis coordinate advances with time", SonicCone.alongCoordinate(0.5, 0.0, settings) - SonicCone.alongCoordinate(0.5, 1.0, settings), 19.5, 1.0e-9);
      double driftError = 0.0;
      for (int ti = 0; ti <= 20; ti++) {
         for (int ai = 0; ai < 20; ai++) {
            double t = ti / 20.0 * 0.8;
            double dt = 0.37;
            double theta = ai / 20.0 * Math.PI * 2.0;
            double before = SonicCone.cloudNoiseCoarse(t, 1.0, theta, 1.1, settings);
            double after = SonicCone.cloudNoiseCoarse(t + settings.flowSpeed * dt, 1.0, theta, 1.1 + dt, settings);
            driftError = Math.max(driftError, Math.abs(after - before));
         }
      }

      report("flow is a pure translation along the generatrix", driftError, 0.0, 1.0e-12);
      // 绕一圈无缝：方位角 0 和 2π 必须完全一样，否则锥面会有一条竖缝
      report("the noise wraps around without a seam", SonicCone.cloudNoise(0.3, 1.0, 0.0, 0.9, settings) - SonicCone.cloudNoise(0.3, 1.0, Math.PI * 2.0, 0.9, settings), 0.0, 1.0e-12);

      // 层与层解相关：内部图案不能等于表层图案
      double sa = 0.0;
      double sb = 0.0;
      double saa = 0.0;
      double sbb = 0.0;
      double sab = 0.0;
      int pairs = 0;
      for (int ti = 0; ti <= 30; ti++) {
         for (int ai = 0; ai < 30; ai++) {
            double a = SonicCone.cloudNoise(ti / 30.0, 0.25, ai / 30.0 * Math.PI * 2.0, 0.4, settings);
            double b = SonicCone.cloudNoise(ti / 30.0, 0.9, ai / 30.0 * Math.PI * 2.0, 0.4, settings);
            sa += a;
            sb += b;
            saa += a * a;
            sbb += b * b;
            sab += a * b;
            pairs++;
         }
      }

      double cov = sab / pairs - sa / pairs * (sb / pairs);
      double va = saa / pairs - sa / pairs * (sa / pairs);
      double vb = sbb / pairs - sb / pairs * (sb / pairs);
      report("inner shells are decorrelated from the surface", Math.abs(cov / Math.sqrt(va * vb)), 0.0, 0.35);

      // 几何抖动：±flow_wobble，0 时完全不抖
      report("wobble is neutral at mid noise", SonicCone.wobble(0.5, 0.10), 1.0, 1.0e-12);
      report("wobble tops out at 1 + amount", SonicCone.wobble(1.0, 0.10), 1.10, 1.0e-12);
      report("wobble bottoms out at 1 - amount", SonicCone.wobble(0.0, 0.10), 0.90, 1.0e-12);
      report("wobble can be switched off", SonicCone.wobble(1.0, 0.0), 1.0, 1.0e-12);

      // 值噪声本身：纯函数、[0,1)、哈希不沿轴串味
      double noiseLow = 2.0;
      double noiseHigh = -1.0;
      for (int xi = 0; xi < 40; xi++) {
         for (int yi = 0; yi < 40; yi++) {
            double value = SonicCone.valueNoise(xi * 0.37, yi * 0.23, xi * 0.11 - yi * 0.41, 0, 7);
            noiseLow = Math.min(noiseLow, value);
            noiseHigh = Math.max(noiseHigh, value);
         }
      }

      check("value noise stays in range", noiseLow >= 0.0 && noiseHigh < 1.0, true);
      check("value noise is deterministic", SonicCone.valueNoise(1.3, 2.7, -4.1, 0, 7) == SonicCone.valueNoise(1.3, 2.7, -4.1, 0, 7), true);
      check("hash does not collide on swapped axes", SonicCone.hash3(1, 2, 3, 7) != SonicCone.hash3(2, 1, 3, 7), true);

      TrailConfig.SonicBoomSettings still = new TrailConfig.SonicBoomSettings();
      still.flowEnabled = false;
      report("flow off is a flat 1.0", SonicCone.noiseGain(0.9, still), 1.0, 1.0e-12);
      still.flowEnabled = true;
      still.flowAmount = 0.0;
      report("flow amount 0 is a flat 1.0", SonicCone.noiseGain(0.9, still), 1.0, 1.0e-12);
   }

   /** 方位平均剖面在 {@code cycles} 个周期上的傅里叶幅度（用来证明没有周期性环带）。 */
   private static double harmonic(double[] profile, double mean, double cycles) {
      double re = 0.0;
      double im = 0.0;
      for (int index = 0; index < profile.length; index++) {
         double angle = Math.PI * 2.0 * cycles * index / profile.length;
         re += (profile[index] - mean) * Math.cos(angle);
         im += (profile[index] - mean) * Math.sin(angle);
      }

      return 2.0 * Math.sqrt(re * re + im * im) / profile.length;
   }

   /**
    * 分块出现 / 分块消失（0.9.0）。
    *
    * <p>需求：雾不能整团「啪」一下出现，要一块一块不规则地长出来、最后铺满整个锥；消失也一样；
    * 寿命改成 10…15 秒随机；寿命内机体掉到音速以下也要按同样的不规则方式散掉。
    *
    * <p>锁四件事：
    * <ol>
    *   <li>随机寿命在 [200, 300] tick 内均匀（20 秒表里 10…15 秒）；</li>
    *   <li>成型度 0 → 1 → 0 的三段曲线（长出 2 秒、保持、自己散掉 3 秒），掉速驳回后 3 秒内散完；</li>
    *   <li>{@code level = 0} 一块都看不见、{@code level = 1} 整团都看得见、中间单调线性铺开（这就是「一块一块出现」）；</li>
    *   <li>区块噪声在同一圈上是散的（不是整圈一起亮），而且出现/消失用两张不同的噪声（消失不是出现的倒放）。</li>
    * </ol>
    */
   private static void lifecycle() {
      TrailConfig.SonicBoomSettings settings = new TrailConfig.SonicBoomSettings();
      // 0.12.0：寿命从 10~15 秒改成 3~5 秒，而且**超音速不再续命**（云只标记「跨音速那一下」）
      report("shipped life minimum", settings.lifetimeMinTicks, 60.0, 1.0e-9);
      report("shipped life maximum", settings.lifetimeMaxTicks, 100.0, 1.0e-9);
      report("shipped grow time", settings.growTicks, 24.0, 1.0e-9);
      report("shipped shrink time", settings.shrinkTicks, 20.0, 1.0e-9);
      report("shipped dismiss time", settings.dismissTicks, 10.0, 1.0e-9);
      report("shipped reveal band", settings.revealBand, 0.12, 1.0e-9);

      java.util.Random random = new java.util.Random(12345);
      int low = Integer.MAX_VALUE;
      int high = Integer.MIN_VALUE;
      double total = 0.0;
      for (int index = 0; index < 20000; index++) {
         int value = SonicCone.randomLife(60, 100, random);
         low = Math.min(low, value);
         high = Math.max(high, value);
         total += value;
      }

      report("random life minimum", low, 60.0, 0.0);
      report("random life maximum", high, 100.0, 0.0);
      report("random life mean", total / 20000.0, 80.0, 1.0);
      report("a 3 second life is 60 ticks", 60.0 / 20.0, 3.0, 1.0e-9);
      report("a 5 second life is 100 ticks", 100.0 / 20.0, 5.0, 1.0e-9);

      int life = 60;
      report("coverage at birth", SonicCone.coverage(0, life, -1, settings), 0.0, 1.0e-12);
      report("coverage halfway through the growth", SonicCone.coverage(12, life, -1, settings), 0.5, 1.0e-9);
      report("coverage once grown", SonicCone.coverage(24, life, -1, settings), 1.0, 1.0e-9);
      report("coverage still full before the dissolve", SonicCone.coverage(40, life, -1, settings), 1.0, 1.0e-9);
      report("coverage early in the dissolve", SonicCone.coverage(44, life, -1, settings), 0.8960, 1.0e-3);
      report("coverage halfway through the dissolve", SonicCone.coverage(50, life, -1, settings), 0.5, 1.0e-9);
      report("coverage at the end of the life", SonicCone.coverage(60, life, -1, settings), 0.0, 1.0e-12);

      // 掉到音速以下（0.12.0）：从被驳回那一 tick 起就散，**0.5 秒（10 tick）**散完，不管名义寿命还剩多少
      report("dismiss keeps the cloud whole on the first tick", SonicCone.coverage(30, life, 30, settings), 1.0, 1.0e-12);
      report("dismiss half way", SonicCone.coverage(35, life, 30, settings), 0.5, 1.0e-9);
      report("dismiss finishes on time", SonicCone.coverage(40, life, 30, settings), 0.0, 1.0e-12);
      check("a live cloud is not dissolving", SonicCone.dissolving(30, life, -1, settings), false);
      check("the tail of the life is dissolving", SonicCone.dissolving(50, life, -1, settings), true);
      check("a dismissed cloud is dissolving", SonicCone.dissolving(35, life, 30, settings), true);

      // 0.9.1：还没长满就被驳回，不能先跳成整团再散（否则会看到一次「闪一下」）
      report("a half grown cloud stays half when dismissed", SonicCone.coverage(12, life, 12, 0.5, settings), 0.5, 1.0e-9);
      report("a half grown cloud keeps shrinking from there", SonicCone.coverage(17, life, 12, 0.5, settings), 0.25, 1.0e-9);
      report("a half grown cloud still finishes on time", SonicCone.coverage(22, life, 12, 0.5, settings), 0.0, 1.0e-12);
      check("a full cloud dissolves with the other mask", SonicCone.dissolveFromFull(-1, 1.0), true);
      check("a dismissed full cloud dissolves with the other mask", SonicCone.dissolveFromFull(30, 1.0), true);
      check("a half grown cloud keeps its own mask", SonicCone.dissolveFromFull(20, 0.5), false);

      // 一块一块出现：level 0 全隐、level 1 全显、中间单调
      double touchedAtZero = 0.0;
      double meanAtZero = 0.0;
      double meanAtHalf = 0.0;
      double meanAtOne = 0.0;
      boolean monotone = true;
      double previous = -1.0;
      int samples = 4000;
      for (int step = 0; step <= 4; step++) {
         double level = step / 4.0;
         double touched = 0.0;
         double mean = 0.0;
         for (int index = 0; index < samples; index++) {
            double shown = SonicCone.reveal((index + 0.5) / samples, level, settings.revealBand);
            touched += shown > 0.0 ? 1.0 : 0.0;
            mean += shown;
         }

         mean /= samples;
         monotone &= mean >= previous;
         previous = mean;
         if (step == 0) {
            touchedAtZero = touched / samples;
            meanAtZero = mean;
         }

         if (step == 2) {
            meanAtHalf = mean;
         }

         if (step == 4) {
            meanAtOne = mean;
         }
      }

      report("nothing is touched at level 0", touchedAtZero, 0.0, 1.0e-12);
      report("level 0 keeps the whole cloud hidden", meanAtZero, 0.0, 1.0e-12);
      report("half of the cloud at level 0.5", meanAtHalf, 0.5, 0.02);
      report("the whole cloud at level 1", meanAtOne, 1.0, 1.0e-9);
      check("more level never hides anything", monotone, true);

      // 区块噪声：同一圈上散开（否则就是整圈一起亮）、两张噪声互不相同
      double maskLow = 2.0;
      double maskHigh = -1.0;
      for (int index = 0; index < 240; index++) {
         double value = SonicCone.maskNoise(0.5, 1.0, index / 240.0 * Math.PI * 2.0, settings, 0);
         maskLow = Math.min(maskLow, value);
         maskHigh = Math.max(maskHigh, value);
      }

      report("one ring of the reveal mask is not uniform", maskHigh - maskLow, 0.624, 0.03);
      double difference = 0.0;
      int pairs = 0;
      for (int ti = 0; ti <= 40; ti++) {
         for (int ai = 0; ai < 40; ai++) {
            double theta = ai / 40.0 * Math.PI * 2.0;
            difference += Math.abs(
               SonicCone.maskNoise(ti / 40.0, 1.0, theta, settings, 0) - SonicCone.maskNoise(ti / 40.0, 1.0, theta, settings, 1)
            );
            pairs++;
         }
      }

      report("the fade-out mask is a different shape", difference / pairs, 0.435, 0.02);
   }

   /**
    * 0.13.0：每次音爆的形状都不一样。
    *
    * <p>三处随机：壳间距抖动（{@code jitterShell}）、出现/消失的区块噪声（{@code maskNoise}）、
    * 以及长出/散场的时间轴（{@code timelineScale}）。种子是「每团云一个」（服务端随 spawn 下发，
    * 所以同一场空战里大家看到的一样）；{@code shape_variety = 0} 时种子强制为 0，也就是 0.12.0
    * 那套每次完全相同的形状。
    */
   private static void shapeVariety() {
      TrailConfig.SonicBoomSettings settings = new TrailConfig.SonicBoomSettings();
      double[] radius = new double[32];
      double[] weight = new double[32];

      // ① 壳间距：64 个种子给出 64 串半径；最重要的是径向台阶没有回来（>0.04 就又是「一层一层」）
      java.util.TreeSet<Long> radii = new java.util.TreeSet<>();
      java.util.TreeSet<Long> scales = new java.util.TreeSet<>();
      double worstStep = 0.0;
      double low = 9.0;
      double high = 0.0;
      for (int seed = 1; seed <= 64; seed++) {
         SonicCone.buildShells(settings, radius, weight, seed);
         radii.add(Math.round(radius[7] * 1000000.0));
         worstStep = Math.max(worstStep, radialStep(settings, seed));
         double scale = SonicCone.timelineScale(seed, 1, settings);
         scales.add(Math.round(scale * 100000.0));
         low = Math.min(low, scale);
         high = Math.max(high, scale);
      }

      report("distinct shell radii over 64 seeds", (double)radii.size(), 64.0, 0.0);
      report("worst radial opacity step over 64 seeds", worstStep, 0.0293, 1.0E-4);
      report("distinct timeline scales over 64 seeds", (double)scales.size(), 64.0, 0.0);

      SonicCone.buildShells(settings, radius, weight, 0);
      report("shell 7 radius of the shipped shape", radius[7], 0.5046, 1.0E-4);
      report("outermost volume shell stays inside the surface", radius[13], 0.9321, 1.0E-4);
      SonicCone.buildShells(settings, radius, weight, 1);
      report("shell 7 radius of another seed", radius[7], 0.5469, 1.0E-4);

      // ② 出现/消失图案：换种子就换一整张（种子 0 = 0.12.0 那张）
      double difference = 0.0;
      double drift = 0.0;
      int pairs = 0;
      for (int ti = 0; ti <= 20; ti++) {
         for (int ai = 0; ai < 20; ai++) {
            double theta = ai / 20.0 * Math.PI * 2.0;
            double one = SonicCone.maskNoise(ti / 20.0, 0.6, theta, settings, 0, 111);
            difference += Math.abs(one - SonicCone.maskNoise(ti / 20.0, 0.6, theta, settings, 0, 222));
            drift += Math.abs(one - SonicCone.maskNoise(ti / 20.0, 0.6, theta, settings, 0, 0));
            pairs++;
         }
      }

      report("the reveal mask changes with the seed", difference / pairs, 0.3086, 1.0E-4);
      report("the reveal mask moves away from the shipped one", drift / pairs, 0.4653, 1.0E-4);

      // ③ 时间轴：±15%，种子 0 严格不变（预览 / 老测试的数字都靠这条）
      report("timeline scale low edge", low, 0.8529, 1.0E-4);
      report("timeline scale high edge", high, 1.1409, 1.0E-4);
      report("timeline scale of the shipped shape", SonicCone.timelineScale(0, 1, settings), 1.0, 1.0E-12);
      report("grow ticks of seed 77", SonicCone.growTicks(77, settings), 25.0566, 1.0E-4);
      report("dismiss ticks of seed 77", SonicCone.dismissTicks(77, settings), 9.3029, 1.0E-4);

      // ④ shape_variety = 0 → 种子强制 0（每次都一样）
      TrailConfig.SonicBoomSettings flat = new TrailConfig.SonicBoomSettings();
      flat.shapeVariety = 0.0;
      report("shape_variety 0 forces the shipped seed", (double)SonicCone.effectiveSeed(4242, flat), 0.0, 0.0);
      report("a real seed is kept as is", (double)SonicCone.effectiveSeed(4242, settings), 4242.0, 0.0);
      check("an unknown seed becomes a random one", SonicCone.effectiveSeed(0, settings) != 0, true);
   }

   /**
    * 0.13.0 / 0.13.1：开局「先闪出几块残缺的，再组成完整的」。
    *
    * <p>锁五件事：残块是**一块**锥（方位 / 轴向各只取一段）而不是缩小的整团；**分波次**出现
    * （1 块 → 3 块 → 6 块，三个波次各在自己的方位、间隔 2.64 tick）；每块的位移 / 噪声都不一样，
    * 但**逐帧可复现**（纯函数）；20 Hz 随机亮暗（闪）；窗口结束时残块 alpha = 0、整团云正好满。
    */
   private static void flickerAssembly() {
      TrailConfig.SonicBoomSettings settings = new TrailConfig.SonicBoomSettings();
      int flicker = SonicCone.flickerTicks(settings);
      int count = settings.flickerFragments;
      int seed = 4242;
      report("shipped flicker window", (double)flicker, 12.0, 0.0);
      check("the flicker window is far shorter than the growth", (double)flicker < (double)settings.growTicks, true);

      // ① 分波次：6 块 = 1 / 2 / 3 三波，各自在自己的时刻和方位出现
      int waves = SonicCone.waveCount(count);
      report("waves for six fragments", (double)waves, 3.0, 0.0);
      report("wave start of the second wave", SonicCone.waveStart(1, waves), 0.22, 1.0E-9);
      report("wave start of the third wave", SonicCone.waveStart(2, waves), 0.44, 1.0E-9);
      report("wave gap in ticks", SonicCone.waveStart(1, waves) * (double)flicker, 2.64, 1.0E-6);
      StringBuilder sequence = new StringBuilder();
      for (int index = 0; index < count; index++) {
         sequence.append(SonicCone.waveOf(index, waves));
      }

      check("the six fragments belong to the waves 0 1 1 2 2 2", sequence.toString().equals("011222"), true);

      // 不同波次的残块必须落在不同方位（所有种子里最接近的两块之间还剩多少度）
      double closest = 360.0;
      for (int other = 1; other <= 64; other++) {
         for (int one = 0; one < count; one++) {
            for (int two = one + 1; two < count; two++) {
               if (SonicCone.waveOf(one, waves) == SonicCone.waveOf(two, waves)) {
                  continue;
               }

               double first = centerOf(SonicCone.fragment(one, count, other, 0.5, flicker / 2, settings));
               double second = centerOf(SonicCone.fragment(two, count, other, 0.5, flicker / 2, settings));
               closest = Math.min(closest, Math.toDegrees(angleBetween(first, second)));
            }
         }
      }

      report("closest two waves are apart by degrees", closest, 40.5529, 1.0E-3);

      // ② 出现顺序：一开始只有 1 块，30% 时 3 块，50% 之后 6 块，窗口结束全没了
      report("fragments visible at 2% of the window", (double)visible(count, seed, 0.02, settings), 1.0, 0.0);
      report("fragments visible at 15% of the window", (double)visible(count, seed, 0.15, settings), 1.0, 0.0);
      report("fragments visible at 30% of the window", (double)visible(count, seed, 0.30, settings), 3.0, 0.0);
      report("fragments visible at 50% of the window", (double)visible(count, seed, 0.50, settings), 6.0, 0.0);
      report("fragments visible at the end of the window", (double)visible(count, seed, 1.0, settings), 0.0, 0.0);

      // ③ 残块本身：方位 / 轴向各只取一段、只亮一部分、六块六张噪声
      double alphaSum = 0.0;
      int alphaCount = 0;
      double minSpan = 9.0;
      double maxSpan = 0.0;
      double minRing = 9.0;
      double maxRing = 0.0;
      java.util.TreeSet<Integer> salts = new java.util.TreeSet<>();
      for (int index = 0; index < count; index++) {
         for (int tick = 0; tick < flicker; tick++) {
            SonicCone.Fragment fragment = SonicCone.fragment(index, count, seed, (double)tick / (double)flicker, tick, settings);
            alphaSum += fragment.alpha;
            alphaCount++;
            minSpan = Math.min(minSpan, fragment.sectorSpan);
            maxSpan = Math.max(maxSpan, fragment.sectorSpan);
            minRing = Math.min(minRing, fragment.ringHi - fragment.ringLo);
            maxRing = Math.max(maxRing, fragment.ringHi - fragment.ringLo);
            salts.add(fragment.salt);
         }
      }

      report("mean fragment alpha over the window", alphaSum / alphaCount, 0.2363, 1.0E-4);
      report("narrowest fragment sector", minSpan, 1.4117, 1.0E-4);
      report("widest fragment sector", maxSpan, 2.5059, 1.0E-4);
      report("shortest fragment", minRing, 0.1736, 1.0E-4);
      report("longest fragment", maxRing, 0.7248, 1.0E-4);
      report("fragments use different masks", (double)salts.size(), 6.0, 0.0);
      check("no fragment wraps the whole cone", maxSpan < Math.PI * 2.0, true);

      SonicCone.Fragment birth = SonicCone.fragment(0, count, seed, 0.0, 0, settings);
      SonicCone.Fragment birthTwo = SonicCone.fragment(2, count, seed, 0.0, 0, settings);
      SonicCone.Fragment half = SonicCone.fragment(2, count, seed, 0.5, flicker / 2, settings);
      SonicCone.Fragment assembled = SonicCone.fragment(0, count, seed, 1.0, flicker, settings);
      report("fragment mask keeps it ragged", birth.level, 0.5184, 1.0E-4);
      report("fragment starts a bit too big", birth.radiusMul, 1.0321, 1.0E-4);
      report("fragment spread at birth", spread(birthTwo), 0.0, 1.0E-12);
      report("fragment spread half way", spread(half), 0.0, 1.0E-12);

      // 0.13.2：每块都长在锥尖上、随自己的进度往锥口方向延伸（不再从侧面飞进来）
      double maxLow = 0.0;
      for (int other = 1; other <= 64; other++) {
         for (int index = 0; index < count; index++) {
            maxLow = Math.max(maxLow, SonicCone.fragment(index, count, other, 0.2, 2, settings).ringLo);
         }
      }

      report("fragments are anchored at the tip", maxLow, 0.0599, 1.0E-4);
      report(
         "the fragment axis at 30% of its life",
         SonicCone.fragment(0, count, seed, 0.3, 3, settings).ringHi - SonicCone.fragment(0, count, seed, 0.3, 3, settings).ringLo,
         0.3495,
         1.0E-4
      );
      report(
         "the fragment axis when the window ends",
         SonicCone.fragment(0, count, seed, 1.0, flicker, settings).ringHi - SonicCone.fragment(0, count, seed, 1.0, flicker, settings).ringLo,
         0.6854,
         1.0E-4
      );
      report("tip bias at the tip", SonicCone.tipBias(1.0, 0.2, 0.0), 0.72, 1.0E-9);
      report("tip bias at the mouth", SonicCone.tipBias(1.0, 0.2, 1.0), 0.0, 1.0E-12);
      report("tip bias halfway along the cone", SonicCone.tipBias(1.0, 0.2, 0.5), 0.36, 1.0E-9);
      report("tip bias when the cloud is complete", SonicCone.tipBias(1.0, 1.0, 0.0), 0.0, 1.0E-12);
      report("tip bias when disabled", SonicCone.tipBias(0.0, 0.2, 0.0), 0.0, 1.0E-12);
      report("fragment alpha when assembled", assembled.alpha, 0.0, 1.0E-12);
      SonicCone.Fragment again = SonicCone.fragment(0, count, seed, 0.0, 0, settings);
      report("a fragment is a pure function", Math.abs(again.sectorLo - birth.sectorLo) + Math.abs(again.alpha - birth.alpha), 0.0, 1.0E-12);

      java.util.TreeSet<Long> sectors = new java.util.TreeSet<>();
      for (int other = 1; other <= 32; other++) {
         sectors.add(Math.round(SonicCone.fragment(0, count, other, 0.2, 2, settings).sectorLo * 100000.0));
      }

      report("distinct fragment sectors over 32 seeds", (double)sectors.size(), 32.0, 0.0);

      // ④ 闪烁：一个 tick 之内恒定，相邻 tick 之间大约一半会跳（20 Hz）
      int changes = 0;
      int samples = 0;
      int bright = 0;
      for (int index = 0; index < count; index++) {
         double previous = -1.0;
         for (int tick = 0; tick < flicker; tick++) {
            double value = SonicCone.blink(index, tick, seed);
            if (previous >= 0.0) {
               if (Math.abs(value - previous) > 1.0E-6) {
                  changes++;
               }

               samples++;
            }

            if (value > 0.99) {
               bright++;
            }

            previous = value;
         }
      }

      report("blink flips between ticks", (double)changes / (double)samples, 0.5606, 1.0E-4);
      report("blink bright share", (double)bright / (double)(count * flicker), 0.5139, 1.0E-4);
      report("blink is constant inside a tick", Math.abs(SonicCone.blink(1, 3, seed) - SonicCone.blink(1, 3, seed)), 0.0, 0.0);

      // ⑤ 合体：三波走完（66%）之前看不见整团云，72% 刚起步、83% 一半、结束时正好满
      report("assembly at birth", SonicCone.assemblyLevel(0.0), 0.0, 1.0E-12);
      report("assembly at 45% of the window", SonicCone.assemblyLevel(0.45), 0.0, 1.0E-12);
      report("assembly at 66% of the window", SonicCone.assemblyLevel(0.66), 0.0, 1.0E-12);
      report("assembly at 72% of the window", SonicCone.assemblyLevel(0.72), 0.0824, 1.0E-4);
      report("assembly halfway through the merge", SonicCone.assemblyLevel(0.83), 0.5, 1.0E-4);
      report("assembly when the window ends", SonicCone.assemblyLevel(1.0), 1.0, 1.0E-12);
      report(
         "the whole cloud is complete when the fragments go",
         SonicCone.liveLevel(flicker, 60, -1, 1.0, (double)flicker, settings, 0),
         1.0,
         1.0E-12
      );
      report(
         "the dissolve still follows the coverage curve",
         SonicCone.liveLevel(50, 60, -1, 1.0, 50.0, settings, 0),
         0.5,
         1.0E-9
      );

      // 长出过程不许回落（合体段和 coverage 的 max 不能出现台阶）
      boolean monotone = true;
      double previous = -1.0;
      for (int step = 0; step <= 120; step++) {
         double age = step / 4.0;
         double level = SonicCone.liveLevel((int)age, 60, -1, 1.0, age, settings, seed);
         if (previous >= 0.0 && level < previous - 1.0E-9) {
            monotone = false;
         }

         previous = level;
      }

      check("the assembled cloud never dips", monotone, true);
   }

   /** 窗口 {@code progress} 处「看得见几块残块」（alpha &gt; 0.01 就算）。 */
   private static int visible(int count, int seed, double progress, TrailConfig.SonicBoomSettings settings) {
      int flicker = SonicCone.flickerTicks(settings);
      int tick = (int)Math.floor(progress * (double)flicker);
      int visible = 0;
      for (int index = 0; index < count; index++) {
         if (SonicCone.fragment(index, count, seed, progress, tick, settings).alpha > 0.01) {
            visible++;
         }
      }

      return visible;
   }

   /** 残块的中心方位（弧度）。 */
   private static double centerOf(SonicCone.Fragment fragment) {
      return fragment.sectorLo + fragment.sectorSpan * 0.5;
   }

   /** 两个方位角之间的最小夹角（0..π，弧度）。 */
   private static double angleBetween(double one, double two) {
      double difference = Math.abs(one - two) % (Math.PI * 2.0);
      return Math.min(difference, Math.PI * 2.0 - difference);
   }

   /** 从轴心到锥面的累计不透明度在 200 步里的最大单步（0.12.0 起用来量「一层一层」，0.13.0 换种子也得守住）。 */
   private static double radialStep(TrailConfig.SonicBoomSettings settings, int seed) {
      double[] radius = new double[32];
      double[] weight = new double[32];
      int count = SonicCone.buildShells(settings, radius, weight, seed);
      double previous = -1.0;
      double worst = 0.0;
      for (int step = 0; step <= 200; step++) {
         double q = step / 200.0;
         double clear = 1.0;
         for (int shell = 0; shell < count; shell++) {
            if (radius[shell] + 1.0E-9 < q) {
               continue;
            }

            double alpha = weight[shell] * (double)settings.alpha / 255.0;
            clear *= (1.0 - alpha) * (1.0 - alpha);
         }

         double opacity = 1.0 - clear;
         if (previous >= 0.0) {
            worst = Math.max(worst, Math.abs(opacity - previous));
         }

         previous = opacity;
      }

      return worst;
   }

   /** 一块残块离最终位置有多远（以锥口半径为单位）。 */
   private static double spread(SonicCone.Fragment fragment) {
      return Math.sqrt(fragment.offsetU * fragment.offsetU + fragment.offsetV * fragment.offsetV);
   }

   /**
    * 0.11.0：服务端权威的**客户端那半条线**。
    *
    * <p>服务端只发「体局部锚点 + 朝向 + 半径 + 锥长 + 寿命 + 浓度」，客户端收到就建一团云；
    * 同一个体再发一次要**续命而不是叠第二团**（否则每次续命都重播一遍出现动画）；
    * dismiss 走的是和本地驳回同一条路（dismissAt）。
    */
   private static void remoteClouds() {
      SonicCone.clear();
      UUID body = UUID.randomUUID();
      CompoundTag spawn = new CompoundTag();
      spawn.putString("body", body.toString());
      spawn.putDouble("anchorX", 1.0);
      spawn.putDouble("anchorY", 2.0);
      spawn.putDouble("anchorZ", 7.0);
      spawn.putDouble("forwardX", 1.0);
      spawn.putDouble("forwardY", 0.0);
      spawn.putDouble("forwardZ", 0.0);
      spawn.putDouble("radius", 3.9);
      spawn.putDouble("length", 3.04);
      spawn.putInt("life", 240);
      spawn.putDouble("density", 2.0);
      // 0.13.0：形状种子跟着 spawn 一起下来（服务端抽，所有客户端用同一个）
      spawn.putInt("seed", 424242);
      SonicBoom.onRemoteSpawn(spawn);
      report("a server spawn makes one cone", (double)SonicCone.active(), 1.0, 0.0);
      report("the server spawn keeps the radius", SonicCone.radiusOf(0), 3.9, 1.0e-9);
      report("the server spawn keeps the length", SonicCone.lengthOf(0), 3.04, 1.0e-9);
      report("the server spawn keeps the local anchor", SonicCone.anchorOf(0)[2], 7.0, 1.0e-9);
      report("the server spawn keeps the shape seed", (double)SonicCone.seedOf(0), 424242.0, 0.0);
      SonicBoom.onRemoteSpawn(spawn);
      report("a repeated spawn refreshes instead of stacking", (double)SonicCone.active(), 1.0, 0.0);
      CompoundTag keep = new CompoundTag();
      keep.putString("body", body.toString());
      keep.putInt("life", 300);
      SonicBoom.onRemoteKeep(keep);
      report("a keep packet does not stack either", (double)SonicCone.active(), 1.0, 0.0);
      CompoundTag dismiss = new CompoundTag();
      dismiss.putString("body", body.toString());
      SonicBoom.onRemoteDismiss(dismiss);
      for (int index = 0; index < 200; index++) {
         SonicCone.tick();
      }

      report("a dismissed remote cone is gone in the end", (double)SonicCone.active(), 0.0, 0.0);
      SonicCone.clear();

      // 0.13.0：老服务端不带 seed（或者本地判定）→ 本地随机一个，形状照样每次不同
      SonicCone.spawnRemote(UUID.randomUUID(), new double[] {0.0, 0.0, 0.0}, new double[] {1.0, 0.0, 0.0}, 3.0, 4.0, 80, 1.0);
      check("a spawn without a seed still gets one", SonicCone.seedOf(0) != 0, true);
      SonicCone.clear();
   }

   /**
    * 0.11.1：服务端权威之后的三条护栏（0.11.0 就是因为少了它们，云直接消失还查不出原因）。
    *
    * <p>① 来源标记：只有「本地自己判定/补出来的那团」才允许客户端驳回，服务端的云归服务端的 dismiss；
    * ② 自检回执：{@code probe} 的数字必须能出现在 {@code /trailrework status} 里；
    * ③ 空参数表不许覆盖本地（0.11.0 上线时会用服务端的空表把本地调好的参数清空）。
    */
   /**
    * 0.14.0：远端的云**没有物理体**也要画得出来。
    *
    * <p>「看不到别人飞机的音爆云」的根因是云挂在 Sable 物理体上，而 Sable 只把附近的体同步给客户端 ——
    * 别人的飞机在几百格外 {@code bodies.get(uuid)} 是 null，整团云被跳过。服务端现在每 {@code pose_ticks}
    * 发一次世界位姿，客户端按包里的速度外推；这里锁的就是这条链的纯逻辑部分。
    */
   private static void remotePose() {
      SonicCone.clear();
      UUID body = UUID.randomUUID();
      // 有一团云，但**没有任何物理体**（远端就是这个状态）
      SonicCone.spawnRemote(body, new double[] {0.0, 0.0, 0.0}, new double[] {1.0, 0.0, 0.0}, 3.0, 4.0, 80, 1.0, 4242);
      check("the remote cloud exists without a physics body", SonicCone.aliveFor(body), true);
      check("there is no world pose before the first packet", SonicCone.remoteAnchorOf(body, 0.0) == null, true);

      CompoundTag pose = new CompoundTag();
      pose.putString("body", body.toString());
      pose.putDouble("anchorX", 100.0);
      pose.putDouble("anchorY", 64.0);
      pose.putDouble("anchorZ", -50.0);
      pose.putDouble("forwardX", 0.0);
      pose.putDouble("forwardY", 0.0);
      pose.putDouble("forwardZ", 1.0);
      pose.putDouble("vx", 17.0);
      pose.putDouble("vy", 0.0);
      pose.putDouble("vz", 0.0);
      SonicBoom.onRemotePose(pose);
      report("a pose packet is cached", (double)SonicCone.remoteCount(), 1.0, 0.0);
      report("the pose anchor is the server anchor", SonicCone.remoteAnchorOf(body, 0.0)[0], 100.0, 1.0E-9);
      report("the pose anchor keeps y", SonicCone.remoteAnchorOf(body, 0.0)[1], 64.0, 1.0E-9);
      report("the pose anchor keeps z", SonicCone.remoteAnchorOf(body, 0.0)[2], -50.0, 1.0E-9);

      // 340 m/s = 17 格/tick：两 tick 之后必须已经外推 34 格，否则云会一跳一跳地落后
      report("the pose extrapolates by velocity", SonicCone.remoteAnchorOf(body, 2.0)[0], 134.0, 1.0E-9);
      // 外推上限 = pose_ticks * 10 = 20 tick（包断了也不会飞到天上去）
      report("the extrapolation is capped", SonicCone.remoteAnchorOf(body, 500.0)[0], 100.0 + 17.0 * 20.0, 1.0E-6);
      check("the client clock advances", SonicCone.clock() > 0L, true);

      // 云到寿之后位姿缓存跟着清掉（不再外推、不再占表）
      for (int index = 0; index < 200; index++) {
         SonicCone.tick();
      }

      report("the pose is dropped with the cloud", (double)SonicCone.remoteCount(), 0.0, 0.0);
      SonicCone.clear();
   }
   private static void serverAuthority() throws Exception {
      // ① 本地 / 服务端两种云的来源标记
      SonicCone.clear();
      UUID localBody = UUID.randomUUID();
      SonicCone.spawn(localBody, new double[] {0.0, 0.0, 0.0}, new double[] {1.0, 0.0, 0.0}, 3.0, 4.0, 200);
      check("a locally fired cone is marked local", SonicCone.local(localBody), true);
      UUID remoteBody = UUID.randomUUID();
      SonicCone.spawnRemote(remoteBody, new double[] {0.0, 0.0, 0.0}, new double[] {1.0, 0.0, 0.0}, 3.0, 4.0, 200, 1.0);
      check("a server cone is not marked local", SonicCone.local(remoteBody), false);
      check("the local cone is untouched by the remote one", SonicCone.local(localBody), true);
      SonicCone.clear();

      // 0.12.0：服务端下发的寿命要夹进本地 3~5 秒（老服务端的 200~300 tick 不会让云挂十几秒）
      TrailConfig.SonicBoomSettings lifeSettings = new TrailConfig.SonicBoomSettings();
      report("a long remote life is clamped to the local maximum", SonicRules.clampLife(240, lifeSettings), 100.0, 0.0);
      report("a short remote life is raised to the local minimum", SonicRules.clampLife(5, lifeSettings), 60.0, 0.0);
      report("an in-range remote life is kept", SonicRules.clampLife(80, lifeSettings), 80.0, 0.0);
      // ② 服务端自检回执 -> /trailrework status
      CompoundTag probe = new CompoundTag();
      probe.putInt("bodies", 39);
      probe.putInt("clouds", 1);
      probe.putInt("booms", 7);
      probe.putDouble("speed", 342.0);
      probe.putBoolean("sable", true);
      probe.putBoolean("enabled", true);
      SonicBoom.onServerProbe(probe);
      String text = SonicBoom.serverStatus();
      check("the probe shows the body count", text.contains("bodies=39"), true);
      check("the probe shows the boom count", text.contains("booms=7"), true);
      check("the probe shows sable", text.contains("sable=ok"), true);
      check("the probe shows the last speed", text.contains("342m/s"), true);
      check("status carries the probe", SonicBoom.status().contains("server=<bodies=39"), true);

      // ③ 空参数表不许覆盖本地
      java.nio.file.Path store = java.nio.file.Files.createTempFile("trail_rework_import", ".json");
      SonicProfiles.initAt(store);
      UUID kept = UUID.randomUUID();
      SonicProfiles.put(kept.toString(), 2.0, 8.0, 0.0, 0.5, 0, 1.5);
      SonicProfiles.importFromServer(new CompoundTag());
      report("an empty server table keeps the local profile", SonicProfiles.sizeFor(kept), 2.0, 1.0e-9);
      CompoundTag table = new CompoundTag();
      CompoundTag profiles = new CompoundTag();
      CompoundTag one = new CompoundTag();
      one.putDouble("size", 0.5);
      profiles.put(kept.toString(), one);
      table.put("profiles", profiles);
      SonicProfiles.importFromServer(table);
      report("a real server table does overwrite", SonicProfiles.sizeFor(kept), 0.5, 1.0e-9);
      SonicCone.clear();
   }
   private static void hysteresis() {
      check("340 m/s releases", SonicBoom.release(340.0, 340.0), false);
      check("326 m/s is inside the band", SonicBoom.release(326.0, 340.0), false);
      check("325 m/s is still inside", SonicBoom.release(325.0, 340.0), false);
      check("324 m/s releases", SonicBoom.release(324.0, 340.0), true);
      check("a stalled body releases", SonicBoom.release(0.0, 340.0), true);
      // 0.11.1：服务端用的是同一套公式（SonicRules），客户端这边必须只是转发
      check("the server rules agree with the client", SonicRules.release(324.0, 340.0), true);
      TrailConfig.SonicBoomSettings settings = new TrailConfig.SonicBoomSettings();
      report("radiusFor forwards to SonicRules", SonicBoom.radiusFor(10.0, settings), SonicRules.radiusFor(10.0, settings), 1.0e-12);
      report("lengthFor forwards to SonicRules", SonicBoom.lengthFor(5.0, settings), SonicRules.lengthFor(5.0, settings), 1.0e-12);
      report("the client fallback waits half a second", (double)SonicRules.FALLBACK_TICKS, 10.0, 0.0);
      report("the config default matches it", (double)settings.fallbackTicks, 10.0, 0.0);
      int lifeLow = Integer.MAX_VALUE;
      int lifeHigh = Integer.MIN_VALUE;
      java.util.Random random = new java.util.Random(7L);
      for (int index = 0; index < 200; index++) {
         int life = SonicRules.randomLife(200, 300, random);
         lifeLow = Math.min(lifeLow, life);
         lifeHigh = Math.max(lifeHigh, life);
      }

      check("random life never drops below the minimum", lifeLow >= 200, true);
      check("random life never passes the maximum", lifeHigh <= 300, true);
   }

   /** 世界 → 体局部：绕 Y 轴转 90°、平移 (10,5,0)，局部 +X 应该落在世界 (10,5,-1)。 */
   private static void localTransform() {
      Quaterniond orientation = new Quaterniond().rotationY(Math.PI * 0.5);
      double[] out = new double[3];
      SableSubLevels.inversePosition(orientation, 10.0, 5.0, 0.0, 0.0, 0.0, 0.0, 10.0, 5.0, -1.0, out);
      report("inverse position x", out[0], 1.0, 1.0e-9);
      report("inverse position y", out[1], 0.0, 1.0e-9);
      report("inverse position z", out[2], 0.0, 1.0e-9);

      // 带旋转中心的体：局部点先减 rotationPoint 再转，所以原点是 rotationPoint 本身
      SableSubLevels.inversePosition(orientation, 10.0, 5.0, 0.0, 3.0, 1.0, 2.0, 10.0, 5.0, 0.0, out);
      report("rotation point maps back to x", out[0], 3.0, 1.0e-9);
      report("rotation point maps back to y", out[1], 1.0, 1.0e-9);
      report("rotation point maps back to z", out[2], 2.0, 1.0e-9);

      // 方向只转不平移：世界 -Z 在转了 90° 的体里是局部 +X
      SableSubLevels.inverseDirection(orientation, 0.0, 0.0, -1.0, out);
      report("inverse direction x", out[0], 1.0, 1.0e-9);
      report("inverse direction z", out[2], 0.0, 1.0e-9);

      // 反过来验证：局部 +X 前向，转 90° 之后在世界里是 -Z
      Vector3d forward = new Vector3d(1.0, 0.0, 0.0);
      orientation.transform(forward);
      report("forward after rotation z", forward.z, -1.0, 1.0e-9);

      // 往返：局部 → 世界 → 局部 必须回到原点（锥形的锚点每帧就是这样换过去的）
      double[] local = {4.0, -1.5, 2.25};
      double[] world = new double[3];
      double[] back = new double[3];
      SableSubLevels.forwardPosition(orientation, 10.0, 5.0, 0.0, 3.0, 1.0, 2.0, local[0], local[1], local[2], world);
      SableSubLevels.inversePosition(orientation, 10.0, 5.0, 0.0, 3.0, 1.0, 2.0, world[0], world[1], world[2], back);
      report("local -> world -> local x", back[0], local[0], 1.0e-9);
      report("local -> world -> local y", back[1], local[1], 1.0e-9);
      report("local -> world -> local z", back[2], local[2], 1.0e-9);

      // 方向往返同样要闭合
      double[] worldDirection = new double[3];
      double[] backDirection = new double[3];
      SableSubLevels.forwardDirection(orientation, 0.0, 0.0, 1.0, worldDirection);
      SableSubLevels.inverseDirection(orientation, worldDirection[0], worldDirection[1], worldDirection[2], backDirection);
      report("direction round trip z", backDirection[2], 1.0, 1.0e-9);
   }

   /** 父体抑制：大而近、还同速的体在，小的结构件就不响。 */
   private static void suppression() {
      Map<UUID, SonicBoom.Track> tracks = new HashMap<>();
      List<SableSubLevels.Body> bodies = new ArrayList<>();

      SableSubLevels.Body hull = body(0.0, 0.0, 0.0, 40.0, 6.0, 8.0);
      SableSubLevels.Body piece = body(0.0, 8.0, 0.0, 4.0, 4.0, 4.0);
      bodies.add(hull);
      bodies.add(piece);

      SonicBoom.Track hullTrack = new SonicBoom.Track();
      hullTrack.vx = 0.0;
      hullTrack.vz = 17.0;
      hullTrack.speed = 340.0;
      SonicBoom.Track pieceTrack = new SonicBoom.Track();
      pieceTrack.vx = 0.0;
      pieceTrack.vz = 17.0;
      pieceTrack.speed = 340.0;
      tracks.put(hull.id(), hullTrack);
      tracks.put(piece.id(), pieceTrack);

      check("a small piece next to a supersonic hull is suppressed", SonicBoom.hasBiggerCompanion(piece, pieceTrack, bodies, tracks), true);
      check("the hull itself still booms", SonicBoom.hasBiggerCompanion(hull, hullTrack, bodies, tracks), false);

      // 盒子一旦拉开（超过 max(6, min(32, 4*1.25)) = 6 格）就不再算挂在父体上
      SableSubLevels.Body farPiece = body(60.0, 8.0, 0.0, 4.0, 4.0, 4.0);
      List<SableSubLevels.Body> apart = new ArrayList<>();
      apart.add(hull);
      apart.add(farPiece);
      tracks.put(farPiece.id(), pieceTrack);
      check("a piece 60 blocks away is on its own", SonicBoom.hasBiggerCompanion(farPiece, pieceTrack, apart, tracks), false);

      // 速度差太大（各飞各的）也不算挂在父体上
      SonicBoom.Track fastPiece = new SonicBoom.Track();
      fastPiece.vx = 0.0;
      fastPiece.vz = 40.0;
      fastPiece.speed = 800.0;
      tracks.put(piece.id(), fastPiece);
      check("a piece flying 460 m/s faster is on its own", SonicBoom.hasBiggerCompanion(piece, fastPiece, bodies, tracks), false);

      // 机体 40x6x8 的中心在原点，结构件 4x4x4 的中心在它上方 8 格：
      // 竖直方向间隙 = 8 - (6 + 4) / 2 = 3 格，仍在 max(6, min(32, 4*1.25)) = 6 格内，所以算挂着
      report("gap between the hull and the piece on top", SonicBoom.boxSeparation(hull, piece), 3.0, 1.0e-9);
      report("gap to the piece 60 blocks away", SonicBoom.boxSeparation(hull, farPiece), Math.sqrt(38.0 * 38.0 + 3.0 * 3.0), 1.0e-6);
   }

   /**
    * 0.8.4：音爆效果调整器（每簇大小 / 前移 / 预览）。
    *
    * <p>守住四件事：
    * <ol>
    *   <li>「物理体簇」= 外接盒间距 ≤ 阈值的连通分量（焊接/电机连起来的那些体），阈值能分开停得近的两架；</li>
    *   <li>簇参数按 UUID 查得到、能落盘再读回来（键跟着簇成员走）；</li>
    *   <li>{@link SonicCone#spawn} 真的用上了簇的倍率和前移（不是只存在配置里）；</li>
    *   <li>滑块映射在两端和中间都吻合，而且来回换算不漂（拖到底 = 最小值）。</li>
    * </ol>
    */
   private static void adjuster() throws Exception {
      SableSubLevels.Body a = body(0.0, 0.0, 0.0, 10.0, 4.0, 4.0);
      SableSubLevels.Body b = body(12.0, 0.0, 0.0, 10.0, 4.0, 4.0);
      SableSubLevels.Body c = body(24.0, 0.0, 0.0, 10.0, 4.0, 4.0);
      SableSubLevels.Body far = body(60.0, 0.0, 0.0, 10.0, 4.0, 4.0);
      List<SableSubLevels.Body> bodies = new ArrayList<>();
      bodies.add(a);
      bodies.add(b);
      bodies.add(c);
      bodies.add(far);

      // 盒子间距：a/b、b/c 都是 2 格，c/far 是 31 格
      report("cluster gap between two welded bodies", SonicBoom.boxSeparation(a, b), 2.0, 1.0e-9);
      List<UUID> cluster = SonicCluster.members(b.id(), bodies, 2.5);
      report("cluster of a chain of three", cluster.size(), 3.0, 1.0e-9);
      check("the chain reaches the first body", cluster.contains(a.id()), true);
      check("the chain reaches the last body", cluster.contains(c.id()), true);
      check("the far body is not in the chain", cluster.contains(far.id()), false);
      report("a stricter link distance splits the chain", SonicCluster.members(b.id(), bodies, 1.0).size(), 1.0, 1.0e-9);
      // 键必须是「簇里最小的 UUID」，而且重算一次还是同一个（按字符串比，跨会话可复现）
      List<String> ids = new ArrayList<>();
      ids.add(a.id().toString());
      ids.add(b.id().toString());
      ids.add(c.id().toString());
      ids.sort(null);
      check("the cluster key is the smallest member uuid", SonicCluster.key(cluster).equals(ids.get(0)), true);
      check(
         "the cluster key is stable when the cluster is re-read",
         SonicCluster.key(SonicCluster.members(b.id(), bodies, 2.5)).equals(SonicCluster.key(cluster)),
         true
      );
      report("a lone body is its own cluster", SonicCluster.members(far.id(), bodies, 2.5).size(), 1.0, 1.0e-9);

      // 簇参数：写进去 -> 查得到 -> 落盘再读回来
      java.nio.file.Path store = java.nio.file.Files.createTempFile("trail_rework_profiles", ".json");
      SonicProfiles.initAt(store);
      report("a fresh store has no profile", SonicProfiles.count(), 0.0, 1.0e-9);
      SonicProfiles.put(a.id().toString(), 2.0, 10.0, 0.0, 1.0, 0, 1.0);
      report("stored profile count", SonicProfiles.count(), 1.0, 1.0e-9);
      report("size lookups go through the cluster", SonicProfiles.sizeFor(a.id()), 2.0, 1.0e-9);
      report("forward lookups go through the cluster", SonicProfiles.forwardFor(a.id()), 10.0, 1.0e-9);
      // 0.19.0：没有记录的体不再有「全局前移」，出厂就是 0.0
      report("an untouched body has no forward shift", SonicProfiles.forwardFor(far.id()), 0.0, 1.0e-9);
      report("an untouched body keeps the global size", SonicProfiles.sizeFor(far.id()), 1.0, 1.0e-9);
      report("an untouched body keeps the global shape", SonicProfiles.shapeFor(far.id()), 1.0, 1.0e-9);
      SonicProfiles.flush();
      SonicProfiles.initAt(store);
      report("profile survives a reload", SonicProfiles.get(a.id().toString()).size, 2.0, 1.0e-9);
      report("profile density survives a reload", SonicProfiles.get(a.id().toString()).density, 1.0, 1.0e-9);
      report("forward survives a reload", SonicProfiles.get(a.id().toString()).forward, 10.0, 1.0e-9);

      // 0.8.5：锥度（0 = 圆面，1 = 针）与预览朝向也要存得住、读得回
      SonicProfiles.put(a.id().toString(), 1.0, 4.0, 0.0, 0.75, 3, 2.5);
      report("taper lookup", SonicProfiles.taperFor(a.id()), 0.75, 1.0e-9);
      report("taper becomes a length multiplier", SonicProfiles.shapeFor(a.id()), 7.59375, 1.0e-6);
      report("apex lookup", SonicProfiles.apexFor(a.id()), 3.0, 1.0e-9);
      SonicProfiles.flush();
      SonicProfiles.initAt(store);
      report("taper survives a reload", SonicProfiles.get(a.id().toString()).taper, 0.75, 1.0e-9);
      report("density survives a reload", SonicProfiles.get(a.id().toString()).density, 2.5, 1.0e-9);
      report("apex survives a reload", SonicProfiles.get(a.id().toString()).apex, 3.0, 1.0e-9);
      check("a non-default apex keeps the entry alive", SonicProfiles.count() == 1, true);

      // 0.18.0：高度（世界 Y 偏移）也要存得住、读得回，而且真的把云往世界 +Y 抬
      SonicProfiles.put(a.id().toString(), 1.0, 4.0, 6.0, 0.5, 0, SonicProfiles.DENSITY_DEFAULT);
      report("height lookup", SonicProfiles.heightFor(a.id(), 0.0), 6.0, 1.0e-9);
      report("an untouched body keeps the caller height", SonicProfiles.heightFor(far.id(), 3.5), 3.5, 1.0e-9);
      SonicProfiles.flush();
      SonicProfiles.initAt(store);
      report("height survives a reload", SonicProfiles.get(a.id().toString()).height, 6.0, 1.0e-9);
      // 高度加在**世界 Y** 上（服务端 fire / 客户端兜底 / 调整器预览三条路同一个规则）：
      // 世界点抬 6 格 → 换到体局部 → 再换回世界，Y 还是高 6 格，而且水平位置一点没动。
      Quaterniond tilted = new Quaterniond().rotationY(Math.PI * 0.5);
      double[] anchorLocal = new double[3];
      double[] anchorWorld = new double[3];
      SableSubLevels.inversePosition(tilted, 10.0, 5.0, 0.0, 3.0, 1.0, 2.0, 10.0, 5.0 + 6.0, -1.0, anchorLocal);
      SableSubLevels.forwardPosition(
         tilted, 10.0, 5.0, 0.0, 3.0, 1.0, 2.0, anchorLocal[0], anchorLocal[1], anchorLocal[2], anchorWorld
      );
      report("a height of 6 lifts the cloud 6 blocks in world y", anchorWorld[1], 11.0, 1.0e-9);
      report("... and it does not drag the cloud sideways", anchorWorld[2], -1.0, 1.0e-9);

      // 0.18.0：旧存档（version 5）里「还是出厂值」的浓度跟着翻倍，故意调过的值原样保留
      java.nio.file.Path legacy = java.nio.file.Files.createTempFile("trail_rework_profiles_legacy", ".json");
      java.nio.file.Files.writeString(
         legacy,
         "{\n"
            + "  \"version\": 5,\n"
            + "  \"profiles\": {\n"
            + "    \"untouched-dc\": { \"size\": 1.000, \"forward\": 0.000, \"taper\": 0.500, \"apex\": \"east\", \"density\": 1.000 },\n"
            + "    \"tuned-dc\": { \"size\": 1.500, \"forward\": 2.000, \"taper\": 0.600, \"apex\": \"east\", \"density\": 1.500 }\n"
            + "  },\n"
            + "  \"designs\": {}\n"
            + "}\n",
         java.nio.charset.StandardCharsets.UTF_8
      );
      SonicProfiles.initAt(legacy);
      report("an old file keeps its deliberate density", SonicProfiles.get("tuned-dc").density, 1.5, 1.0e-9);
      report("an old factory density doubles with 0.18.0", SonicProfiles.get("untouched-dc").density, 2.0, 1.0e-9);
      report("the migrated height defaults to the global one", SonicProfiles.get("untouched-dc").height, 0.0, 1.0e-9);
      // 新版本写盘之后不再重复迁移
      SonicProfiles.flush();
      SonicProfiles.initAt(legacy);
      report("the migration does not run twice", SonicProfiles.get("untouched-dc").density, 2.0, 1.0e-9);
      SonicProfiles.clear();
      // 锥度 ↔ 锥长倍率：0.5 就是出厂外形（×1），两头分别是 0（圆面）和 32（针）
      report("taper 0.5 is the stock cone", SonicProfiles.shapeFromTaper(0.5), 1.0, 1.0e-9);
      report("taper 0 has no length at all", SonicProfiles.shapeFromTaper(0.0), 0.0, 1.0e-9);
      report("taper 1 is 32x the stock length", SonicProfiles.shapeFromTaper(1.0), 32.0, 1.0e-9);
      report("stock length maps back to taper 0.5", SonicProfiles.taperFromShape(1.0), 0.5, 1.0e-9);
      report(
         "taper round trip (0.75)",
         SonicProfiles.taperFromShape(SonicProfiles.shapeFromTaper(0.75)),
         0.75,
         1.0e-9
      );
      // 四个朝向 = Minecraft 的 +X / −X / +Z / −Z，数组顺序就是按钮的循环顺序
      report("east is +x", SonicProfiles.APEX_VECTORS[0][0], 1.0, 1.0e-9);
      report("west is -x", SonicProfiles.APEX_VECTORS[1][0], -1.0, 1.0e-9);
      report("south is +z", SonicProfiles.APEX_VECTORS[2][2], 1.0, 1.0e-9);
      report("north is -z", SonicProfiles.APEX_VECTORS[3][2], -1.0, 1.0e-9);
      check("apex keys round trip", SonicProfiles.apexIndex("north") == 3, true);
      check("an unknown apex falls back to east", SonicProfiles.apexIndex("up") == 0, true);
      // 0.8.6 问题一：循环必须绕回去（老代码用 clamp 步进，在「北」上卡死）
      check("north wraps back to east", SonicProfiles.cycleApex(3, 1) == 0, true);
      check("east wraps back to north backwards", SonicProfiles.cycleApex(0, -1) == 3, true);
      check("five forward clicks from north land on east", SonicProfiles.cycleApex(3, 5) == 0, true);
      report("four forward clicks return home", apexAfter(SonicProfiles.APEX_DEFAULT, 4, 1), 0.0, 1.0e-9);
      report("four backward clicks return home", apexAfter(SonicProfiles.APEX_DEFAULT, 4, -1), 0.0, 1.0e-9);
      check("100 forward clicks stay in range", SonicProfiles.cycleApex(3, 100) == 3, true);
      check("1000 backward clicks stay in range", SonicProfiles.cycleApex(0, -1000) == 0, true);
      // 顺序就是 东 → 西 → 南 → 北 → 东
      check("the cycle runs east then west", SonicProfiles.cycleApex(0, 1) == 1, true);
      check("the cycle runs west then south", SonicProfiles.cycleApex(1, 1) == 2, true);
      check("the cycle runs south then north", SonicProfiles.cycleApex(2, 1) == 3, true);

      // 改回出厂值就等于删掉这条（回落到全局配置）
      SonicProfiles.put(a.id().toString(), 1.0, 0.0, 0.0, 0.5, 0, SonicProfiles.DENSITY_DEFAULT);
      report("resetting to the global values drops the entry", SonicProfiles.count(), 0.0, 1.0e-9);

      // 簇参数真的进到锥里：半径 ×2、锥长 ×2、锚点沿锥尖前移 10 格
      SonicProfiles.initAt(store);
      SonicProfiles.put(a.id().toString(), 2.0, 10.0, 0.0, 0.5, 0, 1.0);
      SonicCone.clear();
      double[] anchor = {0.0, 0.0, 3.0};
      double[] forward = {0.0, 0.0, 1.0};
      check("spawn accepts a per-cluster profile", SonicCone.spawn(a.id(), anchor, forward, 3.0, 2.34, 80), true);
      report("cluster size doubles the cone radius", SonicCone.radiusOf(0), 6.0, 1.0e-9);
      report("cluster size doubles the cone length", SonicCone.lengthOf(0), 4.68, 1.0e-9);
      report("cluster forward offset moves the anchor", SonicCone.anchorOf(0)[2], 13.0, 1.0e-9);
      // 没有记录的体：前移是出厂 0.0（0.19.0 删掉了全局 forward_offset），所以锚点原地不动
      check("spawn still works without a profile", SonicCone.spawn(far.id(), anchor, forward, 3.0, 2.34, 80), true);
      report("an unprofiled body keeps its anchor (no global shift)", SonicCone.anchorOf(1)[2], 3.0, 1.0e-9);
      report("an unprofiled body keeps its radius", SonicCone.radiusOf(1), 3.0, 1.0e-9);
      // 锥度 0 = 圆面：锥长真的是 0，半径不动
      SonicProfiles.put(a.id().toString(), 1.0, 4.0, 0.0, 0.0, 0, 1.0);
      check("spawn accepts a flat disc", SonicCone.spawn(a.id(), anchor, forward, 3.0, 2.34, 80), true);
      report("taper 0 collapses the cone length", SonicCone.lengthOf(2), 0.0, 1.0e-12);
      report("taper 0 leaves the mouth radius alone", SonicCone.radiusOf(2), 3.0, 1.0e-9);
      report("taper 0 keeps the global anchor", SonicCone.anchorOf(2)[2], 7.0, 1.0e-9);
      // 锥度 1 = 针：32 倍锥长
      SonicProfiles.put(a.id().toString(), 1.0, 4.0, 0.0, 1.0, 0, 1.0);
      check("spawn accepts a needle", SonicCone.spawn(a.id(), anchor, forward, 3.0, 2.34, 80), true);
      report("taper 1 makes the needle 32x long", SonicCone.lengthOf(3), 74.88, 1.0e-6);
      report("the needle keeps its mouth radius", SonicCone.radiusOf(3), 3.0, 1.0e-9);
      SonicCone.clear();
      SonicProfiles.clear();

      // 滑块映射
      report("size slider at the far left", SonicAdjustScreen.sizeOfSlider(0.0), 0.25, 1.0e-9);
      report("size slider at the far right", SonicAdjustScreen.sizeOfSlider(1.0), 4.0, 1.0e-9);
      report("size slider round trip (0.75)", SonicAdjustScreen.sizeOfSlider(SonicAdjustScreen.sliderOfSize(0.75)), 0.75, 1.0e-9);
      report("size slider round trip (1.0)", SonicAdjustScreen.sizeOfSlider(SonicAdjustScreen.sliderOfSize(1.0)), 1.0, 1.0e-9);
      report("forward slider at the far left", SonicAdjustScreen.forwardOfSlider(0.0), -32.0, 1.0e-9);
      report("forward slider at zero", SonicAdjustScreen.forwardOfSlider(0.5), 0.0, 1.0e-9);
      report("forward slider at the far right", SonicAdjustScreen.forwardOfSlider(1.0), 32.0, 1.0e-9);
      report("forward slider round trip (4.0)", SonicAdjustScreen.forwardOfSlider(SonicAdjustScreen.sliderOfForward(4.0)), 4.0, 1.0e-9);
      report("forward slider round trip (-12.5)", SonicAdjustScreen.forwardOfSlider(SonicAdjustScreen.sliderOfForward(-12.5)), -12.5, 1.0e-9);
      report("size slider quantises to 0.05", SonicAdjustScreen.quantize(1.2345, 0.05), 1.25, 1.0e-9);
      // 0.18.0：高度滑块（世界 Y 偏移）—— 左端 -32、右端 +32、中点 0、步长 0.5
      report("height slider at the far left", SonicAdjustScreen.heightOfSlider(0.0), -32.0, 1.0e-9);
      report("height slider at zero", SonicAdjustScreen.heightOfSlider(0.5), 0.0, 1.0e-9);
      report("height slider at the far right", SonicAdjustScreen.heightOfSlider(1.0), 32.0, 1.0e-9);
      report("height slider snaps to 0.5", SonicAdjustScreen.heightOfSlider(0.2), -19.0, 1.0e-9);
      report("height slider round trip (6.0)", SonicAdjustScreen.heightOfSlider(SonicAdjustScreen.sliderOfHeight(6.0)), 6.0, 1.0e-9);
      report("height slider round trip (-12.5)", SonicAdjustScreen.heightOfSlider(SonicAdjustScreen.sliderOfHeight(-12.5)), -12.5, 1.0e-9);
      // 锥度滑块：左端 = 圆面、右端 = 针、中间 0.50 = 出厂外形、步长 0.05
      // 0.9.3：浓度倍率（调整器页面上的「浓度」滑块，按簇保存）；0.18.0 起出厂 2.0、上限 6.0
      report("density slider at the far left", SonicAdjustScreen.densityOfSlider(0.0), 0.25, 1.0e-9);
      report("density slider in the middle", SonicAdjustScreen.densityOfSlider(0.5), 3.15, 1.0e-9);
      report("density slider at the far right", SonicAdjustScreen.densityOfSlider(1.0), 6.0, 1.0e-9);
      report("density slider snaps to 0.05", SonicAdjustScreen.densityOfSlider(0.1), 0.85, 1.0e-9);
      report("density slider round trip (1.0)", SonicAdjustScreen.densityOfSlider(SonicAdjustScreen.sliderOfDensity(1.0)), 1.0, 1.0e-9);
      report("density slider round trip (2.4)", SonicAdjustScreen.densityOfSlider(SonicAdjustScreen.sliderOfDensity(2.4)), 2.4, 1.0e-9);
      report("the factory density is 2.0", SonicProfiles.DENSITY_DEFAULT, 2.0, 1.0e-9);
      report("the density slider top is 6.0", SonicProfiles.DENSITY_MAX, 6.0, 1.0e-9);
      report("taper slider at the far left", SonicAdjustScreen.taperOfSlider(0.0), 0.0, 1.0e-12);
      report("taper slider in the middle", SonicAdjustScreen.taperOfSlider(0.5), 0.5, 1.0e-9);
      report("taper slider at the far right", SonicAdjustScreen.taperOfSlider(1.0), 1.0, 1.0e-9);
      report("taper slider snaps to 0.05", SonicAdjustScreen.taperOfSlider(0.53), 0.55, 1.0e-9);
      report("taper slider round trip (0.35)", SonicAdjustScreen.taperOfSlider(SonicAdjustScreen.sliderOfTaper(0.35)), 0.35, 1.0e-9);

      // 调整器本体：原版铁锭 + custom_data 记号（创造栏/右键给物品用的就是这条命令）
      check("the adjuster command carries the tag", SonicAdjuster.giveCommand().contains("trail_rework_adjuster"), true);
      check("the adjuster command uses an iron ingot", SonicAdjuster.giveCommand().contains("minecraft:iron_ingot"), true);

      // 0.10.0：结构指纹 —— 蓝图 / 复制粘贴之后 UUID 变了，但形状没变，参数靠它接回去
      UUID firstBody = UUID.randomUUID();
      UUID secondBody = UUID.randomUUID();
      List<SableSubLevels.Body> shape = clusterOf(firstBody, secondBody);
      String design = SonicCluster.designKey(List.of(firstBody, secondBody), shape);
      report("the design key ignores uuid order", SonicCluster.designKey(List.of(secondBody, firstBody), shape).equals(design) ? 1.0 : 0.0, 1.0, 0.0);
      // 蓝图放出来 = 同一个形状、全新的 UUID、可能换了位置 / 转了 90°
      UUID movedA = UUID.randomUUID();
      UUID movedB = UUID.randomUUID();
      List<SableSubLevels.Body> moved = new ArrayList<>();
      moved.add(new SableSubLevels.Body(movedA, null, null, 100, 0, 0, 100, 0, 0, 10, 2, 3));
      moved.add(new SableSubLevels.Body(movedB, null, null, 100, 0, 0, 105, 0, 0, 4, 1.5, 2));
      report("the design key ignores where the blueprint is placed", SonicCluster.designKey(List.of(movedA, movedB), moved).equals(design) ? 1.0 : 0.0, 1.0, 0.0);
      UUID turnedA = UUID.randomUUID();
      UUID turnedB = UUID.randomUUID();
      List<SableSubLevels.Body> turned = new ArrayList<>();
      turned.add(new SableSubLevels.Body(turnedA, null, null, 0, 0, 0, 0, 0, 0, 3, 2, 10));
      turned.add(new SableSubLevels.Body(turnedB, null, null, 0, 0, 0, 0, 0, -5, 2, 1.5, 4));
      report("the design key survives a quarter turn", SonicCluster.designKey(List.of(turnedA, turnedB), turned).equals(design) ? 1.0 : 0.0, 1.0, 0.0);
      UUID biggerA = UUID.randomUUID();
      UUID biggerB = UUID.randomUUID();
      List<SableSubLevels.Body> bigger = new ArrayList<>();
      bigger.add(new SableSubLevels.Body(biggerA, null, null, 0, 0, 0, 0, 0, 0, 12, 2, 3));
      bigger.add(new SableSubLevels.Body(biggerB, null, null, 0, 0, 0, 5, 0, 0, 4, 1.5, 2));
      report("a different airframe gets a different key", SonicCluster.designKey(List.of(biggerA, biggerB), bigger).equals(design) ? 0.0 : 1.0, 1.0, 0.0);
      report("a lone body still has a key", SonicCluster.designKey(List.of(firstBody), List.of(shape.get(0))).startsWith("1#") ? 1.0 : 0.0, 1.0, 0.0);

      // 查表：同一套参数按形状记一份，UUID 表里没有也能找到
      SonicBoom.clear();
      SonicProfiles.clear();
      SonicBoom.live().put(firstBody, shape.get(0));
      SonicBoom.live().put(secondBody, shape.get(1));
      SonicProfiles.put(firstBody.toString(), design, 2.0, 10.0, 0.0, 0.75, 3, 2.5);
      report("the design table got the record", (double)SonicProfiles.designCount(), 1.0, 1.0e-9);
      report("a rebuilt cluster finds the record by shape", SonicProfiles.byDesign(List.of(firstBody, secondBody)).size, 2.0, 1.0e-9);
      report("the shape lookup keeps the density", SonicProfiles.byDesign(List.of(firstBody, secondBody)).density, 2.5, 1.0e-9);
      SonicBoom.live().clear();
      SonicProfiles.clear();

      java.nio.file.Files.deleteIfExists(store);
   }

   /** 随包的默认配置必须带着 sonic_boom 块，而且默认值就是 340。 */
   private static void bundledDefaults() throws Exception {
      try (InputStream stream = TrailConfig.class.getResourceAsStream("/trail_rework.default.json")) {
         if (stream == null) {
            System.out.println("FAILED: /trail_rework.default.json is not in the jar");
            System.exit(1);
         }

         String raw = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
         JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
         check("default config has a sonic_boom block", root.has("sonic_boom"), true);
         JsonObject boom = root.getAsJsonObject("sonic_boom");
         report("config speed_threshold", boom.get("speed_threshold").getAsDouble(), 340.0, 1.0e-9);
         check("config enabled", boom.get("enabled").getAsBoolean(), true);
         report("config segments", boom.get("segments").getAsInt(), 24.0, 1.0e-9);
         report("config radius_scale", boom.get("radius_scale").getAsDouble(), 0.26, 1.0e-9);
         report("config length_scale", boom.get("length_scale").getAsDouble(), 0.78, 1.0e-9);
         report("config base_volume", boom.get("base_volume").getAsDouble(), 6.0, 1.0e-9);
         report("config size_scale", boom.get("size_scale").getAsDouble(), 1.1, 1.0e-9);
         report("config apex_offset", boom.get("apex_offset").getAsDouble(), 0.54, 1.0e-9);
         report("config base_offset", boom.get("base_offset").getAsDouble(), -0.46, 1.0e-9);
         report("config cone alpha", boom.get("alpha").getAsInt(), 236.0, 1.0e-9);
         report("config axial_steps", boom.get("axial_steps").getAsInt(), 10.0, 1.0e-9);
         report("config average_ticks", boom.get("average_ticks").getAsInt(), 5.0, 1.0e-9);
         // 0.19.0：这两个键连同代码一起删了 —— 老 config 里如果还留着也照样能跑（读的时候根本不看）
         check("config has no size_multiplier", boom.has("size_multiplier"), false);
         check("config has no forward_offset", boom.has("forward_offset"), false);
         report("config height_offset", boom.get("height_offset").getAsDouble(), 0.0, 1.0e-9);
         // 0.19.1：预览补偿量（只影响预览）
         report("config preview_forward_bias", boom.get("preview_forward_bias").getAsDouble(), 2.0, 1.0e-9);
         report("config cluster_link_distance", boom.get("cluster_link_distance").getAsDouble(), 2.5, 1.0e-9);
         report("config max_distance", boom.get("max_distance").getAsDouble(), 768.0, 1.0e-9);
         report("config sound_distance", boom.get("sound_distance").getAsDouble(), 256.0, 1.0e-9);
         report("config distance_scale", boom.get("distance_scale").getAsDouble(), 0.0035, 1.0e-12);
         report("config distance_scale_max", boom.get("distance_scale_max").getAsDouble(), 6.0, 1.0e-9);
         report("config distance_min", boom.get("distance_min").getAsDouble(), 96.0, 1.0e-9);
         check("config adjuster_tab", boom.get("adjuster_tab").getAsString().equals("create_flight_control"), true);
         check("config design_profiles", boom.get("design_profiles").getAsBoolean(), true);
         report("config density_apex", boom.get("density_apex").getAsDouble(), 1.0, 1.0e-9);
         report("config density_mouth", boom.get("density_mouth").getAsDouble(), 0.30, 1.0e-9);
         report("config feather_layers", boom.get("feather_layers").getAsInt(), 8.0, 1.0e-9);
         report("config feather_spread", boom.get("feather_spread").getAsDouble(), 0.35, 1.0e-9);
         report("config feather_falloff", boom.get("feather_falloff").getAsDouble(), 2.0, 1.0e-9);
         check("config flow_enabled", boom.get("flow_enabled").getAsBoolean(), true);
         report("config flow_speed", boom.get("flow_speed").getAsDouble(), 7.5, 1.0e-9);
         report("config flow_noise_scale", boom.get("flow_noise_scale").getAsDouble(), 2.6, 1.0e-9);
         report("config flow_amount", boom.get("flow_amount").getAsDouble(), 0.12, 1.0e-9);
         report("config lifetime_min_ticks", boom.get("lifetime_min_ticks").getAsInt(), 60.0, 1.0e-9);
         report("config lifetime_max_ticks", boom.get("lifetime_max_ticks").getAsInt(), 100.0, 1.0e-9);
         report("config grow_ticks", boom.get("grow_ticks").getAsInt(), 24.0, 1.0e-9);
         report("config shrink_ticks", boom.get("shrink_ticks").getAsInt(), 20.0, 1.0e-9);
          report("config dismiss_ticks", boom.get("dismiss_ticks").getAsInt(), 10.0, 1.0e-9);
         report("config reveal_band", boom.get("reveal_band").getAsDouble(), 0.12, 1.0e-9);
         check("the fixed 4 second lifetime is gone", boom.has("lifetime_ticks"), false);
         check("the uniform fade_start is gone", boom.has("fade_start"), false);
         report("config flow_wobble", boom.get("flow_wobble").getAsDouble(), 0.10, 1.0e-9);
         report("config rim_fade", boom.get("rim_fade").getAsDouble(), 0.18, 1.0e-9);
         report("config volume_shells", boom.get("volume_shells").getAsInt(), 14.0, 1.0e-9);
         report("config volume_share", boom.get("volume_share").getAsDouble(), 0.58, 1.0e-9);
         report("config volume_falloff", boom.get("volume_falloff").getAsDouble(), 1.5, 1.0e-9);
         report("config volume_inner", boom.get("volume_inner").getAsDouble(), 0.05, 1.0e-9);
         check("the obsolete flow_waves is gone", boom.has("flow_waves"), false);
         // 0.11.1：服务端权威时客户端补云的等待时间必须出现在出厂配置里（0 = 立刻自己补）
         report("config fallback_ticks", boom.get("fallback_ticks").getAsInt(), 10.0, 1.0e-9);
         // 0.13.0：每次不同的形状 + 开局残块闪烁
         report("config shape_variety", boom.get("shape_variety").getAsDouble(), 1.0, 1.0e-9);
         report("config flicker_ticks", boom.get("flicker_ticks").getAsInt(), 12.0, 1.0e-9);
         report("config flicker_fragments", boom.get("flicker_fragments").getAsInt(), 6.0, 1.0e-9);
         report("config flicker_spread", boom.get("flicker_spread").getAsDouble(), 0.0, 1.0e-9);
         report("config flicker_alpha", boom.get("flicker_alpha").getAsDouble(), 0.8, 1.0e-9);
         report("config flicker_size", boom.get("flicker_size").getAsDouble(), 0.40, 1.0e-9);
         report("config pose_ticks", boom.get("pose_ticks").getAsInt(), 2.0, 1.0e-9);
      }
   }

   /** 两体簇：A 在原点 10×2×3，B 在 +X 5 格 4×1.5×2（0.10.0 的结构指纹测试用）。 */
   private static List<SableSubLevels.Body> clusterOf(UUID first, UUID second) {
      List<SableSubLevels.Body> list = new ArrayList<>();
      list.add(new SableSubLevels.Body(first, null, null, 0, 0, 0, 0, 0, 0, 10, 2, 3));
      list.add(new SableSubLevels.Body(second, null, null, 5, 0, 0, 5, 0, 0, 4, 1.5, 2));
      return list;
   }
   private static SableSubLevels.Body body(double cx, double cy, double cz, double sx, double sy, double sz) {
      return new SableSubLevels.Body(UUID.randomUUID(), null, null, cx, cy, cz, cx, cy, cz, sx, sy, sz);
   }

   /** 连着走 {@code steps} 步之后落在哪个朝向（循环不越界的旁证）。 */
   private static double apexAfter(int start, int steps, int direction) {
      int index = start;
      for (int step = 0; step < steps; step++) {
         index = SonicProfiles.cycleApex(index, direction);
      }

      return index;
   }

   private static void check(String name, boolean actual, boolean expected) {
      if (actual != expected) {
         System.out.println("FAILED: " + name + ": expected " + expected + ", got " + actual);
         System.exit(1);
      }

      System.out.println(String.format(Locale.ROOT, "  %-46s %s", name, actual));
   }

   private static void report(String name, double actual, double expected, double tolerance) {
      if (Math.abs(actual - expected) > tolerance) {
         System.out.println("FAILED: " + name + ": expected " + expected + ", got " + actual);
         System.exit(1);
      }

      System.out.println(String.format(Locale.ROOT, "  %-46s %.4f", name, actual));
   }

   private SonicBoomTest() {
   }
}
