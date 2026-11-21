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

      Vec3 last = trail.lastPosition;
      double distance = last == null ? 0.0 : last.distanceTo(position);
      // a stationary emitter would otherwise stack identical samples and break the ribbon
      if (last != null && distance < 1.0E-4) {
         trail.lastPushTime = now;
         trail.headLive = true;
         return false;
      }

      if (trail.minSpeed > 0.0) {
         // measure the real speed between two consecutive probes, not from the last accepted sample:
         // otherwise a slow mover keeps accumulating distance and eventually punches through the gate
         double probeDistance = trail.probePosition == null ? distance : trail.probePosition.distanceTo(position);
         long probeTicks = trail.probePosition == null ? 1L : Math.max(1L, now - trail.probeTime);
         trail.probePosition = position;
         trail.probeTime = now;
         if (probeDistance / (double)probeTicks < trail.minSpeed) {
            // below the block's minimum speed the aerodynamic trail simply does not exist
            trail.lastPosition = position;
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
      trail.appendInterpolated(last, position, (double)now, breakBefore, key);
      trail.lastPosition = position;
      trail.lastPushTime = now;
      trail.lastAcceptedTick = now;
      trail.headLive = true;
      return true;
   }

   /** Marks a trail as no longer emitting, so its tip retracts smoothly instead of reaching on. */
   static void markStopped(long key) {
      Trail trail = TRAILS.get(key);
      if (trail != null) {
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
         if (!trail.attached && trail.samples.isEmpty()) {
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

   static int liveSamples() {
      int total = 0;
      for (Trail trail : TRAILS.values()) {
         total += trail.samples.size();
      }

      return total;
   }

   public record Sample(Vec3 position, Vec3 driftPerTick, double createdAt, boolean breakBefore, double cumulativeDistance) {
      public Vec3 renderPosition(double now) {
         return this.position.add(this.driftPerTick.scale(Math.max(0.0, now - this.createdAt)));
      }

      Sample withBreakBefore() {
         return this.breakBefore ? this : new Sample(this.position, this.driftPerTick, this.createdAt, true, this.cumulativeDistance);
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

   static double hashUnit(long value) {
      long mixed = value ^ value >>> 33;
      mixed *= -49064778989728563L;
      mixed ^= mixed >>> 33;
      mixed *= -4265267296055464877L;
      mixed ^= mixed >>> 33;
      return (mixed >>> 11 & 9007199254740991L) * 1.110223E-16F;
   }
}
