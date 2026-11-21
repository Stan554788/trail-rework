package com.trailrework;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

/**
 * 干扰弹（flare）的粒子链——<b>只有 flare</b>。
 *
 * <p>0.6.0 之前这个类同时是导弹尾迹的第二套连接方式（{@code selectChain} 就近匹配、{@code ownedChain}、
 * {@code OWNER_KEYS}、{@code LINK_TIMEOUT_TICKS}、{@code attach} 的 radiusScale 参数）。那一整套已经删掉了，
 * 导弹的采样现在只走 {@link MissileTrailLink}：一级 ID（弹体）决定接哪条带子，二级 ID（段）决定接哪一段。
 *
 * <p>留下这一段是有原因的，而且只对干扰弹成立：一次投放的多枚干扰弹每 tick 各自只报一个位置、彼此只隔一两格，
 * 没有 id 可用；如果都按 id 分链就会并成一条（织网），如果都进同一条链也会并成一条。所以这里保留“本 tick 尚未
 * 被占用的最近链”这一种分派方式——<b>它是干扰弹的分派，不是导弹的连接</b>：本类不认识导弹，导弹也进不来
 * （{@link MissileTrailLink} 从不调用本类）。
 *
 * <p>气动尾迹与本类无关：它走 {@code SonicAerodynamicTrailMixin -> TrailApi.pushInIdentity}，既不进本类也不进
 * {@link MissileTrailLink}。
 */
public final class ParticleTrailFeed {
   /** 干扰弹一次投放的多枚之间只隔一两格，只能按“最近且本 tick 没被占用”来分派。 */
   private static final double FLARE_LINK_RADIUS = 24.0;
   /** 一条干扰弹链沉默这么久就不再接受新的采样。 */
   private static final long FLARE_LINK_TIMEOUT_TICKS = 10L;
   private static final String FLARE_PROFILE = "flare";

   private static final long KEY_BASE = 0x3000_0000_0000_0000L;

   /** 一条干扰弹的粒子链。 */
   static final class Chain {
      private final String profile;
      private Vec3 previous;
      private Vec3 point;
      private long tick;

      Chain(String profile) {
         this.profile = profile;
      }

      String profile() {
         return this.profile;
      }

      Vec3 point() {
         return this.point;
      }

      double step() {
         return this.previous == null ? 0.0 : this.previous.distanceTo(this.point);
      }

      void advance(Vec3 position, long now) {
         this.previous = this.point;
         this.point = position;
         this.tick = now;
      }
   }

   private record Pending(Vec3 point, long tick) {
   }

   private static final Map<Long, Chain> CHAINS = new HashMap<>();
   private static final List<Pending> PENDING = new ArrayList<>();
   private static long nextKey = KEY_BASE;
   private static int statRejected;

   private ParticleTrailFeed() {
   }

   /**
    * 一个干扰弹采样。
    *
    * <p>只有 {@code flare} 这个 profile 会进来；别的 profile 一律拒绝，这样“导弹尾迹还有第二条路”这件事
    * 在代码里就不可能发生。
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

      if (PENDING.size() < 256) {
         PENDING.add(new Pending(new Vec3(x, y, z), level.getGameTime()));
      }
   }

   /** {@code /trailrework status}: samples that were aimed at a non-flare profile and refused here. */
   static int rejected() {
      return statRejected;
   }

   /** Profile of the nearest 干扰弹 chain within {@code radius}, or null. Used to exempt flares from cleanup. */
   public static String nearestProfile(double x, double y, double z, double radius) {
      double limit = radius * radius;
      double best = limit;
      String found = null;

      for (Chain chain : CHAINS.values()) {
         Vec3 point = chain.point;
         if (point == null) {
            continue;
         }

         double dx = point.x - x;
         double dy = point.y - y;
         double dz = point.z - z;
         double distance = dx * dx + dy * dy + dz * dz;
         if (distance <= best) {
            best = distance;
            found = chain.profile();
         }
      }

      return found;
   }

   public static void tick() {
      flushPending();
      if (CHAINS.isEmpty()) {
         return;
      }

      Map<Long, TrailStore.Trail> live = TrailStore.view();
      Iterator<Map.Entry<Long, Chain>> iterator = CHAINS.entrySet().iterator();
      while (iterator.hasNext()) {
         if (!live.containsKey(iterator.next().getKey())) {
            iterator.remove();
         }
      }
   }

   private static void flushPending() {
      if (PENDING.isEmpty()) {
         return;
      }

      ClientLevel level = Minecraft.getInstance().level;
      TrailConfig.ParticleTrailSettings settings = TrailConfig.particleTrails();
      if (level == null || settings == null) {
         PENDING.clear();
         return;
      }

      java.util.Set<Long> taken = new java.util.HashSet<>();
      for (Pending pending : PENDING) {
         long linked = flareChain(pending.point(), pending.tick(), taken);
         if (linked == 0L) {
            if (CHAINS.size() >= settings.maxTrails) {
               continue;
            }

            linked = nextKey++;
            Chain created = new Chain(FLARE_PROFILE);
            created.advance(pending.point(), pending.tick());
            CHAINS.put(linked, created);
         } else {
            CHAINS.get(linked).advance(pending.point(), pending.tick());
         }

         taken.add(linked);
         TrailApi.pushIn(level, linked, FLARE_PROFILE, pending.point(), 1.0, 1.0, -1.0, -1, settings.minSpeed, -1.0);
         TrailConfig.countFed();
      }

      PENDING.clear();
   }

   /**
    * 本 tick 还没被别的干扰弹占用的、最近的一条链。
    *
    * <p>一次投放是一个“分配问题”：每枚干扰弹每 tick 只报一个点，于是按顺序各取一条空闲的最近链，投放散了就
    * 自然分成几条，不会几个点挤在一条链上拉出高频锯齿。
    */
   private static long flareChain(Vec3 point, long now, java.util.Set<Long> taken) {
      long best = 0L;
      double bestDistance = Double.MAX_VALUE;
      for (Map.Entry<Long, Chain> entry : CHAINS.entrySet()) {
         if (taken.contains(entry.getKey())) {
            continue;
         }

         Chain chain = entry.getValue();
         if (chain.point == null || !FLARE_PROFILE.equals(chain.profile())) {
            continue;
         }

         long idle = now - chain.tick;
         if (idle > FLARE_LINK_TIMEOUT_TICKS) {
            continue;
         }

         double distance = chain.point.distanceToSqr(point);
         if (distance >= bestDistance) {
            continue;
         }

         // 快速下落的干扰弹一 tick 能走好几格，所以半径跟着这条链自己的步长长
         double limit = Math.max(FLARE_LINK_RADIUS, chain.step() * 2.5) * Math.max(1.0, (double)idle) * 2.0;
         if (distance > limit * limit) {
            continue;
         }

         bestDistance = distance;
         best = entry.getKey();
      }

      return best;
   }

   static int activeChains() {
      return CHAINS.size();
   }

   public static void clear() {
      CHAINS.clear();
      PENDING.clear();
      nextKey = KEY_BASE;
      statRejected = 0;
   }
}
