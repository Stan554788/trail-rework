package com.trailrework;

import java.util.Random;

/**
 * 音爆判定的纯数学部分（0.11.1）：双端共用，**绝不 import 任何 {@code net.minecraft.client.*}**。
 *
 * <p>为什么要单独拆一个类：0.11.0 的服务端代码直接调了 {@link SonicBoom#release}、
 * {@link SonicBoom#radiusFor} 和 {@link SonicCone#randomLife}，那两个类属于客户端渲染
 * （方法体里全是 {@code Minecraft} / {@code RenderType} / {@code VertexConsumer}）。
 * 在专用服务器上它们「今天」能加载——静态字段都是纯 Java 对象，JVM 的符号解析是懒的；
 * 但这纯属运气：哪天真有人往它们的静态初始化里塞一个渲染类型，服务端就会在**第一次音爆的那一刻**
 * 抛 {@code NoClassDefFoundError}，而且是在 tick 事件里、直接把服务器打崩。
 *
 * <p>所以判定用的这几个公式全搬到这里：服务端只依赖 {@code SonicRules}（纯 Java），客户端
 * （{@link SonicBoom} / {@link SonicCone}）保留同名方法转发过来，两边的数字永远一致。
 */
final class SonicRules {
   /** 掉速驳回的滞回带宽（m/s）：低于「阈值 - 15」才算这一趟超音速真的结束了。 */
   static final double RELEASE_BAND = 15.0;

   /**
    * 服务端权威时客户端「补云」的等待时间（tick，默认 0.5 秒）。
    *
    * <p>服务端判定成功时，它的 {@code spawn} 大约 RTT/2（局域网 1 tick、跨省 3~6 tick）就到客户端；
    * 等 10 tick 才由客户端自己补一团，正常情况永远轮不到这条路径，但服务端看不到物理体 / 没装 mod /
    * 包丢了的时候，云最多晚半秒出现，不会像 0.11.0 那样彻底没有。
    */
   static final int FALLBACK_TICKS = 10;

   /** 随机寿命用的随机源（客户端本地行为，不需要可复现；测试走带 {@link Random} 的重载）。 */
   private static final Random LIFE_RANDOM = new Random();

   private SonicRules() {
   }

   /** 掉到滞回带以下才认为「这一趟超音速结束了」（双端同一个公式，不许各写一份）。 */
   static boolean release(double speed, double threshold) {
      return speed < Math.max(0.0, threshold - RELEASE_BAND);
   }

   /**
    * 锥口半径：最大边长 × {@code radius_scale}，夹在 [min_radius, max_radius]。
    *
    * <p><b>0.19.0：这里不再乘任何全局倍率。</b>0.8.2（调整器出现**之前**）加过一个
    * {@code size_multiplier = 0.75}（当时的需求是「形状太大，缩到 0.75 倍」）。它和调整器的大小滑块是
    * 乘在一起的，于是「滑块 1.00」并不等于原版大小，调参时永远要心算那 0.75。
    * 现在这个公式就是原版粒子云本来那一条：出厂云 = 初版云，想要更大更小全部交给调整器
    * （每簇 {@code SonicProfiles.Profile.size}，0.25…4.00）。
    */
   static double radiusFor(double largest, TrailConfig.SonicBoomSettings settings) {
      if (settings == null) {
         return 0.0;
      }

      return clamp(largest * settings.radiusScale, settings.minRadius, settings.maxRadius);
   }

   /** 锥长 = 锥口半径 × 长径比（锥度在调用方另乘，服务端和客户端都是「半径算完再乘」）。 */
   static double lengthFor(double radius, TrailConfig.SonicBoomSettings settings) {
      return settings == null ? 0.0 : radius * settings.lengthScale;
   }

   /** 音效基础音量（只跟体积有关，服务端下发的云也用它，保证同一声响两边音量一样）。 */
   static double volumeFor(double largest, TrailConfig.SonicBoomSettings settings) {
      return settings == null ? 0.0 : clamp(settings.baseVolume + largest * settings.volumePerBlock, 0.0, settings.maxVolume);
   }

   /** 一团云的新寿命（tick）：在 {@code lifetime_min_ticks … lifetime_max_ticks} 里随机（出厂 200…300 = 10…15 秒）。 */
   static int randomLife(TrailConfig.SonicBoomSettings settings) {
      if (settings == null) {
         return FALLBACK_TICKS * 20;
      }

      return randomLife(Math.max(1, settings.lifetimeMinTicks), Math.max(1, settings.lifetimeMaxTicks), LIFE_RANDOM);
   }

   /**
    * 把服务端下发的寿命夹进**本地配置**的寿命区间（0.12.0）。
    *
    * <p>为什么客户端要管这个：寿命是服务端在 {@code spawn} 包里给的。服务器如果还停在 0.11.x，
    * 它给的是 200~300 tick（10~15 秒）—— 客户端照着用的话，玩家看到的还是「一直挂着」，
    * 会以为这轮改动没生效。夹一下之后，「云活多久」这件事的最终解释权在客户端配置里，
    * 双端都升级时两边本来也一致，不会有可见差别。
    */
   static int clampLife(int life, TrailConfig.SonicBoomSettings settings) {
      if (settings == null) {
         return Math.max(1, life);
      }

      int min = Math.max(1, settings.lifetimeMinTicks);
      int max = Math.max(min, settings.lifetimeMaxTicks);
      return Math.max(min, Math.min(max, Math.max(1, life)));
   }

   /** 可复现的版本（无头测试用固定 seed 的 {@link Random} 调它）。 */
   static int randomLife(int min, int max, Random random) {
      int low = Math.max(1, min);
      int high = Math.max(low, max);
      return low + random.nextInt(high - low + 1);
   }

   static double clamp(double value, double min, double max) {
      return value < min ? min : Math.min(value, max);
   }
}
