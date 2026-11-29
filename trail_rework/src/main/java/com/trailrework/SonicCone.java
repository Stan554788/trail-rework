package com.trailrework;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * 音爆云（0.8.0 起）——和尾迹**同一套渲染层**（{@link SmokeRenderType#smoke()}，`POSITION_COLOR` + `QUADS`，
 * 测深度、不写深度）。
 *
 * <p>形状和朝向逐项照抄 Create: Flight Control 的粒子云（这样「大小和原版一样」）：
 * <ul>
 *   <li>锥尖在锚点前方 {@code length × 1.1 × 0.54}，锥底在锚点后方 {@code length × 1.1 × 0.46}；</li>
 *   <li>锥口半径 = {@code radius × 1.1}；</li>
 *   <li>锥面只是侧面：**不画底盖**，锥尖方向 = 速度方向；</li>
 *   <li>颜色从偏冷的白（226/235/238）过渡到纯白（255/255/255），整个寿命最后一段线性淡出。</li>
 * </ul>
 *
 * <p>锥是**长在物理体上**的：锚点/朝向存成体局部坐标，每帧用 {@code renderPose(partialTick)} 变换回世界，
 * 所以它跟着机体一起转、一起动。
 *
 * <p>演进：
 * <ul>
 *   <li>0.8.6 锥面浓度沿轴从锥尖（最浓）连续变浅到锥口（最淡），并叠 {@code feather_layers} 层同轴锥壳做羽化厚度；</li>
 *   <li>0.8.7 加「锥尖 → 圆口」的浓度流动（当时是正弦波，代价是**一圈一圈同心的规则环带**）；</li>
 *   <li><b>0.8.9</b>：
 *     <ol>
 *       <li>把正弦环带换成 {@link #cloudNoise 3D 值噪声}（沿母线推进、方位无缝、双八度），
 *           浓度与几何都不再有任何周期性同心结构；</li>
 *       <li>把弦上浓度预算按 {@link #buildShells 体积层 + 表面/羽化层} 切开，
 *           用 6 层半径递减的同心锥壳把圆锥**内部填满**（不再是一张空壳）；</li>
 *       <li>径向浓度按 {@link #radialDensity} 给成 浅 → 深 → 浅（锥面浅、轴心深、另一侧再变浅），连续无跳变。</li>
 *     </ol>
 *   </li>
 *   <li><b>0.9.0</b>：
 *     <ol>
 *       <li>云雾不再整团「啪」一下出现/整段淡出：{@link #coverage 成型度} 0→1→0，配合
 *           {@link #reveal 空间阈值} 和静止的 {@link #maskNoise 区块噪声}，**一块一块不规则地长满 / 散掉**；</li>
 *       <li>寿命 3~5 秒随机（{@link #randomLife}），超音速也不续命（0.12.0），
 *           掉到音速以下 {@link #dismiss 驳回}后按同一套不规则区块散完；</li>
 *       <li>流动的深浅幅度收小（{@code flow_amount} 0.35 → 0.12）：噪点太强会显得不自然。</li>
 *     </ol>
 *   </li>
 *   <li><b>0.13.0</b>：每次音爆不再长得一模一样。
 *     <ol>
 *       <li>每团云带一个形状种子 {@link Cone#seed}：壳间距抖动、出现/消失的区块噪声、时间轴长短全都按它变；</li>
 *       <li>开局多一段「残块闪烁」：{@link #fragment 6 块残缺的锥块}在 8 tick（0.4 秒）内以 20 Hz 随机闪亮、
 *           从旁边收拢过来，窗口结束时整团云已经长满 —— 也就是「先闪出几块残缺的，再组成完整的」。</li>
 *     </ol>
 *   </li>
 * </ul>
 */
final class SonicCone {
   private static final List<Cone> CONES = new ArrayList<>();
   private static final double[] ANCHOR = new double[3];
   private static final double[] FORWARD = new double[3];
   private static final double[] OFFSET_ANCHOR = new double[3];
   /** 预览状态（调整器页面每帧写一次；null body = 没在预览）。 */
   private static final double[] PREVIEW_FORWARD = new double[3];
   private static final double[] PREVIEW_DIRECTION = {1.0, 0.0, 0.0};
   /** 预览锚点用的临时数组（世界 → 局部，0.18.0 起锚点是位姿位置，不再是包围盒中心）。 */
   private static final double[] PREVIEW_ANCHOR = new double[3];
   private static UUID previewBody;
   private static double previewRadius;
   private static double previewLength;
   private static double previewOffset;
   /** 0.18.0：预览的高度（世界 Y 偏移，格）。 */
   private static double previewHeight;
   private static double previewDensity = SonicProfiles.DENSITY_DEFAULT;

   private static final double TWO_PI = Math.PI * 2.0;
   /** 体积层最多 12 + 羽化层最多 6。 */
   private static final int MAX_SHELLS = 32;
   /** 每帧逐顶点网格的容量：(32 + 1) 圈 × 128 段，和 {@link TrailConfig.SonicBoomSettings} 的上限对齐。 */
   private static final int MAX_GRID = 33 * 128;

   /**
    * 噪声 → 浓度的对比拉伸。值噪声三线性插值之后分布比 [0,1] 窄得多（±1σ 只有 0.18 左右），
    * 不拉伸的话 {@code flow_amount = 0.35} 实际只兑现得出一半（±0.17），看起来「不动」。
    */
   private static final double NOISE_GAIN = 2.0;
   /** 噪声在半径方向跨几个格：2 = 轴心到锥面之间隔两个格，于是每层壳的图案都不同（不会「径向对齐」）。 */
   private static final double RADIAL_CELLS = 2.0;
   /** 方位向格数 = {@code round(flow_noise_scale × 这个比例)}，再夹在 [6, 12]（默认 24 段圆周至少 2 个采样/格）。 */
   private static final double AZIMUTH_RATIO = 4.0;
   private static final int SEED_COARSE = 0x51ED2B;
   private static final int SEED_FINE = 0x2B7F91;
   private static final int SEED_REVEAL = 0x3C6EF3;
   /** 出现/消失噪声的沿轴格数 = {@code flow_noise_scale × 这个比例}（比流动噪声粗，团块才够大）。 */
   private static final double REVEAL_ALONG = 0.8;
   /** 出现/消失噪声的径向格数（1.5 → 内层和外层的区块错开，但不会碎）。 */
   private static final double REVEAL_ACROSS = 1.5;
   /** 随机寿命用的随机源（客户端本地行为，不需要可复现；测试走带 {@link java.util.Random} 的重载）。 */
   private static final java.util.Random LIFE_RANDOM = new java.util.Random();
   /** 形状种子用的随机源（0.13.0；服务端下发的那团用服务端给的 seed，不走这里）。 */
   private static final java.util.Random SHAPE_RANDOM = new java.util.Random();
   /** 残块闪烁的「暗」档（0.13.0）：不是 0 —— 全黑会看成丢帧，留 28% 才是「闪」。 */
   private static final double BLINK_DIM = 0.28;

   private static final double[] SHELL_RADIUS = new double[MAX_SHELLS];
   private static final double[] SHELL_WEIGHT = new double[MAX_SHELLS];
   private static final double[] GRID_X = new double[MAX_GRID];
   private static final double[] GRID_Y = new double[MAX_GRID];
   private static final double[] GRID_Z = new double[MAX_GRID];
   private static final int[] GRID_COLOR = new int[MAX_GRID];
   private static final int[] GRID_ALPHA = new int[MAX_GRID];
   private static final double[] COS = new double[MAX_GRID];
   private static final double[] SIN = new double[MAX_GRID];

   private SonicCone() {
   }

   /** 一次音爆对应的一圈锥，寿命和点击一样跟着物理体走。 */
   static final class Cone {
      final UUID body;
      /** 锚点（体局部坐标）。 */
      final double lx;
      final double ly;
      final double lz;
      /** 锥尖朝向（体局部坐标，单位向量）。 */
      final double fx;
      final double fy;
      final double fz;
      /** 锥口半径 / 锥长，都还是「配置单位」（画的时候再乘 {@code size_scale}）。 */
      final double radius;
      final double length;
      /** 总寿命（tick）。0.12.0 起不再续命，所以生命期内不会变；留着可变是为了以后加「加速散场」之类的效果。 */
      int life;
      int age;
      /**
       * 掉到音速以下的那一 tick（0.9.0）；{@code -1} = 还在挂着。
       *
       * <p>一旦置上，这团云就从这一刻开始按「不规则区块」散掉（{@link #coverage}），而不是整个消失。
       */
      int dismissAt = -1;
      /** 驳回瞬间的成型度（0.9.1）：散场从这里往下走，而不是先跳成整团。 */
      double dismissLevel = 1.0;
      /** 预览用：跳过出现/消失的过渡，永远整团可见（调整器页面上要看的是形状）。 */
      final boolean revealed;
      /** 浓度倍率（0.9.3，调整器按簇调）：乘在 {@code alpha} 上。 */
      final double alphaScale;
      /**
       * 0.11.1：这团云是**服务端下发**的（{@code true}）还是本地判定/补出来的（{@code false}）。
       *
       * <p>用处只有一个：服务端权威时，掉速驳回由服务端发 {@code dismiss}，客户端不该再用自己
       * （可能和服务端差十几 m/s）的测量去驳回服务端那团；但**自己补的那团**没有人管，必须自己驳回，
       * 否则机头都停下来了云还挂着十秒。
       */
      boolean remote;
      /**
       * 形状种子（0.13.0）：决定这团云的壳间距抖动、出现/消失的区块形状、以及时间轴长短，所以**每次都不一样**。
       *
       * <p>0 = 出厂的固定形状（预览锥就是 0，调整器页面上要看的是标准形状，不能一闪一闪）。
       * 服务端下发的那团用服务端随 payload 带过来的值，所以同一场空战里每个人看到的形状一致。
       */
      int seed;

      Cone(UUID body, double lx, double ly, double lz, double fx, double fy, double fz, double radius, double length, int life) {
         this(body, lx, ly, lz, fx, fy, fz, radius, length, life, false, 1.0);
      }

      Cone(
         UUID body, double lx, double ly, double lz, double fx, double fy, double fz, double radius, double length, int life, boolean revealed
      ) {
         this(body, lx, ly, lz, fx, fy, fz, radius, length, life, revealed, 1.0);
      }

      Cone(
         UUID body,
         double lx,
         double ly,
         double lz,
         double fx,
         double fy,
         double fz,
         double radius,
         double length,
         int life,
         boolean revealed,
         double alphaScale
      ) {
         this.body = body;
         this.lx = lx;
         this.ly = ly;
         this.lz = lz;
         this.fx = fx;
         this.fy = fy;
         this.fz = fz;
         this.radius = radius;
         this.length = length;
         this.life = Math.max(1, life);
         this.revealed = revealed;
         this.alphaScale = Math.max(0.05, Math.min(8.0, alphaScale));
      }
   }

   /**
    * 要画的一块锥（0.13.0）。
    *
    * <p>整团云就是「全范围」的 Piece（方位 2π、轴向 0…1、层全取）；开局的闪烁残块是「方位只取一段 +
    * 轴向只取一段」的 Piece —— 两者共用同一套顶点/噪声代码，所以残块合成时不会跳形。
    */
   static final class Piece {
      /** 不透明度倍率（1 = 整团云）。 */
      double alpha = 1.0;
      /** 成型度 0..1（&lt; 1 时按区块掩码只画一部分）。 */
      double level = 1.0;
      /** 用哪一张出现/消失噪声（出现 0，消失 1…3）。 */
      int salt;
      /** 形状种子（0 = 出厂固定形状）。 */
      int seed;
      /** 半径的额外倍率（残块收拢用；1 = 和整团云完全重合）。 */
      double radiusMul = 1.0;
      /** 方位起点（弧度；会吸附到段网格上）。 */
      double sectorLo;
      /** 方位跨度（弧度；2π = 整圈）。 */
      double sectorSpan = TWO_PI;
      /** 轴向范围（0 = 锥尖，1 = 锥底）。 */
      double ringLo;
      double ringHi = 1.0;
      /** 世界横向位移（单位 = 锥口半径，沿截面的两条基向量）。 */
      double offsetU;
      double offsetV;
      /** 块的边缘淡出宽度（0 = 硬边；残块用 0.22，免得被一条直线切断）。 */
      double edgeFade;
      /**
       * 出现时优先从**锥尖**亮起（0.13.2，0…1）：&gt;0 时把掩码阈值按「离锥尖多近」降低，
       * 于是整团云是「锥尖先实、锥口最后铺满」，和残块「从锥尖向外沿长」同一个方向。
       * 偏置随 level → 1 收回到 0，所以完整的云不会永久偏心。散场（dissolve）用 0。
       */
      double tipFirst;
      /** 简化绘制：不跑流动噪声、轴向圈数减半（残块只活 0.4 秒，看不出差别，但顶点少一半）。 */
      boolean simple;
   }

   /** 一块开局残块算出来的东西（纯函数 {@link #fragment} 的返回值，无头测试可以直接对拍）。 */
   static final class Fragment {
      double alpha;
      double level;
      double radiusMul;
      double offsetU;
      double offsetV;
      double sectorLo;
      double sectorSpan;
      double ringLo;
      double ringHi;
      int salt;
      int seed;
   }

   static boolean spawn(
      UUID body, double[] localAnchor, double[] localForward, double radius, double length, int life
   ) {
      if (body == null || localAnchor == null || localForward == null || radius < 1.0E-3 || length < 1.0E-3) {
         return false;
      }

      // 锚点沿锥尖方向前移（体局部坐标里加，所以跟着机体一起转）
      // 0.19.0：全局 forward_offset 已删除 —— 前移只来自调整器（这个簇的 Profile，没记录就是 0.0）
      // 0.8.4：这个簇被「音爆效果调整器」改过的话，前移/大小/锥度都用簇自己的值（没有记录就是出厂值）
      double offset = SonicProfiles.forwardFor(body);
      double scale = SonicProfiles.clamp(SonicProfiles.sizeFor(body), SonicProfiles.SIZE_MIN, SonicProfiles.SIZE_MAX);
      // 0.8.5：锥度只乘锥长（锥口半径不动）：0 = 锥长归零（圆面），0.5 = 出厂外形，1 = 32 倍的针
      double taper = SonicProfiles.shapeFor(body);
      // 0.9.3：浓度倍率也是按簇的（调整器页面上的「浓度」滑块）
      double density = SonicProfiles.densityFor(body);
      anchorWithOffset(localAnchor, localForward, offset, OFFSET_ANCHOR);

      Cone cone = new Cone(
         body,
         OFFSET_ANCHOR[0],
         OFFSET_ANCHOR[1],
         OFFSET_ANCHOR[2],
         localForward[0],
         localForward[1],
         localForward[2],
         radius * scale,
         length * scale * taper,
         life,
         false,
         density
      );
      // 0.13.0：每团云一个形状种子 → 每次的出现/消失形状都不一样
      cone.seed = effectiveSeed(0, TrailConfig.sonicBoom());
      CONES.add(cone);
      return true;
   }

   /** 新的形状种子：非 0（0 在 {@link #spawnRemote} 里表示「老服务端没给，本地随机一个」）。 */
   static int nextShapeSeed() {
      int seed = SHAPE_RANDOM.nextInt();
      return seed == 0 ? 0x0BADF00D : seed;
   }

   /**
    * 这一团云真正用的形状种子（0.13.0）。
    *
    * <p>{@code seed == 0} 表示「调用方没有种子」（本地判定 / 老服务端）→ 现抽一个；
    * {@code shape_variety = 0} 则强制 0 = 出厂固定形状（每次音爆完全一样，0.12.0 的行为）。
    * 随机的**入口只有这里**，所以「关掉随机」只需要改一个配置值。
    */
   static int effectiveSeed(int seed, TrailConfig.SonicBoomSettings settings) {
      if (settings == null || settings.shapeVariety <= 0.0) {
         return 0;
      }

      return seed == 0 ? nextShapeSeed() : seed;
   }

   // -------------------------------------------------------------------------------------------
   // 0.11.0：服务端权威下发（spawn / keep / dismiss）
   //
   // 服务端只发「体局部锚点 + 朝向 + 半径 + 锥长 + 寿命 + 浓度」，位姿每帧还是客户端自己取 ——
   // 这样云跟着机体动（340 m/s 也不会慢一拍），而「谁该响、什么时候散」由服务端决定。
   // -------------------------------------------------------------------------------------------

   /** 服务端说这个体开了一团云：已经有就只更新寿命（不重播出现动画），没有才新建。 */
   static void spawnRemote(UUID body, double[] localAnchor, double[] localForward, double radius, double length, int life, double density) {
      spawnRemote(body, localAnchor, localForward, radius, length, life, density, 0);
   }

   /**
    * 同上，但带服务端给的形状种子（0.13.0）：同一场空战里所有客户端看到的形状一致。
    *
    * <p>{@code seed == 0} = 老服务端没带 → 本地随便取一个（形状照样每次不同，只是各人看到的可能不一样）。
    */
   static void spawnRemote(
      UUID body, double[] localAnchor, double[] localForward, double radius, double length, int life, double density, int seed
   ) {
      if (body == null || localAnchor == null || localForward == null || radius < 1.0E-3) {
         return;
      }

      for (Cone cone : CONES) {
         if (cone.body.equals(body)) {
            cone.life = Math.max(cone.life, cone.age + Math.max(1, life));
            return;
         }
      }

      Cone spawned = new Cone(
         body,
         localAnchor[0],
         localAnchor[1],
         localAnchor[2],
         localForward[0],
         localForward[1],
         localForward[2],
         radius,
         length,
         life,
         false,
         density
      );
      spawned.remote = true;
      spawned.seed = effectiveSeed(seed, TrailConfig.sonicBoom());
      CONES.add(spawned);
   }

   /** 这个体有没有一团**本地**（自己判定 / 0.11.1 的补云）的云；服务端下发的那团不算。 */
   static boolean local(UUID body) {
      if (body == null) {
         return false;
      }

      for (Cone cone : CONES) {
         if (body.equals(cone.body) && !cone.remote) {
            return true;
         }
      }

      return false;
   }

   /** 服务端续命：把这个体的云寿命延到「现在 + life」。 */
   static void refreshRemote(UUID body, int life) {
      if (body == null) {
         return;
      }

      for (Cone cone : CONES) {
         if (cone.body.equals(body)) {
            cone.life = Math.max(cone.life, cone.age + Math.max(1, life));
            return;
         }
      }
   }

   /** 服务端说掉到音速以下了：按不规则区块散掉（和本地驳回走同一条路）。 */
   static void dismissRemote(UUID body) {
      dismiss(body);
   }
   // -------------------------------------------------------------------------------------------
   // 预览（0.8.4）：不是一次音爆，是「如果现在就破音速会长什么样」，所以每帧现算、寿命恒为 0
   // -------------------------------------------------------------------------------------------

   /**
    * 喂预览参数。
    *
    * <p>0.8.5 起朝向由调整器页面直接给（东/南/西/北的单位向量），不再看速度——这样停着的机体也能
    * 按你选的方向看形状；真实音爆永远朝速度方向，两者互不影响。
    *
    * <p>0.18.0 起多一个 {@code height}：音爆云的**高度**（世界 Y 偏移，格）。它和 {@code offset} 一样只在
    * 「选锚点」这一步加，锥体几何不变。
    */
   static void preview(
      UUID body, double radius, double length, double offset, double height, double dx, double dy, double dz, double density
   ) {
      previewBody = body;
      previewDensity = Math.max(0.05, density);
      previewRadius = radius;
      previewLength = length;
      previewOffset = offset;
      previewHeight = height;
      PREVIEW_DIRECTION[0] = dx;
      PREVIEW_DIRECTION[1] = dy;
      PREVIEW_DIRECTION[2] = dz;
   }

   static void clearPreview() {
      previewBody = null;
   }

   static boolean previewing() {
      return previewBody != null;
   }

   /** 锚点沿前向平移 {@code offset} 格（结果写进 {@code out[0..2]}；前向必须是单位向量）。 */
   static void anchorWithOffset(double[] localAnchor, double[] localForward, double offset, double[] out) {
      out[0] = localAnchor[0] + localForward[0] * offset;
      out[1] = localAnchor[1] + localForward[1] * offset;
      out[2] = localAnchor[2] + localForward[2] * offset;
   }

   /**
    * 预览的前移补偿量（格，沿锥尖方向）：**只影响预览**。
    *
    * <p>0.19.1：用户实测「预览还是在实际效果后面两格」。真实那团云在成型的那一秒里是一块一块
    * **从锥尖往外**长出来的（{@code tipFirst}），可见重心比锚点靠前；预览永远整团摆在锚点上，
    * 于是差出这两格。这里的值只加在 {@code renderPreview} 里，{@link #spawn} / 服务端 / 蓝图都不读它，
    * 所以它不会移动任何一团真实的云，也不会写进存档。
    *
    * @return {@code settings.previewForwardBias}（出厂 2.0）；没有配置就是 0（= 0.18.0 的行为）
    */
   static double previewForwardBias(TrailConfig.SonicBoomSettings settings) {
      return settings == null ? 0.0 : settings.previewForwardBias;
   }

   /** 预览最终沿锥尖方向平移多少格 = 调整器的前移滑块 + 预览补偿量（{@link #previewForwardBias}）。 */
   static double previewShift(double sliderForward, TrailConfig.SonicBoomSettings settings) {
      return sliderForward + previewForwardBias(settings);
   }

   /** 诊断/测试用：第 {@code index} 个锥的实际锚点（体局部坐标），越界返回 null。 */
   static double[] anchorOf(int index) {
      if (index < 0 || index >= CONES.size()) {
         return null;
      }

      Cone cone = CONES.get(index);
      return new double[] {cone.lx, cone.ly, cone.lz};
   }

   /** 诊断/测试用：第 {@code index} 个锥最终存下来的半径（已经乘过簇倍率），越界返回 -1。 */
   static double radiusOf(int index) {
      return index < 0 || index >= CONES.size() ? -1.0 : CONES.get(index).radius;
   }

   /** 诊断/测试用：第 {@code index} 个锥最终存下来的锥长（已经乘过簇倍率），越界返回 -1。 */
   static double lengthOf(int index) {
      return index < 0 || index >= CONES.size() ? -1.0 : CONES.get(index).length;
   }

   /** 诊断/测试用：第 {@code index} 个锥的形状种子（0.13.0），越界返回 -1。 */
   static int seedOf(int index) {
      return index < 0 || index >= CONES.size() ? -1 : CONES.get(index).seed;
   }

   /**
    * {@code /trailrework status} 的诊断行：最年轻那个锥的锚点/朝向/尺寸，外加流量、寿命、闪烁、预览状态。
    *
    * <p>0.19.0：全局前移（{@code fwd=}）已经不存在了，这里固定报 0.0 —— 真正的前移来自调整器里那一簇的
    * {@code Profile.forward}，它**已经**加在下面的 {@code anchor=} 里，所以看锚点就是最终结果。
    * 0.8.9 起再带上体积填充与噪声的参数。
    */
   static String describe() {
      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      String offset = "0.0";
      String preview = previewBody == null
         ? "off"
         : String.format(
            "on r=%.2f l=%.2f fwd=%+.1f h=%+.1f dir=(%.0f, %.0f, %.0f)",
            previewRadius,
            previewLength,
            previewOffset,
            previewHeight,
            PREVIEW_DIRECTION[0],
            PREVIEW_DIRECTION[1],
            PREVIEW_DIRECTION[2]
         );
      String flow = settings == null
         ? "?"
         : (!settings.flowEnabled
            ? "off"
            : String.format(
               "on x%.2f %.2fL/s noise=%.1f wob=%.2f vol=%dx%.2f",
               settings.flowAmount,
               settings.flowSpeed,
               settings.flowNoiseScale,
               settings.flowWobble,
               settings.volumeShells,
               settings.volumeShare
            ));
      String life = settings == null
         ? "?"
         : String.format("life=%d..%dt grow=%d shrink=%d dismiss=%d", settings.lifetimeMinTicks, settings.lifetimeMaxTicks, settings.growTicks, settings.shrinkTicks, settings.dismissTicks);
      // 0.13.0：开局残块闪烁（flicker_ticks = 0 就是关掉了）
      String flicker = settings == null
         ? "?"
         : (settings.flickerTicks <= 0
            ? "off"
            : String.format("on %dt x%d spread=%.2f alpha=%.2f size=%.2f", settings.flickerTicks, settings.flickerFragments, settings.flickerSpread, settings.flickerAlpha, settings.flickerSize));
      if (CONES.isEmpty()) {
         return "cone none  fwd="
            + offset
            + "m  "
            + life
            + "  flicker="
            + flicker
            + "  flow="
            + flow
            + "  remote="
            + WORLD.size()
            + "  preview="
            + preview;
      }

      Cone cone = CONES.get(CONES.size() - 1);
      double level = cone.revealed ? 1.0 : liveLevel(cone.age, cone.life, cone.dismissAt, cone.dismissLevel, cone.age, settings, cone.seed);
      return "cone fwd="
         + offset
         + "m anchor=("
         + String.format("%.2f, %.2f, %.2f", cone.lx, cone.ly, cone.lz)
         + ") forward=("
         + String.format("%.2f, %.2f, %.2f", cone.fx, cone.fy, cone.fz)
         + ") r="
         + String.format("%.2f", cone.radius)
         + " l="
         + String.format("%.2f", cone.length)
         + " age="
         + cone.age
         + "/"
         + cone.life
         + (cone.dismissAt >= 0 ? " dying" : "")
         + " cov="
         + String.format("%.2f", level)
         + " seed="
         + cone.seed
         + "  "
         + life
         + "  flicker="
         + flicker
         + "  flow="
         + flow
         + "  remote="
         + WORLD.size()
         + "  preview="
         + preview;
   }

   static boolean hasAny() {
      return !CONES.isEmpty() || previewBody != null;
   }

   static int active() {
      return CONES.size();
   }

   static void clear() {
      CONES.clear();
      WORLD.clear();
   }

   /** 每客户端 tick 老化一次；到寿命就丢掉（被驳回的云在 {@code dismiss_ticks} 内散完后就丢）。 */
   static void tick() {
      clock++;
      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      double dismiss = settings == null ? 10.0 : Math.max(1.0, (double)settings.dismissTicks);
      long stale = settings == null ? 40L : Math.max(20L, (long)settings.poseTicks * 10L);
      Iterator<Cone> iterator = CONES.iterator();
      while (iterator.hasNext()) {
         Cone cone = iterator.next();
         boolean done = ++cone.age > cone.life;
         if (!done && cone.dismissAt >= 0) {
            done = cone.age - cone.dismissAt > dismiss;
         }

         if (done) {
            iterator.remove();
         }
      }

      // 0.14.0：世界位姿缓存跟着云一起清（云没了就没有再外推的意义了）
      WORLD.entrySet().removeIf(entry -> clock - entry.getValue().at > stale);
      WORLD.keySet().removeIf(body -> !aliveFor(body));
   }

   /**
    * 画在尾迹那个烟层批次里（调用方已经 push 过 {@code -camera} 的平移）。
    *
    * <p>0.14.0：**不再要求有物理体**。远到 Sable 根本不同步这个物理体时，云靠服务端发来的
    * {@code pose}（世界锚点/朝向/速度）画 —— 这是「看不到别人的音爆云」的根因：云是挂在物理体上的，
    * 而别人的飞机在几百格外根本没有体，{@code bodies.get(...)} 是 null，整团云就被跳过了。
    */
   static void render(Matrix4f matrix, VertexConsumer consumer, Vec3 camera, Map<UUID, SableSubLevels.Body> bodies, float partialTick) {
      if (CONES.isEmpty() && previewBody == null) {
         return;
      }

      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      if (settings == null) {
         return;
      }

      // 流动用的时间轴（秒，带 partialTick，所以 60 fps 下每帧都在走）
      double time = flowTime(partialTick);

      for (Cone cone : CONES) {
         SableSubLevels.Body body = bodies.get(cone.body);
         if (body != null) {
            Object pose = SableSubLevels.renderPose(body.subLevel(), partialTick);
            if (pose == null) {
               pose = body.pose();
            }

            if (!SableSubLevels.toWorld(pose, cone.lx, cone.ly, cone.lz, ANCHOR)) {
               continue;
            }

            if (!SableSubLevels.directionToWorld(pose, cone.fx, cone.fy, cone.fz, FORWARD)) {
               continue;
            }
         } else if (!worldAnchor(cone.body, partialTick)) {
            // 既没有物理体、也没有世界位姿：这一帧画不出来（等 pose 包）；此时不再重试别的云
            continue;
         }

         Vec3 anchor = new Vec3(ANCHOR[0], ANCHOR[1], ANCHOR[2]);
         Vec3 axis = new Vec3(FORWARD[0], FORWARD[1], FORWARD[2]);
         if (axis.lengthSqr() < 1.0E-8) {
            continue;
         }

         // 0.9.3：超视距可见。远处（> distance_min）按距离整体放大，否则 8 格宽的锥在 700 格外只剩一个白点。
         // 放大是连续的（距离一变就跟着变），所以飞近时不会跳一下。
         double scale = distanceScale(camera.distanceTo(anchor), settings);
         draw(matrix, consumer, cone, anchor, axis.normalize(), settings, time, scale, partialTick);
      }

      renderPreview(matrix, consumer, bodies, settings, partialTick, time);
   }

   /**
    * 服务端下发的一团云的世界位姿（0.14.0）：{@code anchor} 世界坐标、{@code axis} 世界朝向单位向量、
    * 速度 {@code vx/vy/vz}（格/tick，用来在两次包之间外推），{@code at} 是收到的时刻（{@link #clock} 计数）。
    */
   private static final class WorldPose {
      final double x;
      final double y;
      final double z;
      final double fx;
      final double fy;
      final double fz;
      final double vx;
      final double vy;
      final double vz;
      final long at;

      WorldPose(double x, double y, double z, double fx, double fy, double fz, double vx, double vy, double vz, long at) {
         this.x = x;
         this.y = y;
         this.z = z;
         this.fx = fx;
         this.fy = fy;
         this.fz = fz;
         this.vx = vx;
         this.vy = vy;
         this.vz = vz;
         this.at = at;
      }
   }

   /** 客户端 tick 计数（{@link #tick()} 每次 +1）；世界位姿的外推用它，不依赖 {@code Minecraft}（可无头测试）。 */
   private static long clock;
   /** 每个体最近一次世界位姿（0.14.0）。 */
   private static final Map<UUID, WorldPose> WORLD = new java.util.HashMap<>();

   /**
    * 记下服务端发来的世界位姿（0.14.0）——**远端看不到物理体的那种云**就靠它画。
    *
    * <p>为什么不直接存世界锚点了事：服务端每 {@code pose_ticks}（默认 2 tick）才发一次，
    * 而 340 m/s 的飞机 2 tick 就飞 34 格，不按速度外推的话云会一跳一跳地落后。
    */
   static void noteWorldPose(
      UUID body, double[] anchor, double[] axis, double vx, double vy, double vz
   ) {
      if (body == null || anchor == null || axis == null) {
         return;
      }

      double norm = Math.sqrt(axis[0] * axis[0] + axis[1] * axis[1] + axis[2] * axis[2]);
      if (norm < 1.0E-6) {
         return;
      }

      WORLD.put(
         body,
         new WorldPose(
            anchor[0],
            anchor[1],
            anchor[2],
            axis[0] / norm,
            axis[1] / norm,
            axis[2] / norm,
            vx,
            vy,
            vz,
            clock
         )
      );
   }

   /**
    * 把一个体的世界位姿解算到这一刻（含按速度外推），写进 {@link #ANCHOR} / {@link #FORWARD}。
    *
    * @return false = 没有任何位姿可用（等包 / 这个体从来没发过）
    */
   private static boolean worldAnchor(UUID body, float partialTick) {
      WorldPose pose = body == null ? null : WORLD.get(body);
      if (pose == null) {
         return false;
      }

      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      double limit = settings == null ? 20.0 : Math.max(1.0, (double)settings.poseTicks * 10.0);
      // 帧内用 partialTick 继续外推（60 fps 下 1 tick 里还有 3~4 帧，不外推就会每 tick 顿一下）
      double dt = Math.max(0.0, Math.min(limit, (double)(clock - pose.at) + (double)partialTick));
      ANCHOR[0] = pose.x + pose.vx * dt;
      ANCHOR[1] = pose.y + pose.vy * dt;
      ANCHOR[2] = pose.z + pose.vz * dt;
      FORWARD[0] = pose.fx;
      FORWARD[1] = pose.fy;
      FORWARD[2] = pose.fz;
      return true;
   }

   /** 诊断/测试用：现在缓存了几个体的世界位姿（0.14.0）。 */
   static int remoteCount() {
      return WORLD.size();
   }

   /** 诊断/测试用：外推之后的锚点（没有就返回 null），不碰渲染状态。 */
   static double[] remoteAnchorOf(UUID body, double ticks) {
      WorldPose pose = body == null ? null : WORLD.get(body);
      if (pose == null) {
         return null;
      }

      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      double limit = settings == null ? 20.0 : Math.max(1.0, (double)settings.poseTicks * 10.0);
      double dt = Math.max(0.0, Math.min(limit, ticks));
      return new double[] {pose.x + pose.vx * dt, pose.y + pose.vy * dt, pose.z + pose.vz * dt};
   }

   /** 诊断/测试用：当前时钟（0.14.0）。 */
   static long clock() {
      return clock;
   }

   /**
    * 远距离放大倍率（0.9.3）：{@code 1 + (distance - distance_min) × distance_scale}，封顶 {@code distance_scale_max}。
    *
    * <p>和气动尾迹的 {@code puff_distance_scale} 是同一个思路（那边注释写的是「两格的烟在 800 格外是亚像素」）。
    * 近处返回 1.0（也就是完全不改变真实尺寸），所以贴脸看的时候比例是对的。
    */
   static double distanceScale(double distance, TrailConfig.SonicBoomSettings settings) {
      double perBlock = Math.max(0.0, settings.distanceScale);
      double max = Math.max(1.0, settings.distanceScaleMax);
      double min = Math.max(0.0, settings.distanceMin);
      if (perBlock <= 0.0 || distance <= min) {
         return 1.0;
      }

      return Math.min(max, 1.0 + (distance - min) * perBlock);
   }

   /** 流动的时间轴：{@code (游戏 tick + partialTick) / 20} 秒；没有世界时退回 0（静态）。 */
   static double flowTime(float partialTick) {
      net.minecraft.client.multiplayer.ClientLevel level = net.minecraft.client.Minecraft.getInstance().level;
      return level == null ? 0.0 : (level.getGameTime() + (double)partialTick) / 20.0;
   }

   /**
    * 预览锥：锚点、朝向、大小全都每帧现算，所以拖动滑块/机体在飞都跟手。
    *
    * <p>朝向是调整器页面上选的**世界方向**（东/南/西/北）：先把这个世界向量转成体局部、加完前移再转回世界，
    * 净效果就是「世界方向不变，但锚点跟着机体的插值位姿走」（所以机体在动的时候预览不卡顿）。
    * 停着的机体也有确定朝向，不再靠猜。
    */
   private static void renderPreview(
      Matrix4f matrix,
      VertexConsumer consumer,
      Map<UUID, SableSubLevels.Body> bodies,
      TrailConfig.SonicBoomSettings settings,
      float partialTick,
      double time
   ) {
      if (previewBody == null) {
         return;
      }

      SableSubLevels.Body body = bodies.get(previewBody);
      if (body == null) {
         return;
      }

      Object pose = SableSubLevels.renderPose(body.subLevel(), partialTick);
      if (pose == null) {
         pose = body.pose();
      }

      // 0.18.0：锚点和真实音爆完全一致 —— 用**位姿位置**（rotationPoint 的世界位置），不用包围盒中心。
      // 0.17.x 及更早预览取的是包围盒中心，于是预览比真实的云靠前「中心到重心」那几格
      // （用户量到约 5 格：预览在机体中心、真实的云在机尾）。这里改预览，不动真实路径。
      if (!SableSubLevels.poseOrigin(pose, PREVIEW_ANCHOR)) {
         return;
      }

      // 0.18.0：高度（世界 Y 偏移）也在选锚点这一步加
      PREVIEW_ANCHOR[1] += previewHeight;

      if (!SableSubLevels.toLocal(pose, PREVIEW_ANCHOR[0], PREVIEW_ANCHOR[1], PREVIEW_ANCHOR[2], ANCHOR)) {
         return;
      }

      if (!SableSubLevels.directionToLocal(
         pose, PREVIEW_DIRECTION[0], PREVIEW_DIRECTION[1], PREVIEW_DIRECTION[2], FORWARD
      )) {
         FORWARD[0] = 1.0;
         FORWARD[1] = 0.0;
         FORWARD[2] = 0.0;
      }

      normalize(FORWARD);

      // 0.19.1：预览沿锥尖方向再补 {@code preview_forward_bias} 格（出厂 2.0）。
      // 为什么：真实那团云在成型的那一秒里，可见的团块是**从锥尖往外**长出来的，视觉重心比锚点靠前
      // 约两格；预览是一上来就整团摆好、永远停在锚点上，于是「预览在实际效果后面两格」。
      // 这个补偿只加在预览这条路上（spawn / 服务端包 / 蓝图 / 簇参数都不读它）。
      anchorWithOffset(ANCHOR, FORWARD, previewShift(previewOffset, settings), OFFSET_ANCHOR);
      if (!SableSubLevels.toWorld(pose, OFFSET_ANCHOR[0], OFFSET_ANCHOR[1], OFFSET_ANCHOR[2], ANCHOR)) {
         return;
      }

      if (!SableSubLevels.directionToWorld(pose, FORWARD[0], FORWARD[1], FORWARD[2], PREVIEW_FORWARD)) {
         return;
      }

      Vec3 axis = new Vec3(PREVIEW_FORWARD[0], PREVIEW_FORWARD[1], PREVIEW_FORWARD[2]);
      // 锥度 0 时 previewLength 真的是 0（圆面），所以这里不能因为「长度为 0」跳过
      if (axis.lengthSqr() < 1.0E-8 || previewRadius < 1.0E-3) {
         return;
      }

      // age = 0 / life = 1 → 预览不走进度，直接整团可见（要看的是形状，不是出现动画）
      Cone cone = new Cone(previewBody, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, previewRadius, previewLength, 1, true, previewDensity);
      draw(matrix, consumer, cone, new Vec3(ANCHOR[0], ANCHOR[1], ANCHOR[2]), axis.normalize(), settings, time, 1.0, partialTick);
   }

   private static void normalize(double[] vector) {
      double length = Math.sqrt(vector[0] * vector[0] + vector[1] * vector[1] + vector[2] * vector[2]);
      if (length < 1.0E-6) {
         vector[0] = 1.0;
         vector[1] = 0.0;
         vector[2] = 0.0;
         return;
      }

      vector[0] /= length;
      vector[1] /= length;
      vector[2] /= length;
   }

   /**
    * 画一团云（0.13.0）：先算好这一帧的几何（锚点 / 轴 / 截面基 / 锥口半径），然后
    * <ol>
    *   <li>画整团云 —— 一个「全范围」的 {@link Piece}；</li>
    *   <li>开局 {@code flicker_ticks} 内再画几块**残缺残块**（{@link #fragment}），每块带自己的位移 / 掩码 / 透明度，
    *       窗口结束时它们已经收拢到 0 并淡出。</li>
    * </ol>
    *
    * <p>逐顶点（而不是逐圈）是关键：0.8.7 的正弦流动是**整圈同一个 alpha**，所以那圈就是一条等浓度线，
    * 一圈一圈往外交替 —— 也就是用户看到的「规则圆环状扩张」。现在同一圈上每个顶点的 alpha 都不一样，
    * 层与层之间的图案也各不相同，`alpha` 的等值线是一条条不规则闭合曲线，肉眼读不出任何环。
    *
    * <p>0.9.0 起每个顶点的 alpha 再多乘一个 `appear`（{@link #reveal}）：成型度不足时，
    * 只有 `maskNoise` 高过阈值的那一块被画出来 —— 于是整团云是「一块一块长出来 / 散掉」的。
    */
   private static void draw(
      Matrix4f matrix,
      VertexConsumer consumer,
      Cone cone,
      Vec3 anchor,
      Vec3 axis,
      TrailConfig.SonicBoomSettings settings,
      double time,
      double distanceScale,
      float partialTick
   ) {
      // 远处整体放大（0.9.3）：半径和锥长一起乘，形状不变、只是屏幕尺寸够看
      double view = Math.max(1.0, Math.min(16.0, distanceScale));
      double mouth = mouthRadius(cone.radius * view, settings);
      if (mouth < 1.0E-3) {
         return;
      }

      // 锥尖朝速度方向；锥底在反方向。跨度就是 1.1 × 长度（0.54 + 0.46），和原版粒子云的轴对称范围一致。
      // 锥度 = 0 时锥长真的是 0：锥尖锥底重合，锥面塌成一张垂直于朝向的圆面 —— 这也是需求，所以不 return。
      Vec3 apex = anchor.add(axis.scale(apexDistance(cone.length * view, settings)));
      Vec3 base = anchor.add(axis.scale(baseDistance(cone.length * view, settings)));
      Vec3 span = base.subtract(apex);
      double spanLength = span.length();
      if (spanLength < 1.0E-10) {
         span = Vec3.ZERO;
         spanLength = 0.0;
      }

      // 截面基：随便找一个和轴不平行的参考向量
      Vec3 reference = Math.abs(axis.y) > 0.9 ? new Vec3(1.0, 0.0, 0.0) : new Vec3(0.0, 1.0, 0.0);
      Vec3 u = axis.cross(reference).normalize();
      Vec3 v = axis.cross(u).normalize();

      int segments = Math.max(8, Math.min(128, settings.segments));
      double ageF = (double)cone.age + (double)partialTick;
      int flicker = flickerTicks(settings);
      int fragments = Math.max(0, Math.min(12, settings.flickerFragments));
      // 开局残块是否正在播（预览不播：调整器页面上要看的是最终形状，不能一闪一闪）
      boolean assembling = flicker > 0 && fragments > 0 && !cone.revealed && cone.dismissAt < 0 && ageF < (double)flicker;

      // 成型度（0.9.0 / 0.13.0）：不是整团一起淡入淡出，而是按噪声区块一块一块长出来 / 掉下去。
      // level = 0 → 一个区块都没有（不画）；level = 1 → 整团都在（不做掩码，省一次噪声）。
      double level = cone.revealed
         ? 1.0
         : liveLevel(cone.age, cone.life, cone.dismissAt, cone.dismissLevel, ageF, settings, cone.seed);
      if (level > 0.0) {
         boolean masked = level < 1.0;
         // 散场时用哪一张噪声：从整团开始撒 → 换成 salt 1…3（换图案，消失不是出现的倒放）；
         // 还没长满就被驳回 → 继续用 salt 0（否则图案在驳回那一帧会整体换形，看着像闪一下）
         boolean dissolving = masked && !cone.revealed && dissolving(cone.age, cone.life, cone.dismissAt, settings);
         int salt = dissolving && dissolveFromFull(cone.dismissAt, cone.dismissLevel) ? 1 + Math.floorMod(cone.seed, 3) : 0;
         Piece whole = new Piece();
         whole.level = level;
         whole.salt = salt;
         whole.seed = cone.seed;
         // 0.13.2：合体段里整团云也从**锥尖**往外铺（和残块同一个方向）。
         // 不这么干的话，残块从锥尖长出来、最后 0.2 秒整团云却是一整片同时冒出来，方向感就断了。
         whole.tipFirst = assembling ? 1.0 : 0.0;
         paint(matrix, consumer, cone, settings, whole, apex, span, spanLength, u, v, axis, mouth, time, segments);
      }

      // 0.13.0：开局残块闪烁
      if (assembling) {
         int tick = Math.max(0, (int)Math.floor(ageF));
         double progress = assemblyProgress(ageF, flicker);
         for (int index = 0; index < fragments; index++) {
            Fragment fragment = fragment(index, fragments, cone.seed, progress, tick, settings);
            if (fragment.alpha <= 1.0E-4) {
               continue;
            }

            Piece piece = new Piece();
            piece.alpha = fragment.alpha;
            piece.level = fragment.level;
            piece.salt = fragment.salt;
            piece.seed = fragment.seed;
            piece.radiusMul = fragment.radiusMul;
            piece.sectorLo = fragment.sectorLo;
            piece.sectorSpan = fragment.sectorSpan;
            piece.ringLo = fragment.ringLo;
            piece.ringHi = fragment.ringHi;
            piece.offsetU = fragment.offsetU;
            piece.offsetV = fragment.offsetV;
            piece.edgeFade = 0.22;
            piece.simple = true;
            paint(matrix, consumer, cone, settings, piece, apex, span, spanLength, u, v, axis, mouth, time, segments);
         }
      }
   }

   /**
    * 画一块锥（0.13.0）：{@link Piece} 决定画锥的哪一段（方位弧 + 轴向区间）、摆在哪里、多浓、用哪张噪声。
    *
    * <p>整团云和开局残块走的是**同一段代码**，差别只有 Piece 的取值 —— 所以残块合成时不会跳形
    * （残块的顶点位置、浓度分布、颜色都和整团云严格对齐）。
    */
   private static void paint(
      Matrix4f matrix,
      VertexConsumer consumer,
      Cone cone,
      TrailConfig.SonicBoomSettings settings,
      Piece piece,
      Vec3 apex,
      Vec3 span,
      double spanLength,
      Vec3 u,
      Vec3 v,
      Vec3 axis,
      double mouth,
      double time,
      int segments
   ) {
      double level = Math.max(0.0, Math.min(1.0, piece.level));
      if (level <= 0.0 || piece.alpha <= 1.0E-4) {
         return;
      }

      boolean masked = level < 1.0 - 1.0E-9;
      double band = settings.revealBand;
      double edge = Math.max(0.0, Math.min(0.45, piece.edgeFade));

      int steps = Math.max(2, Math.min(32, settings.axialSteps));
      if (piece.simple) {
         // 残块只活 0.4 秒，看不出流动细节：不跑流动噪声、轴向 8 圈足够
         steps = Math.min(steps, 8);
      }

      boolean noisy = !piece.simple && settings.flowEnabled && (settings.flowAmount > 0.0 || settings.flowWobble > 0.0);
      if (!piece.simple && (noisy || masked)) {
         // 噪声沿轴要有足够采样才不是折线；开流动、或者在按区块出现/消失时，给个 18 圈的下限
         steps = Math.max(steps, 18);
      }

      // ---- 这一块的边界：全部吸附到段 / 圈网格上，所以残块和整团云永远严丝合缝 ------------------
      int shells = buildShells(settings, SHELL_RADIUS, SHELL_WEIGHT, piece.seed);
      int ringFrom = Math.max(0, Math.min(steps - 1, (int)Math.floor(piece.ringLo * (double)steps)));
      int ringTo = Math.max(ringFrom + 1, Math.min(steps, (int)Math.ceil(piece.ringHi * (double)steps)));
      int columns = Math.max(1, Math.min(segments, (int)Math.round(piece.sectorSpan / TWO_PI * (double)segments)));
      int baseSegment = (int)Math.round(piece.sectorLo / TWO_PI * (double)segments);
      boolean full = columns >= segments;
      int cols = full ? segments : columns + 1;
      int rows = ringTo - ringFrom;
      if ((rows + 1) * cols > MAX_GRID) {
         return;
      }

      double offsetU = piece.offsetU * mouth;
      double offsetV = piece.offsetV * mouth;
      double wobble = Math.max(0.0, Math.min(0.5, settings.flowWobble));
      double step = TWO_PI / (double)segments;
      for (int segment = 0; segment < segments; segment++) {
         COS[segment] = Math.cos(segment * step);
         SIN[segment] = Math.sin(segment * step);
      }

      for (int shell = 0; shell < shells; shell++) {
         double radiusScale = SHELL_RADIUS[shell] * piece.radiusMul;
         double weight = SHELL_WEIGHT[shell];
         if (weight <= 1.0E-5) {
            continue;
         }

         // ---- 逐顶点：噪声 → 半径抖动 / 轴向抖动 / 浓度 modulate ------------------------------
         for (int row = 0; row <= rows; row++) {
            int ring = ringFrom + row;
            double t = (double)ring / (double)steps;
            double ringFade = edgeFade(edge, rows <= 0 ? 1.0 : (double)row / (double)rows);
            double ringRadius = mouth * radiusScale * t;
            // 沿轴的浓度 + 锥口圆边的淡出（0.9.2）：圆边不再是「30% 的雾被一刀切断」
            double ringDensity = density(t, settings) * rimFade(t, settings) * weight;
            int ringColor = ringColor(settings, t);
            double centerX = apex.x + span.x * t;
            double centerY = apex.y + span.y * t;
            double centerZ = apex.z + span.z * t;

            for (int column = 0; column < cols; column++) {
               int segment = Math.floorMod(baseSegment + column, segments);
               double columnFade = full ? 1.0 : edgeFade(edge, cols <= 1 ? 1.0 : (double)column / (double)(cols - 1));
               double noise = 0.5;
               double jitter = 1.0;
               double axial = 0.0;
               double gain = 1.0;
               if (noisy) {
                  noise = cloudNoise(t, radiusScale, segment * step, time, settings);
                  jitter = wobble(noise, wobble);
                  gain = noiseGain(noise, settings);
                  // 轴向也抖一点（≤ 0.35 个环距），这样「环」本身也不是平的圆，而是波浪形的闭合曲线
                  axial = spanLength * (2.0 * noise - 1.0) * wobble * 3.0 / (double)steps;
               } else if (piece.simple) {
                  // 残块不跑流动噪声，但它们也不能是「切得整整齐齐的锥面」：用 time = 0 的静态噪声抖形状
                  double shape = cloudNoise(t, radiusScale, segment * step, 0.0, settings);
                  jitter = wobble(shape, wobble);
                  axial = spanLength * (2.0 * shape - 1.0) * wobble * 3.0 / (double)steps;
               }

               // 出现/消失的不规则区块（整团云在过渡时、残块则一直带着自己的噪声形状）
               double appear = 1.0;
               if (masked) {
                  double mask = maskNoise(t, radiusScale, segment * step, settings, piece.salt, piece.seed);
                  // 0.13.2：锥尖优先（见 {@link Piece#tipFirst}）—— 越靠锥尖阈值降得越多，level → 1 时偏置收回 0
                  mask += tipBias(piece.tipFirst, level, t);
                  appear = reveal(mask, level, band);
                  if (appear <= 0.0) {
                     appear = 0.0;
                  }
               }

               double radius = ringRadius * jitter;
               double cos = COS[segment];
               double sin = SIN[segment];
               int index = row * cols + column;
               GRID_X[index] = centerX + (u.x * cos + v.x * sin) * radius + axis.x * axial + u.x * offsetU + v.x * offsetV;
               GRID_Y[index] = centerY + (u.y * cos + v.y * sin) * radius + axis.y * axial + u.y * offsetU + v.y * offsetV;
               GRID_Z[index] = centerZ + (u.z * cos + v.z * sin) * radius + axis.z * axial + u.z * offsetU + v.z * offsetV;
               GRID_COLOR[index] = ringColor;
               GRID_ALPHA[index] = toAlpha(
                  settings.alpha * cone.alphaScale * ringDensity * gain * appear * piece.alpha * columnFade * ringFade
               );
            }
         }

         // ---- 四边形：四个角各自带自己的颜色/alpha，所以四边形内部是连续插值的 ------------------
         for (int row = 0; row < rows; row++) {
            int ring = ringFrom + row;
            if (mouth * radiusScale * ((double)ring / (double)steps) < 1.0E-4) {
               continue; // 锥尖那一圈没有面积
            }

            for (int column = 0; column < columns; column++) {
               int nextColumn = full && column + 1 == columns ? 0 : column + 1;
               int i00 = row * cols + column;
               int i01 = row * cols + nextColumn;
               int i11 = (row + 1) * cols + nextColumn;
               int i10 = (row + 1) * cols + column;
               if (GRID_ALPHA[i00] == 0 && GRID_ALPHA[i01] == 0 && GRID_ALPHA[i11] == 0 && GRID_ALPHA[i10] == 0) {
                  continue;
               }

               TrailRenderer.quad(
                  matrix,
                  consumer,
                  GRID_X[i00], GRID_Y[i00], GRID_Z[i00], GRID_COLOR[i00], GRID_ALPHA[i00],
                  GRID_X[i01], GRID_Y[i01], GRID_Z[i01], GRID_COLOR[i01], GRID_ALPHA[i01],
                  GRID_X[i11], GRID_Y[i11], GRID_Z[i11], GRID_COLOR[i11], GRID_ALPHA[i11],
                  GRID_X[i10], GRID_Y[i10], GRID_Z[i10], GRID_COLOR[i10], GRID_ALPHA[i10]
               );
            }
         }
      }
   }

   /**
    * 「锥尖优先」的掩码偏置（0.13.2）：{@code tipFirst} 越大、成型度 {@code level} 越低、越靠近锥尖（{@code t → 0}），
    * 阈值降得越多 —— 于是整团云在合体段里是「锥尖先实、锥口最后铺满」。
    *
    * <p>偏置乘了 {@code (1 - level)}：{@code level = 1} 时严格为 0，所以**完整的云不会永久偏心**，
     * 也不会改变 0.12.0 以来任何「整团可见」的判定。散场（dissolve）时 {@code tipFirst = 0}，形状和以前一样。
    */
   static double tipBias(double tipFirst, double level, double t) {
      double strength = Math.max(0.0, Math.min(1.0, tipFirst));
      double opening = 1.0 - Math.max(0.0, Math.min(1.0, level));
      double depth = 1.0 - Math.max(0.0, Math.min(1.0, t));
      return strength * 0.9 * opening * depth;
   }

   /**
    * 一块残块边缘的淡出（0.13.0）：{@code a} 是这块边界内的归一化位置（0…1），中段保持 1.0。
    *
    * <p>为什么不能省：残块是把锥**切**出来的一段，不淡出的话两条切线就是两条笔直的边 —— 一眼看出
    * 是几何体而不是云。淡到 15% 而不是 0：全透明的边会缩成一条缝，看起来像贴图破洞。
    */
   static double edgeFade(double edge, double a) {
      if (edge <= 1.0E-6) {
         return 1.0;
      }

      double width = Math.max(0.02, Math.min(0.45, edge));
      double clamped = Math.max(0.0, Math.min(1.0, a));
      double value = smoothstep(0.0, width, clamped) * smoothstep(0.0, width, 1.0 - clamped);
      return 0.15 + 0.85 * value;
   }

   private static int toAlpha(double value) {
      return (int)Math.round(Math.max(0.0, Math.min(255.0, value)));
   }

   // -------------------------------------------------------------------------------------------
   // 体积填充：把「一张锥面 + 3 层羽化」换成一团有径向浓度剖面的雾
   // -------------------------------------------------------------------------------------------

   /**
    * 把一圈锥拆成「体积层 + 表面/羽化层」两张表（0.8.9）。
    *
    * <p>0.8.8 及以前只有 3 层**同一张锥面**外扩出来的羽化壳，壳与壳之间没有任何几何，
    * 所以圆锥内部是空的（「一张发光的纸」）。现在把 alpha 预算按 {@code volume_share} 切开：
    *
    * <ul>
    *   <li>{@code volume_share} 那一份分给 {@code volume_shells} 层**半径更小、同轴嵌套**的锥壳
    *       （半径倍率 {@code p} 从 {@code volume_inner} 排到接近 1），每层权重由 {@link #radialDensity} 给
    *       —— 贴轴心那层最浓、贴锥面那层最淡，中间连续过渡。一层套一层的锥壳从侧面看过去就是
    *       「雾从锥面往里越来越浓」，也就是需求里的 浅 → 深 → 浅；</li>
    *   <li>剩下的 {@code 1 - volume_share} 仍然是 0.8.6 的表面 + 外扩羽化层，**层数与权重比例一点没动**
    *       （最内层最大、往外越来越淡），所以「锥面由内到外由深到浅」和「外侧柔和、有厚度」都还在。</li>
    * </ul>
    *
    * <p>两张表的权重加起来仍然是 1.0 —— 总不透明度不变，只是把原来摊在 3 层壳上的预算分给了体积，
    * 所以锥不会突然变亮/变暗，只是从「空壳」变成「实的雾」。
    *
    * <p>层数上限：体积 1…12（1 = 关掉体积，退回 0.8.8 的空壳），羽化 1…6。
    */
   static int buildShells(TrailConfig.SonicBoomSettings settings, double[] radiusOut, double[] weightOut) {
      return buildShells(settings, radiusOut, weightOut, 0);
   }

   /**
    * 同上，但壳间距抖动带形状种子（0.13.0）：{@code seed = 0} 就是 0.12.0 的那一串半径（预览/测试照旧），
    * 其它种子把抖动相位整体挪掉 —— 于是每团云的内部轮廓都不再是同一张「洋葱」。
    */
   static int buildShells(TrailConfig.SonicBoomSettings settings, double[] radiusOut, double[] weightOut, int seed) {
      int feathers = Math.max(1, Math.min(12, settings.featherLayers));
      int volume = settings.volumeShells <= 1 ? 0 : Math.max(2, Math.min(20, settings.volumeShells));
      double share = volume == 0 ? 0.0 : Math.max(0.0, Math.min(0.95, settings.volumeShare));
      double inner = Math.max(0.0, Math.min(0.95, settings.volumeInner));

      double featherSum = 0.0;
      for (int layer = 0; layer < feathers; layer++) {
         featherSum += featherWeight((double)layer / (double)feathers, settings.featherFalloff);
      }
      if (featherSum < 1.0E-9) {
         featherSum = 1.0;
      }

      double volumeSum = 0.0;
      for (int layer = 0; layer < volume; layer++) {
         volumeSum += radialDensity(volumePosition(layer, volume, inner), settings);
      }
      if (volumeSum < 1.0E-9) {
         volumeSum = 1.0;
      }

      int count = 0;
      for (int layer = 0; layer < volume; layer++) {
         double position = volumePosition(layer, volume, inner);
         radiusOut[count] = jitterShell(position, layer, volume, inner, seed);
         weightOut[count] = share * radialDensity(position, settings) / volumeSum;
         count++;
      }

      for (int layer = 0; layer < feathers; layer++) {
         double position = (double)layer / (double)feathers;
         radiusOut[count] = featherRadiusScale(position, settings.featherSpread);
         weightOut[count] = (1.0 - share) * featherWeight(position, settings.featherFalloff) / featherSum;
         count++;
      }

      return count;
   }

   /**
    * 第 {@code layer} 层体积壳的半径倍率：{@code volume_inner} … 接近 1。
    *
    * <p>上端故意**不到 1**：锥面本身留给羽化第一层（{@code p = 1}），否则那一层的 alpha 会被算两遍。
    */
   static double volumePosition(int layer, int shells, double inner) {
      double start = Math.max(0.0, Math.min(0.95, inner));
      if (shells <= 1) {
         return start;
      }

      return start + (1.0 - start) * (double)layer / (double)shells;
   }

   /**
    * 体积壳半径的**抖动**（0.12.0）：把等间距的壳推开一点点，让它们不构成规则的同心洋葱。
    *
    * <p>为什么需要：一层壳就是一张锥面，从侧面看它的**轮廓**会收成一条边；等间距的几张壳叠起来就是几条
    * 等距同心轮廓 —— 这正是「看起来一层一层的」。壳数加到 14 之后台阶本来就淡了，再让相邻壳的半径错开
    * 半个间距，轮廓就不再是规则条纹，而是叠成一片雾（「立体饱满」）。
    *
    * <p>抖动是一串固定的伪随机（{@code fract(sin(layer·12.9898)·43758.5453)}），所以同一份配置每帧、
    * 每台机器都一样（不会闪）。0.13.0 起相位再乘上这一团云的形状种子（见 {@link #jitterShell(double, int, int, double, int)}），
    * 于是**每次音爆的壳间距都不一样**，但同一团云每帧仍然固定。
    * 首尾两层不动：最内层仍是 {@code volume_inner}，最外层仍严格小于 1
    * （锥面那一份 alpha 留给羽化第一层）。
    */
   static double jitterShell(double position, int layer, int shells, double inner) {
      return jitterShell(position, layer, shells, inner, 0);
   }

   /**
    * 同上，带形状种子（0.13.0）：抖动相位整体按 {@code seed} 挪，所以每团云的壳半径都不一样。
    *
    * <p>{@code seed = 0} 时相位偏移是 0，结果和 0.12.0 的那一串完全相同（预览、无头测试都不用改）。
    * 首尾两层依旧不动（最内层 = {@code volume_inner}，最外层严格小于 1），所以「体积壳不露出锥面」
    * 这条不随种子变化。
    */
   static double jitterShell(double position, int layer, int shells, double inner, int seed) {
      double start = Math.max(0.0, Math.min(0.95, inner));
      if (shells <= 2 || layer <= 0 || layer >= shells - 1) {
         return position;
      }

      double spacing = (1.0 - start) / (double)shells;
      double noise = Math.sin((double)layer * 12.9898 + (double)seed * 1.0E-4) * 43758.5453;
      noise -= Math.floor(noise);
      double shifted = position + (noise - 0.5) * spacing * 0.9;
      return Math.max(start, Math.min(1.0 - spacing * 0.25, shifted));
   }

   /**
    * 体积填充的**径向**浓度曲线（0.8.9）：{@code p} 是归一化半径（0 = 轴心，1 = 锥面）。
    *
    * <p>{@code (1 - p²)^volume_falloff}：轴心最深，向锥面连续变浅，两端导数都是 0（无跳变、无折角），
    * 所以「锥面 → 轴心 → 另一侧锥面」读出来就是 浅 → 深 → 浅。
    */
   static double radialDensity(double p, TrailConfig.SonicBoomSettings settings) {
      double q = Math.max(0.0, Math.min(1.0, p));
      double base = 1.0 - q * q;
      return Math.pow(Math.max(0.0, base), Math.max(0.0, settings.volumeFalloff));
   }

   /**
    * 沿「锥面 → 轴心 → 另一侧锥面」这条弦的累计不透明度（0..1），用来验证 浅→深→浅 的连续单调。
    *
    * <p>{@code q} 是归一化半径（0 轴心、1 锥面）。q 处一条视线会穿过的壳 = 所有半径倍率 ≥ q 的壳，
    * 每层穿两次（近侧、远侧），所以 {@code 1 - Π(1-a)²}。
    */
   static double cumulativeOpacity(double q, TrailConfig.SonicBoomSettings settings) {
      double[] radius = new double[MAX_SHELLS];
      double[] weight = new double[MAX_SHELLS];
      int count = buildShells(settings, radius, weight);
      double clear = 1.0;
      for (int shell = 0; shell < count; shell++) {
         if (radius[shell] + 1.0E-9 < q) {
            continue;
         }

         double alpha = weight[shell] * (double)settings.alpha / 255.0;
         clear *= (1.0 - alpha) * (1.0 - alpha);
      }

      return 1.0 - clear;
   }

   // -------------------------------------------------------------------------------------------
   // 不规则流动：3D 值噪声（方位无缝、沿母线推进）
   // -------------------------------------------------------------------------------------------

   /** 方位向的噪声格数（整数，保证绕一圈无缝；同时不超过 24 段圆周能分辨的上限）。 */
   static int azimuthCells(TrailConfig.SonicBoomSettings settings) {
      double cells = Math.max(0.5, settings.flowNoiseScale) * AZIMUTH_RATIO;
      return Math.max(6, Math.min(12, (int)Math.round(cells)));
   }

   /**
    * 云雾噪声（0..1）。输入是**锥自己的柱面坐标**，和世界无关：
    * 机体在 340 m/s 上飞时图案不会在世界坐标里打滑（那会变成逐帧闪烁）。
    *
    * <ul>
    *   <li>{@code t}：沿轴 0（锥尖）→ 1（底面）；</li>
    *   <li>{@code radial}：该点所在壳的半径倍率（0 轴心 → 1 锥面），这是内部各层图案互相错开的来源；</li>
    *   <li>{@code theta}：方位角（噪声在这一维按 {@link #azimuthCells} 的整数格数回绕，绕一圈无缝）。</li>
    * </ul>
    *
    * <p><b>流动方向</b>：在这套坐标里「沿母线走」正好是「{@code t} 增大、{@code radial} 不变」
    * （母线就是锥尖到底面某点的连线，母线上每点的半径倍率恒定），所以把采样点的 {@code t} 平移
    * {@code flow_speed × time} 个锥长，图案就严格沿着母线从锥尖流向底面。
    *
    * <p><b>为什么不会出现规则环带</b>：噪声只对 (t, θ, radial) 做哈希插值，没有任何一个维度是单一正弦，
    * 所以等值线是不规则闭合曲线；两个八度（0.68 / 0.32）再叠一次，第二层还带一点方位向慢漂移
    * （{@code time × 0.25}），让图案是「流动 + 沸腾」而不是一块刚性平移的贴图。
    */
   static double cloudNoise(double t, double radial, double theta, double time, TrailConfig.SonicBoomSettings settings) {
      return 0.68 * cloudNoiseCoarse(t, radial, theta, time, settings) + 0.32 * cloudNoiseFine(t, radial, theta, time, settings);
   }

   /**
    * 噪声的粗八度。**单独拆出来**是为了可验证：它对 {@code t} 的推进是纯平移，
    * 所以 {@code coarse(t + flow_speed·dt, time + dt) == coarse(t, time)} 精确成立（测试就靠这条钉住流向）。
    *
    * <p>注意参数顺序：{@link #valueNoise} 只让**第一维**按整数周期回绕，所以方位角必须放第一个参数，
    * 否则 θ = 0 与 θ = 2π 落到不同的格点上，锥面会出现一条竖缝。
    */
   static double cloudNoiseCoarse(double t, double radial, double theta, double time, TrailConfig.SonicBoomSettings settings) {
      return valueNoise(
         aroundCoordinate(theta, settings),
         alongCoordinate(t, time, settings),
         acrossCoordinate(radial),
         azimuthCells(settings),
         SEED_COARSE
      );
   }

   /** 噪声的细八度：维度翻倍、再加一点方位向慢漂移（{@code time × 0.25}），让图案是「流动 + 沸腾」而不是刚性平移。 */
   static double cloudNoiseFine(double t, double radial, double theta, double time, TrailConfig.SonicBoomSettings settings) {
      return valueNoise(
         aroundCoordinate(theta, settings) + time * 0.25,
         alongCoordinate(t, time, settings) * 2.3 + 11.7,
         acrossCoordinate(radial) * 2.3 + 5.3,
         azimuthCells(settings),
         SEED_FINE
      );
   }

   /**
    * 沿母线的采样坐标（噪声格单位）：{@code (t - flow_speed × time) × flow_noise_scale}。
    *
    * <p>t 每增加 {@code flow_speed × 1 秒}，采样点就沿母线前进 1 秒的量 —— 这才是「流动方向」的定义。
    */
   static double alongCoordinate(double t, double time, TrailConfig.SonicBoomSettings settings) {
      return (t - settings.flowSpeed * time) * Math.max(0.5, settings.flowNoiseScale);
   }

   /** 方位采样坐标：把一整圈映射到 {@link #azimuthCells} 个整数格（整数格才能绕一圈无缝）。 */
   static double aroundCoordinate(double theta, TrailConfig.SonicBoomSettings settings) {
      return theta / TWO_PI * (double)azimuthCells(settings);
   }

   /** 径向采样坐标：半径倍率 0..1 → 0..{@link #RADIAL_CELLS} 格（每层壳落在不同的格上）。 */
   static double acrossCoordinate(double radial) {
      return Math.max(0.0, Math.min(1.0, radial)) * RADIAL_CELLS;
   }

   /**
    * 噪声 → 浓度倍率：{@code [1 - flow_amount, 1 + flow_amount]}，均值 1（所以不改整体浓度）。
    *
    * <p>刻意不用 {@code sin}：正弦只随 t 变化，等值线就是一圈一圈同心的环 —— 那正是要禁掉的形态。
    */
   static double noiseGain(double noise, TrailConfig.SonicBoomSettings settings) {
      if (!settings.flowEnabled || settings.flowAmount <= 0.0) {
         return 1.0;
      }

      double stretched = Math.max(0.0, Math.min(1.0, (noise - 0.5) * NOISE_GAIN + 0.5));
      return 1.0 + settings.flowAmount * (2.0 * stretched - 1.0);
   }

   /** 噪声 → 半径抖动倍率：{@code 1 ± flow_wobble}（几何本身不规则，而不是只改 alpha）。 */
   static double wobble(double noise, double amount) {
      double scale = Math.max(0.0, Math.min(0.5, amount));
      return 1.0 + scale * (2.0 * noise - 1.0);
   }

   /** 5 次平滑插值（C2，二阶导也连续，所以浓度不会有可见的折线）。 */
   static double fade5(double value) {
      return value * value * value * (value * (value * 6.0 - 15.0) + 10.0);
   }

   /**
    * 3D 值噪声：格点值由 {@link #hash3} 给出，格内用 {@link #fade5} 做三线性插值，返回 [0,1)。
    *
    * @param period 大于 0 时第一维（方位角）按整数周期回绕，保证绕一圈无缝
    */
   static double valueNoise(double x, double y, double z, int period, int seed) {
      int xi = fastFloor(x);
      int yi = fastFloor(y);
      int zi = fastFloor(z);
      double fx = fade5(x - xi);
      double fy = fade5(y - yi);
      double fz = fade5(z - zi);
      int x0 = period > 0 ? Math.floorMod(xi, period) : xi;
      int x1 = period > 0 ? Math.floorMod(xi + 1, period) : xi + 1;

      double c000 = hash3(x0, yi, zi, seed);
      double c100 = hash3(x1, yi, zi, seed);
      double c010 = hash3(x0, yi + 1, zi, seed);
      double c110 = hash3(x1, yi + 1, zi, seed);
      double c001 = hash3(x0, yi, zi + 1, seed);
      double c101 = hash3(x1, yi, zi + 1, seed);
      double c011 = hash3(x0, yi + 1, zi + 1, seed);
      double c111 = hash3(x1, yi + 1, zi + 1, seed);

      double x00 = c000 + (c100 - c000) * fx;
      double x10 = c010 + (c110 - c010) * fx;
      double x01 = c001 + (c101 - c001) * fx;
      double x11 = c011 + (c111 - c011) * fx;
      double y0 = x00 + (x10 - x00) * fy;
      double y1 = x01 + (x11 - x01) * fy;
      return y0 + (y1 - y0) * fz;
   }

   /** 整数哈希 → [0,1)：纯函数，无状态、无随机源，所以无头测试可以直接对拍。 */
   static double hash3(int x, int y, int z, int seed) {
      int h = x * 0x165667B1 + y * 0x27D4EB2F + z * 0x9E3779B1 + seed * 0x85EBCA77;
      h = (h ^ h >>> 13) * 0x9E3779B1;
      h ^= h >>> 16;
      return (h >>> 8) * (1.0 / 16777216.0);
   }

   /**
    * 形状随机数（0.13.0）：{@code (a, b, seed)} → [0,1)，纯函数。
    *
    * <p>为什么不用 {@link java.util.Random}：残块是**每帧重算**的，随机源一旦带状态或者带时间，
    * 同一块残块每帧都会换个形状 —— 那不是「闪」，那是噪点。
    */
   static double hash01(int a, int b, int seed) {
      return hash3(a, b, 7927, seed * 0x2545F49 + 0x13A5B7);
   }

   private static int fastFloor(double value) {
      int truncated = (int)value;
      return value < (double)truncated ? truncated - 1 : truncated;
   }

   // -------------------------------------------------------------------------------------------
   // 纯几何 / 曲线：单独拆出来，无头测试可以直接对着算（见 SonicBoomTest）
   // -------------------------------------------------------------------------------------------

   /** 锥尖相对锚点的前向距离（格）。 */
   static double apexDistance(double length, TrailConfig.SonicBoomSettings settings) {
      return length * settings.sizeScale * settings.apexOffset;
   }

   /** 锥底相对锚点的后向距离（格，通常是负数）。 */
   static double baseDistance(double length, TrailConfig.SonicBoomSettings settings) {
      return length * settings.sizeScale * settings.baseOffset;
   }

   /** 锥口半径（格）。 */
   static double mouthRadius(double radius, TrailConfig.SonicBoomSettings settings) {
      return radius * settings.sizeScale;
   }

   /**
    * 锥面**沿轴**的浓度曲线（0.8.6）：{@code t = 0} 是锥尖（最内、最浓），{@code t = 1} 是锥口/圆面边缘（最外、最淡）。
    *
    * <p>用 smoothstep 过渡，两端导数为 0，所以从锥尖到边缘是**连续、单调变浅**，不会出现浓度跳变。
    * 端点由配置给：{@code density_apex = 1.0}、{@code density_mouth = 0.30}。
    */
   static double density(double t, TrailConfig.SonicBoomSettings settings) {
      double apex = settings.densityApex;
      double mouth = settings.densityMouth;
      return apex + (mouth - apex) * smoothstep(0.0, 1.0, t);
   }

   /** 浓度在 [锥口, 锥尖] 之间的归一化位置：1 = 最浓（锥尖，颜色偏纯白），0 = 最淡（锥口，边缘色）。 */
   static double densityBlend(double t, TrailConfig.SonicBoomSettings settings) {
      double span = settings.densityApex - settings.densityMouth;
      if (span < 1.0E-6) {
         return 1.0;
      }

      return Math.max(0.0, Math.min(1.0, (density(t, settings) - settings.densityMouth) / span));
   }

   /** 羽化第 {@code layer} 层的半径倍率：越外层的锥口越大（{@code featherSpread} = 最外层加宽的比例）。 */
   static double featherRadiusScale(double position, double spread) {
      return 1.0 + Math.max(0.0, spread) * Math.max(0.0, Math.min(1.0, position));
   }

   /** 羽化第 {@code layer} 层的 alpha 权重（未归一化）：外层按 {@code featherFalloff} 次幂衰减。 */
   static double featherWeight(double position, double falloff) {
      double inner = 1.0 - Math.max(0.0, Math.min(1.0, position));
      return Math.pow(inner, Math.max(0.0, falloff));
   }

   /**
    * 锥口**圆边**的柔化（0.9.2）：{@code t → 1} 时把 alpha 平滑降到 0。
    *
    * <p>为什么需要：{@link #density} 在锥口还留着 {@code density_mouth = 0.30}（「由深到浅」不能到 0，
    * 否则锥面会提前消失），而几何到 t = 1 就结束 —— 浓度 30% 的一圈雾被一条看不见的圆线切断，
    * 就是用户说的「圆边上有硬边」。这里在最后 {@code rim_fade}（默认 18%）的锥长里淡出到 0，
    * 圆边就散了；{@code density} 本身一点没改，所以「由内到外由深到浅」的观感保留。
    */
   static double rimFade(double t, TrailConfig.SonicBoomSettings settings) {
      double width = Math.max(0.0, Math.min(0.6, settings.rimFade));
      if (width <= 1.0E-6) {
         return 1.0;
      }

      return 1.0 - smoothstep(1.0 - width, 1.0, t);
   }

   /**
    * 云雾的**成型度**（0.9.0）：0 = 一个区块都还没有，1 = 整团云都在。
    *
    * <p>三个阶段，全部按 tick 算（不受帧率影响）：
    * <ol>
    *   <li>长出：{@code age 0 → grow_ticks}，0 → 1（{@code smoothstep}，两头缓）；</li>
    *   <li>保持：直到 {@code life - shrink_ticks}；</li>
    *   <li>自己散掉：最后 {@code shrink_ticks}，1 → 0。</li>
    * </ol>
    *
    * <p>若窗口里被 {@link #dismiss(UUID) 驳回}（机体掉到音速以下），第 2/3 阶段立刻换成
    * 「从 {@code dismissAt} 开始、{@code shrink_ticks} 内散完」——也就是「掉速就散」，而且散的方式一样是不规则区块。
    */
   static double coverage(int age, int life, int dismissAt, TrailConfig.SonicBoomSettings settings) {
      return coverage(age, life, dismissAt, 1.0, settings);
   }

   /**
    * 同上，但带「驳回瞬间的成型度」{@code dismissLevel}（0.9.1）。
    *
    * <p>被驳回时从 {@code dismissLevel} 往下走，而不是硬跳回 1.0 —— 这样「刚长到 40% 就掉速」的云
    * 是从 40% 平滑散掉，不会先"啪"地涨满再散。
    */
   static double coverage(int age, int life, int dismissAt, double dismissLevel, TrailConfig.SonicBoomSettings settings) {
      return coverage(
         age, life, dismissAt, dismissLevel, (double)settings.growTicks, (double)settings.shrinkTicks, (double)settings.dismissTicks
      );
   }

   /** 带这一团云自己的时间轴抖动（0.13.0）：{@code seed = 0} 或 {@code shape_variety = 0} 时和上面那个完全相同。 */
   static double coverage(int age, int life, int dismissAt, double dismissLevel, TrailConfig.SonicBoomSettings settings, int seed) {
      return coverage(
         age,
         life,
         dismissAt,
         dismissLevel,
         growTicks(seed, settings),
         shrinkTicks(seed, settings),
         dismissTicks(seed, settings)
      );
   }

   /** 同上，三段时长直接给（0.13.0 拆出来：每团云可以有自己的长出 / 散场 / 驳回时长）。 */
   static double coverage(int age, int life, int dismissAt, double dismissLevel, double growTicks, double shrinkTicks, double dismissTicks) {
      double grow = Math.max(1.0, growTicks);
      double shrink = Math.max(1.0, shrinkTicks);
      if (dismissAt >= 0) {
         // 0.12.0：掉速驳回用**自己的**散场时间（{@code dismiss_ticks}，出厂 10 tick = 0.5 秒）：
         // 需求是「这期间若飞机掉下音速，音爆云立即消散」，比自然到寿（shrink_ticks）快得多。
         double fast = Math.max(0.0, dismissTicks);
         if (fast <= 0.0) {
            return 0.0;
         }

         double progress = (age - dismissAt) / fast;
         return Math.max(0.0, Math.min(1.0, dismissLevel)) * (1.0 - smoothstep(0.0, 1.0, progress));
      }

      if (age < grow) {
         return smoothstep(0.0, 1.0, age / grow);
      }

      // 寿命配得比「长出 + 散掉」还短时（配置写歪才会发生），把散场起点压到长出结束之后，
      // 免得 go 到 1 的瞬间又跳下来
      double die = Math.max(grow, life - shrink);
      if (age > die) {
         return 1.0 - smoothstep(0.0, 1.0, (age - die) / shrink);
      }

      return 1.0;
   }

   // -------------------------------------------------------------------------------------------
   // 0.13.0：每团云自己的时间轴 + 开局残块闪烁 + 合体成型度
   // -------------------------------------------------------------------------------------------

   /**
    * 这一团云自己的时间轴倍率（0.13.0）：长出 / 自然散场 / 掉速散场各乘一个 0.85…1.15 的随机倍率，
    * 于是每团云的**节奏**也不一样，不只是形状。
    *
    * <p>{@code seed = 0}（预览锥）或 {@code shape_variety = 0} 时严格返回 1.0 —— 预览和老的
    * 无头测试仍然对着 0.12.0 的数字。
    */
   static double timelineScale(int seed, int which, TrailConfig.SonicBoomSettings settings) {
      double variety = settings == null ? 0.0 : Math.max(0.0, Math.min(1.0, settings.shapeVariety));
      if (seed == 0 || variety <= 0.0) {
         return 1.0;
      }

      return 1.0 + (hash01(which, 0x99, seed) - 0.5) * 0.30 * variety;
   }

   /** 这一团云自己的长出时间（tick，含 0.13.0 的时间轴抖动）。 */
   static double growTicks(int seed, TrailConfig.SonicBoomSettings settings) {
      return Math.max(1.0, (double)settings.growTicks * timelineScale(seed, 1, settings));
   }

   /** 这一团云自己的自然散场时间（tick）。 */
   static double shrinkTicks(int seed, TrailConfig.SonicBoomSettings settings) {
      return Math.max(1.0, (double)settings.shrinkTicks * timelineScale(seed, 2, settings));
   }

   /** 这一团云自己的掉速散场时间（tick；配置成 0 时仍是 0 = 整团立刻消失）。 */
   static double dismissTicks(int seed, TrailConfig.SonicBoomSettings settings) {
      double base = (double)settings.dismissTicks * timelineScale(seed, 3, settings);
      return settings.dismissTicks <= 0 ? 0.0 : Math.max(0.0, base);
   }

   /** 开局残块窗口（tick，0 = 关掉，退回 0.12.0 的整团慢慢长）。 */
   static int flickerTicks(TrailConfig.SonicBoomSettings settings) {
      return Math.max(0, Math.min(40, settings.flickerTicks));
   }

   /** 残块合体进度 0..1（{@code ageF} = 带 partialTick 的浮点年龄）。 */
   static double assemblyProgress(double ageF, int flickerTicks) {
      if (flickerTicks <= 0) {
         return 1.0;
      }

      return Math.max(0.0, Math.min(1.0, ageF / (double)flickerTicks));
   }

   /**
    * 整团云在「残块合体」这一段里的成型度（0.13.0 / 0.13.1）：前 66% 的窗口只有闪块，后 34% 整团云淡入。
    *
    * <p>它和 {@link #coverage} 的长出取 max：窗口结束时 assembly = 1，所以整团云在 0.6 秒内就「组成完整」，
    * 而不是还要再慢慢长 1.2 秒。0.13.1 把起点从 45% 推到 66%：三波残块要先把 1 → 3 → 6 走完
    * （最后一波在 44%），合成段必须排在它们后面。
    */
   static double assemblyLevel(double progress) {
      return smoothstep(0.66, 1.0, Math.max(0.0, Math.min(1.0, progress)));
   }

   /**
    * 第 {@code index} 块开局残块（0.13.0）—— 纯函数：同一 {@code (index, seed, progress, tick)} 永远同一结果，
    * 所以同一团云每帧画的是同一块（不会自己抖），换一团云则整套换掉。
    *
    * <p>四件事：
    * <ol>
    *   <li><b>序</b>：按 {@link #waveCount 波次}出现 —— 1 块 / 2 块 / 3 块，各在自己的方位和自己的时刻
    *       （{@link #waveStart}、{@link #waveCenter}），所以是「这边出现一块 → 那边出现两块 → 另一边又几块」；</li>
    *   <li><b>残</b>：方位只取 {@code 2π × flicker_size × (0.55…1)} 的一段（一块 80°~145° 的锥块），
    *       再用一张自己的噪声掩码（level 0.45…0.70）只亮其中一部分 —— 是「残缺的锥块」而不是缩小的整团；</li>
    *   <li><b>长</b>（0.13.2）：轴向范围**从锥尖起**，远端随这一块自己的进度从约 20% 锥长往锥口方向伸到
    *       55%~100% —— 所以是「残缺部分从锥尖处形成、向外沿延伸」，不再有从侧面飞进来的位移；</li>
    *   <li><b>闪</b>：{@link #blink} 每 tick 随机亮/暗（20 Hz）；alpha 在窗口后 34% 淡出，
    *       窗口结束那一刻整团云已经长满（整团自己的淡入也用 {@link #tipBias 锥尖优先}，方向一致）。</li>
    * </ol>
    */
   static Fragment fragment(int index, int count, int seed, double progress, int tick, TrailConfig.SonicBoomSettings settings) {
      Fragment fragment = new Fragment();
      double p = Math.max(0.0, Math.min(1.0, progress));
      double size = Math.max(0.1, Math.min(1.0, settings.flickerSize));

      // ---- 0.13.1：分波次出现 ----------------------------------------------------------------
      // 6 块 → 3 波（1 / 2 / 3 块），每一波在自己的方位、自己的时刻出现：
      // 「这边出现一块 → 那边出现两块 → 另一边又出现几块 → 组成完整的」。
      int waves = waveCount(count);
      int wave = waveOf(index, waves);
      double start = waveStart(wave, waves);
      if (index != 0) {
         // 同一波次里也不完全同时（最多晚 0.36 tick），否则两块会读成一块
         start += 0.03 * hash01(index, 0x11, seed);
      }

      // 这一块自己的进度：从它出现的时刻算起 0 → 1。轴向延伸（锥尖 → 外沿）按它走，
      // 所以每块都是「先在锥尖冒出来，再往锥口方向长开」。
      double local = Math.max(0.0, Math.min(1.0, (p - start) / Math.max(0.12, 1.0 - start)));

      double appear = smoothstep(start, start + 0.06, p);
      // 收尾：窗口最后 34% 淡出，和整团云的淡入交叉（中间不会出现「都没画」的空档）
      double vanish = 1.0 - smoothstep(0.66, 1.0, p);
      fragment.alpha = Math.max(0.0, Math.min(2.0, settings.flickerAlpha)) * appear * vanish * blink(index, tick, seed);

      // 只亮一部分（掩码阈值）：这就是「残缺」
      fragment.level = 0.45 + 0.25 * hash01(index, 0x22, seed);
      // 0.13.2：出现时只大 8%（0.13.1 是 30%）—— 残块不再「从外面缩进来」，那正是要反过来去掉的观感
      fragment.radiusMul = 1.0 + 0.08 * (1.0 - local) * hash01(index, 0x33, seed);

      // 方位：波次决定「哪一边」，同一波里再错开一点（同一边的几块不叠在同一处）
      double center = waveCenter(wave, waves, seed)
         + (hash01(index, 0x45, seed) - 0.5) * (TWO_PI / (double)waves) * 0.70;
      double spread = Math.max(0.0, settings.flickerSpread) * Math.pow(1.0 - local, 1.3);
      fragment.offsetU = Math.cos(center) * spread;
      fragment.offsetV = Math.sin(center) * spread;

      fragment.sectorSpan = Math.min(TWO_PI, TWO_PI * size * (0.55 + 0.45 * hash01(index, 0x55, seed)));
      fragment.sectorLo = center - fragment.sectorSpan * 0.5;

      // ---- 0.13.2：残块长在**锥尖**上，随进度向**外沿**（锥口）延伸 ------------------------------
      // 每块的轴向范围都以锥尖为起点（tip 只是 0…6% 的错开，免得六块在锥尖那一个点上叠六层），
      // 远端 ringHi 随 local 从约 20% 锥长一路长到 {@code finalReach}（55%~100%）。所以「残缺部分从锥尖处形成、
      // 向外沿延伸」，而不是原来那样「在锥长中间取一段、再从侧面飞进来」。
      double tip = 0.06 * hash01(index, 0x99, seed);
      double finalReach = 0.55 + 0.45 * hash01(index, 0x88, seed);
      double shortest = tip + 0.12;
      double reach = tip + (Math.max(finalReach, shortest) - tip) * (0.30 + 0.70 * local);
      fragment.ringLo = tip;
      fragment.ringHi = Math.min(1.0, reach);

      // 每块一张不同的出现/消失噪声（salt 进 maskNoise 的两个偏移），所以六块的缺口形状互不相干
      fragment.salt = 1 + Math.floorMod(index, 12);
      fragment.seed = seed;
      return fragment;
   }

   /**
    * 残块分几波（0.13.1）：第 1 波 1 块、第 2 波 2 块、第 3 波 3 块……直到把 {@code fragments} 分完（最多 4 波）。
    *
    * <p>为什么要分波：0.13.0 是「6 块各自随机一个 0…0.35 窗口的延迟」，实测六块在 3 tick 内就全出来了，
    * 眼睛里读成「一起闪了一下」。分波之后是明确的 1 → 3 → 6 三拍，也才符合「这边一块、那边两块、另一边几块」。
    */
   static int waveCount(int fragments) {
      int count = Math.max(0, Math.min(12, fragments));
      if (count <= 1) {
         return 1;
      }

      int waves = 1;
      while (waves < 4 && waves * (waves + 1) / 2 < count) {
         waves++;
      }

      return waves;
   }

   /** 第 {@code index} 块属于第几波（0 起）：0 | 1,1 | 2,2,2 | …，多出来的都算最后一波。 */
   static int waveOf(int index, int waves) {
      int last = Math.max(0, Math.min(4, waves) - 1);
      int start = 0;
      for (int wave = 0; wave < last; wave++) {
         if (index < start + wave + 1) {
            return wave;
         }

         start += wave + 1;
      }

      return last;
   }

   /**
    * 第 {@code wave} 波在窗口的哪个位置开始（0…0.44）。最后一波在 44%，后面还留 34% 做「合成整团」的交叉淡入。
    *
    * <p>0.44 / (波数 - 1)：3 波 = 0 / 0.22 / 0.44，也就是 12 tick 窗口下每波间隔 2.6 tick（130 ms）——
    * 够眼睛分出「先这一块、再那两块」，又仍然是「闪一下」的速度。
    */
   static double waveStart(int wave, int waves) {
      int count = Math.max(1, Math.min(4, waves));
      if (count <= 1) {
         return 0.0;
      }

      return 0.44 * (double)Math.max(0, Math.min(count - 1, wave)) / (double)(count - 1);
   }

   /**
    * 第 {@code wave} 波出现在哪一边（弧度）：整团云随机一个转向，然后按波次把一圈等分。
    *
    * <p>所以三波正好差 120°，读出来就是「这边 / 那边 / 另一边」；转向本身也随种子变，
    * 所以同一次空战里两团云的出块方向不会一模一样。
    */
   static double waveCenter(int wave, int waves, int seed) {
      int count = Math.max(1, Math.min(4, waves));
      double rotation = hash01(0x77, 0x44, seed) * TWO_PI;
      return rotation + TWO_PI * (double)Math.max(0, Math.min(count - 1, wave)) / (double)count;
   }

   /**
    * 残块的闪烁（0.13.0）：每 tick 每块掷一次，亮（1.0）或暗（{@value #BLINK_DIM}）。
    *
    * <p>20 Hz 是**故意的**：要让眼睛读出「闪」，一格不能比 1 tick 更长；但也不能每帧随机
    * （240 fps 下那样会糊成一片灰）。所以随机源是 tick 索引，一个 tick 之内恒定。
    */
   static double blink(int index, int tick, int seed) {
      return hash3(index, Math.max(0, tick), seed, 0x6F4B2D) < 0.42 ? BLINK_DIM : 1.0;
   }

   /**
    * 这一团云此刻的成型度（0.13.0）：{@link #coverage} + 开局的「残块合体」段。
    *
    * <p>为什么不是直接改 coverage：合体结束时整团云必须**已经满**（0.4 秒内「闪出几块 → 组成完整的」），
    * 而 coverage 的长出是 1.2 秒。这里只在长出阶段内取两者较大值 —— 窗口结束那一刻 assembly = 1，
    * 之后 coverage 自己也到 1 了，所以任何 tick 上都不会跳一下。
    *
    * <p>被驳回（掉速）之后一律只看 coverage：那一刻该散就得散，不能还被合体段抬着。
    */
   static double liveLevel(
      int age, int life, int dismissAt, double dismissLevel, double ageF, TrailConfig.SonicBoomSettings settings, int seed
   ) {
      double level = coverage(age, life, dismissAt, dismissLevel, settings, seed);
      if (dismissAt >= 0) {
         return level;
      }

      int flicker = flickerTicks(settings);
      if (flicker <= 0 || age >= growTicks(seed, settings)) {
         return level;
      }

      return Math.max(level, assemblyLevel(assemblyProgress(ageF, flicker)));
   }

   /** 这一刻是不是处在「散场」阶段（决定用哪一张噪声：出现用 0 号，消失用 1 号）。 */
   static boolean dissolving(int age, int life, int dismissAt, TrailConfig.SonicBoomSettings settings) {
      if (dismissAt >= 0) {
         return true;
      }

      double grow = Math.max(1.0, settings.growTicks);
      double shrink = Math.max(1.0, settings.shrinkTicks);
      return age > Math.max(grow, life - shrink);
   }

   /**
    * 把「成型度」翻译成单个顶点的可见系数：{@code mask} 是这块空间的不规则噪声值（0..1）。
    *
    * <p>{@code level = 0} 时阈值高过 1（一个都看不见），{@code level = 1} 时阈值低于 0（全都看得见），
    * 中间是一条宽度恒为 {@code 2 × band} 的软边 —— 所以每一块都是**边界柔和地**长大 / 收缩，
    * 而不是二值地「啪」一下出现（硬边会被看成贴图）。
    *
    * <p>阈值只跟 {@code level} 有关、跟位置无关，但 {@code mask} 是不规则噪声 → 可见区域的形状是不规则团块，
    * 随 level 增大而长大、互相融合，最终铺满整个锥（这就是「一部分一部分出现」）。
    */
   static double reveal(double mask, double level, double band) {
      double soft = Math.max(0.02, Math.min(0.45, band));
      double clamped = Math.max(0.0, Math.min(1.0, level));
      // 两条边一起平移：level = 0 → [1+soft, 1+3soft]（看不见），level = 1 → [-3soft, -soft]（全看得见）
      double low = 1.0 + soft - clamped * (1.0 + 4.0 * soft);
      return smoothstep(low, low + 2.0 * soft, mask);
   }

   /**
    * 出现/消失用的噪声（0..1）。和 {@link #cloudNoise} 分开采样：
    *
    * <ul>
    *   <li><b>不带时间</b> —— 区块在锥自己的坐标里是固定的，所以是「哪一块什么时候亮起来」，
    *       不会一边出现一边被流走；</li>
    *   <li>频率更低（沿轴约 2 格、方位 8 格、径向 1.5 格）—— 团块要够大，才看得出「一块一块」；</li>
    *   <li>{@code salt} 选 0/1：长出用一张、散掉用另一张，所以消失不是出现的倒放。</li>
    * </ul>
    */
   static double maskNoise(double t, double radial, double theta, TrailConfig.SonicBoomSettings settings, int salt) {
      return maskNoise(t, radial, theta, settings, salt, 0);
   }

   /**
    * 同上，带形状种子（0.13.0）：整张出现/消失图案按 {@code seed} 平移，所以**每团云长出来、散掉的形状都不同**。
    *
    * <p>方位那一段必须保持「绕一圈无缝」，所以只能加一个**小数**相位（整数格由 {@code floorMod} 回绕）；
    * 沿轴与径向这两维没有周期性，直接加一个格数偏移就能整张换掉。
    * {@code seed = 0} 时两个偏移都是 0，结果和 0.12.0 完全一样（{@code seed} 为 0 的预览/测试不受影响）。
    */
   static double maskNoise(double t, double radial, double theta, TrailConfig.SonicBoomSettings settings, int salt, int seed) {
      int period = Math.max(4, Math.min(8, azimuthCells(settings)));
      double around = theta / TWO_PI * (double)period + (double)Math.floorMod(seed, 977) * 0.618;
      double along = t * Math.max(0.4, settings.flowNoiseScale * REVEAL_ALONG) + (double)salt * 17.3 + alongShift(seed);
      double across = Math.max(0.0, Math.min(1.0, radial)) * REVEAL_ACROSS + (double)salt * 5.7 + acrossShift(seed);
      double value = valueNoise(around, along, across, period, SEED_REVEAL);
      return Math.max(0.0, Math.min(1.0, (value - 0.5) * 2.0 + 0.5));
   }

   /** 出现/消失噪声沿轴的整格偏移（0.13.0）：整数格 → 换一整套团块，同时不破坏任何连续性。 */
   static double alongShift(int seed) {
      return (double)Math.floorMod(seed * 37, 4096) * 0.913;
   }

   /** 出现/消失噪声径向的整格偏移（0.13.0）。 */
   static double acrossShift(int seed) {
      return (double)Math.floorMod(seed * 61, 4096) * 1.371;
   }

   // -------------------------------------------------------------------------------------------
   // 生命周期（0.9.0）：随机寿命 + 超音速时续命 + 掉速驳回
   // -------------------------------------------------------------------------------------------

   /**
    * 一目云的新寿命（tick）：在 {@code lifetime_min_ticks … lifetime_max_ticks} 里随机（出厂 200…300 = 10…15 秒）。
    *
    * <p>0.11.1：公式搬去了 {@link SonicRules}——服务端也要算寿命，而它不能碰这个渲染类。
    */
   static int randomLife(TrailConfig.SonicBoomSettings settings) {
      return SonicRules.randomLife(settings);
   }

   /** 可复现的版本（无头测试用固定 seed 的 {@link java.util.Random} 调它）。 */
   static int randomLife(int min, int max, java.util.Random random) {
      return SonicRules.randomLife(min, max, random);
   }

   /**
    * 这个体掉到音速以下了：让它的云从这一 tick 开始按不规则区块散掉（幂等）。
    *
    * <p>0.9.1 修：记下**驳回瞬间的成型度**（{@code dismissLevel}）。0.9.0 直接假设「驳回时是满的」，
    * 于是「刚长到一半就被驳回」的云会先跳成整团再开始散（一次可见的闪）。
    * 顺带也让「长出到一半就掉速」这种情况从当前浓度平滑往下走。
    *
    * <p>0.12.0：散场时间改用 {@code dismiss_ticks}（出厂 0.5 秒）—— 需求是「掉下音速立即消散」。
    */
   static void dismiss(UUID body) {
      if (body == null) {
         return;
      }

      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      for (Cone cone : CONES) {
         if (body.equals(cone.body) && cone.dismissAt < 0) {
            // 0.13.0：记的是**当前看得见的**成型度（含开局的残块合体段），所以「刚闪出几块就掉速」
            // 也是从那几块的亮度直接往下散，而不是先跳成满团再散。
            cone.dismissLevel = settings == null
               ? 1.0
               : liveLevel(cone.age, cone.life, -1, 1.0, cone.age, settings, cone.seed);
            cone.dismissAt = cone.age;
         }
      }
   }

   /**
    * 散场的时候是不是「从整团开始散」（0.9.1）。
    *
    * <p>决定用哪张噪声：从整团开始散 → 用 salt 1（换一张图案，消失序列不是出现的倒放）；
    * 还没长满就被驳回 → 必须继续用 salt 0，否则图案会在驳回那一帧整体换个形状，看着像闪了一下。
    * 从整团开始散的时候换图案是**看不出来**的：那时刻 {@code level = 1}，两张噪声都等于全可见。
    */
   static boolean dissolveFromFull(int dismissAt, double dismissLevel) {
      return dismissAt < 0 || dismissLevel >= 1.0 - 1.0E-9;
   }

   /** 这个体现在有没有云（正在出现 / 保持 / 散场都算）。 */
   static boolean aliveFor(UUID body) {
      if (body == null) {
         return false;
      }

      for (Cone cone : CONES) {
         if (body.equals(cone.body)) {
            return true;
         }
      }

      return false;
   }

   private static int ringColor(TrailConfig.SonicBoomSettings settings, double t) {
      double blend = densityBlend(t, settings);
      int red = mix(settings.colorEdge[0], settings.colorCenter[0], blend);
      int green = mix(settings.colorEdge[1], settings.colorCenter[1], blend);
      int blue = mix(settings.colorEdge[2], settings.colorCenter[2], blend);
      return red << 16 | green << 8 | blue;
   }

   private static int mix(int edge, int center, double blend) {
      return Math.max(0, Math.min(255, (int)Math.round(edge + (center - edge) * blend)));
   }

   static double smoothstep(double edge0, double edge1, double value) {
      if (edge1 <= edge0) {
         return value < edge0 ? 0.0 : 1.0;
      }

      double t = Math.max(0.0, Math.min(1.0, (value - edge0) / (edge1 - edge0)));
      return t * t * (3.0 - 2.0 * t);
   }
}
