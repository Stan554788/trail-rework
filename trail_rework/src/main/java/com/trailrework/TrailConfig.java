package com.trailrework;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.neoforged.fml.loading.FMLPaths;

/** Loads {@code config/trail_rework.json} and keeps it hot reloadable. */
public final class TrailConfig {
   private static final Map<String, TrailSettings> PROFILES = new LinkedHashMap<>();
   private static final Map<EntityType<?>, DriverRule> BY_TYPE = new HashMap<>();
   private static final List<DriverRule> RULES = new ArrayList<>();
   private static final Set<ParticleType<?>> SUPPRESSED_TYPES = new HashSet<>();
   private static final Set<ParticleType<?>> EXPLOSION_TYPES = new HashSet<>();
   private static final Map<ParticleType<?>, String> PARTICLE_SOURCES = new LinkedHashMap<>();
   /** Particles that feed a ribbon but are NOT removed (flare sparkle keeps its own particles). */
   private static final Map<ParticleType<?>, String> TAP_SOURCES = new LinkedHashMap<>();
   /**
    * Id patterns (glob) that classify a particle as one of a munition's own trail particles.
    *
    * <p>The same mods ship dozens of coloured trail particle variants ({@code newtrailsmokered},
    * {@code ...blue}, ...) and they pick one at runtime, so a fixed id list always misses some of them
    * and the missed ones keep drawing their own second trail next to our ribbon.
    */
   private static final List<String> TRAIL_SOURCE_PATTERNS = new ArrayList<>();
   /** Same idea for explosion particles. */
   private static final List<String> EXPLOSION_PATTERNS = new ArrayList<>();
   /** Per type cache of the pattern classification: "" means "no pattern matched". */
   private static final Map<ParticleType<?>, String> PATTERN_CACHE = new HashMap<>();
   /** Particles we spawn ourselves for the replacement blast: never cleaned up next to a ribbon. */
   private static final Set<ParticleType<?>> PROTECTED_TYPES = new HashSet<>();
   /** Optional per particle id visual power, so a small munition blast can still throw a big cloud. */
   private static final Map<String, Double> EXPLOSION_HINTS = new LinkedHashMap<>();
   private static final Set<String> SUPPRESSION_EXEMPT = new HashSet<>();
   /** Vanilla particles hidden only right next to a flare ribbon (vanilla fire is used all over the world). */
   private static final Set<ParticleType<?>> FLARE_HIDDEN = new HashSet<>();
   private static double flareHideRadius = 3.0;
   /** {@code debug} only: how many times each particle id slipped through, so leftovers can be identified. */
   private static final Map<String, int[]> PARTICLE_LOG = new HashMap<>();
   private static final Map<Long, Integer> AERO_LIFETIME = new HashMap<>();
   private static Path aeroPath;

   private static double suppressionRadius = 96.0;
   /** Everything that spawns this close to one of our ribbons is a leftover of the mod's own trail. */
   private static double cleanupRadius = 2.5;
   /** Known munition smoke ids are removed wherever they appear, even after their ribbon already faded. */
   private static boolean suppressAlways = true;
   /** Last sample position / tick of every aerodynamic emitter, mirroring the original speed gate. */
   private static final Map<Long, double[]> AERO_PROBE = new HashMap<>();
   /** Emitters that are currently "fast enough", so the gate cannot flicker at the threshold. */
   private static final Map<Long, Boolean> AERO_ACTIVE = new HashMap<>();
   /** Last direction of travel of every aerodynamic emitter, unit vector in world units (blocks). */
   private static final Map<Long, net.minecraft.world.phys.Vec3> AERO_DIRECTION = new HashMap<>();
   /** Filtered speed of the last aerodynamic sample, for {@code /trailrework status}. */
   private static double aeroLastSpeed = -1.0;
   /** Smoothing of the head motion used to glue a ribbon tip to its emitter (1 = none). */
   private static double tipSmoothing = 0.35;
   /** How much of the estimated travel a tip may reach; below 1.0 so it can never run ahead. */
   private static double tipReachScale = 0.98;
   /** Ticks a tip takes to retract to the last sample once its emitter stops. */
   private static double tipRetractTicks = 2.0;
   private static final Set<String> CLEANUP_PROFILES = new HashSet<>();
   private static AeroSettings aero = new AeroSettings();
   private static TaovSettings taov = new TaovSettings();
   private static ExplosionSettings explosion = new ExplosionSettings();
   private static ParticleTrailSettings particleTrails = new ParticleTrailSettings();
   private static VirtualTrailSettings virtualTrail = new VirtualTrailSettings();
   private static OneRibbonSettings oneRibbon = new OneRibbonSettings();
   private static FlareGlowSettings flareGlow = new FlareGlowSettings();
   private static SonicBoomSettings sonicBoom = new SonicBoomSettings();
   private static boolean debug;
   private static boolean debugDemo;
   /**
    * 尾迹用自己的 core shader 画（{@link TrailShaders}），而不是 vanilla 的 {@code position_color}。
    *
    * <p>这是光影兼容的关键开关：用 {@code position_color} 时 Iris 会把尾迹塞进光影包的
    * {@code gbuffers_basic}（不透明通道），透明度和烟雾感会被那个通道吃掉。改成自己的 shader 就不会被替换。
    * 只在 {@code SmokeRenderType} 第一次构造时读一次，所以改这个键要**重启游戏**（不像其它键存盘即生效）。
    */
   private static boolean ownSmokeShader = true;
   private static Path path;
   private static long stamp = Long.MIN_VALUE;
   private static int cooldown;

   private static int statSeen;
   private static int statSuppressed;
   private static int statExplosions;
   private static int statBlasts;
   private static int statReplaced;
   private static int statMatched;
   private static int statPushed;
   private static int statFed;
   private static double lastBlastPower = -1.0;
   private static double lastBlastRadius = -1.0;
   private static boolean noticedAero;
   private static boolean noticedTaov;

   private TrailConfig() {
   }

   public static AeroSettings aero() {
      return aero;
   }

   public static TaovSettings taov() {
      return taov;
   }

   public static ExplosionSettings explosion() {
      return explosion;
   }

   public static FlareGlowSettings flareGlow() {
      return flareGlow;
   }

   public static SonicBoomSettings sonicBoom() {
      return sonicBoom;
   }

   public static ParticleTrailSettings particleTrails() {
      return particleTrails;
   }

   public static VirtualTrailSettings virtualTrail() {
      return virtualTrail;
   }

   public static OneRibbonSettings oneRibbon() {
      return oneRibbon;
   }

   public static int statFed() {
      return statFed;
   }

   public static boolean debug() {
      return debug;
   }

   /** See {@link #ownSmokeShader}: draw the trail with our own core shader so shaderpacks cannot reroute it. */
   public static boolean ownSmokeShader() {
      return ownSmokeShader;
   }

   static Set<String> cleanupProfiles() {
      return CLEANUP_PROFILES;
   }

   /**
    * The speed gate Create: Flight Control applies to its aerodynamic trail, on a filtered signal.
    *
    * <p>Its own {@code ClientTrail.sample} divides the distance between two consecutive samples by the ticks
    * between them and treats anything below the GUI value as "no trail at all".
    *
    * <p>The raw signal cannot be used as is: the mod samples once per game tick but takes the emitter
    * position from {@code renderPose(partialTick)}, so two consecutive samples are {@code 1 + p - p_prev}
    * ticks apart, not one. Dividing by the integer tick count therefore produced a speed that could jump by
    * tens of percent between ticks purely from frame timing, which opened and closed the gate at random -
    * the "appears and disappears" and the interrupted trail. Here the phase is compensated, then the speed
    * is low pass filtered, then a hysteresis band plus a short release timer decides the state, so the gate
    * only flips on a real, sustained change.
    */
   public static boolean aeroFastEnough(long key, double x, double y, double z, double minSpeedMetersPerSecond, float phase) {
      // getInstance() is null in a headless harness (and only there), so the gate stays callable off screen
      net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
      net.minecraft.client.multiplayer.ClientLevel level = minecraft == null ? null : minecraft.level;
      long now = level == null ? 0L : level.getGameTime();
      AeroSettings settings = aero;
      double[] probe = AERO_PROBE.get(key);
      if (probe == null) {
         if (AERO_PROBE.size() > 512) {
            AERO_PROBE.clear();
            AERO_ACTIVE.clear();
         }

         // {x, y, z, tick, phase, smoothed speed, ticks below threshold}
         AERO_PROBE.put(key, new double[]{x, y, z, (double)now, phase, 0.0, 0.0});
         AERO_ACTIVE.put(key, Boolean.FALSE);
         return minSpeedMetersPerSecond <= 0.0;
      }

      double dx = x - probe[0];
      double dy = y - probe[1];
      double dz = z - probe[2];
      double sampleTime = (double)now + (double)phase;
      double previousTime = probe[3] + probe[4];
      double ticks = Math.max(0.25, sampleTime - previousTime);
      probe[0] = x;
      probe[1] = y;
      probe[2] = z;
      probe[3] = (double)now;
      probe[4] = phase;

      double instantMetersPerSecond = Math.sqrt(dx * dx + dy * dy + dz * dz) / ticks * 20.0;
      double smoothing = Math.max(0.02, Math.min(1.0, settings.speedSmoothing));
      double smoothed = probe[5] <= 0.0 ? instantMetersPerSecond : probe[5] + (instantMetersPerSecond - probe[5]) * smoothing;
      probe[5] = smoothed;
      aeroLastSpeed = smoothed;

      // heading of travel, used to push the generated ribbon backwards along its own direction
      if (dx * dx + dy * dy + dz * dz > 1.0E-8) {
         if (AERO_DIRECTION.size() > 512) {
            AERO_DIRECTION.clear();
         }

         AERO_DIRECTION.put(key, new net.minecraft.world.phys.Vec3(dx, dy, dz).normalize());
      }

      if (minSpeedMetersPerSecond <= 0.0) {
         probe[6] = 0.0;
         AERO_ACTIVE.put(key, Boolean.TRUE);
         return true;
      }

      boolean wasActive = Boolean.TRUE.equals(AERO_ACTIVE.get(key));
      boolean active;
      if (smoothed >= minSpeedMetersPerSecond) {
         // open at once: the ribbon itself grows in slowly, so there is no pop
         probe[6] = 0.0;
         active = true;
      } else {
         probe[6] += 1.0;
         boolean clearlySlower = smoothed < minSpeedMetersPerSecond * settings.speedHysteresis;
         // inside the hysteresis band a running trail keeps going for a few ticks, so a noisy sample cannot
         // chop the ribbon in half; a clearly slower emitter stops immediately
         active = wasActive && !clearlySlower && probe[6] <= settings.speedReleaseTicks;
      }

      AERO_ACTIVE.put(key, active);
      return active;
   }

   /** First order low pass factor for the head motion of every trail (1 = no smoothing). */
   public static double tipSmoothing() {
      return tipSmoothing;
   }

   /**
    * Direction the emitter is travelling in (unit vector, world units = blocks), or null until it moved.
    *
    * <p>Used to shift the generated ribbon backwards along its own direction, in blocks: 1 block is exactly
    * 1 world unit in this code base, so a "4 格" offset is {@code 4.0} in these units.
    */
   public static net.minecraft.world.phys.Vec3 aeroTravelDirection(long key) {
      return AERO_DIRECTION.get(key);
   }

   /** Fraction of the estimated travel the tip is allowed to reach (never 1.0: keeps it behind). */
   public static double tipReachScale() {
      return tipReachScale;
   }

   /** Ticks a stale tip takes to retract to the last sample instead of popping away. */
   public static double tipRetractTicks() {
      return tipRetractTicks;
   }

   public static double aeroSpeed() {
      return aeroLastSpeed;
   }

   /** Draws a synthetic ribbon in front of the camera so rendering can be verified without firing anything. */
   public static boolean debugDemo() {
      return debugDemo;
   }

   public static void noteAeroTakeover() {
      if (!noticedAero) {
         noticedAero = true;
         TrailRework.LOGGER.info("[trail_rework] taking over aerodynamic trails with profile '{}'", aero.profile);
      }
   }

   public static void noteTaovTakeover() {
      if (!noticedTaov) {
         noticedTaov = true;
         TrailRework.LOGGER.info("[trail_rework] taking over TaoV rocket trails with profile '{}'", taov.profile);
      }
   }

   public static void init() {
      try {
         path = FMLPaths.CONFIGDIR.get().resolve("trail_rework.json");
         if (!Files.exists(path)) {
            Files.createDirectories(path.getParent());
            if (!copyBundledDefault(path)) {
               Files.write(path, defaultJson().toString().getBytes(StandardCharsets.UTF_8));
            }

            TrailRework.LOGGER.info("[trail_rework] wrote default config to {}", path);
         }

         loadAeroLifetimes();
         reload();
      } catch (Throwable error) {
         TrailRework.LOGGER.warn("[trail_rework] config init failed, using defaults", error);
         applyBuiltInDefaults();
      }
   }

   /** The entity registry is empty during mod construction, so re-resolve once the game is ticking. */
   public static void ensureRulesResolved() {
      if (BY_TYPE.isEmpty() && !RULES.isEmpty()) {
         resolveTypes();
      }
   }

   public static void tickWatch() {
      if (path == null) {
         return;
      }

      if (--cooldown > 0) {
         return;
      }

      cooldown = 20;

      try {
         long modified = Files.getLastModifiedTime(path).toMillis();
         if (modified != stamp) {
            stamp = modified;
            loadAeroLifetimes();
         reload();
            TrailRework.LOGGER.info(
               "[trail_rework] config reloaded: {} profile(s), {} rule(s), {} trail-source particle(s), {} suppressed particle(s), {} explosion particle(s)",
               PROFILES.size(),
               RULES.size(),
               PARTICLE_SOURCES.size(),
               SUPPRESSED_TYPES.size(),
               EXPLOSION_TYPES.size()
            );
         }
      } catch (Throwable ignored) {
      }
   }

   public static DriverRule ruleFor(EntityType<?> type) {
      return BY_TYPE.get(type);
   }

   public static int ruleCount() {
      return RULES.size();
   }

   public static int boundTypeCount() {
      return BY_TYPE.size();
   }

   public static int statSeen() {
      return statSeen;
   }

   public static int statSuppressed() {
      return statSuppressed;
   }

   public static int statExplosions() {
      return statExplosions;
   }

   public static int statBlasts() {
      return statBlasts;
   }

   public static double lastBlastPower() {
      return lastBlastPower;
   }

   public static double lastBlastRadius() {
      return lastBlastRadius;
   }

   /**
    * Called from the vanilla {@code Explosion} the client builds for every detonation packet.
    *
    * <p>The radius carried there is the final power, i.e. after mianbao-performance rewrote it for the
    * missile that went off, so the replacement cloud is exactly as wide as the real blast.
    *
    * <p>{@code min_power} is a floor, not a filter: a munition that hard codes a small blast (mianbao's
    * dumb rockets use power 3) used to keep its own tiny puff, which is why some missiles exploded in a
    * single small cloud while others looked right.
    */
   public static void onVanillaExplosion(float power, double x, double y, double z) {
      ExplosionSettings settings = explosion;
      if (settings == null || !settings.enabled) {
         return;
      }

      // A munition that hard codes a tiny blast (mianbao's dumb rockets use power 3) still has to read as
      // a real explosion, so the configured power is a floor - but only for munition blasts. TNT, creepers
      // and other vanilla blasts keep their own look instead of being inflated.
      boolean munition = munitionNear(x, y, z, 24.0);
      double visual = power;
      if (munition) {
         visual = Math.max(power, settings.minPower);
      } else if (power < settings.minPower) {
         return;
      }

      double radius = Math.min(settings.maxRadius, Math.max(1.0, visual * settings.blastSpread));
      statBlasts++;
      lastBlastPower = visual;
      lastBlastRadius = radius;
      ExplosionFx.vanillaBlast(x, y, z, (float)visual, radius);
      ExplosionFx.armVanillaSuppression(x, y, z);
   }

   /** True when one of the projectiles we draw trails for is this close to the detonation. */
   private static boolean munitionNear(double x, double y, double z, double radius) {
      if (BY_TYPE.isEmpty()) {
         return false;
      }

      net.minecraft.client.multiplayer.ClientLevel level = net.minecraft.client.Minecraft.getInstance().level;
      if (level == null) {
         return false;
      }

      double limit = radius * radius;
      for (net.minecraft.world.entity.Entity entity : level.entitiesForRendering()) {
         if (entity == null || entity.isRemoved() || !BY_TYPE.containsKey(entity.getType())) {
            continue;
         }

         if (entity.position().distanceToSqr(x, y, z) <= limit) {
            return true;
         }
      }

      return false;
   }

   /** Fire control's virtual warhead: no real explosion exists, so size it from the configured fallback. */
   public static void onVirtualExplosion(double x, double y, double z) {
      ExplosionSettings settings = explosion;
      if (settings == null || !settings.enabled) {
         return;
      }

      double power = Math.max(settings.fallbackPower, settings.minPower);
      double radius = Math.min(settings.maxRadius, Math.max(3.0, power * settings.blastSpread));
      lastBlastPower = power;
      lastBlastRadius = radius;
      ExplosionFx.vanillaBlast(x, y, z, (float)power, radius);
   }

   /**
    * Fire control's virtual missile exhaust, turned into a ribbon sample.
    *
    * <p>The round has no entity, but it does have an identity: the proxy entity fire control builds for it
    * ({@code VirtualRocketVisuals}, captured by {@code VirtualRocketVisualsMixin}). Every sample of that round
    * carries that identity, so this missile's dashes can never be woven into another missile's ribbon - see
    * {@link MissileTrailLink}.
    */
   public static void onVirtualMissileTrail(net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.world.phys.Vec3 position, net.minecraft.world.phys.Vec3 velocity) {
      if (level == null || position == null || virtualTrail == null || !virtualTrail.enabled) {
         return;
      }

      net.minecraft.world.phys.Vec3 exhaust = velocity != null && velocity.lengthSqr() > 1.0E-6
         ? position.subtract(velocity.scale(0.25))
         : position;

      // 一级 ID（弹体级）：proxy 实体 id（火控虚拟弹的真身份）→ 弹体实体（紧匹配）→ 铸造
      long level1 = MissileTrailLink.identifyVirtual(level, position, velocity);
      if (level1 == 0L) {
         return;
      }

      // 这一发弹从这一刻起由火控的虚拟排气画：它自己的尾迹粒子在接下来几 tick 内保持沉默
      // （见 virtual_trail.block_particles），一个喷口只有一个生产者
      MissileTrailLink.markVirtual(position, velocity, level.getGameTime(), level1);
      MissileTrailLink.sampleVirtual(level, virtualTrail.profile, exhaust, level1);
   }

   /** Fire control's virtual countermeasure: keep only our flare ribbon and star. */
   public static void onVirtualCountermeasure(net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.world.phys.Vec3 position) {
      if (level == null || position == null) {
         return;
      }

      // identity first: a virtual flare still has a proxy entity, so its ribbon lives under that id and a
      // salvo can never weave two flares together
      long owner = EmitterIndex.ownerKeyAt(position.x, position.y, position.z);
      if (owner != 0L) {
         TrailApi.pushInIdentity(level, owner, "flare", position, 1.0, 1.0, -1.0, -1, 0.0, -1.0);
         return;
      }

      if (countermeasureNear(level, position, 8.0)) {
         return;
      }

      ParticleTrailFeed.feedFlare(level, "flare", position.x, position.y, position.z);
   }

   private static boolean countermeasureNear(net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.world.phys.Vec3 position, double radius) {
      double limit = radius * radius;
      for (net.minecraft.world.entity.Entity entity : level.entitiesForRendering()) {
         if (entity == null) {
            continue;
         }

         ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
         if (key == null || !key.getPath().contains("countermeasure")) {
            continue;
         }

         if (entity.position().distanceToSqr(position) <= limit) {
            return true;
         }
      }

      return false;
   }

   public static int statMatched() {
      return statMatched;
   }

   public static int statPushed() {
      return statPushed;
   }

   public static void setDebugLive(boolean value) {
      debug = value;
   }

   public static boolean hasAnyRule() {
      return !BY_TYPE.isEmpty();
   }

   public static void countMatched() {
      statMatched++;
   }

   public static void countPushed() {
      statPushed++;
   }

   public static void countFed() {
      statFed++;
   }

   /** Records a particle id so {@code debug} can name whatever still leaks past the filter. */
   private static void noteParticle(ParticleType<?> type, boolean removed) {
      if (!debug || PARTICLE_LOG.size() > 256) {
         return;
      }

      ResourceLocation key = BuiltInRegistries.PARTICLE_TYPE.getKey(type);
      if (key == null) {
         return;
      }

      int[] counts = PARTICLE_LOG.computeIfAbsent(key.toString(), ignored -> new int[2]);
      counts[removed ? 1 : 0]++;
   }

   /** Logs the ids that were only seen but never removed, biggest first. */
   private static void flushParticleLog() {
      if (PARTICLE_LOG.isEmpty()) {
         return;
      }

      List<Map.Entry<String, int[]>> entries = new ArrayList<>(PARTICLE_LOG.entrySet());
      entries.sort((left, right) -> Integer.compare(right.getValue()[0], left.getValue()[0]));
      PARTICLE_LOG.clear();
      StringBuilder builder = new StringBuilder();
      int shown = 0;
      for (Map.Entry<String, int[]> entry : entries) {
         if (entry.getValue()[0] < 2 || shown >= 12) {
            continue;
         }

         if (shown > 0) {
            builder.append(", ");
         }

         builder.append(entry.getKey())
            .append(" x")
            .append(entry.getValue()[0])
            .append(entry.getValue()[1] > 0 ? "(kept " + entry.getValue()[1] + ")" : "");
         shown++;
      }

      if (shown > 0) {
         TrailRework.LOGGER.info("[debug] particles passing through: {}", builder);
      }
   }

   /**
    * Called for every particle spawn on the client. Returns true when the particle must be dropped.
    *
    * <p>Order matters: explosion bursts are replaced wholesale, trail particles are turned into
    * ribbon samples, and the remaining smoke puffs are only hidden next to a live ribbon.
    */
   public static boolean interceptParticle(ParticleType<?> type, double x, double y, double z) {
      statSeen++;

      if (ExplosionFx.consumeVanillaSuppression(type, x, y, z)) {
         statReplaced++;
         return true;
      }

      if (isExplosionType(type)) {
         statExplosions++;
         ExplosionFx.burst(idOf(type), x, y, z);
         return true;
      }

      String tapped = TAP_SOURCES.get(type);
      if (tapped != null) {
         // position only: the particle itself stays so the flare keeps its flicker
         MissileTrailLink.sampleFromParticle(
            net.minecraft.client.Minecraft.getInstance().level, tapped, new net.minecraft.world.phys.Vec3(x, y, z)
         );
         noteParticle(type, false);
         return false;
      }

      String sourceProfile = sourceFor(type);
      if (sourceProfile != null) {
         // 弹体自己已经在画这条尾迹（实体驱动 / 火控虚拟排气）→ 粒子只吞掉，不再喂一条新的带子。
         // “附近有没有别的带子”这种就近判定（旧 identityCovers）已经删掉：它会把邻弹的粒子一起吞掉。
         String owner = EmitterIndex.ownerAt(x, y, z);
         boolean owned = owner != null || EmitterIndex.ownerKeyBehind(x, y, z) != 0L;
         if (!owned) {
            MissileTrailLink.sampleFromParticle(
               net.minecraft.client.Minecraft.getInstance().level, sourceProfile, new net.minecraft.world.phys.Vec3(x, y, z)
            );
         }

         noteParticle(type, true);
         return true;
      }

      // vanilla fire that the countermeasure / missile code adds on top of its own trail particles
      if (!FLARE_HIDDEN.isEmpty() && FLARE_HIDDEN.contains(type)) {
         String near = ParticleTrailFeed.nearestProfile(x, y, z, flareHideRadius);
         if ("flare".equals(near)) {
            statSuppressed++;
            noteParticle(type, true);
            return true;
         }
      }

      if (SUPPRESSED_TYPES.isEmpty() || !SUPPRESSED_TYPES.contains(type)) {
         if (cleanupNearRibbon(type, x, y, z)) {
            return true;
         }

         noteParticle(type, false);
         return false;
      }

      if (suppressAlways) {
         // the ribbon may already have faded while the projectile keeps puffing, and those puffs are the
         // dashed second trail that only showed up at long range
         statSuppressed++;
         noteParticle(type, true);
         return true;
      }

      if (suppressionRadius > 0.0) {
         if (!TrailStore.hasSampleOrHeadNear(x, y, z, suppressionRadius)) {
            noteParticle(type, false);
            return false;
         }

         // a flare keeps its own sparkle: never eat particles around a flare ribbon
         String nearProfile = ParticleTrailFeed.nearestProfile(x, y, z, suppressionRadius);
         if (nearProfile != null && SUPPRESSION_EXEMPT.contains(nearProfile)) {
            noteParticle(type, false);
            return false;
         }
      }

      statSuppressed++;
      noteParticle(type, true);
      return true;
   }

   /** Particle id ({@code namespace:path}) or an empty string when the type is not registered yet. */
   private static String idOf(ParticleType<?> type) {
      ResourceLocation key = type == null ? null : BuiltInRegistries.PARTICLE_TYPE.getKey(type);
      return key == null ? "" : key.toString();
   }

   /** A configured trail source, either by exact id or by one of the id patterns. */
   private static String sourceFor(ParticleType<?> type) {
      if (type == null) {
         return null;
      }

      String exact = PARTICLE_SOURCES.get(type);
      if (exact != null) {
         return exact;
      }

      if (TRAIL_SOURCE_PATTERNS.isEmpty()) {
         return null;
      }

      // an explicitly suppressed id (e.g. the countermeasure's own trail) is never re-classified as a
      // source by a wildcard, otherwise a flare would start feeding the missile ribbon
      if (SUPPRESSED_TYPES.contains(type)) {
         return null;
      }

      String cached = PATTERN_CACHE.get(type);
      if (cached == null) {
         cached = classify(type);
         PATTERN_CACHE.put(type, cached);
      }

      return cached.isEmpty() ? null : cached;
   }

   private static String classify(ParticleType<?> type) {
      String id = idOf(type);
      if (id.isEmpty()) {
         return "";
      }

      for (String pattern : TRAIL_SOURCE_PATTERNS) {
         if (glob(pattern, id)) {
            return particleTrails.profile;
         }
      }

      return "";
   }

   private static boolean isExplosionType(ParticleType<?> type) {
      if (type == null) {
         return false;
      }

      if (EXPLOSION_TYPES.contains(type)) {
         return true;
      }

      if (EXPLOSION_PATTERNS.isEmpty()) {
         return false;
      }

      String id = idOf(type);
      for (String pattern : EXPLOSION_PATTERNS) {
         if (glob(pattern, id)) {
            return true;
         }
      }

      return false;
   }

   /** Configured visual power of an explosion particle, or -1 when there is none. */
   static double explosionHint(String id) {
      if (id == null || EXPLOSION_HINTS.isEmpty()) {
         return -1.0;
      }

      Double exact = EXPLOSION_HINTS.get(id);
      if (exact != null) {
         return exact;
      }

      for (Map.Entry<String, Double> entry : EXPLOSION_HINTS.entrySet()) {
         if (entry.getKey().indexOf('*') >= 0 && glob(entry.getKey(), id)) {
            return entry.getValue();
         }
      }

      return -1.0;
   }

   /**
    * Last resort for particles our id lists do not know: anything spawning right next to one of our
    * ribbons is a leftover of the trail we replaced. This is what removes the "dashed second trail"
    * that only showed up far away, where the mod's own particles outlived the ribbon head.
    */
   private static boolean cleanupNearRibbon(ParticleType<?> type, double x, double y, double z) {
      if (cleanupRadius <= 0.0 || CLEANUP_PROFILES.isEmpty()) {
         return false;
      }

      if (PROTECTED_TYPES.contains(type)) {
         return false;
      }

      if (!TrailStore.hasWakeNear(x, y, z, cleanupRadius)) {
         return false;
      }

      statSuppressed++;
      noteParticle(type, true);
      return true;
   }

   /** Per second diagnostics, only when {@code "debug": true}. */
   public static void debugTick() {
      if (!debug) {
         statSeen = statSuppressed = statExplosions = statMatched = statPushed = statBlasts = statReplaced = 0;
         return;
      }

      TrailRework.LOGGER.info(
         "[debug] matched={} pushed={} fed={} trails={} samples={} particlesSeen={} suppressed={} explosions={} blasts={} replaced={}",
         statMatched,
         statPushed,
         statFed,
         TrailStore.liveTrails(),
         TrailStore.liveSamples(),
         statSeen,
         statSuppressed,
         statExplosions,
         statBlasts,
         statReplaced
      );
      statSeen = statSuppressed = statExplosions = statMatched = statPushed = statFed = statBlasts = statReplaced = 0;
      flushParticleLog();
   }

   private static boolean copyBundledDefault(Path target) {
      try (java.io.InputStream stream = TrailConfig.class.getResourceAsStream("/trail_rework.default.json")) {
         if (stream == null) {
            return false;
         }

         Files.copy(stream, target);
         return true;
      } catch (Throwable ignored) {
         return false;
      }
   }

   private static void reload() {
      try {
         String raw = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
         apply(JsonParser.parseString(raw).getAsJsonObject());
      } catch (Throwable error) {
         TrailRework.LOGGER.warn("[trail_rework] failed to read {}, keeping previous settings", path, error);
      }
   }

   private static void applyBuiltInDefaults() {
      PROFILES.clear();
      BY_TYPE.clear();
      RULES.clear();
      SUPPRESSED_TYPES.clear();
      EXPLOSION_TYPES.clear();
      FLARE_HIDDEN.clear();
      PARTICLE_SOURCES.clear();
      TAP_SOURCES.clear();
      SUPPRESSION_EXEMPT.clear();
      CLEANUP_PROFILES.clear();
      TRAIL_SOURCE_PATTERNS.clear();
      EXPLOSION_PATTERNS.clear();
      PATTERN_CACHE.clear();
      PROTECTED_TYPES.clear();
      EXPLOSION_HINTS.clear();
      aero = new AeroSettings();
      taov = new TaovSettings();
      explosion = new ExplosionSettings();
      sonicBoom = new SonicBoomSettings();
      virtualTrail = new VirtualTrailSettings();
      debugDemo = false;
      PROFILES.put("missile", TrailSettings.defaults("missile"));
      PROFILES.put("rocket", TrailSettings.defaults("rocket"));
      PROFILES.put("taov_rocket", TrailSettings.defaults("taov_rocket"));
      PROFILES.put("aero", TrailSettings.defaults("aero"));
   }

   private static void apply(JsonObject json) {
      applyBuiltInDefaults();
      debug = TrailSettings.readBoolean(json, "debug", false);
      debugDemo = TrailSettings.readBoolean(json, "debug_demo", false);
      ownSmokeShader = TrailSettings.readBoolean(json, "own_smoke_shader", true);
      suppressionRadius = TrailSettings.readDouble(json, "suppression_radius", suppressionRadius);
      cleanupRadius = Math.max(0.0, TrailSettings.readDouble(json, "cleanup_radius", cleanupRadius));
      suppressAlways = TrailSettings.readBoolean(json, "suppress_always", suppressAlways);
      tipSmoothing = Math.max(0.0, Math.min(1.0, TrailSettings.readDouble(json, "tip_smoothing", tipSmoothing)));
      tipReachScale = Math.max(0.5, Math.min(1.0, TrailSettings.readDouble(json, "tip_reach_scale", tipReachScale)));
      tipRetractTicks = Math.max(0.5, Math.min(10.0, TrailSettings.readDouble(json, "tip_retract_ticks", tipRetractTicks)));
      for (JsonElement element : readArray(json, "cleanup_profiles")) {
         try {
            CLEANUP_PROFILES.add(element.getAsString());
         } catch (Throwable ignored) {
         }
      }
      for (JsonElement element : readArray(json, "suppression_exempt_profiles")) {
         try {
            SUPPRESSION_EXEMPT.add(element.getAsString());
         } catch (Throwable ignored) {
         }
      }

      if (json.has("aerodynamic") && json.get("aerodynamic").isJsonObject()) {
         JsonObject aeroJson = json.getAsJsonObject("aerodynamic");
         aero.enabled = TrailSettings.readBoolean(aeroJson, "enabled", aero.enabled);
         aero.profile = aeroJson.has("profile") ? aeroJson.get("profile").getAsString() : aero.profile;
         aero.useBlockColor = TrailSettings.readBoolean(aeroJson, "use_block_color", aero.useBlockColor);
         aero.referenceThickness = Math.max(1.0E-4, TrailSettings.readDouble(aeroJson, "reference_thickness", aero.referenceThickness));
         aero.referenceAlpha = Math.max(1.0, TrailSettings.readDouble(aeroJson, "reference_alpha", aero.referenceAlpha));
         aero.trailOffset = Math.max(0.0, Math.min(32.0, TrailSettings.readDouble(aeroJson, "trail_offset", aero.trailOffset)));
         aero.speedSmoothing = Math.max(0.02, Math.min(1.0, TrailSettings.readDouble(aeroJson, "speed_smoothing", aero.speedSmoothing)));
         aero.speedHysteresis = Math.max(0.1, Math.min(1.0, TrailSettings.readDouble(aeroJson, "speed_hysteresis", aero.speedHysteresis)));
         aero.speedReleaseTicks = Math.max(
            0, Math.min(40, (int)TrailSettings.readDouble(aeroJson, "speed_release_ticks", (double)aero.speedReleaseTicks))
         );
      }

      if (json.has("taov_rocket_trail") && json.get("taov_rocket_trail").isJsonObject()) {
         JsonObject taovJson = json.getAsJsonObject("taov_rocket_trail");
         taov.enabled = TrailSettings.readBoolean(taovJson, "enabled", taov.enabled);
         taov.profile = taovJson.has("profile") ? taovJson.get("profile").getAsString() : taov.profile;
      }

      if (json.has("sonic_boom") && json.get("sonic_boom").isJsonObject()) {
         JsonObject boomJson = json.getAsJsonObject("sonic_boom");
         sonicBoom.enabled = TrailSettings.readBoolean(boomJson, "enabled", sonicBoom.enabled);
         sonicBoom.speedThreshold = Math.max(1.0, Math.min(10000.0, TrailSettings.readDouble(boomJson, "speed_threshold", sonicBoom.speedThreshold)));
         sonicBoom.averageTicks = Math.max(
            2, Math.min(40, (int)TrailSettings.readDouble(boomJson, "average_ticks", (double)sonicBoom.averageTicks))
         );
         sonicBoom.cooldownTicks = Math.max(0, Math.min(12000, (int)TrailSettings.readDouble(boomJson, "cooldown_ticks", (double)sonicBoom.cooldownTicks)));
         sonicBoom.suppressChildBodies = TrailSettings.readBoolean(boomJson, "suppress_child_bodies", sonicBoom.suppressChildBodies);
         sonicBoom.maxDistance = Math.max(16.0, TrailSettings.readDouble(boomJson, "max_distance", sonicBoom.maxDistance));
         // 0.9.3：视觉 768 格、音效 256 格分开；远距离放大（和气动尾迹的 puff_distance_scale 同思路）
         sonicBoom.soundDistance = Math.max(0.0, TrailSettings.readDouble(boomJson, "sound_distance", sonicBoom.soundDistance));
         sonicBoom.distanceScale = Math.max(0.0, Math.min(0.1, TrailSettings.readDouble(boomJson, "distance_scale", sonicBoom.distanceScale)));
         sonicBoom.distanceScaleMax = Math.max(1.0, Math.min(16.0, TrailSettings.readDouble(boomJson, "distance_scale_max", sonicBoom.distanceScaleMax)));
         sonicBoom.distanceMin = Math.max(0.0, Math.min(4096.0, TrailSettings.readDouble(boomJson, "distance_min", sonicBoom.distanceMin)));
         sonicBoom.maxPerTick = Math.max(1, Math.min(32, (int)TrailSettings.readDouble(boomJson, "max_per_tick", (double)sonicBoom.maxPerTick)));
         // 0.11.1：服务端权威时客户端补云的等待 tick（0 = 立刻自己补，效果≈0.10.0 的纯客户端判定）
         sonicBoom.fallbackTicks = Math.max(0, Math.min(200, (int)TrailSettings.readDouble(boomJson, "fallback_ticks", (double)sonicBoom.fallbackTicks)));
         // 0.8.4：物理体簇 = 外接盒间距 ≤ 这个值的连通分量；调整器放在哪个创造栏
         sonicBoom.clusterLinkDistance = Math.max(0.0, Math.min(16.0, TrailSettings.readDouble(boomJson, "cluster_link_distance", sonicBoom.clusterLinkDistance)));
         if (boomJson.has("adjuster_tab")) {
            try {
               sonicBoom.adjusterTab = boomJson.get("adjuster_tab").getAsString();
         sonicBoom.designProfiles = TrailSettings.readBoolean(boomJson, "design_profiles", sonicBoom.designProfiles);
            } catch (Throwable ignored) {
            }
         }
         sonicBoom.radiusScale = Math.max(0.01, Math.min(10.0, TrailSettings.readDouble(boomJson, "radius_scale", sonicBoom.radiusScale)));
         sonicBoom.lengthScale = Math.max(0.1, Math.min(10.0, TrailSettings.readDouble(boomJson, "length_scale", sonicBoom.lengthScale)));
         sonicBoom.sizeMultiplier = Math.max(0.1, Math.min(20.0, TrailSettings.readDouble(boomJson, "size_multiplier", sonicBoom.sizeMultiplier)));
         sonicBoom.minRadius = Math.max(0.25, Math.min(256.0, TrailSettings.readDouble(boomJson, "min_radius", sonicBoom.minRadius)));
         sonicBoom.maxRadius = Math.max(1.0, Math.min(512.0, TrailSettings.readDouble(boomJson, "max_radius", sonicBoom.maxRadius)));
         // 0.9.0：寿命改成 10~15 秒随机，另外多了「长出 / 散掉」两段时间（lifetime_ticks / fade_start 已废弃）
         sonicBoom.lifetimeMinTicks = Math.max(1, Math.min(2400, (int)TrailSettings.readDouble(boomJson, "lifetime_min_ticks", (double)sonicBoom.lifetimeMinTicks)));
         sonicBoom.lifetimeMaxTicks = Math.max(sonicBoom.lifetimeMinTicks, Math.min(2400, (int)TrailSettings.readDouble(boomJson, "lifetime_max_ticks", (double)sonicBoom.lifetimeMaxTicks)));
         sonicBoom.growTicks = Math.max(1, Math.min(400, (int)TrailSettings.readDouble(boomJson, "grow_ticks", (double)sonicBoom.growTicks)));
         sonicBoom.shrinkTicks = Math.max(1, Math.min(400, (int)TrailSettings.readDouble(boomJson, "shrink_ticks", (double)sonicBoom.shrinkTicks)));
         sonicBoom.dismissTicks = Math.max(0, Math.min(200, (int)TrailSettings.readDouble(boomJson, "dismiss_ticks", (double)sonicBoom.dismissTicks)));
         sonicBoom.revealBand = Math.max(0.02, Math.min(0.45, TrailSettings.readDouble(boomJson, "reveal_band", sonicBoom.revealBand)));
         // 0.13.0：出现/消失的形状每次不同 + 开局多块残缺残块闪一下再合成整团
         sonicBoom.shapeVariety = Math.max(0.0, Math.min(1.0, TrailSettings.readDouble(boomJson, "shape_variety", sonicBoom.shapeVariety)));
         sonicBoom.flickerTicks = Math.max(0, Math.min(40, (int)TrailSettings.readDouble(boomJson, "flicker_ticks", (double)sonicBoom.flickerTicks)));
         sonicBoom.flickerFragments = Math.max(0, Math.min(12, (int)TrailSettings.readDouble(boomJson, "flicker_fragments", (double)sonicBoom.flickerFragments)));
         sonicBoom.flickerSpread = Math.max(0.0, Math.min(2.0, TrailSettings.readDouble(boomJson, "flicker_spread", sonicBoom.flickerSpread)));
         sonicBoom.flickerAlpha = Math.max(0.0, Math.min(2.0, TrailSettings.readDouble(boomJson, "flicker_alpha", sonicBoom.flickerAlpha)));
         sonicBoom.flickerSize = Math.max(0.1, Math.min(1.0, TrailSettings.readDouble(boomJson, "flicker_size", sonicBoom.flickerSize)));
         // 0.14.0：每 pose_ticks 给客户端发一次云的世界位姿（远端没有物理体时靠它画）
         sonicBoom.poseTicks = Math.max(1, Math.min(20, (int)TrailSettings.readDouble(boomJson, "pose_ticks", (double)sonicBoom.poseTicks)));
         sonicBoom.segments = Math.max(8, Math.min(64, (int)TrailSettings.readDouble(boomJson, "segments", (double)sonicBoom.segments)));
         sonicBoom.baseVolume = Math.max(0.0, Math.min(64.0, TrailSettings.readDouble(boomJson, "base_volume", sonicBoom.baseVolume)));
         sonicBoom.volumePerBlock = Math.max(0.0, Math.min(4.0, TrailSettings.readDouble(boomJson, "volume_per_block", sonicBoom.volumePerBlock)));
         sonicBoom.maxVolume = Math.max(0.1, Math.min(64.0, TrailSettings.readDouble(boomJson, "max_volume", sonicBoom.maxVolume)));
         // 0.8.0：锥形（SonicCone）的外观
         sonicBoom.sizeScale = Math.max(0.1, Math.min(10.0, TrailSettings.readDouble(boomJson, "size_scale", sonicBoom.sizeScale)));
         sonicBoom.apexOffset = Math.max(0.0, Math.min(4.0, TrailSettings.readDouble(boomJson, "apex_offset", sonicBoom.apexOffset)));
         sonicBoom.baseOffset = Math.max(-4.0, Math.min(0.0, TrailSettings.readDouble(boomJson, "base_offset", sonicBoom.baseOffset)));
         sonicBoom.forwardOffset = Math.max(-64.0, Math.min(64.0, TrailSettings.readDouble(boomJson, "forward_offset", sonicBoom.forwardOffset)));
         sonicBoom.axialSteps = Math.max(2, Math.min(32, (int)TrailSettings.readDouble(boomJson, "axial_steps", (double)sonicBoom.axialSteps)));
         sonicBoom.alpha = Math.max(0, Math.min(255, (int)TrailSettings.readDouble(boomJson, "alpha", (double)sonicBoom.alpha)));
         // 0.8.6：浓度由锥尖到锥口变浅 + 外部羽化
         sonicBoom.densityApex = Math.max(0.0, Math.min(1.0, TrailSettings.readDouble(boomJson, "density_apex", sonicBoom.densityApex)));
         sonicBoom.densityMouth = Math.max(0.0, Math.min(1.0, TrailSettings.readDouble(boomJson, "density_mouth", sonicBoom.densityMouth)));
         sonicBoom.featherLayers = Math.max(1, Math.min(12, (int)TrailSettings.readDouble(boomJson, "feather_layers", (double)sonicBoom.featherLayers)));
         sonicBoom.featherSpread = Math.max(0.0, Math.min(1.0, TrailSettings.readDouble(boomJson, "feather_spread", sonicBoom.featherSpread)));
         sonicBoom.featherFalloff = Math.max(0.0, Math.min(6.0, TrailSettings.readDouble(boomJson, "feather_falloff", sonicBoom.featherFalloff)));
         // 0.9.2：锥口那条圆边的柔化带（不设就是旧观感）
         sonicBoom.rimFade = Math.max(0.0, Math.min(0.6, TrailSettings.readDouble(boomJson, "rim_fade", sonicBoom.rimFade)));
         // 0.8.7：锥面流动（锥尖 → 圆口边缘）；0.8.9 起是噪声驱动，flow_waves 已废弃（留在旧配置里也无害）
         sonicBoom.flowEnabled = TrailSettings.readBoolean(boomJson, "flow_enabled", sonicBoom.flowEnabled);
         sonicBoom.flowSpeed = Math.max(0.0, Math.min(20.0, TrailSettings.readDouble(boomJson, "flow_speed", sonicBoom.flowSpeed)));
         sonicBoom.flowNoiseScale = Math.max(0.5, Math.min(12.0, TrailSettings.readDouble(boomJson, "flow_noise_scale", sonicBoom.flowNoiseScale)));
         sonicBoom.flowAmount = Math.max(0.0, Math.min(1.0, TrailSettings.readDouble(boomJson, "flow_amount", sonicBoom.flowAmount)));
         sonicBoom.flowWobble = Math.max(0.0, Math.min(0.5, TrailSettings.readDouble(boomJson, "flow_wobble", sonicBoom.flowWobble)));
         // 0.8.9：把圆锥内部填满（体积层）
         sonicBoom.volumeShells = Math.max(1, Math.min(20, (int)TrailSettings.readDouble(boomJson, "volume_shells", (double)sonicBoom.volumeShells)));
         sonicBoom.volumeShare = Math.max(0.0, Math.min(0.95, TrailSettings.readDouble(boomJson, "volume_share", sonicBoom.volumeShare)));
         sonicBoom.volumeFalloff = Math.max(0.0, Math.min(6.0, TrailSettings.readDouble(boomJson, "volume_falloff", sonicBoom.volumeFalloff)));
         sonicBoom.volumeInner = Math.max(0.0, Math.min(0.95, TrailSettings.readDouble(boomJson, "volume_inner", sonicBoom.volumeInner)));
         sonicBoom.colorEdge = TrailSettings.readColor(boomJson, "color_edge", sonicBoom.colorEdge);
         sonicBoom.colorCenter = TrailSettings.readColor(boomJson, "color_center", sonicBoom.colorCenter);
         // 0.9.0：fade_start 已废弃（整段淡出换成按区块散掉）
      }

      if (json.has("explosion") && json.get("explosion").isJsonObject()) {
         JsonObject ex = json.getAsJsonObject("explosion");
         explosion.enabled = TrailSettings.readBoolean(ex, "enabled", explosion.enabled);
         explosion.minPower = TrailSettings.readDouble(ex, "min_power", explosion.minPower);
         explosion.blastSpread = Math.max(0.1, TrailSettings.readDouble(ex, "blast_spread", explosion.blastSpread));
         explosion.maxRadius = Math.max(2.0, TrailSettings.readDouble(ex, "max_radius", explosion.maxRadius));
         explosion.minVisualRadius = Math.max(0.0, TrailSettings.readDouble(ex, "min_visual_radius", explosion.minVisualRadius));
         explosion.coreScale = Math.max(0.0, TrailSettings.readDouble(ex, "core_scale", explosion.coreScale));
         explosion.cloudSpacing = Math.max(1.0, TrailSettings.readDouble(ex, "cloud_spacing", explosion.cloudSpacing));
         explosion.cloudsBase = Math.max(1.0, TrailSettings.readDouble(ex, "clouds_base", explosion.cloudsBase));
         explosion.cloudsMax = Math.max(1.0, TrailSettings.readDouble(ex, "clouds_max", explosion.cloudsMax));
         explosion.puffDensity = Math.max(0.1, TrailSettings.readDouble(ex, "puff_density", explosion.puffDensity));
         explosion.puffScale = Math.max(0.1, TrailSettings.readDouble(ex, "puff_scale", explosion.puffScale));
         explosion.puffLifetime = Math.max(4, (int)TrailSettings.readDouble(ex, "puff_lifetime", (double)explosion.puffLifetime));
         explosion.puffDrift = TrailSettings.readDouble(ex, "puff_drift", explosion.puffDrift);
         explosion.suppressVanilla = TrailSettings.readBoolean(ex, "suppress_vanilla", explosion.suppressVanilla);
         explosion.fallbackPower = Math.max(1.0, TrailSettings.readDouble(ex, "fallback_power", explosion.fallbackPower));
         explosion.minBurstParticles = Math.max(1, (int)TrailSettings.readDouble(ex, "min_burst_particles", (double)explosion.minBurstParticles));
         explosion.singleParticleBlasts = TrailSettings.readBoolean(ex, "single_particle_blasts", explosion.singleParticleBlasts);
         for (JsonElement element : readArray(ex, "replace_particles")) {
            try {
               ParticleType<?> type = BuiltInRegistries.PARTICLE_TYPE.get(ResourceLocation.parse(element.getAsString()));
               if (type != null) {
                  EXPLOSION_TYPES.add(type);
               }
            } catch (Throwable ignored) {
            }
         }

         for (JsonElement element : readArray(ex, "patterns")) {
            try {
               EXPLOSION_PATTERNS.add(element.getAsString());
            } catch (Throwable ignored) {
            }
         }

         if (ex.has("power_hints") && ex.get("power_hints").isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : ex.getAsJsonObject("power_hints").entrySet()) {
               try {
                  EXPLOSION_HINTS.put(entry.getKey(), entry.getValue().getAsDouble());
               } catch (Throwable ignored) {
               }
            }
         }
      }

      if (json.has("virtual_trail") && json.get("virtual_trail").isJsonObject()) {
         JsonObject vt = json.getAsJsonObject("virtual_trail");
         virtualTrail.enabled = TrailSettings.readBoolean(vt, "enabled", virtualTrail.enabled);
         virtualTrail.profile = vt.has("profile") ? vt.get("profile").getAsString() : virtualTrail.profile;
         virtualTrail.dedupeRadius = Math.max(0.0, TrailSettings.readDouble(vt, "dedupe_radius", virtualTrail.dedupeRadius));
         virtualTrail.blockParticles = TrailSettings.readBoolean(vt, "block_particles", virtualTrail.blockParticles);
         virtualTrail.blockRadius = Math.max(0.0, TrailSettings.readDouble(vt, "block_radius", virtualTrail.blockRadius));
         virtualTrail.blockTicks = Math.max(0, (int)TrailSettings.readDouble(vt, "block_ticks", (double)virtualTrail.blockTicks));
      }

      if (json.has("one_ribbon") && json.get("one_ribbon").isJsonObject()) {
         JsonObject or = json.getAsJsonObject("one_ribbon");
         oneRibbon.enabled = TrailSettings.readBoolean(or, "enabled", oneRibbon.enabled);
         oneRibbon.headRadius = Math.max(0.0, TrailSettings.readDouble(or, "head_radius", oneRibbon.headRadius));
         oneRibbon.overlapRadius = Math.max(0.0, TrailSettings.readDouble(or, "overlap_radius", oneRibbon.overlapRadius));
         oneRibbon.minSamples = Math.max(2, (int)TrailSettings.readDouble(or, "min_samples", (double)oneRibbon.minSamples));
         for (JsonElement element : readArray(or, "exempt_profiles")) {
            if (element.isJsonPrimitive() && !oneRibbon.exemptProfiles.contains(element.getAsString())) {
               oneRibbon.exemptProfiles.add(element.getAsString());
            }
         }
      }

      if (json.has("particle_trails") && json.get("particle_trails").isJsonObject()) {
         JsonObject pt = json.getAsJsonObject("particle_trails");
         particleTrails.enabled = TrailSettings.readBoolean(pt, "enabled", particleTrails.enabled);
         particleTrails.profile = pt.has("profile") ? pt.get("profile").getAsString() : particleTrails.profile;
         particleTrails.linkRadius = Math.max(0.5, TrailSettings.readDouble(pt, "link_radius", particleTrails.linkRadius));
         particleTrails.maxTrails = Math.max(1, (int)TrailSettings.readDouble(pt, "max_trails", (double)particleTrails.maxTrails));
         particleTrails.minSpeed = TrailSettings.readDouble(pt, "min_speed", particleTrails.minSpeed);
         for (JsonElement element : readArray(pt, "sources")) {
            try {
               String profileName = particleTrails.profile;
               String id;
               if (element.isJsonObject()) {
                  JsonObject source = element.getAsJsonObject();
                  id = source.has("particle") ? source.get("particle").getAsString() : "";
                  if (source.has("profile")) {
                     profileName = source.get("profile").getAsString();
                  }
               } else {
                  id = element.getAsString();
               }

               ParticleType<?> type = BuiltInRegistries.PARTICLE_TYPE.get(ResourceLocation.parse(id));
               if (type != null) {
                  PARTICLE_SOURCES.put(type, profileName);
               }
            } catch (Throwable ignored) {
            }
         }

      for (JsonElement element : readArray(pt, "tap_sources")) {
         try {
            String profileName = particleTrails.profile;
            String id;
            if (element.isJsonObject()) {
               JsonObject source = element.getAsJsonObject();
               id = source.has("particle") ? source.get("particle").getAsString() : "";
               if (source.has("profile")) {
                  profileName = source.get("profile").getAsString();
               }
            } else {
               id = element.getAsString();
            }
            ParticleType<?> type = BuiltInRegistries.PARTICLE_TYPE.get(ResourceLocation.parse(id));
            if (type != null) {
               TAP_SOURCES.put(type, profileName);
            }
         } catch (Throwable ignored) {
         }
      }

      for (JsonElement element : readArray(pt, "source_patterns")) {
         try {
            TRAIL_SOURCE_PATTERNS.add(element.getAsString());
         } catch (Throwable ignored) {
         }
      }

      if (TRAIL_SOURCE_PATTERNS.isEmpty()) {
         // default: every coloured trail variant those mods ship, not just the ids listed above. Deliberately
         // narrow ("trailsmoke", "rocketmissiletrail", ...) so smoke launchers and explosions stay untouched.
         TRAIL_SOURCE_PATTERNS.add("mianbaos_modernwarfare:*trailsmoke*");
         TRAIL_SOURCE_PATTERNS.add("mianbaos_modernwarfare:*rocketmissiletrail*");
         TRAIL_SOURCE_PATTERNS.add("mianbaos_modernwarfare:*rockettrail*");
         TRAIL_SOURCE_PATTERNS.add("mianbaos_modernwarfare:*trailsecond*");
      }
      }

      // never clean up the particles we spawn ourselves for the replacement blast
      for (String protectedId : new String[]{
         "createbigcannons:shell_explosion_cloud", "createbigcannons:shell_explosion_smoke", "createbigcannons:shell_blast_wave"
      }) {
         ParticleType<?> type = BuiltInRegistries.PARTICLE_TYPE.get(ResourceLocation.parse(protectedId));
         if (type != null) {
            PROTECTED_TYPES.add(type);
         }
      }

      if (json.has("flare_glow") && json.get("flare_glow").isJsonObject()) {
         JsonObject glow = json.getAsJsonObject("flare_glow");
         flareGlow.enabled = TrailSettings.readBoolean(glow, "enabled", flareGlow.enabled);
         flareGlow.color = TrailSettings.readColor(glow, "color_rgb", flareGlow.color);
         flareGlow.size = Math.max(0.05, TrailSettings.readDouble(glow, "size", flareGlow.size));
         flareGlow.alpha = TrailSettings.readDouble(glow, "alpha", flareGlow.alpha);
         flareGlow.spikeLength = Math.max(0.2, TrailSettings.readDouble(glow, "spike_length", flareGlow.spikeLength));
         flareGlow.spikeThickness = Math.max(0.05, TrailSettings.readDouble(glow, "spike_thickness", flareGlow.spikeThickness));
         flareGlow.distanceScale = Math.max(0.0, TrailSettings.readDouble(glow, "distance_scale", flareGlow.distanceScale));
         flareGlow.distanceScaleMax = Math.max(1.0, TrailSettings.readDouble(glow, "distance_scale_max", flareGlow.distanceScaleMax));
         flareHideRadius = Math.max(0.5, TrailSettings.readDouble(glow, "hide_radius", flareHideRadius));
         for (JsonElement element : readArray(glow, "hide_particles")) {
            try {
               ParticleType<?> type = BuiltInRegistries.PARTICLE_TYPE.get(ResourceLocation.parse(element.getAsString()));
               if (type != null) {
                  FLARE_HIDDEN.add(type);
               }
            } catch (Throwable ignored) {
            }
         }
      }

      JsonObject profiles = json.has("profiles") && json.get("profiles").isJsonObject()
         ? json.getAsJsonObject("profiles")
         : new JsonObject();
      for (Map.Entry<String, JsonElement> entry : profiles.entrySet()) {
         if (!entry.getValue().isJsonObject()) {
            continue;
         }

         TrailSettings settings = PROFILES.getOrDefault(entry.getKey(), TrailSettings.defaults(entry.getKey())).copy();
         settings.read(entry.getValue().getAsJsonObject());
         PROFILES.put(entry.getKey(), settings);
      }

      for (JsonElement element : readArray(json, "suppress_particles")) {
         try {
            ParticleType<?> type = BuiltInRegistries.PARTICLE_TYPE.get(ResourceLocation.parse(element.getAsString()));
            if (type != null) {
               SUPPRESSED_TYPES.add(type);
            }
         } catch (Throwable ignored) {
         }
      }

      for (JsonElement element : readArray(json, "drivers")) {
         if (!element.isJsonObject()) {
            continue;
         }

         JsonObject driver = element.getAsJsonObject();
         String profileName = driver.has("profile") ? driver.get("profile").getAsString() : "";
         TrailSettings settings = PROFILES.get(profileName);
         if (settings == null) {
            TrailRework.LOGGER.warn("[trail_rework] driver references unknown profile '{}'", profileName);
            continue;
         }

         List<String> patterns = new ArrayList<>();
         for (JsonElement pattern : readArray(driver, "entity_types")) {
            patterns.add(pattern.getAsString());
         }

         RULES.add(
            new DriverRule(
               settings,
               patterns,
               TrailSettings.readDouble(driver, "nozzle_offset", 0.6),
               (int)TrailSettings.readDouble(driver, "burn_ticks", 0.0),
               (int)TrailSettings.readDouble(driver, "min_ticks", 1.0),
               TrailSettings.readDouble(driver, "min_speed", 0.0)
            )
         );
      }

      resolveTypes();
   }

   private static Iterable<JsonElement> readArray(JsonObject json, String key) {
      if (json.has(key) && json.get(key).isJsonArray()) {
         return json.getAsJsonArray(key);
      }

      return new JsonArray();
   }

   private static void resolveTypes() {
      BY_TYPE.clear();
      if (RULES.isEmpty()) {
         return;
      }

      int matched = 0;
      for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
         ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
         if (key == null) {
            continue;
         }

         String id = key.toString();
         for (DriverRule rule : RULES) {
            if (rule.matches(id)) {
               BY_TYPE.put(type, rule);
               matched++;
               break;
            }
         }
      }

      TrailRework.LOGGER.info("[trail_rework] {} entity type(s) bound to trails", matched);
   }

   // ------------------------------------------------------------------
   // per emitter aerodynamic trail lifetime (set from the block's own GUI)
   // ------------------------------------------------------------------

   /** Learned fade time per emitter key, so the GUI lookup cannot flap between two values while flying. */
   private static final Map<Long, Double> AERO_KEY_LIFETIME = new HashMap<>();

   /**
    * Fade time configured for this emitter's trail creator block, or -1 when there is none.
    *
    * <p>The GUI value is stored by block position, and a block on a moving sub level keeps plot local
    * coordinates, so the positional match only happens to be correct near the place where the GUI was used.
    * Looking it up on every sample therefore returned the value for some positions and "unset" for others -
    * which rescaled the whole ribbon between two fade times. Once an emitter has been matched, the value is
    * remembered for that emitter key, so it stays put.
    */
   public static double aeroLifetimeFor(long key, net.minecraft.world.phys.Vec3 world) {
      Double known = AERO_KEY_LIFETIME.get(key);
      if (known != null && known > 0.0) {
         return known;
      }

      double found = aeroLifetimeNear(world);
      if (found > 0.0) {
         if (AERO_KEY_LIFETIME.size() > 256) {
            AERO_KEY_LIFETIME.clear();
         }

         AERO_KEY_LIFETIME.put(key, found);
      }

      return found;
   }

   public static double aeroLifetimeNear(net.minecraft.world.phys.Vec3 worldPosition) {
      if (AERO_LIFETIME.isEmpty() || worldPosition == null) {
         return -1.0;
      }

      double best = 3.0 * 3.0;
      int found = -1;
      for (Map.Entry<Long, Integer> entry : AERO_LIFETIME.entrySet()) {
         net.minecraft.core.BlockPos pos = net.minecraft.core.BlockPos.of(entry.getKey());
         double dx = pos.getX() + 0.5 - worldPosition.x;
         double dy = pos.getY() + 0.5 - worldPosition.y;
         double dz = pos.getZ() + 0.5 - worldPosition.z;
         double distance = dx * dx + dy * dy + dz * dz;
         if (distance <= best) {
            best = distance;
            found = entry.getValue();
         }
      }

      return found;
   }

   public static int aeroLifetimeAt(long blockKey, int fallbackTicks) {
      return AERO_LIFETIME.getOrDefault(blockKey, fallbackTicks);
   }

   public static int cycleAeroLifetime(long blockKey, int deltaTicks, int fallbackTicks) {
      int current = AERO_LIFETIME.getOrDefault(blockKey, fallbackTicks);
      int next = Math.max(20, Math.min(400, current + deltaTicks));
      AERO_LIFETIME.put(blockKey, next);
      // the GUI value changed, so any value learned for an emitter key is stale
      AERO_KEY_LIFETIME.clear();
      saveAeroLifetimes();
      return next;
   }

   private static void loadAeroLifetimes() {
      try {
         // the GUI values may have changed, so any learned per emitter mapping is stale now
         AERO_KEY_LIFETIME.clear();
         aeroPath = FMLPaths.CONFIGDIR.get().resolve("trail_rework_aero.json");
         if (!Files.exists(aeroPath)) {
            return;
         }

         String raw = new String(Files.readAllBytes(aeroPath), StandardCharsets.UTF_8);
         for (Map.Entry<String, JsonElement> entry : JsonParser.parseString(raw).getAsJsonObject().entrySet()) {
            try {
               AERO_LIFETIME.put(Long.parseLong(entry.getKey()), entry.getValue().getAsInt());
            } catch (Throwable ignored) {
            }
         }
      } catch (Throwable ignored) {
      }
   }

   private static void saveAeroLifetimes() {
      try {
         if (aeroPath == null) {
            aeroPath = FMLPaths.CONFIGDIR.get().resolve("trail_rework_aero.json");
         }

         JsonObject json = new JsonObject();
         for (Map.Entry<Long, Integer> entry : AERO_LIFETIME.entrySet()) {
            json.addProperty(Long.toString(entry.getKey()), entry.getValue());
         }

         Files.write(aeroPath, json.toString().getBytes(StandardCharsets.UTF_8));
      } catch (Throwable ignored) {
      }
   }

   public static TrailSettings profile(String name) {
      return PROFILES.get(name);
   }

   public static Map<String, TrailSettings> profiles() {
      return PROFILES;
   }

   private static JsonObject defaultJson() {
      JsonObject json = new JsonObject();
      json.addProperty("_readme", "trail_rework: soft ribbon trails. Save while the game runs to hot-reload.");
      json.addProperty("debug", false);
      json.addProperty("suppression_radius", 96.0);
      json.add("suppress_particles", new JsonArray());
      json.add("drivers", new JsonArray());
      JsonObject profiles = new JsonObject();
      profiles.add("missile", TrailSettings.defaults("missile").toJson());
      profiles.add("rocket", TrailSettings.defaults("rocket").toJson());
      profiles.add("taov_rocket", TrailSettings.defaults("taov_rocket").toJson());
      profiles.add("aero", TrailSettings.defaults("aero").toJson());
      json.add("profiles", profiles);
      return json;
   }

   public static final class AeroSettings {
      public boolean enabled = true;
      public String profile = "aero";
      public boolean useBlockColor = true;
      public double referenceThickness = 0.2;
      public double referenceAlpha = 118.0;
      /** How far the generated ribbon is shifted behind the emitter, in blocks (1 block = 1 格 = 1 unit). */
      public double trailOffset = 0.0;
      /** First order low pass factor of the measured emitter speed (0.02 .. 1, higher = snappier). */
      public double speedSmoothing = 0.45;
      /** Below this fraction of the GUI threshold the trail stops immediately instead of holding. */
      public double speedHysteresis = 0.85;
      /** How many ticks a running trail survives inside the hysteresis band before it stops. */
      public int speedReleaseTicks = 4;
   }

   public static final class TaovSettings {
      public boolean enabled = true;
      public String profile = "taov_rocket";
   }

   /**
    * 音爆（{@link SonicBoom}）的外观参数。
    *
    * <p>默认值全部照抄 Create: Flight Control 的 {@code SonicBoomConfig}（那个 mod 的 {@code config/create_flight_control-common.toml}），
    * 所以抄过来的效果第一眼就该和飞控计算机上勾了音爆的飞机一模一样；要改风格就改这里，不用碰那边的配置。
    */
   public static final class SonicBoomSettings {
      public boolean enabled = true;
      /** 触发速度，m/s。原版飞控计算机的默认阈值就是 340（≈ 音速）。 */
      public double speedThreshold = 340.0;
      /**
       * 判定用的平均窗口（tick）。默认 5 = 0.25 秒。
       *
       * <p>服务端物理是一 tick 一跳的，单次采样里可能夹着传送修正、子步跳变、快照成批到达之类的尖峰；
       * 用时间窗的位移平均就能把尖峰摊掉（340 m/s 的体在 0.25 秒里走 85 格，一个 30 格的尖峰只值
       * 0.35 马赫），这是「0.5 马赫也响」那一轮问题的根治办法。窗口越短越跟手（破音速那一下更及时），
       * 越长越稳；尖峰的额外防护（清窗 / 连续两个窗口）不依赖窗口长度。
       */
      public int averageTicks = 5;
      /** 同一个体两次音爆之间至少隔多少 tick。 */
      public int cooldownTicks = 40;
      /**
       * 结构件抑制：附近那个更大的体也在超音速时，小的体不响（留给父体）。
       *
       * <p>原版靠 `质量 > 1.35x 或 体积 > 1.8x` 认父体，客户端拿不到质量，只留体积这一条。
       */
      public boolean suppressChildBodies = true;
      /** 超过这个距离（格）的体不响。0.9.3 起默认 768，和气动尾迹的 render_distance 一样远。 */
      public double maxDistance = 768.0;
      /**
       * 音效（飞控计算机那一声）只在这么远以内才请求（0.9.3）。
       *
       * <p>视觉要「超视距可见」，但声音没必要在 700 格外还让服务端发一次 payload；
       * 分开之后：云能看到 768 格，声音还是原来的 256 格。
       */
      public double soundDistance = 256.0;
      /**
       * 远距离放大：{@code 1 + (distance - distance_min) × distance_scale}，封顶 {@code distance_scale_max}（0.9.3）。
       *
       * <p>和气动尾迹的 {@code puff_distance_scale} 是同一个思路：一个 8 格宽的锥在 700 格外只有几个像素，
       * 不放大就只剩一个「白点」，放大之后才有轮廓可读。近处（≤ distance_min）完全不动。
       *
       * <p>0.14.0：上限 3.5 → **6.0**。3.5 在 800 格刚好到顶，再远就又不长大了；6.0 让 1500 格外
       * （8 格 → 48 格）还是一个能看见的团 —— 「像气动尾迹那样超远视距可见」需要这一步。
       */
      public double distanceScale = 0.0035;
      public double distanceScaleMax = 6.0;
      /** 从多少格开始放大（0.9.3）。96 格以内保持真实尺寸。 */
      public double distanceMin = 96.0;
      /** 每 tick 最多放几次，防止一整个编队同时破音速把客户端冲垮。多出来的下个 tick 补。 */
      public int maxPerTick = 2;
      /**
       * 服务端权威时客户端「补云」的等待时间（tick，0.11.1，出厂 10 = 0.5 秒）。
       *
       * <p>为什么需要：0.11.0 一收到服务端的 {@code status(authoritative=1)} 就把客户端自己的判定整段关掉，
       * 服务端只要有一个环节不成立（专用服务器上 Sable 看不到物理体、服务器没更新 mod、包丢了），
       * 云就**彻底**没有。现在客户端照常测速，只是多等这么久：服务端正常时它的 {@code spawn} 一个 RTT
       * 就到（≈2~6 tick），这里永远轮不到；服务端没反应时最多晚 0.5 秒，云还是会出现。
       *
       * <p>{@code 0} = 立刻自己补（效果≈0.10.0 的纯客户端判定，服务端的云只做追加）；
       * 调大 = 更信任服务端（比如跨洋服务器 RTT 高、或者想严格用服务端的位姿）。
       */
      public int fallbackTicks = 10;
      /**
       * 物理体簇的判定间距（格，0.8.4）。
       *
       * <p>「簇」= 用电机、焊接连成一台机器的那些物理体。客户端拿不到服务端的约束图，所以按几何算：
       * 两个体的**外接盒间距**不超过这个值就算连在一起（焊接是贴着的 = 0，电机两头也基本贴着）。
       * 调小能防止两架停得近的飞机被并成一簇（0 = 只并盒子真的重叠的），调大则更宽松。
       */
      public double clusterLinkDistance = 2.5;
      /**
       * 结构指纹查找（0.10.0）：调整器调的参数同时按「簇的形状」记一份，于是蓝图保存/放置、
       * 复制粘贴、拆了重拼之后仍然接得上（UUID 变了，形状没变）。
       *
       * <p>{@code false} = 只按 UUID 记（老行为：蓝图放出来就回落到全局值）。
       */
      public boolean designProfiles = true;
      /** 「音爆效果调整器」放进哪个创造栏（按资源命名空间匹配，飞控学的物品都在 create_flight_control 下）。 */
      public String adjusterTab = "create_flight_control";
      /** 锥口半径 = 最大边长 × 这个比例，再夹在 [min_radius, max_radius] 内。 */
      public double radiusScale = 0.26;
      public double minRadius = 2.5;
      public double maxRadius = 14.0;
      /** 全局尺寸倍率（1.0 = 和原版粒子云一样大；0.8.2 起默认 0.75）。 */
      public double sizeMultiplier = 0.75;
      /** 锥长 = 锥口半径 × 这个比例。 */
      public double lengthScale = 0.78;
      /**
       * 云雾存活时间的随机下限 / 上限（tick，0.12.0）。
       *
       * <p>出厂 60…100 tick = **3…5 秒**：0.12.0 起音爆云是「跨音速瞬间的那一团」——
       * 破音速时出现，3~5 秒后自己散掉，**即使机体一直保持超音速也不会续命**（0.9.0~0.11.x 是 10~15 秒 +
       * 超音速无限续命，等于「一直超音速就一直挂着一团云」，那不是音爆云而是发动机尾焰了）。
       *
       * <p>这 3~5 秒里如果机体掉到音速以下，云立刻开始散（{@code dismiss_ticks}，0.5 秒，按不规则区块散完）。
       * 想回到老行为：把这两个值调回 200/300（但注意续命逻辑已经删掉了，所以仍然是一次性寿命）。
       */
      public int lifetimeMinTicks = 60;
      public int lifetimeMaxTicks = 100;
      /**
       * 长出时间（tick，0.9.0）：整团云不是一下出现，而是这么久之内**一块一块**长满。
       *
       * <p>40 tick = 2 秒。太短（&lt; 10 tick）会重新变成「啪一下出现」，太长（&gt; 60）会像在慢慢凝结。
       */
      public int growTicks = 24;
      /** 自然到寿时的散场时间（tick，0.12.0）：20 tick = 1 秒，按不规则区块一块一块掉下去。 */
      public int shrinkTicks = 20;
      /**
       * 被驳回（掉到音速以下）时的散场时间（tick，0.12.0）：**比自然到寿快得多**。
       *
       * <p>出厂 10 tick = 0.5 秒 —— 需求是「这期间若飞机掉下音速，音爆云立即消散」，0.5 秒的不规则散开
       * 既读作「立刻」，又不会像整团瞬间消失那样突兀。0 = 直接整团消失。
       */
      public int dismissTicks = 10;
      /**
       * 出现/消失时区块边缘的软边宽度（0.9.0）。
       *
       * <p>0.12 = 阈值上下各 0.12 的过渡带：区块长大/收缩时边界是柔的（硬边会像贴图在开关）。
       * 调大到 0.25 更朦胧（但「一块一块」会不明显），调到 0.05 边界清楚但会有纸片感。
       */
      public double revealBand = 0.12;
      // ---- 0.13.0：形状每次都不同 + 开局「残块闪一下再合成」----
      /**
       * 形状随机度（0.13.0）：每次音爆的**壳间距抖动、出现/消失图块、时间轴长短**按这个比例随机。
       *
       * <p>0 = 每次完全一样（0.12.0 的行为，可复现）；1 = 最大随机（出厂）。
       * 影响的是「这一团长什么样、怎么长出来、怎么散掉」，不改尺寸/寿命区间/浓度。
       */
      public double shapeVariety = 1.0;
      /**
       * 开局「残块闪一下」持续多少 tick（0.13.0）：0 = 关掉（退回 0.12.0 的整团慢慢长）。
       *
       * <p>0.13.1 起 12 tick = 0.6 秒（0.13.0 是 8 tick）：残块要**分波次**出现
       * （1 块 / 2 块 / 3 块，每波间隔 2.6 tick = 130 ms），8 tick 只有 90 ms 间隔，眼睛容易读成一整下。
       * 这段时间里画的是 {@code flicker_fragments} 块**残缺的锥块**，每块都**长在锥尖上**、随进度往锥口方向延伸
       * （0.13.2），在 20 Hz 的频率上随机亮/暗（闪烁）；窗口结束时它们消失、
       * 整团云已经是满的 —— 也就是「先闪出几块残缺的，再组成完整的」。必须远小于 {@code grow_ticks}，
       * 否则整团云会先长满再被残块盖住。
       */
      public int flickerTicks = 12;
      /** 同时闪出几块残缺残块（0.13.0）。6 块 = 3 波（1 / 2 / 3 块，各在自己的方位和时刻出现）。 */
      public int flickerFragments = 6;
      /**
       * 残块离最终位置的横向散布（0.13.0，单位 = 锥口半径）：出现时散开这么多，随合成进度线性收拢到 0。
       *
       * <p><b>0.13.2 起出厂 0</b>（0.13.1 是 0.55）：横向「从旁边飞进来」读起来就是「从外沿往内部收」，
       * 和需求要的「残缺部分从锥尖处形成、向外沿延伸」正好相反。残块现在改为**长在锥尖上、沿轴向外延伸**
       * （见 {@code SonicCone.fragment}），这个键只在想额外加一点侧向偏移时才用（0.2~0.5 会重新出现「扑过来」的观感）。
       */
      public double flickerSpread = 0.0;
      /** 残块的相对不透明度（0.13.0）：0.80 比整团淡一点，闪烁时不会白得刺眼。 */
      public double flickerAlpha = 0.8;
      /**
       * 每块残块占整团云多大（0.13.0，0.1…1.0）：方位跨度 = {@code 2π × 这个 × (0.55…1.0)}。
       *
       * <p>0.13.1 起 0.40（≈ 一块 80°~145° 的锥块）。轴向上 0.13.2 改成「从锥尖往外长、最长到锥长的 55%~100%」，
       * 所以是「残缺」而不是缩小的整团；比 0.45 收一点是为了让三个波次的分界看得出来（一块不会自己盖住半个锥）。
       */
      public double flickerSize = 0.40;
      /**
       * 服务端每隔多少 tick 给客户端发一次「这团云的世界位姿」（0.14.0，锚点 + 朝向 + 速度）。
       *
       * <p>为什么需要：云是挂在 Sable 物理体上的，而**别人的飞机**在几百格外这个客户端根本拿不到物理体
       * （Sable 只同步附近的体）→ 没有世界位姿就画不出来，这就是「看不到别人音爆云」的根因。
       *
       * <p>2 = 10 Hz：340 m/s 的飞机两 tick 飞 34 格，客户端按包里的速度外推（帧内还带 partialTick），
       * 所以看不出跳动。1 = 每 tick 发（最顺、包量翻倍）；4~6 = 省流量但转弯时会有几格的滞后。
       */
      public int poseTicks = 2;
      /** 锥面圆周分段数（我们自己的锥形用它；原版粒子云是夹到 60..68 圈的另一种做法）。 */
      public int segments = 24;
      /** 音效：基础音量 + 每个最大边长格数加一点，封顶 max_volume。 */
      public double baseVolume = 6.0;
      public double volumePerBlock = 0.04;
      public double maxVolume = 10.0;

      // ---- 0.8.0：锥形改用尾迹自己的渲染层画（见 SonicCone），下面是它的外观 ----
      /**
       * 原版把锥口半径和锥长都乘了 1.1（它 {@code createCloudParticles} 里的 {@code scaledRadius} /
       * {@code scaledLength}）。保持 1.1 就是「大小和原版一样」。
       */
      public double sizeScale = 1.1;
      /** 锥尖在锚点前方 = 锥长 × size_scale × 这个值（原版 coneOffset 的 0.54）。 */
      public double apexOffset = 0.54;
      /** 锥底在锚点后方 = 锥长 × size_scale × 这个值（原版是 -0.46，于是总跨度正好 1.1 个锥长）。 */
      public double baseOffset = -0.46;
      /**
       * 整个锥沿锥尖方向前移多少格（0.8.2 起默认 4.0）。
       *
       * <p>锚点取的是物理体外接盒中心，而机体、发动机喷口、激波锥其实在重心之前，所以原位置看起来「偏后」。
       * 这个偏移加在**体局部坐标**里，跟着机体一起转。
       */
      public double forwardOffset = 0.0;
      /** 沿轴向的圈数，越大透明度/颜色的渐变越细。 */
      public int axialSteps = 10;
      /** 锥面基础不透明度 0..255（原版粒子的基准就是 118）。0.9.2 起 236 = 浓度翻倍。 */
      public int alpha = 236;
      // ---- 0.8.6：锥面浓度分布 + 外部羽化（问题二 / 问题三）----
      /** 锥尖处（最内）的相对浓度，1.0 = 用 alpha。 */
      public double densityApex = 1.0;
      /** 锥口 / 圆面边缘处（最外）的相对浓度，0.30 = 30%（再低边缘会提前消失，看起来像闪烁）。 */
      public double densityMouth = 0.30;
      /**
       * 羽化层数：由内到外叠几层同轴锥壳。
       *
       * <p>1 = 单层（无过渡的纸片感，0.8.5 及以前就是这样）；4 = 有厚度且边缘柔和（0.9.2 起出厂值）；
       * 5 以上几何量继续翻倍但肉眼差别不大。
       */
      public int featherLayers = 8;
      /**
       * 羽化宽度：最外层锥口比核心宽多少（0.45 = 45% 的锥口半径，20 格机体约 1.9 格晕边）。
       *
       * <p>0.9.2 从 0.22 加宽到 0.45：光靠「有浓度 → 没浓度」一刀切永远有硬边，
       * 必须让最外那几级的 alpha 小到看不见，并且把台阶铺在足够宽的径向范围上。
       */
      public double featherSpread = 0.35;
      /** 羽化衰减：外层 alpha 权重的指数（1.5 时四层权重约 0.47 / 0.31 / 0.17 / 0.06）。 */
      public double featherFalloff = 2.0;
      /**
       * 锥口那条**圆边**的柔化带（0.9.2）：沿轴最后这一段把 alpha 平滑降到 0。
       *
       * <p>原来 {@code density_mouth = 0.30} 让锥口还留着 30% 的浓度，几何却在 t = 1 处戛然而止，
       * 于是那条圆形边界是一条硬线（从背后看更明显：视线擦过锥面，边缘那一圈 alpha 叠得最厚）。
       * 0.18 = 最后 18% 的锥长做淡出（20 格机体约 0.6 格），圆边就化开了。0 = 不淡出（旧观感）。
       */
      public double rimFade = 0.18;
      // ---- 0.8.7：锥面「流动」；0.8.9 换成噪声（不再有正弦环带）----
      /** 流动开关（关掉 = 0.8.6 的静态浓度分布，几何也不再抖）。 */
      public boolean flowEnabled = true;
      /**
       * 流动速度：每秒沿**母线**（锥尖 → 底面点）推进几个锥长。
       *
       * <p>0.8.7/0.8.8 这个键的含义是「每秒扫过几个波长」（4.0），换算成沿锥面推进是
       * 4.0 / 1.6 = 2.5 个锥长/秒；0.8.9 去掉波长之后直接沿用这个换算结果。
       * 0.9.2：用户嫌 2.5 太慢 → **7.5**（再快 3 倍）。20 格机体一个锥长 3.04 格 → 约 23 格/秒。
       */
      public double flowSpeed = 7.5;
      /**
       * 噪声频率：沿锥长方向跨几个噪声格。
       *
       * <p>2.6 → 一个 3 格长的锥上有 2.6 个起伏（格宽约 1.2 格），配合 default 的 18 圈采样
       * 大约 7 个采样/格，既不会糊成一片也不会闪烁。方位向格数由它乘 4 再夹到 [6, 12]。
       */
      public double flowNoiseScale = 2.6;
      /**
       * 流动幅度：浓度在 {@code [1 - amount, 1 + amount]} 内起伏（均值仍为 1.0，所以不改整体浓度）。
       *
       * <p>0.9.0 起默认 0.12（0.65…1.35 太抢眼，看着像在水下打灯；±12% 只是「有东西在动」的暗示）。
       */
      public double flowAmount = 0.12;
      /**
       * 几何抖动幅度（0.8.9）：半径与轴向位置各按噪声抖 {@code ±flow_wobble}。
       *
       * <p>只抖浓度是不够的 —— alpha 的等值线会沿着规则的锥面走，看上去还是一层一层的环。
       * 0.10 = 半径 ±10%、轴向 ±0.35 个环距，锥的轮廓变成不规则云雾，但整体仍是锥形。0 = 完全规则的锥。
       */
      public double flowWobble = 0.10;
      // ---- 0.8.9：把圆锥内部填满（体积层 + 径向 浅→深→浅）----
      /**
       * 体积层数：圆锥内部叠几层半径递减的同轴锥壳。
       *
       * <p>1 = 关掉体积填充（退回 0.8.8 的「空壳」）；6 = 内部填满且格数不爆；上限 12。
       * 这是本功能唯一的性能旋钮：顶点数 ≈ 圈数 × 段数 × (体积层 + 羽化层) × 4。
       */
      public int volumeShells = 14;
      /**
       * 体积层占用多少 alpha 预算（0…0.95）。
       *
       * <p>0.5 = 一半预算给内部、一半留给锥面 + 羽化：总不透明度不变（两张表的权重加起来还是 1.0），
       * 所以锥不会突然变亮变暗。调大内部更浓、锥面更淡（边缘更虚）；调小则相反。
       */
      public double volumeShare = 0.58;
      /** 径向浓度曲线的指数：{@code (1 - p²)^falloff}，越大「贴轴心浓、贴锥面薄」的反差越强。 */
      public double volumeFalloff = 1.5;
      /** 最内层体积壳的半径倍率（0.10 = 距轴心 10% 的锥口半径，避免在轴心退化成一条线）。 */
      public double volumeInner = 0.05;
      /** 锥口处（边缘）的颜色，RGB。 */
      public int[] colorEdge = {226, 235, 238};
      /** 锥心（中段最浓处）的颜色，RGB。 */
      public int[] colorCenter = {255, 255, 255};
   }

   /** Our own flicker at the flare body, replacing the fire control mod sparkle particles. */
   public static final class FlareGlowSettings {
      public boolean enabled = true;
      public int[] color = {255, 186, 64};
      public double size = 1.0;
      public double alpha = 210.0;
      /** Star spike half length in blocks = size * spikeLength. */
      public double spikeLength = 3.2;
      public double spikeThickness = 0.42;
      /** Star growth per block of distance, so a distant flare is still a readable star. */
      public double distanceScale = 0.03;
      public double distanceScaleMax = 2.5;
      public double hideRadius = 3.0;
   }

   public static final class ParticleTrailSettings {
      public boolean enabled = true;
      public String profile = "missile";
      public double linkRadius = 24.0;
      public int maxTrails = 256;
      public double minSpeed = 0.0;
   }

   public static final class ExplosionSettings {
      public boolean enabled = false;
      /** Lower bound for the visible blast power: weaker blasts are drawn at this size, not skipped. */
      public double minPower = 5.0;
      /** Visible radius = explosion power * blastSpread. 2.0 is the vanilla entity damage radius. */
      public double blastSpread = 2.0;
      public double maxRadius = 220.0;
      /** Never draw a blast smaller than this radius, so small munitions still throw a real cloud. */
      public double minVisualRadius = 16.0;
      /** CBC fireball power = visible radius * coreScale. */
      public double coreScale = 0.35;
      /** Extra fireballs = radius / cloudSpacing, on top of {@link #cloudsBase}. */
      public double cloudSpacing = 14.0;
      public double cloudsBase = 2.0;
      public double cloudsMax = 9.0;
      /** Smoke puffs = radius * puffDensity, clamped to 8 .. 96. */
      public double puffDensity = 1.0;
      /** Puff screen size in CBC scale units = radius * puffScale (a puff is about 0.15 * scale blocks). */
      public double puffScale = 1.7;
      public int puffLifetime = 140;
      public double puffDrift = 1.2;
      public boolean suppressVanilla = true;
      /** Power assumed for blasts that only exist as another mod's own virtual particles (no real Explosion). */
      public double fallbackPower = 8.0;
      /** A particle burst needs at least this many particles to count as a detonation (trail markers send one). */
      public int minBurstParticles = 3;
      /**
       * Draw a blast for a lone explosion particle that carries a {@code power_hints} entry.
       *
       * <p>Mianbao munitions send their whole detonation as one {@code force=true} particle, which is the
       * only thing that reaches a client beyond the 64 block vanilla explosion packet - without this the
       * far half of every engagement looks like nothing happened. Trail markers are told apart by waiting
       * a few ticks for a follow-up (see {@code ExplosionFx}).
       */
      public boolean singleParticleBlasts = true;
   }

   /** Fire control's "virtual" (beyond visual range) missile visuals carry no entity, only particles. */
   public static final class VirtualTrailSettings {
      public boolean enabled = true;
      public String profile = "missile";
      /**
       * Radius in blocks in which a virtual exhaust swallows the munition's own trail particle.
       *
       * <p>Fire control pushes its exhaust from the warhead while the munition keeps puffing its own
       * particle from the tail, a fraction of a block to a couple of blocks behind. Feeding both built two
       * ribbons for one missile, printed on top of each other. Both samples arrive in the same tick, so the
       * dedupe only ever compares samples of one tick and a salvo flying a few blocks apart stays intact.
       */
      public double dedupeRadius = 6.0;
      /**
       * Fire control launched the round, so the munition's own trail particle is blocked outright.
       *
       * <p>Exactly one producer per missile: a round fired from the fire control panel is drawn by fire
       * control's virtual exhaust, a round fired directly has no virtual exhaust and is drawn by its own
       * trail particles. {@link #dedupeRadius} only catches the same tick; this mark survives a couple of
       * ticks, so a particle that spawns a tick late cannot start the second ribbon either.
       */
      public boolean blockParticles = true;
      /** Half width of the exhaust corridor behind the warhead in which particles are blocked. */
      public double blockRadius = 4.0;
      /** How many ticks a fire control mark keeps blocking, so timing jitter cannot slip through. */
      public int blockTicks = 3;
   }

   /**
    * One ribbon per exhaust.
    *
    * <p>Two producers can draw the same missile: its own particle stream and fire control's virtual one.
    * The dedupe above stops the second point from being fed at all; this block is the safety net for the
    * cases where both already own a chain - the redundant ribbon is <em>hidden</em>, never deleted, so the
    * trail can never break up into the dashes a deletion sweep caused.
    */
   public static final class OneRibbonSettings {
      public boolean enabled = true;
      /** Heads further apart than this cannot be the same exhaust (two missiles in a salvo sit wider). */
      public double headRadius = 2.5;
      /** A sample of the thin ribbon must lie this close to the other ribbon to count as the same exhaust. */
      public double overlapRadius = 2.0;
      /** Ribbons shorter than this are left alone: a fresh trail has nothing to be a duplicate of yet. */
      public int minSamples = 4;
      /** Profiles that must never be collapsed, because several of them legitimately fly together. */
      public java.util.List<String> exemptProfiles = new java.util.ArrayList<>(java.util.List.of("flare"));
   }

   public static final class DriverRule {
      private final TrailSettings settings;
      private final List<String> patterns;
      private final double nozzleOffset;
      private final int burnTicks;
      private final int minTicks;
      private final double minSpeed;

      DriverRule(TrailSettings settings, List<String> patterns, double nozzleOffset, int burnTicks, int minTicks, double minSpeed) {
         this.settings = settings;
         this.patterns = patterns;
         this.nozzleOffset = nozzleOffset;
         this.burnTicks = burnTicks;
         this.minTicks = minTicks;
         this.minSpeed = minSpeed;
      }

      public TrailSettings settings() {
         return this.settings;
      }

      public double nozzleOffset() {
         return this.nozzleOffset;
      }

      public boolean wantsSample(int ageTicks, double speed) {
         if (ageTicks < this.minTicks) {
            return false;
         }

         if (this.minSpeed > 0.0 && speed < this.minSpeed) {
            return false;
         }

         return this.burnTicks <= 0 || ageTicks <= this.burnTicks;
      }

      boolean matches(String id) {
         for (String pattern : this.patterns) {
            if (glob(pattern, id)) {
               return true;
            }
         }

         return false;
      }
   }

   static boolean glob(String pattern, String value) {
      if (pattern.indexOf('*') < 0) {
         return pattern.equals(value);
      }

      String[] parts = pattern.split("\\*", -1);
      int index = 0;
      for (int part = 0; part < parts.length; part++) {
         String chunk = parts[part];
         if (chunk.isEmpty()) {
            continue;
         }

         int found = value.indexOf(chunk, index);
         if (found < 0) {
            return false;
         }

         if (part == 0 && !pattern.startsWith("*") && found != 0) {
            return false;
         }

         index = found + chunk.length();
      }

      String last = parts[parts.length - 1];
      return pattern.endsWith("*") || (!last.isEmpty() && value.endsWith(last));
   }
}
