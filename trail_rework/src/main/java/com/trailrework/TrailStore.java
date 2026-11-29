package com.trailrework;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/** Per-projectile / per-emitter sample history plus drift bookkeeping. */
public final class TrailStore {
   private static final double MAX_CONNECTED_DISTANCE = 96.0;
   private static final double GRID_CELL = 4.0;
   private static final Map<Long, List<Vec3>> SAMPLE_GRID = new HashMap<>();
   private static final Map<Long, Trail> TRAILS = new HashMap<>();
   private static ClientLevel trackedLevel;

   private TrailStore() {
   }

   static void ensureLevel(ClientLevel level) {
      if (trackedLevel != level) {
         TRAILS.clear();
         trackedLevel = level;
      }
   }

   static void clear() {
      TRAILS.clear();
      trackedLevel = null;
   }

   static boolean push(ClientLevel level, long key, Vec3 position, TrailConfig.DriverRule rule, long now) {
      return push(level, key, position, rule.settings(), now, 1.0, 1.0, -1.0, -1, rule.settings().minSpeed, -1.0, false, -1);
   }

   /** A sample that belongs to a real projectile / emitter, so it may claim the particles around it. */
   static boolean pushIdentity(ClientLevel level, long key, Vec3 position, TrailConfig.DriverRule rule, long now, int entityId) {
      return push(level, key, position, rule.settings(), now, 1.0, 1.0, -1.0, -1, rule.settings().minSpeed, -1.0, true, entityId, 0.0F);
   }

   static boolean push(
      ClientLevel level,
      long key,
      Vec3 position,
      TrailSettings settings,
      long now,
      double widthScale,
      double alphaScale,
      double maxLength,
      int solidColor,
      double minSpeed,
      double lifetimeOverride
   ) {
      return push(
         level, key, position, settings, now, widthScale, alphaScale, maxLength, solidColor, minSpeed, lifetimeOverride, false, -1, 0.0F
      );
   }

   static boolean push(
      ClientLevel level,
      long key,
      Vec3 position,
      TrailSettings settings,
      long now,
      double widthScale,
      double alphaScale,
      double maxLength,
      int solidColor,
      double minSpeed,
      double lifetimeOverride,
      boolean identity,
      int entityId
   ) {
      return push(
         level,
         key,
         position,
         settings,
         now,
         widthScale,
         alphaScale,
         maxLength,
         solidColor,
         minSpeed,
         lifetimeOverride,
         identity,
         entityId,
         0.0F
      );
   }

   /**
    * @param phase the partial tick of the frame that captured the emitter position
    *              ({@code subLevel.renderPose(partialTick)} in Create: Flight Control). It is normally
    *              <em>not</em> zero: that mod samples its trail creators once per game tick, at whichever
    *              render frame first observes the new tick, so the sample sits anywhere in {@code [0, 1)}.
    *              Ignoring it is what drew the ribbon tip up to a whole tick in front of the emitter.
    */
   static boolean push(
      ClientLevel level,
      long key,
      Vec3 position,
      TrailSettings settings,
      long now,
      double widthScale,
      double alphaScale,
      double maxLength,
      int solidColor,
      double minSpeed,
      double lifetimeOverride,
      boolean identity,
      int entityId,
      float phase
   ) {
      return push(
         level, key, position, settings, now, widthScale, alphaScale, maxLength, solidColor, minSpeed, lifetimeOverride, identity, entityId, phase, false
      );
   }

   /**
    * @param lagOneTick 0.21.6: append this capture one tick late, so the history never runs ahead of the tip.
    *                   Only the aero / smoker generator asks for it - it is the one producer whose tip is
    *                   evaluated from {@code renderPose(partialTick)} every frame, and that pose lerps the
    *                   previous tick into this one, i.e. it lies inside the very segment the newest sample
    *                   closes. Every other producer keeps the old behaviour bit for bit.
    * @see SampleLag
    */
   static boolean push(
      ClientLevel level,
      long key,
      Vec3 position,
      TrailSettings settings,
      long now,
      double widthScale,
      double alphaScale,
      double maxLength,
      int solidColor,
      double minSpeed,
      double lifetimeOverride,
      boolean identity,
      int entityId,
      float phase,
      boolean lagOneTick
   ) {
      ensureLevel(level);
      Trail trail = TRAILS.computeIfAbsent(key, ignored -> new Trail(settings));
      trail.settings = settings;
      trail.widthScale = widthScale;
      trail.alphaScale = alphaScale;
      trail.solidColor = solidColor;
      trail.minSpeed = Math.max(0.0, minSpeed);
      trail.lifetimeOverride = lifetimeOverride;
      trail.maxLength = maxLength > 0.0 ? maxLength : settings.maxLength;
      trail.identity |= identity;
      if (entityId >= 0) {
         trail.emitterEntity = entityId;
      }

      // head bookkeeping, done before any gate so the tip can be glued to the emitter on every frame.
      // The sample carries the phase it was captured at, so its absolute render time is tick + phase.
      double previousHeadTime = trail.headPosition == null ? 0.0 : (double)trail.headTick + (double)trail.headPhase;
      Vec3 previousHead = trail.headPosition;
      float clampedPhase = Math.max(0.0F, Math.min(0.999F, phase));
      double headTime = (double)now + (double)clampedPhase;
      trail.headPosition = position;
      trail.headTick = now;
      trail.headPhase = clampedPhase;

      if (previousHead != null) {
         double dt = headTime - previousHeadTime;
         if (dt < 0.5) {
            // two samples inside one tick (a producer that pushes more than once): keep the previous motion,
            // dividing by a tiny dt would blow the velocity up
            dt = 0.0;
         }

         if (dt > 0.0) {
            Vec3 raw = position.subtract(previousHead).scale(1.0 / dt);
            trail.headRawVelocity = raw;
            double smoothing = Math.max(0.0, Math.min(1.0, TrailConfig.tipSmoothing()));
            if (trail.headSmoothVelocity == null || smoothing >= 0.999) {
               trail.headSmoothVelocity = raw;
            } else {
               // first order low pass: removes the per tick phase / speed noise without a visible lag, and the
               // newest raw step still caps how far the tip is allowed to reach (Trail.headReachVelocity)
               trail.headSmoothVelocity = trail.headSmoothVelocity.add(raw.subtract(trail.headSmoothVelocity).scale(smoothing));
            }

            trail.headVelocity = trail.headSmoothVelocity;
         }
      }

      trail.attached = true;
      trail.lastSeen = now;

      // 0.21.6: the history may only hold positions the tip has already passed. For a generator hanging on a
      // physical body the capture of THIS tick is not one of them: renderPose(partialTick) lerps the previous
      // tick into this one, so the drawn tip is still on its way towards it. Holding the capture for one tick
      // (flight control does exactly the same, `this.active.append(this.previous, ...)`) turns the head piece
      // from a backwards overlay of the last tick of travel into the smoothly growing segment at the front.
      Vec3 sample = position;
      double sampleTime = (double)now;
      if (lagOneTick) {
         trail.lagged = true;
         if (trail.lag.offer(position, headTime, now)) {
            sample = trail.lag.held();
            sampleTime = trail.lag.heldTime();
         } else if (trail.samples.isEmpty()) {
            // 0.21.7（0.21.6 的回归）：这条带子的第一次采样还是要立刻入历史。否则它有整整一个 tick 是
            // 「没有历史」的，而 TrailStore.tick 里那条清理是 `!attached && samples.isEmpty() → remove`，
            // 气动尾迹的 key 又永远不在 SEEN 里 —— 于是带子每 tick 都被建出来又删掉，永远拿不到第二个采样，
            // 尾迹整条消失。第一次先落一个点，延迟从第二次采样开始生效（下一个点跟它重合，去重直接跳过，
            // 所以实际延迟还是一 tick，只是这个 tick 里带子不会再是空的）。
            sample = position;
            sampleTime = headTime;
         } else {
            // nothing to append yet: the tip starts at the first capture and grows from the next one on
            trail.lastPushTime = now;
            trail.headLive = true;
            return true;
         }
      }

      Vec3 last = trail.lastPosition;
      double distance = last == null ? 0.0 : last.distanceTo(sample);
      // a stationary emitter would otherwise stack identical samples and break the ribbon
      if (last != null && distance < 1.0E-4) {
         trail.lastPushTime = now;
         trail.headLive = true;
         return false;
      }

      if (trail.minSpeed > 0.0) {
         // measure the real speed between two consecutive probes, not from the last accepted sample:
         // otherwise a slow mover keeps accumulating distance and eventually punches through the gate
         double probeDistance = trail.probePosition == null ? distance : trail.probePosition.distanceTo(sample);
         long probeTicks = trail.probePosition == null ? 1L : Math.max(1L, now - trail.probeTime);
         trail.probePosition = sample;
         trail.probeTime = now;
         if (probeDistance / (double)probeTicks < trail.minSpeed) {
            // below the block's minimum speed the aerodynamic trail simply does not exist
            trail.lastPosition = sample;
            trail.lastPushTime = now;
            trail.headLive = false;
            return false;
         }
      }

      if (trail.samples.isEmpty()) {
         // brand new ribbon (first sample, or the previous one has fully faded): arm the ease in and freeze
         // the fade time. Freezing matters because the per emitter fade time is looked up from the GUI, and a
         // value that changed between two ticks would rescale every sample's age -> whole ribbon flash.
         // Deliberately *not* re-armed for a gap in the stream: while the old ribbon is still visible that
         // re-arm made it collapse to its newborn thickness and grow again, the "thick/thin" cycle.
         trail.armEaseIn(now, lifetimeOverride > 0.0 ? lifetimeOverride : settings.lifetimeTicks);
      }

      boolean breakBefore = last != null && distance > MAX_CONNECTED_DISTANCE;
      trail.appendInterpolated(last, sample, sampleTime, breakBefore, key);
      trail.lastPosition = sample;
      trail.lastPushTime = now;
      trail.lastAcceptedTick = now;
      trail.headLive = true;
      return true;
   }

   /** Marks a trail as no longer emitting, so its tip retracts smoothly instead of reaching on. */
   static void markStopped(long key) {
      Trail trail = TRAILS.get(key);
      if (trail != null) {
         // 0.21.6: the capture of the last tick is still in the lag queue; a stopped generator must still end
         // its plume on the position it actually emitted from
         trail.flushPending();
         trail.headLive = false;
      }
   }

   static void tick(long now, Set<Long> seen) {
      Iterator<Trail> iterator = TRAILS.values().iterator();
      while (iterator.hasNext()) {
         Trail trail = iterator.next();
         if (seen != null && trail.attached && !seen.contains(trail.key)) {
            trail.attached = false;
         }

         trail.trim(now);
         // 0.21.7: 刚采过样的带子即便这一刻还没有采样也不算陈旧 —— 晚一 tick 入队的气动尾迹在第一个 tick
         // 里正好是这种状态（`TrailStore.tick` 可能排在这一 tick 的采样之前，也可能在之后）。
         // 真的没发生器的带子 lastSeen 会一路变老，两 tick 后照旧被收掉，不会漏。
         boolean fresh = now - trail.lastSeen <= 1L;
         if (!trail.attached && trail.samples.isEmpty() && !fresh) {
            iterator.remove();
         }
      }
   }

   static Map<Long, Trail> view() {
      return TRAILS;
   }

   /** Coarse grid of the sample positions of every trail, rebuilt once per tick for cleanup lookups. */
   static void rebuildGrid(Set<String> profiles) {
      SAMPLE_GRID.clear();
      if (profiles == null || profiles.isEmpty()) {
         return;
      }

      for (Trail trail : TRAILS.values()) {
         if (trail.settings == null || !profiles.contains(trail.settings.name)) {
            continue;
         }

         for (Sample sample : trail.samples) {
            Vec3 point = sample.position();
            long cell = cell(point.x, point.y, point.z);
            SAMPLE_GRID.computeIfAbsent(cell, ignored -> new ArrayList<>()).add(point);
         }
      }
   }

   /** True when any ribbon sample of one of those profiles is within {@code radius}. */
   static boolean hasSampleNear(double x, double y, double z, double radius) {
      if (SAMPLE_GRID.isEmpty()) {
         return false;
      }

      double limit = radius * radius;
      int cellX = (int)Math.floor(x / GRID_CELL);
      int cellY = (int)Math.floor(y / GRID_CELL);
      int cellZ = (int)Math.floor(z / GRID_CELL);
      int reach = (int)Math.max(1.0, Math.ceil(radius / GRID_CELL));
      for (int dx = -reach; dx <= reach; dx++) {
         for (int dy = -reach; dy <= reach; dy++) {
            for (int dz = -reach; dz <= reach; dz++) {
               List<Vec3> points = SAMPLE_GRID.get(cell(cellX + dx, cellY + dy, cellZ + dz));
               if (points == null) {
                  continue;
               }

               for (Vec3 point : points) {
                  if (point.distanceToSqr(x, y, z) <= limit) {
                     return true;
                  }
               }
            }
         }
      }

      return false;
   }

   /**
    * True when a ribbon sample <em>or the live head</em> is this close.
    *
    * <p>The head matters: a projectile emits its particles at its current position while the newest
    * sample still sits one tick behind, so a check that only knows the samples leaves exactly the
    * newest piece of the mod's own trail alive - that is the short second trail that kept flickering
    * right behind fast projectiles.
    */
   static boolean hasSampleOrHeadNear(double x, double y, double z, double radius) {
      if (hasSampleNear(x, y, z, radius)) {
         return true;
      }

      for (Trail trail : TRAILS.values()) {
         Vec3 head = trail.headPosition;
         if (head == null) {
            continue;
         }

         double speed = trail.headVelocity == null ? 0.0 : trail.headVelocity.length();
         double limit = radius + speed * 1.2;
         if (head.distanceToSqr(x, y, z) <= limit * limit) {
            return true;
         }
      }

      return false;
   }

   /**
    * True when a sample, or the part of the living head <em>behind</em> the emitter, is this close.
    *
    * <p>The wake restriction matters: a rocket's exhaust flame and the muzzle flash spawn at or in front
    * of the nozzle, i.e. at the head, and must not be eaten by the trail cleanup. Only what trails behind
    * the emitter is a leftover of the trail we replaced.
    */
   static boolean hasWakeNear(double x, double y, double z, double radius) {
      for (Trail trail : TRAILS.values()) {
         Vec3 head = trail.headPosition;
         if (head == null) {
            continue;
         }

         Vec3 velocity = trail.headVelocity;
         double speed = velocity == null ? 0.0 : velocity.length();
         double limit = radius + speed * 1.2;
         if (head.distanceToSqr(x, y, z) > limit * limit) {
            continue;
         }

         // close to the emitter: only what is behind it counts, so the exhaust flame survives
         if (speed < 1.0E-4) {
            return true;
         }

         Vec3 offset = new Vec3(x - head.x, y - head.y, z - head.z);
         return offset.dot(velocity) <= 0.0;
      }

      return hasSampleNear(x, y, z, radius);
   }

   private static long cell(double x, double y, double z) {
      return cell((int)Math.floor(x / GRID_CELL), (int)Math.floor(y / GRID_CELL), (int)Math.floor(z / GRID_CELL));
   }

   private static long cell(int x, int y, int z) {
      return ((long)(x & 0x1FFFFF) << 42) | ((long)(y & 0x1FFFFF) << 21) | (long)(z & 0x1FFFFF);
   }

   /**
    * Hides (never deletes) the ribbon that duplicates another ribbon of the same profile.
    *
    * <p>One missile can be drawn from two exhausts at once - the munition's own trail particle and fire
    * control's virtual exhaust - and both land a fraction of a block apart, so the player sees a single
    * ribbon printed twice. Deleting the second ribbon is what made the trail look dashed: the stream that
    * lost kept emitting and started a fresh chain, tick after tick. This sweep only sets a render flag, so
    * the hidden stream stays fed and comes straight back if the winner fades.
    *
    * <p>The pair test is deliberately narrow: the two heads must sit within {@code headRadius} blocks (two
    * exhausts of one emitter cannot be further apart than that) and at least 60% of the thin trail's
    * samples must lie on the other ribbon's polyline, which keeps a two missile salvo flying a few blocks
    * apart from ever being taken for one missile.
    *
    * @return how many ribbons are hidden after this sweep
    */
   static int hideDuplicateRibbons(double headRadius, double overlapRadius, int minSamples, List<String> exemptProfiles) {
      for (Trail trail : TRAILS.values()) {
         trail.shadowed = false;
      }

      int floor = Math.max(2, minSamples);
      List<Map.Entry<Long, Trail>> candidates = new ArrayList<>();
      for (Map.Entry<Long, Trail> entry : TRAILS.entrySet()) {
         Trail trail = entry.getValue();
         // identity ribbons belong to one named emitter each (aerodynamic generators, projectile ids): two of
         // them are always two trails, never one exhaust drawn twice
         if (trail.identity()) {
            continue;
         }

         if (trail.lastPosition != null && trail.samples.size() >= floor && !exemptProfiles.contains(trail.settings.name)) {
            candidates.add(entry);
         }
      }

      if (candidates.size() < 2) {
         return 0;
      }

      // densest first, then oldest, then lowest key: the winner never flips between frames
      candidates.sort((left, right) -> {
         int order = Integer.compare(right.getValue().samples.size(), left.getValue().samples.size());
         if (order != 0) {
            return order;
         }

         order = Long.compare(left.getValue().birthTick, right.getValue().birthTick);
         return order != 0 ? order : Long.compare(left.getKey(), right.getKey());
      });

      List<Map.Entry<Long, Trail>> kept = new ArrayList<>();
      int hidden = 0;
      for (Map.Entry<Long, Trail> candidate : candidates) {
         boolean duplicate = false;
         for (Map.Entry<Long, Trail> winner : kept) {
            if (sameProfile(winner.getValue(), candidate.getValue())
               && overlaps(winner.getValue(), candidate.getValue(), headRadius, overlapRadius)) {
               duplicate = true;
               break;
            }
         }

         if (duplicate) {
            candidate.getValue().shadowed = true;
            hidden++;
         } else {
            kept.add(candidate);
         }
      }

      return hidden;
   }

   /** Ribbons currently hidden by {@link #hideDuplicateRibbons}. */
   static int shadowedTrails() {
      int total = 0;
      for (Trail trail : TRAILS.values()) {
         if (trail.shadowed) {
            total++;
         }
      }

      return total;
   }

   private static boolean sameProfile(Trail left, Trail right) {
      return left.settings.name.equals(right.settings.name);
   }

   private static boolean overlaps(Trail winner, Trail loser, double headRadius, double overlapRadius) {
      Vec3 winnerHead = winner.lastPosition;
      Vec3 loserHead = loser.lastPosition;
      if (winnerHead == null || loserHead == null || winnerHead.distanceTo(loserHead) > headRadius) {
         return false;
      }

      int step = Math.max(1, loser.samples.size() / 12);
      int index = 0;
      int used = 0;
      int near = 0;
      for (Sample sample : loser.samples) {
         if (index++ % step != 0) {
            continue;
         }

         used++;
         if (distanceToSamples(winner, sample.position()) <= overlapRadius) {
            near++;
         }
      }

      return used > 0 && near * 100 >= used * 60;
   }

   /** Distance from {@code point} to the nearest sample of {@code trail}, subsampled for long ribbons. */
   private static double distanceToSamples(Trail trail, Vec3 point) {
      int step = Math.max(1, trail.samples.size() / 64);
      int index = 0;
      double best = Double.MAX_VALUE;
      for (Sample sample : trail.samples) {
         if (index++ % step != 0) {
            continue;
         }

         best = Math.min(best, sample.position().distanceTo(point));
      }

      return best;
   }

   public record Statistics(int trails, int samples, double nearest) {
   }

   static Statistics statistics(Vec3 origin) {
      int samples = 0;
      double nearest = -1.0;
      for (Trail trail : TRAILS.values()) {
         samples += trail.samples.size();
         Vec3 point = trail.lastPosition;
         if (point == null || origin == null) {
            continue;
         }

         double distance = point.distanceTo(origin);
         if (nearest < 0.0 || distance < nearest) {
            nearest = distance;
         }
      }

      return new Statistics(TRAILS.size(), samples, nearest);
   }

   static int liveTrails() {
      return TRAILS.size();
   }

   /**
    * 0.21.3：现在有几条带子是「尖端贴在发生器上」的（{@link Trail#attachHead} 生效中）。
    *
    * <p>为什么要在 {@code /trailrework status} 里看见它：贴附路径任何一环失败都会**静默**退回速度外推
    * （这是故意的，宁可退也不能不画），于是「高速下还是一闪一闪」既可能是没生效，也可能是别的原因。
    * 有这一行就能一眼分开。
    */
   static int gluedTrails() {
      int glued = 0;
      for (Trail trail : TRAILS.values()) {
         if (trail.headBody() != null && trail.headLive()) {
            glued++;
         }
      }

      return glued;
   }

   static int liveSamples() {
      int total = 0;
      for (Trail trail : TRAILS.values()) {
         total += trail.samples.size();
      }

      return total;
   }

   /**
    * 0.21.6：有几条带子的历史是「晚一 tick 入队」的（只有气动/拉烟发生器）。
    *
    * <p>和 {@link #gluedTrails()} 一样是为了能在游戏里分开「没生效」和「生效了但还看得出别的毛病」：
    * {@code lag} 应该等于正在拉烟的那几台发生器，{@code glued} 相等就说明「历史在尖端后面」这条也成立了。
    */
   static int laggedTrails() {
      int lagged = 0;
      for (Trail trail : TRAILS.values()) {
         if (trail.lagged()) {
            lagged++;
         }
      }

      return lagged;
   }

   /**
    * 0.21.9：「贴附中的那条气动尾迹现在拿到的透明度系数」。
    *
    * <p>方块 GUI 的 alpha 滑条（0..100% = 存储 0..255）应该 1:1 地变成这条系数（30% → 0.30）。
    * 游戏里看不出滑条有没有生效时，看这一行：拖动滑条它应该跟着变；一直是同一个数就说明没接到。
    *
    * @return 透明度系数；没有贴附中的带子时返回 -1
    */
   static double gluedAlphaScale() {
      for (Trail trail : TRAILS.values()) {
         if (trail.headBody() != null) {
            return trail.alphaScale;
         }
      }

      return -1.0;
   }

   public record Sample(Vec3 position, Vec3 driftPerTick, double createdAt, boolean breakBefore, double cumulativeDistance) {
      public Vec3 renderPosition(double now) {
         return this.position.add(this.driftPerTick.scale(Math.max(0.0, now - this.createdAt)));
      }

      Sample withBreakBefore() {
         return this.breakBefore ? this : new Sample(this.position, this.driftPerTick, this.createdAt, true, this.cumulativeDistance);
      }
   }

   /**
    * 0.21.2：把这条带子的**尖端**挂到一台发生器（客户端物理体）上。
    *
    * <p>为什么：发生器每 tick 才被采样一次，位置来自那一 tick 的位姿；靠「最新采样 + 速度外推」去补，
    * 高速时（17 格/tick）外推方向/速率任何一点误差都会被放大成肉眼可见的「一跳一跳」。
    * 飞控自己的尾迹不这么做：它每帧用 {@code body.renderPose(partialTick).transformPosition(localEmitter)}
    * 直接把尖端算在发生器上（见 {@code AerodynamicTrailMesh.build}）。这里存的就是那次变换要用的输入：
    * 物理体、体局部发射点、体局部朝向、以及沿朝向后退的距离。
    */
   static void attachHead(long key, Object subLevel, double[] local, double[] localDir, double offset) {
      Trail trail = TRAILS.get(key);
      if (trail != null) {
         trail.attachHead(subLevel, local, localDir, offset);
      }
   }

   public static final class Trail {
      private TrailSettings settings;
      private final ArrayDeque<Sample> samples = new ArrayDeque<>();
      private long sequence;
      private boolean attached;
      private long key;
      private Vec3 lastPosition;
      private long lastSeen;
      private long lastPushTime;
      private long lastAcceptedTick;
      private double widthScale = 1.0;
      private double alphaScale = 1.0;
      private double maxLength = 80.0;
      private int solidColor = -1;
      private double minSpeed;
      private Vec3 probePosition;
      private long probeTime;
      private double lifetimeOverride = -1.0;
      /** True for trails that belong to a projectile / emitter, false for particle fed chains. */
      private boolean identity;
      /** True when another ribbon of the same profile already draws this exhaust: still fed, not rendered. */
      private boolean shadowed;
      /** Live head of the emitter: position at {@code headTick + headPhase}, its motion, and whether it emits. */
      private Vec3 headPosition;
      /** Smoothed per tick motion of the head: what the tip extension uses. */
      private Vec3 headVelocity;
      /** Newest, phase corrected, unsmoothed step. Used to cap the reach, never to extend it. */
      private Vec3 headRawVelocity;
      private Vec3 headSmoothVelocity;
      private long headTick;
      /** Partial tick of the frame the head position was captured at. */
      private float headPhase;
      private boolean headLive;
      private int emitterEntity = -1;
      private long birthTick;
      /** Fade time frozen when this ribbon started, so a changing GUI value cannot rescale a live ribbon. */
      private double frozenLifetime = -1.0;
      /** Highest ease in value this ribbon has ever reached: the ribbon can only ever get thicker. */
      private double growFloor;
      /** 0.20.9: smoothed render tip and its velocity (see {@link #smoothTip}). */
      private Vec3 tipPosition;
      private Vec3 tipVelocity;
      private Vec3 tipTarget;
      private long tipNanos;
      /**
       * 0.21.2：尖端贴着的发生器（客户端物理体）+ 体局部发射点 / 朝向 / 后退距离。
       * 非空时渲染每帧用 {@code renderPose(partialTick)} 现算尖端（{@link TrailRenderer}），不再靠速度外推。
       */
      private Object headBody;
      private double[] headLocal;
      private double[] headLocalDir;
      private double headLocalOffset;
      /**
       * 0.21.6：一 tick 的采样延迟（见 {@code push(..., lagOneTick)}）。
       *
       * <p>飞控自己的那份历史就是这么入队的：反编译的
       * {@code AerodynamicTrailClientEffects.Trail.sample} 里
       * {@code this.active.append(this.previous, this.previousLight)} —— 它 append 的是**上一 tick** 的发射点，
       * 这一 tick 的点留到下一 tick 才入历史。于是历史永远只到「上一 tick 的位置」，而每帧画出来的尖端
       * （{@code renderPose(partial)}，在 lastPose 和 logicalPose 之间插值）永远落在历史**前面**，
       * 中间那一格正好是本 tick 连续长出来的那一段。
       */
      private final SampleLag lag = new SampleLag();
      /** True when the samples of this trail are appended one tick late ({@link #lag}). */
      private boolean lagged;

      Trail(TrailSettings settings) {
         this.settings = settings;
         this.maxLength = settings.maxLength;
         this.minSpeed = settings.minSpeed;
      }

      public TrailSettings settings() {
         return this.settings;
      }

      public double widthScale() {
         return this.widthScale;
      }

      public double alphaScale() {
         return this.alphaScale;
      }

      public double maxLength() {
         return this.maxLength;
      }

      /**
       * Effective fade time in ticks.
       *
       * <p>Frozen when the ribbon started: the per emitter value comes from a GUI lookup, and letting a live
       * ribbon follow it means every sample's {@code age / lifetime} ratio - and therefore the whole ribbon's
       * thickness and density - jumps the moment the lookup returns something else.
       */
      public double lifetimeTicks() {
         if (this.frozenLifetime > 0.0) {
            return this.frozenLifetime;
         }

         return this.lifetimeOverride > 0.0 ? this.lifetimeOverride : this.settings.lifetimeTicks;
      }

      /** Starts a new ribbon: arm the ease in, and freeze the fade time it will use for its whole life. */
      void armEaseIn(long now, double lifetime) {
         this.birthTick = now;
         this.frozenLifetime = lifetime > 0.0 ? lifetime : this.settings.lifetimeTicks;
         this.growFloor = 0.0;
      }

      /**
       * Whole ribbon growth, monotone by construction.
       *
       * <p>{@code settings.appear()} is a 0..1 ramp over {@code fade_in_ticks}; keeping the highest value the
       * ribbon ever reached means a clock hickup, a re-armed birth tick or a stray re-sample can never make
       * the ribbon thinner or fainter than it already was, which is what the "flashback" looked like.
       */
      public double grow(double now) {
         double value = this.settings.appear((double)now - (double)this.birthTick);
         if (value > this.growFloor) {
            this.growFloor = value;
         }

         return this.growFloor;
      }

      /** Packed 0xRRGGBB override for the whole ribbon, or -1 to use the profile gradient. */
      public int solidColor() {
         return this.solidColor;
      }

      public ArrayDeque<Sample> samples() {
         return this.samples;
      }

      /** Tick this trail (re)started emitting; the whole ribbon grows in from here. */
      public long birthTick() {
         return this.birthTick;
      }

      /** Store key of this ribbon: one emitter / one projectile is always exactly one key. */
      public long key() {
         return this.key;
      }

      public Vec3 headPosition() {
         return this.headPosition;
      }

      public Vec3 headVelocity() {
         return this.headVelocity;
      }

      public long headTick() {
         return this.headTick;
      }

      /** Partial tick the head position was captured at, so the tip can be placed on the same timeline. */
      public float headPhase() {
         return this.headPhase;
      }

      /** Absolute render time of the newest sample: {@code tick + phase}. */
      public double headTime() {
         return (double)this.headTick + (double)this.headPhase;
      }

      /**
       * Motion used to reach from the newest sample to the emitter's current position.
       *
       * <p>Never the smoothed vector alone: the newest raw step (phase corrected) caps the magnitude, so a
       * sudden deceleration can never leave the tip in front of the emitter. On acceleration the smoothed
       * vector is already the shorter one, so this only ever shortens the reach.
       */
      public Vec3 headReachVelocity() {
         Vec3 smooth = this.headVelocity;
         Vec3 raw = this.headRawVelocity;
         if (smooth == null) {
            return raw;
         }

         if (raw == null) {
            return smooth;
         }

         return raw.lengthSqr() < smooth.lengthSqr() ? raw : smooth;
      }

      public boolean headLive() {
         return this.headLive;
      }

      /**
       * 0.21.2：把尖端挂到这台发生器上（参数含义见 {@link TrailStore#attachHead}）。
       *
       * <p>只在「有物理体 + 有体局部发射点」时生效；任何一项不成立就退回原来的速度外推，不会两边都算一遍。
       */
      void attachHead(Object subLevel, double[] local, double[] localDir, double offset) {
         if (subLevel == null || local == null || local.length < 3) {
            this.headBody = null;
            return;
         }

         this.headBody = subLevel;
         this.headLocal = new double[] {local[0], local[1], local[2]};
         this.headLocalDir = localDir != null && localDir.length >= 3
            ? new double[] {localDir[0], localDir[1], localDir[2]}
            : null;
         // 0.21.10：负数 = 沿航向往前（拉烟器用 -1），所以这里不能再钳到 0
         this.headLocalOffset = Math.max(-32.0, Math.min(32.0, offset));
      }

      /** 尖端挂着的发生器；null = 这条带子不挂物理体（导弹 / 火箭 / 粒子链）。 */
      public Object headBody() {
         return this.headBody;
      }

      /** 体局部发射点（块面中心，不含量程偏移）。 */
      public double[] headLocal() {
         return this.headLocal;
      }

      /** 体局部航向（单位向量），沿它后退 {@link #headLocalOffset()} 格就是尖端。 */
      public double[] headLocalDir() {
         return this.headLocalDir;
      }

      public double headLocalOffset() {
         return this.headLocalOffset;
      }

      /**
       * 0.20.9: the tip the renderer actually draws, following {@code target} as a critically damped spring.
       *
       * <p>An aerodynamic generator is sampled once per client tick, and the pose that sample is taken from only
       * advances at the body's own rate, so the raw target lands in jumps - the tip then reads as a blinking point
       * instead of a tip glued to the generator. Feeding the spring with the target's own velocity as well means a
       * constant motion is followed with NO lag at all (the spring's error is zero once it matches), while a jump is
       * spread over about one time constant and settles without overshoot.
       *
       * @param target world position the tip should reach
       * @param tau    time constant in seconds (0 = follow the target exactly, the old behaviour)
       * @param nanos  frame time (System.nanoTime)
       */
      public Vec3 smoothTip(Vec3 target, Vec3 feedVelocity, double tau, long nanos) {
         if (target == null) {
            return this.tipPosition;
         }

         if (tau <= 0.0) {
            this.tipPosition = target;
            this.tipVelocity = feedVelocity == null ? Vec3.ZERO : feedVelocity;
            this.tipNanos = nanos;
            return target;
         }

         if (this.tipPosition == null) {
            this.tipPosition = target;
            this.tipVelocity = feedVelocity == null ? Vec3.ZERO : feedVelocity;
            this.tipNanos = nanos;
            return target;
         }

         double dt = (double)(nanos - this.tipNanos) / 1.0E9;
         this.tipNanos = nanos;
         if (dt <= 0.0) {
            return this.tipPosition;
         }

         dt = Math.min(dt, 0.1);
         Vec3 feed = feedVelocity == null ? Vec3.ZERO : feedVelocity;
         if (feed.lengthSqr() > 256.0 * 256.0) {
            feed = feed.normalize().scale(256.0);
         }

         // critically damped follower, fed with the emitter's own velocity so a constant motion has NO lag:
         // the spring term only has to absorb what the feed cannot predict (a jump, a reversal, a cut)
         double omega = 2.0 / Math.max(0.01, tau);
         // sub-step so one long frame cannot blow the spring up (omega * h stays small)
         int steps = (int)Math.ceil(omega * dt / 0.2);
         steps = Math.max(1, Math.min(8, steps));
         double h = dt / (double)steps;
         Vec3 position = this.tipPosition;
         Vec3 velocity = this.tipVelocity;
         for (int step = 0; step < steps; step++) {
            Vec3 accel = target.subtract(position).scale(omega * omega)
               .add(feed.subtract(velocity).scale(2.0 * omega));
            velocity = velocity.add(accel.scale(h));
            position = position.add(velocity.scale(h));
         }

         this.tipVelocity = velocity;
         Vec3 next = position;
         if (next.distanceToSqr(target) > 65536.0) {
            // a cut or a teleport: do not drag the smoke across the map
            next = target;
            this.tipVelocity = feed;
         }

         this.tipPosition = next;
         return next;
      }
      public boolean identity() {
         return this.identity;
      }

      /**
       * Hidden by {@link TrailStore#hideDuplicateRibbons}: another ribbon of the same profile draws this
       * exhaust. The trail keeps being fed and keeps its samples, it is only not rendered.
       */
      public boolean shadowed() {
         return this.shadowed;
      }

      /** The live projectile this trail belongs to, or null for block emitters and particle chains. */
      public Entity emitter() {
         if (this.emitterEntity < 0) {
            return null;
         }

         ClientLevel level = Minecraft.getInstance().level;
         return level == null ? null : level.getEntity(this.emitterEntity);
      }

      public void detach() {
         this.attached = false;
         // 0.21.2: 发生器不再产烟时立刻松手，尖端回退到「速度外推 + 收尖」那条老路径
         this.headBody = null;
         // 0.21.6: 那一 tick 还没入历史的点也不要了，否则复活时会先补一段旧烟
         this.lag.clear();
      }

      /** 0.21.6: 这条带子的采样是不是比发射点晚一 tick 入历史（只有气动/拉烟发生器是）。 */
      public boolean lagged() {
         return this.lagged;
      }

      /**
       * 0.21.6: appends the point that was held back one tick, so a stopped generator still ends on its last
       * emitted position instead of one tick short of it.
       */
      void flushPending() {
         Vec3 pending = this.lag.take();
         if (pending == null) {
            return;
         }

         Vec3 last = this.lastPosition;
         if (last != null && last.distanceTo(pending) < 1.0E-4) {
            return;
         }

         boolean breakBefore = last != null && last.distanceTo(pending) > MAX_CONNECTED_DISTANCE;
         this.appendInterpolated(last, pending, this.lag.heldTime(), breakBefore, this.key);
         this.lastPosition = pending;
      }

      /** Appends the new sample, filling the segment with extra points so fast movers stay continuous. */
      void appendInterpolated(Vec3 previous, Vec3 position, double createdAt, boolean breakBefore, long key) {
         if (!breakBefore && previous != null && this.settings.interpolationStep > 0.0 && this.settings.interpolationMax > 0) {
            double distance = previous.distanceTo(position);
            int count = (int)Math.ceil(distance / this.settings.interpolationStep);
            if (count > 1) {
               int capped = Math.min(count - 1, this.settings.interpolationMax);
               double previousTime = this.samples.isEmpty() ? createdAt - 1.0 : this.samples.peekLast().createdAt();
               for (int index = 1; index <= capped; index++) {
                  double t = (double)index / (double)(capped + 1);
                  Vec3 point = previous.add(position.subtract(previous).scale(t));
                  this.append(point, previousTime + (createdAt - previousTime) * t, false, key);
               }
            }
         }

         this.append(position, createdAt, breakBefore, key);
      }

      void append(Vec3 position, double createdAt, boolean breakBefore, long key) {
         this.key = key;
         long seed = key * 31L + this.sequence++;
         double angle = hashUnit(seed) * Math.PI * 2.0;
         double horizontalSpeed = this.settings.driftHorizontalMin
            + hashUnit(seed ^ -3335678366873096957L) * (this.settings.driftHorizontalMax - this.settings.driftHorizontalMin);
         Vec3 drift = new Vec3(
            Math.cos(angle) * horizontalSpeed,
            this.settings.driftVerticalMin
               + hashUnit(seed ^ -7723592293110705685L) * (this.settings.driftVerticalMax - this.settings.driftVerticalMin),
            Math.sin(angle) * horizontalSpeed
         );

         Sample previous = this.samples.peekLast();
         double cumulative = previous == null || breakBefore
            ? 0.0
            : previous.cumulativeDistance() + previous.position().distanceTo(position);
         this.samples.addLast(new Sample(position, drift, createdAt, breakBefore, cumulative));

         while (this.samples.size() > Math.max(2, this.settings.maxSamples)) {
            this.samples.removeFirst();
         }
      }

      void trim(double now) {
         while (!this.samples.isEmpty() && now - this.samples.peekFirst().createdAt() > this.lifetimeTicks()) {
            this.samples.removeFirst();
            if (!this.samples.isEmpty()) {
               Sample first = this.samples.removeFirst();
               this.samples.addFirst(first.withBreakBefore());
            }
         }

         if (this.samples.isEmpty()) {
            // the ribbon is gone: the next sample starts a fresh one (ease in + fresh fade time)
            this.growFloor = 0.0;
            this.frozenLifetime = -1.0;
         }

         if (this.settings.extent == TrailSettings.Extent.LENGTH && this.samples.size() > 2) {
            Sample newest = this.samples.peekLast();
            while (this.samples.size() > 2) {
               Sample first = this.samples.peekFirst();
               if (newest == null || newest.cumulativeDistance() - first.cumulativeDistance() <= this.maxLength) {
                  break;
               }

               this.samples.removeFirst();
            }
         }
      }
   }

   /**
    * 0.21.6: one tick of delay between the emitter capture and the history.
    *
    * <p>The generator is sampled once per tick, at {@code logicalPose()} of that tick, while the drawn tip is
    * {@code renderPose(partialTick)} - a lerp from the <b>previous</b> tick into the current one. Appending the
    * current capture immediately therefore puts the newest sample up to a whole tick of travel <em>in front</em>
    * of the drawn tip, and the head segment has to run backwards over ground the ribbon already covers. Its
    * length is one tick of travel, so it grows with speed and the tip seems to be thrown forward and back once
    * per tick.
    *
    * <p>Holding every capture for one tick - exactly what the flight control mod does with
    * {@code this.active.append(this.previous, ...)} - keeps the history strictly behind the tip: the head then
    * extends <em>forward</em> from the newest sample and the piece between the two is the smoothly growing
    * segment the eye follows.
    */
   static final class SampleLag {
      /** A gap larger than this means the trail was not being fed: the held point is stale and is dropped. */
      static final long MAX_GAP = 2L;
      private Vec3 point;
      private double time;
      private long tick = Long.MIN_VALUE;
      private Vec3 held;
      private double heldTime;

      /**
       * Takes this tick's capture and hands the previous one over.
       *
       * @return true when {@link #held()} is the capture of the previous tick and may be appended now
       */
      boolean offer(Vec3 position, double positionTime, long now) {
         Vec3 previous = this.point;
         double previousTime = this.time;
         long previousTick = this.tick;
         this.point = position;
         this.time = positionTime;
         this.tick = now;
         this.held = previous;
         this.heldTime = previousTime;
         return previous != null && now - previousTick <= MAX_GAP;
      }

      /** The capture {@link #offer} handed over, or null. */
      Vec3 held() {
         return this.held;
      }

      /** Creation time of {@link #held()} / of the last {@link #take()}. */
      double heldTime() {
         return this.heldTime;
      }

      /** Hands the still pending capture over (used when the generator stops). */
      Vec3 take() {
         Vec3 pending = this.point;
         this.held = pending;
         this.heldTime = this.time;
         this.point = null;
         this.time = 0.0;
         this.tick = Long.MIN_VALUE;
         return pending;
      }

      void clear() {
         this.point = null;
         this.held = null;
         this.heldTime = 0.0;
         this.tick = Long.MIN_VALUE;
      }
   }

   static double hashUnit(long value) {
      long mixed = value ^ value >>> 33;
      mixed *= -49064778989728563L;
      mixed ^= mixed >>> 33;
      mixed *= -4265267296055464877L;
      mixed ^= mixed >>> 33;
      return (mixed >>> 11 & 9007199254740991L) * 1.110223E-16F;
   }
}
