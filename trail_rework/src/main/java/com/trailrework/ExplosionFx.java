package com.trailrework;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.RandomSource;

/**
 * Replaces a munition blast with Create Big Cannons' shell explosion look, sized to the real blast.
 *
 * <p>Two sources feed this:
 * <ul>
 *   <li>the vanilla {@code Explosion} the client receives for a detonation - this carries the final
 *       power, which is what mods such as mianbao-performance rewrite per missile, so the fireball and
 *       smoke cloud end up as wide as the actual damage radius;</li>
 *   <li>the munition's own explosion particles, for bursts that never build a vanilla explosion.</li>
 * </ul>
 *
 * <p>CBC's particles are addressed reflectively so this mod has no compile time dependency on it, and
 * spawning is deferred to the client tick so we never re-enter the particle filter we are inside of.
 */
public final class ExplosionFx {
   private static final List<Blast> QUEUED = new ArrayList<>();
   private static final List<Blast> RECENT = new ArrayList<>();
   private static final List<double[]> SUPPRESS = new ArrayList<>();
   /** Live streams of lone explosion markers: {@code x, y, z, hint, lastTick}. */
   private static final List<double[]> LONE = new ArrayList<>();
   private static final int RECENT_TICKS = 40;
   private static final int SUPPRESS_TICKS = 6;
   /** How long a lone marker waits for a follow-up before it is treated as a detonation. */
   private static final int LONE_HOLD_TICKS = 6;
   /** Two lone markers this close belong to the same stream (one projectile's markers or its blast). */
   private static final double LONE_LINK_RADIUS = 96.0;
   private static Burst burst;
   private static Constructor<?> cloudCtor;
   private static Constructor<?> smokeCtor;
   private static boolean looked;
   private static int statLoneMarkers;
   private static int statRemoteBlasts;

   private ExplosionFx() {
   }

   /** Detonation with a known power (from the vanilla {@code Explosion} the client just received). */
   public static void vanillaBlast(double x, double y, double z, float power, double radius) {
      queue(x, y, z, power, radius, power * Math.max(0.5, TrailConfig.explosion().blastSpread));
   }

   /** A munition explosion particle: gather the whole burst and size it once it stops growing. */
   public static void burst(String particleId, double x, double y, double z) {
      long tick = now();
      if (burst == null || tick - burst.lastTick > 1L || !burst.near(x, y, z)) {
         flushBurst();
         burst = new Burst(x, y, z, tick);
      }

      burst.add(x, y, z, tick, TrailConfig.explosionHint(particleId));
   }

   /** Armed right before the vanilla explosion spawns its own white flash, so only that is hidden. */
   public static void armVanillaSuppression(double x, double y, double z) {
      TrailConfig.ExplosionSettings settings = TrailConfig.explosion();
      if (settings == null || !settings.suppressVanilla) {
         return;
      }

      long tick = now();
      SUPPRESS.removeIf(token -> tick - (long)token[3] > SUPPRESS_TICKS);
      if (SUPPRESS.size() < 64) {
         SUPPRESS.add(new double[]{x, y, z, (double)tick});
      }
   }

   /** True when this particle is the vanilla flash of a blast we already re-drew. */
   public static boolean consumeVanillaSuppression(ParticleType<?> type, double x, double y, double z) {
      if (SUPPRESS.isEmpty() || type != ParticleTypes.EXPLOSION && type != ParticleTypes.EXPLOSION_EMITTER) {
         return false;
      }

      long tick = now();
      SUPPRESS.removeIf(token -> tick - (long)token[3] > SUPPRESS_TICKS);
      for (Iterator<double[]> it = SUPPRESS.iterator(); it.hasNext();) {
         double[] token = it.next();
         double dx = token[0] - x;
         double dy = token[1] - y;
         double dz = token[2] - z;
         if (dx * dx + dy * dy + dz * dz <= 1.0) {
            it.remove();
            return true;
         }
      }

      return false;
   }

   public static void clear() {
      QUEUED.clear();
      RECENT.clear();
      SUPPRESS.clear();
      LONE.clear();
      burst = null;
   }

   public static void tick() {
      flushBurst();
      flushLone();
      if (QUEUED.isEmpty()) {
         return;
      }

      ClientLevel level = Minecraft.getInstance().level;
      if (level == null) {
         QUEUED.clear();
         return;
      }

      TrailConfig.ExplosionSettings settings = TrailConfig.explosion();
      if (settings == null || !settings.enabled) {
         QUEUED.clear();
         return;
      }

      resolve();
      if (cloudCtor == null && smokeCtor == null) {
         QUEUED.clear();
         return;
      }

      long tick = now();
      while (!QUEUED.isEmpty()) {
         Blast blast = QUEUED.remove(0);
         blast.tick = tick;
         RECENT.add(blast);
         spawn(level, blast, settings);
      }

      RECENT.removeIf(blast -> tick - blast.tick > RECENT_TICKS);
   }

   // ------------------------------------------------------------------
   // queueing / merging
   // ------------------------------------------------------------------

   private static void queue(double x, double y, double z, double power, double radius, double realRadius) {
      long tick = now();
      RECENT.removeIf(blast -> tick - blast.tick > RECENT_TICKS);

      for (Blast queued : QUEUED) {
         if (near(queued, x, y, z, Math.max(3.0, queued.realRadius * 0.5))) {
            queued.radius = Math.max(queued.radius, radius);
            queued.power = Math.max(queued.power, power);
            queued.realRadius = Math.max(queued.realRadius, realRadius);
            return;
         }
      }

      for (Blast drawn : RECENT) {
         // the burst that belongs to a blast we already drew must not spawn a second fireball
         if (near(drawn, x, y, z, Math.max(4.0, drawn.realRadius * 0.9))) {
            return;
         }
      }

      if (QUEUED.size() < 32) {
         Blast blast = new Blast(x, y, z, power, radius);
         blast.realRadius = realRadius;
         blast.tick = tick;
         QUEUED.add(blast);
      }
   }

   private static boolean near(Blast blast, double x, double y, double z, double radius) {
      double dx = blast.x - x;
      double dy = blast.y - y;
      double dz = blast.z - z;
      return dx * dx + dy * dy + dz * dz <= radius * radius;
   }

   private static void flushBurst() {
      if (burst == null) {
         return;
      }

      long tick = now();
      if (tick - burst.lastTick <= 1L && burst.count > 0) {
         return;
      }

      Burst finished = burst;
      burst = null;
      TrailConfig.ExplosionSettings settings = TrailConfig.explosion();
      if (settings == null || !settings.enabled) {
         return;
      }

      // A real detonation sends its whole particle burst inside one tick. A trail marker (some missiles
      // spawn explosion particles along their flight path) arrives one per tick, and must not turn into a
      // chain of explosions.
      if (finished.firstTick != finished.lastTick) {
         return;
      }

      if (!isDetonation(finished.count, finished.hint, settings.minBurstParticles, settings.singleParticleBlasts)) {
         return;
      }

      if (finished.count < settings.minBurstParticles) {
         // exactly one particle: this is either a whole detonation that the munition sends as a single
         // force-sent particle (that packet ignores distance, which is what makes it the only thing a
         // client far beyond the 64 block vanilla explosion packet ever sees), or the per tick trail
         // marker of a live projectile. Wait a few ticks: a marker is followed by another one, a
         // detonation is not.
         offerLone(finished.x, finished.y, finished.z, finished.hint);
         return;
      }

      // three sources for the size, strongest wins: the particle cloud's own spread, the configured
      // per id hint (a small munition that should still throw a big cloud) and the configured floor
      double extent = finished.extent();
      double spread = Math.max(0.5, settings.blastSpread);
      double real = extent * 0.5 * spread;
      double power = Math.max(extent * 0.5, Math.max(finished.hint, settings.minPower));
      double radius = Math.min(settings.maxRadius, Math.max(settings.minVisualRadius, power * spread));
      queue(finished.x, finished.y, finished.z, power, radius, real);
   }

   /**
    * Whether a finished burst is a detonation worth drawing.
    *
    * <p>Pure so it can be checked without a client: a single particle only counts when it carries a
    * per-id detonation hint (that is the "sent with force=true from far away" case) and the feature is on.
    */
   static boolean isDetonation(int count, double hint, int minParticles, boolean singleParticleBlasts) {
      if (count <= 0) {
         return false;
      }

      return count >= minParticles || singleParticleBlasts && hint > 0.0;
   }

   /** Index of the stream this marker continues, or {@code -1} when it starts a new one. */
   static int streamIndex(List<double[]> streams, double x, double y, double z, double radius) {
      double limit = radius * radius;
      for (int index = 0; index < streams.size(); index++) {
         double[] stream = streams.get(index);
         double dx = stream[0] - x;
         double dy = stream[1] - y;
         double dz = stream[2] - z;
         if (dx * dx + dy * dy + dz * dz <= limit) {
            return index;
         }
      }

      return -1;
   }

   private static void offerLone(double x, double y, double z, double hint) {
      long tick = now();
      int index = streamIndex(LONE, x, y, z, LONE_LINK_RADIUS);
      if (index >= 0) {
         // another marker of the same stream: this one was a trail marker, not a blast
         double[] stream = LONE.get(index);
         stream[0] = x;
         stream[1] = y;
         stream[2] = z;
         stream[3] = Math.max(stream[3], hint);
         stream[4] = (double)tick;
         statLoneMarkers++;
         return;
      }

      if (LONE.size() >= 32) {
         LONE.remove(0);
      }

      LONE.add(new double[]{x, y, z, hint, (double)tick});
   }

   /** Draws the last marker of every stream that has gone quiet: that silence is the detonation. */
   private static void flushLone() {
      if (LONE.isEmpty()) {
         return;
      }

      TrailConfig.ExplosionSettings settings = TrailConfig.explosion();
      if (settings == null || !settings.enabled) {
         LONE.clear();
         return;
      }

      long tick = now();
      for (Iterator<double[]> it = LONE.iterator(); it.hasNext();) {
         double[] stream = it.next();
         long idle = tick - (long)stream[4];
         if (idle < LONE_HOLD_TICKS) {
            continue;
         }

         it.remove();
         if (idle > LONE_HOLD_TICKS + 60L) {
            continue;
         }

         double hint = stream[3];
         double spread = Math.max(0.5, settings.blastSpread);
         double power = Math.max(hint, settings.minPower);
         double radius = Math.min(settings.maxRadius, Math.max(settings.minVisualRadius, power * spread));
         queue(stream[0], stream[1], stream[2], power, radius, hint * 0.5 * spread);
         statRemoteBlasts++;
      }
   }

   private static long now() {
      ClientLevel level = Minecraft.getInstance().level;
      return level == null ? 0L : level.getGameTime();
   }

   // ------------------------------------------------------------------
   // spawning
   // ------------------------------------------------------------------

   private static void spawn(ClientLevel level, Blast blast, TrailConfig.ExplosionSettings settings) {
      try {
         double radius = Math.max(1.0, Math.min(settings.maxRadius, blast.radius));
         int puffs = (int)Math.round(Math.max(8.0, Math.min(96.0, radius * settings.puffDensity)));
         float puffScale = (float)Math.max(2.0, Math.min(600.0, radius * settings.puffScale));
         RandomSource random = level.random;

         // TaoV's rocket explosion is a CBC shell blast, and CBC's cloud particle itself spawns dozens of
         // differently sized smoke puffs. One cloud alone reads as a single small ball, so seed a handful
         // of them at different sizes and offsets: that is the "many clouds of different size" look.
         if (cloudCtor != null) {
            float core = (float)Math.max(1.5, Math.min(240.0, radius * settings.coreScale));
            int clouds = (int)Math.round(
               Math.max(2.0, Math.min(settings.cloudsMax, settings.cloudsBase + radius / settings.cloudSpacing))
            );
            double spread = radius * 0.42;
            for (int index = 0; index < clouds; index++) {
               float power = (float)(core * (0.35 + 1.05 * random.nextDouble()));
               double offsetX = (random.nextDouble() * 2.0 - 1.0) * spread;
               double offsetY = (random.nextDouble() * 2.0 - 1.0) * spread * 0.55;
               double offsetZ = (random.nextDouble() * 2.0 - 1.0) * spread;
               Object data = cloudCtor.newInstance(power, false);
               // always visible: beyond visual range the vanilla addParticle overload drops particles
               // more than 1024 blocks from the camera, which would clip the cloud
               level.addAlwaysVisibleParticle(
                  (ParticleOptions)data,
                  true,
                  blast.x + offsetX,
                  blast.y + Math.max(0.5, radius * 0.12) + offsetY,
                  blast.z + offsetZ,
                  0.0,
                  Math.max(0.0, radius * 0.02),
                  0.0
               );
            }
         }

         if (smokeCtor == null) {
            return;
         }

         for (int index = 0; index < puffs; index++) {
            double up = random.nextDouble() * 2.0 - 1.0;
            double angle = random.nextDouble() * Math.PI * 2.0;
            double ring = Math.sqrt(Math.max(0.0, 1.0 - up * up));
            double distance = radius * Math.cbrt(random.nextDouble());
            double px = blast.x + Math.cos(angle) * ring * distance;
            double py = blast.y + up * distance;
            double pz = blast.z + Math.sin(angle) * ring * distance;
            double drift = 0.02 * settings.puffDrift;
            int lifetime = (int)(settings.puffLifetime * (0.7 + 0.6 * random.nextDouble()));
            Object data = smokeCtor.newInstance(lifetime, puffScale * (float)(0.55 + 0.9 * random.nextDouble()));
            level.addAlwaysVisibleParticle(
               (ParticleOptions)data,
               true,
               px,
               py,
               pz,
               (px - blast.x) * drift,
               (py - blast.y) * drift + 0.05,
               (pz - blast.z) * drift
            );
         }
      } catch (Throwable ignored) {
      }
   }

   /** CBC ships these as {@code (float power, boolean isPlume)} and {@code (int lifetime, float scale)}. */
   private static void resolve() {
      if (looked) {
         return;
      }

      looked = true;
      try {
         Class<?> cloud = Class.forName("rbasamoyai.createbigcannons.effects.particles.explosions.ShellExplosionCloudParticleData");
         cloudCtor = cloud.getConstructor(float.class, boolean.class);
      } catch (Throwable ignored) {
         cloudCtor = null;
      }

      try {
         Class<?> smoke = Class.forName("rbasamoyai.createbigcannons.effects.particles.smoke.ShellExplosionSmokeParticleData");
         smokeCtor = smoke.getConstructor(int.class, float.class);
      } catch (Throwable ignored) {
         smokeCtor = null;
      }

      TrailRework.LOGGER.info(
         "[trail_rework] explosion fx: cloud={} smoke={}", cloudCtor != null ? "yes" : "no", smokeCtor != null ? "yes" : "no"
      );
   }

   static List<String> describe() {
      List<String> out = new ArrayList<>();
      out.add("queued=" + QUEUED.size() + " recent=" + RECENT.size() + " burst=" + (burst != null ? burst.count : 0));
      out.add("lone=" + LONE.size() + " markers=" + statLoneMarkers + " remote=" + statRemoteBlasts);
      return out;
   }

   private static final class Blast {
      final double x;
      final double y;
      final double z;
      double radius;
      double power;
      /** Radius the blast would have had without the visual floor: used to keep salvos apart. */
      double realRadius;
      long tick;

      Blast(double x, double y, double z, double power, double radius) {
         this.x = x;
         this.y = y;
         this.z = z;
         this.power = power;
         this.radius = radius;
         this.realRadius = radius;
      }
   }

   /** Explosion particles of one burst, accumulated so the cloud can be sized from its real spread. */
   private static final class Burst {
      final double x;
      final double y;
      final double z;
      double minX;
      double maxX;
      double minY;
      double maxY;
      double minZ;
      double maxZ;
      long firstTick;
      long lastTick;
      int count;
      double hint = -1.0;

      Burst(double x, double y, double z, long tick) {
         this.x = x;
         this.y = y;
         this.z = z;
         this.minX = this.maxX = x;
         this.minY = this.maxY = y;
         this.minZ = this.maxZ = z;
         this.firstTick = tick;
         this.lastTick = tick;
      }

      boolean near(double px, double py, double pz) {
         double limit = Math.max(8.0, this.extent());
         double dx = px - this.x;
         double dy = py - this.y;
         double dz = pz - this.z;
         return dx * dx + dy * dy + dz * dz <= limit * limit;
      }

      void add(double px, double py, double pz, long tick, double hint) {
         this.minX = Math.min(this.minX, px);
         this.maxX = Math.max(this.maxX, px);
         this.minY = Math.min(this.minY, py);
         this.maxY = Math.max(this.maxY, py);
         this.minZ = Math.min(this.minZ, pz);
         this.maxZ = Math.max(this.maxZ, pz);
         this.lastTick = tick;
         this.hint = Math.max(this.hint, hint);
         this.count++;
      }

      double extent() {
         double dx = this.maxX - this.minX;
         double dy = this.maxY - this.minY;
         double dz = this.maxZ - this.minZ;
         return Math.sqrt(dx * dx + dy * dy + dz * dz);
      }
   }
}
