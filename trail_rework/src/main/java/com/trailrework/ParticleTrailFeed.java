package com.trailrework;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

/**
 * 干扰弹（flare）尾迹<b>没有身份时</b>的兜底：一颗样本一条极短的带子。
 *
 * <p>0.16.2 及更早，这个类是干扰弹的“第二套连接方式”：按「本 tick 还没被占用的最近链」把样本归堆
 * （{@code FLARE_LINK_RADIUS = 24}、{@code FLARE_LINK_TIMEOUT_TICKS = 10}、{@code flareChain}）。
 * 那正是热诱弹之间互串与并轨的根因 —— 一次投放的几颗干扰弹彼此只隔一两格，最近匹配没有信息量：
 * A 的样本这一 tick 被算到 B 的带子上、下一 tick 又换回来（同一条带子来回折返 = 互串），
 * 投放散开又会被并回一条（并轨）。
 *
 * <p>0.17.x 起干扰弹有了真身份（{@link CountermeasureFeed#remember}，key 是
 * {@code 0x8000_0000 | proxyId}），正常路径由 {@link CountermeasureFeed} 直接 push 到它自己那条带子上。
 * 本类只剩<b>没有身份</b>的那条路：每一颗样本独立成一条短寿命带子 —— 宁可多条短线，也不要并轨。
 * 它<b>不</b>认识任何发射器、也不认识别的干扰弹，因此<b>不可能</b>把样本接到别人的带子上。
 *
 * <p>本类还留着一圈「最近出现过干扰弹的位置」，只给两件事用：
 * {@code flare_glow.hide_radius} 附近的 vanilla 火苗要不要吞（{@link TrailConfig#interceptParticle} 的
 * {@code FLARE_HIDDEN} 分支），以及 {@code suppression_exempt_profiles} 的豁免判断。这两个判断关心的是
 * 「这儿有没有干扰弹」，不是「样本接到哪条带子」，所以和连接方式无关，判据也就没有跟着改。
 */
public final class ParticleTrailFeed {
   private static final String FLARE_PROFILE = "flare";
   /** 没有身份时，一颗样本的带子活多久。够它化成一团烟，又不会拖出一条假弹道。 */
   private static final int FALLBACK_LIFETIME_TICKS = 20;
   /** 「附近有没有干扰弹」的窗口：这么多个 tick 之内出现过的位置都算。 */
   private static final long NEARBY_TICKS = 40L;
   /** 位置环上限：某个版本疯狂上报时也不至于把内存吃掉。 */
   private static final int NEARBY_CAP = 512;
   private static final long KEY_BASE = 0x3000_0000_0000_0000L;

   private record Point(Vec3 position, long tick) {
   }

   private static final List<Point> NEARBY = new ArrayList<>();
   private static long nextKey = KEY_BASE;
   private static int statRejected;
   private static int statFallbackRibbons;

   private ParticleTrailFeed() {
   }

   /**
    * 一个<b>没有身份</b>的干扰弹采样：自己一条带子。
    *
    * <p>只有 {@code flare} 这个 profile 会进来；别的 profile 一律拒绝，所以「干扰弹喂到导弹带子上」这件事
    * 在代码里根本没有路径。
    */
   public static void feedFlare(ClientLevel level, String profile, double x, double y, double z) {
      TrailConfig.ParticleTrailSettings settings = TrailConfig.particleTrails();
      if (settings == null || !settings.enabled || level == null || profile == null) {
         return;
      }

      if (!FLARE_PROFILE.equals(profile) || TrailConfig.profile(profile) == null) {
         statRejected++;
         return;
      }

      Vec3 point = new Vec3(x, y, z);
      note(point, level.getGameTime());

      // 一颗样本 = 一条带子 = 一个 key：没有比「独立」更彻底的分法了。寿命由 override 压短，
      // 所以它们只会各自散掉，绝不会连成一条。
      TrailApi.pushIn(level, nextKey++, FLARE_PROFILE, point, 1.0, 1.0, -1.0, -1, 0.0, FALLBACK_LIFETIME_TICKS);
      statFallbackRibbons++;
      TrailConfig.countFed();
   }

   /** 记一个「此刻这儿有干扰弹」的位置（身份路径也会调，用来维持下面的附近判断）。 */
   public static void noteFlare(Vec3 position) {
      ClientLevel level = Minecraft.getInstance().level;
      note(position, level == null ? 0L : level.getGameTime());
   }

   private static void note(Vec3 position, long now) {
      if (position == null) {
         return;
      }

      NEARBY.add(new Point(position, now));
      while (NEARBY.size() > NEARBY_CAP) {
         NEARBY.remove(0);
      }
   }

   /**
    * Profile of a flare seen within {@code radius} in the last {@link #NEARBY_TICKS} ticks, or null.
    *
    * <p>Used to exempt flares from cleanup and to keep their own sparkle: both only ask "is a flare here",
    * never "which ribbon does this particle belong to".
    */
   public static String nearestProfile(double x, double y, double z, double radius) {
      if (NEARBY.isEmpty() || radius <= 0.0) {
         return null;
      }

      ClientLevel level = Minecraft.getInstance().level;
      long now = level == null ? Long.MIN_VALUE : level.getGameTime();
      double limit = radius * radius;
      for (int index = NEARBY.size() - 1; index >= 0; index--) {
         Point point = NEARBY.get(index);
         if (now != Long.MIN_VALUE && now - point.tick() > NEARBY_TICKS) {
            continue;
         }

         if (point.position().distanceToSqr(x, y, z) <= limit) {
            return FLARE_PROFILE;
         }
      }

      return null;
   }

   public static void tick() {
      ClientLevel level = Minecraft.getInstance().level;
      long now = level == null ? 0L : level.getGameTime();
      NEARBY.removeIf(point -> now - point.tick() > NEARBY_TICKS);
   }

   /** {@code /trailrework status}: how many identity-less flare samples became their own short ribbon. */
   static int fallbackRibbons() {
      return statFallbackRibbons;
   }

   /** {@code /trailrework status}: samples that were aimed at a non-flare profile and refused here. */
   public static int rejected() {
      return statRejected;
   }

   /** Live entries of the "a flare was here" ring, for diagnostics. */
   static int nearby() {
      return NEARBY.size();
   }

   public static void clear() {
      NEARBY.clear();
      nextKey = KEY_BASE;
      statRejected = 0;
      statFallbackRibbons = 0;
   }
}
