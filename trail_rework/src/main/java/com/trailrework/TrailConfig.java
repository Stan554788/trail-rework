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
   /**
    * 0.20.2: aerodynamic emitters whose "smoker" (la yan qi) toggle is on, keyed by the store key
    * ({@code aeroKey(uuid, blockPos)}). Absent = off, so a generator that was never toggled keeps the plain
    * smooth ribbon. Client side only: the aero trail is a pure client visual.
    */
   private static final Map<Long, Boolean> AERO_SMOKER = new HashMap<>();
   private static Path aeroSmokerPath;
   /** 0.21.12: {@code aerodynamic.smoker} of the bundled default, used when the user config predates it. */
   private static JsonObject bundledSmoker;
   private static boolean bundledSmokerLoaded;
   private static boolean smokerFallbackLogged;
   /** Suffix appended to the base profile name to build the smoker variant ({@code aero+smoke}). */
   private static final String SMOKER_SUFFIX = "+smoke";
   /** The smoker variant of the aerodynamic profile, or null when the feature / the base is missing. */
   private static TrailSettings smokerProfile;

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
   /**
    * 0.20.9: time constant (ticks) of the filter that keeps the visible tip from stepping.
    *
    * <p>The emitter of an aerodynamic generator is sampled once per client tick, and the flight control pose it is
    * taken from only advances at the body's own update rate, so the raw tip lands in jumps. The tip the renderer
    * uses is therefore a decaying offset from that raw target: it keeps moving at the old speed across a jump and
    * settles onto the new target in about one time constant. 0 = off (the tip is exactly the raw target).
    */
   private static double tipSmoothTicks = 1.5;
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
    * 灏捐抗鐢ㄨ嚜宸辩殑 core shader 鐢伙紙{@link TrailShaders}锛夛紝鑰屼笉鏄?vanilla 鐨?{@code position_color}銆?
    *
    * <p>杩欐槸鍏夊奖鍏煎鐨勫叧閿紑鍏筹細鐢?{@code position_color} 鏃?Iris 浼氭妸灏捐抗濉炶繘鍏夊奖鍖呯殑
    * {@code gbuffers_basic}锛堜笉閫忔槑閫氶亾锛夛紝閫忔槑搴﹀拰鐑熼浘鎰熶細琚偅涓€氶亾鍚冩帀銆傛敼鎴愯嚜宸辩殑 shader 灏变笉浼氳鏇挎崲銆?
    * 鍙湪 {@code SmokeRenderType} 绗竴娆℃瀯閫犳椂璇讳竴娆★紝鎵€浠ユ敼杩欎釜閿**閲嶅惎娓告垙**锛堜笉鍍忓叾瀹冮敭瀛樼洏鍗崇敓鏁堬級銆?
    */
   private static boolean ownSmokeShader = true;
   /**
    * 0.15.0：整层尾迹改由一个 {@code PARTICLE_SHEET_TRANSLUCENT} 粒子来画（见 TrailParticles）。
    *
    * <p>开光影时这是「和场景融合」的唯一办法：粒子通道会被光影包接管，吃到 lightmap / 雾 / 曝光；
    * 我们自己的 core shader 虽然不会被改名，但也吃不到任何后处理，看着发亮。关掉它退回 0.14.0 的自绘路径。
    */
   private static boolean renderViaParticles = false;
   /**
    * 0.16.0: flatten the modelview stack while the trail is drawn (same as the fire control / Mianbao channel).
    *
    * <p>The camera transform moves from the GPU modelview to the CPU side ({@code event.getModelViewMatrix()}),
    * so whatever matrix the level pass left behind can no longer push the trail off screen. Turn this off to
    * get exactly the 0.15.x behaviour back (GPU modelview untouched).
    */
   private static boolean flattenModelView = true;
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

   /** See {@link #renderViaParticles}: draw the trail layer through the vanilla particle pipeline (0.15.0). */
   public static boolean renderViaParticles() {
      return renderViaParticles;
   }

   /** See {@link #flattenModelView}: draw with an identity modelview (0.16.0, the reference channel). */
   public static boolean flattenModelView() {
      return flattenModelView;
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
    * 1 world unit in this code base, so a "4 鏍? offset is {@code 4.0} in these units.
    */
   public static net.minecraft.world.phys.Vec3 aeroTravelDirection(long key) {
      return AERO_DIRECTION.get(key);
   }

   /** Fraction of the estimated travel the tip is allowed to reach (never 1.0: keeps it behind). */
   public static double tipReachScale() {
      return tipReachScale;
   }

   /** Ticks a stale tip takes to retract to the last sample instead of popping away. */
   public static double tipSmoothTicks() {
      return tipSmoothTicks;
   }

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
         loadAeroSmoker();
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
            loadAeroSmoker();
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

      // 涓€绾?ID锛堝脊浣撶骇锛夛細proxy 瀹炰綋 id锛堢伀鎺ц櫄鎷熷脊鐨勭湡韬唤锛夆啋 寮逛綋瀹炰綋锛堢揣鍖归厤锛夆啋 閾搁€?
      long level1 = MissileTrailLink.identifyVirtual(level, position, velocity);
      if (level1 == 0L) {
         return;
      }

      // 杩欎竴鍙戝脊浠庤繖涓€鍒昏捣鐢辩伀鎺х殑铏氭嫙鎺掓皵鐢伙細瀹冭嚜宸辩殑灏捐抗绮掑瓙鍦ㄦ帴涓嬫潵鍑?tick 鍐呬繚鎸佹矇榛?
      // 锛堣 virtual_trail.block_particles锛夛紝涓€涓柗鍙ｅ彧鏈変竴涓敓浜ц€?
      MissileTrailLink.markVirtual(position, velocity, level.getGameTime(), level1);
      MissileTrailLink.sampleVirtual(level, virtualTrail.profile, exhaust, level1);
   }

   /**
    * Fire control's virtual countermeasure: one ribbon per flare, identity first.
    *
    * <p>0.17.x moved the whole (flare only) policy to {@link CountermeasureFeed}: the flare's proxy entity is
    * captured at the generation point ({@code CountermeasureIdentityMixin}), so one flare is always one ribbon.
    * The old geometric attribution and the "nearest free chain" guess are gone - those two are what made two
    * flares of one burst swap ribbons every tick (back and forth) and eventually merge into a single track.
    */
   public static void onVirtualCountermeasure(net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.world.phys.Vec3 position) {
      CountermeasureFeed.sample(level, position);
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
         // 寮逛綋鑷繁宸茬粡鍦ㄧ敾杩欐潯灏捐抗锛堝疄浣撻┍鍔?/ 鐏帶铏氭嫙鎺掓皵锛夆啋 绮掑瓙鍙悶鎺夛紝涓嶅啀鍠備竴鏉℃柊鐨勫甫瀛愩€?
         // 鈥滈檮杩戞湁娌℃湁鍒殑甯﹀瓙鈥濊繖绉嶅氨杩戝垽瀹氾紙鏃?identityCovers锛夊凡缁忓垹鎺夛細瀹冧細鎶婇偦寮圭殑绮掑瓙涓€璧峰悶鎺夈€?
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

   /**
    * 0.21.12：这份配置该用哪个 {@code aerodynamic.smoker} 块。
    *
    * <p>0.20.2 之后的配置文件里才有这个块。用**旧版本 config** 的人（配置文件还在，只是没有新键）读出来是
    * 「这个功能不存在」，于是界面上那一行显示「停用」—— 朋友装上去看到的就是这个。现在缺块时用 jar 里
    * 自带默认配置的那一块顶上：功能可用、数值就是出货默认值，用户那份文件不用动。
    *
    * @param aeroJson 配置里的 {@code aerodynamic} 对象
    * @return 实际使用的 smoker 块；null = 连默认配置都读不到（那就真的停用）
    */
   static JsonObject smokerBlock(JsonObject aeroJson) {
      if (aeroJson != null && aeroJson.has("smoker") && aeroJson.get("smoker").isJsonObject()) {
         return aeroJson.getAsJsonObject("smoker");
      }

      JsonObject fallback = bundledSmokerBlock();
      if (fallback != null && !smokerFallbackLogged) {
         smokerFallbackLogged = true;
         TrailRework.LOGGER.info(
            "[trail_rework] {} has no aerodynamic.smoker block (it was written by an older version), so the shipped"
               + " one is used - the feature works, but the other keys in that file are their old values. Delete"
               + " that file to get the whole current default config.",
            path == null ? "the config" : path.getFileName().toString()
         );
      }

      return fallback;
   }

   /** jar 里那份 {@code trail_rework.default.json} 的 {@code aerodynamic.smoker}（只读一次）。 */
   private static JsonObject bundledSmokerBlock() {
      if (bundledSmokerLoaded) {
         return bundledSmoker;
      }

      bundledSmokerLoaded = true;
      try (java.io.InputStream stream = TrailConfig.class.getResourceAsStream("/trail_rework.default.json")) {
         if (stream == null) {
            return null;
         }

         JsonObject root = JsonParser.parseString(new String(stream.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
         JsonObject aero = root.getAsJsonObject("aerodynamic");
         if (aero != null && aero.has("smoker") && aero.get("smoker").isJsonObject()) {
            bundledSmoker = aero.getAsJsonObject("smoker");
         }
      } catch (Throwable ignored) {
         // 读不到就当没有：拉烟器整块停用，其它一切照旧
      }

      return bundledSmoker;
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
      smokerProfile = null;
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
      // 0.16.0 migration: a config file written before 0.16.0 has no "flatten_modelview" key, and its
      // "render_via_particles: true" was the 0.15.0 default - it must not keep the old particle channel
      // selected, or upgrading would silently change nothing. 0.16.0 draws through the RenderType channel.
      boolean pre016 = !json.has("flatten_modelview");
      renderViaParticles = !pre016 && TrailSettings.readBoolean(json, "render_via_particles", false);
      flattenModelView = TrailSettings.readBoolean(json, "flatten_modelview", true);
      suppressionRadius = TrailSettings.readDouble(json, "suppression_radius", suppressionRadius);
      cleanupRadius = Math.max(0.0, TrailSettings.readDouble(json, "cleanup_radius", cleanupRadius));
      suppressAlways = TrailSettings.readBoolean(json, "suppress_always", suppressAlways);
      tipSmoothing = Math.max(0.0, Math.min(1.0, TrailSettings.readDouble(json, "tip_smoothing", tipSmoothing)));
      tipReachScale = Math.max(0.5, Math.min(1.0, TrailSettings.readDouble(json, "tip_reach_scale", tipReachScale)));
      tipRetractTicks = Math.max(0.5, Math.min(10.0, TrailSettings.readDouble(json, "tip_retract_ticks", tipRetractTicks)));
      tipSmoothTicks = Math.max(0.0, Math.min(10.0, TrailSettings.readDouble(json, "tip_smooth_ticks", tipSmoothTicks)));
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
         // 0.21.10: negative = the smoke starts IN FRONT of the generator (blocks along the heading)
         aero.trailOffset = Math.max(-32.0, Math.min(32.0, TrailSettings.readDouble(aeroJson, "trail_offset", aero.trailOffset)));
         aero.speedSmoothing = Math.max(0.02, Math.min(1.0, TrailSettings.readDouble(aeroJson, "speed_smoothing", aero.speedSmoothing)));
         aero.speedHysteresis = Math.max(0.1, Math.min(1.0, TrailSettings.readDouble(aeroJson, "speed_hysteresis", aero.speedHysteresis)));
         aero.speedReleaseTicks = Math.max(
            0, Math.min(40, (int)TrailSettings.readDouble(aeroJson, "speed_release_ticks", (double)aero.speedReleaseTicks))
         );
         // 0.21.12: 旧配置文件里可能还没有 smoker 块，那时用 jar 里默认配置的那一块（见 smokerBlock）
         JsonObject smokerJson = smokerBlock(aeroJson);
         if (smokerJson != null) {
            aero.smoker.configured = true;
            aero.smoker.enabled = TrailSettings.readBoolean(smokerJson, "enabled", aero.smoker.enabled);

            // 0.21.10: negative = the smoker's smoke starts that many blocks in front of the generator
            aero.smoker.trailOffsetExtra = Math.max(-16.0, Math.min(16.0, TrailSettings.readDouble(smokerJson, "trail_offset_extra", aero.smoker.trailOffsetExtra)));
            if (smokerJson.has("profile")) {
               aero.smoker.profile = smokerJson.get("profile").getAsString();
            }

            // the rest of that object is a normal profile block: read onto a copy of the base profile below
            aero.smoker.detail = smokerJson;
         }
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
         // 0.9.3锛氳瑙?768 鏍笺€侀煶鏁?256 鏍煎垎寮€锛涜繙璺濈鏀惧ぇ锛堝拰姘斿姩灏捐抗鐨?puff_distance_scale 鍚屾€濊矾锛?
         sonicBoom.soundDistance = Math.max(0.0, TrailSettings.readDouble(boomJson, "sound_distance", sonicBoom.soundDistance));
         sonicBoom.distanceScale = Math.max(0.0, Math.min(0.1, TrailSettings.readDouble(boomJson, "distance_scale", sonicBoom.distanceScale)));
         sonicBoom.distanceScaleMax = Math.max(1.0, Math.min(16.0, TrailSettings.readDouble(boomJson, "distance_scale_max", sonicBoom.distanceScaleMax)));
         sonicBoom.distanceMin = Math.max(0.0, Math.min(4096.0, TrailSettings.readDouble(boomJson, "distance_min", sonicBoom.distanceMin)));
         sonicBoom.maxPerTick = Math.max(1, Math.min(32, (int)TrailSettings.readDouble(boomJson, "max_per_tick", (double)sonicBoom.maxPerTick)));
         // 0.11.1锛氭湇鍔＄鏉冨▉鏃跺鎴风琛ヤ簯鐨勭瓑寰?tick锛? = 绔嬪埢鑷繁琛ワ紝鏁堟灉鈮?.10.0 鐨勭函瀹㈡埛绔垽瀹氾級
         sonicBoom.fallbackTicks = Math.max(0, Math.min(200, (int)TrailSettings.readDouble(boomJson, "fallback_ticks", (double)sonicBoom.fallbackTicks)));
         // 0.8.4锛氱墿鐞嗕綋绨?= 澶栨帴鐩掗棿璺?鈮?杩欎釜鍊肩殑杩為€氬垎閲忥紱璋冩暣鍣ㄦ斁鍦ㄥ摢涓垱閫犳爮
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
         // 0.19.0: size_multiplier removed (it was the 0.8.2 shrink-to-0.75 tweak, from before the adjuster)
         sonicBoom.minRadius = Math.max(0.25, Math.min(256.0, TrailSettings.readDouble(boomJson, "min_radius", sonicBoom.minRadius)));
         sonicBoom.maxRadius = Math.max(1.0, Math.min(512.0, TrailSettings.readDouble(boomJson, "max_radius", sonicBoom.maxRadius)));
         // 0.9.0锛氬鍛芥敼鎴?10~15 绉掗殢鏈猴紝鍙﹀澶氫簡銆岄暱鍑?/ 鏁ｆ帀銆嶄袱娈垫椂闂达紙lifetime_ticks / fade_start 宸插簾寮冿級
         sonicBoom.lifetimeMinTicks = Math.max(1, Math.min(2400, (int)TrailSettings.readDouble(boomJson, "lifetime_min_ticks", (double)sonicBoom.lifetimeMinTicks)));
         sonicBoom.lifetimeMaxTicks = Math.max(sonicBoom.lifetimeMinTicks, Math.min(2400, (int)TrailSettings.readDouble(boomJson, "lifetime_max_ticks", (double)sonicBoom.lifetimeMaxTicks)));
         sonicBoom.growTicks = Math.max(1, Math.min(400, (int)TrailSettings.readDouble(boomJson, "grow_ticks", (double)sonicBoom.growTicks)));
         sonicBoom.shrinkTicks = Math.max(1, Math.min(400, (int)TrailSettings.readDouble(boomJson, "shrink_ticks", (double)sonicBoom.shrinkTicks)));
         sonicBoom.dismissTicks = Math.max(0, Math.min(200, (int)TrailSettings.readDouble(boomJson, "dismiss_ticks", (double)sonicBoom.dismissTicks)));
         sonicBoom.revealBand = Math.max(0.02, Math.min(0.45, TrailSettings.readDouble(boomJson, "reveal_band", sonicBoom.revealBand)));
         // 0.13.0锛氬嚭鐜?娑堝け鐨勫舰鐘舵瘡娆′笉鍚?+ 寮€灞€澶氬潡娈嬬己娈嬪潡闂竴涓嬪啀鍚堟垚鏁村洟
         sonicBoom.shapeVariety = Math.max(0.0, Math.min(1.0, TrailSettings.readDouble(boomJson, "shape_variety", sonicBoom.shapeVariety)));
         sonicBoom.flickerTicks = Math.max(0, Math.min(40, (int)TrailSettings.readDouble(boomJson, "flicker_ticks", (double)sonicBoom.flickerTicks)));
         sonicBoom.flickerFragments = Math.max(0, Math.min(12, (int)TrailSettings.readDouble(boomJson, "flicker_fragments", (double)sonicBoom.flickerFragments)));
         sonicBoom.flickerSpread = Math.max(0.0, Math.min(2.0, TrailSettings.readDouble(boomJson, "flicker_spread", sonicBoom.flickerSpread)));
         sonicBoom.flickerAlpha = Math.max(0.0, Math.min(2.0, TrailSettings.readDouble(boomJson, "flicker_alpha", sonicBoom.flickerAlpha)));
         sonicBoom.flickerSize = Math.max(0.1, Math.min(1.0, TrailSettings.readDouble(boomJson, "flicker_size", sonicBoom.flickerSize)));
         // 0.14.0锛氭瘡 pose_ticks 缁欏鎴风鍙戜竴娆′簯鐨勪笘鐣屼綅濮匡紙杩滅娌℃湁鐗╃悊浣撴椂闈犲畠鐢伙級
         sonicBoom.poseTicks = Math.max(1, Math.min(20, (int)TrailSettings.readDouble(boomJson, "pose_ticks", (double)sonicBoom.poseTicks)));
         sonicBoom.segments = Math.max(8, Math.min(64, (int)TrailSettings.readDouble(boomJson, "segments", (double)sonicBoom.segments)));
         sonicBoom.baseVolume = Math.max(0.0, Math.min(64.0, TrailSettings.readDouble(boomJson, "base_volume", sonicBoom.baseVolume)));
         sonicBoom.volumePerBlock = Math.max(0.0, Math.min(4.0, TrailSettings.readDouble(boomJson, "volume_per_block", sonicBoom.volumePerBlock)));
         sonicBoom.maxVolume = Math.max(0.1, Math.min(64.0, TrailSettings.readDouble(boomJson, "max_volume", sonicBoom.maxVolume)));
         // 0.8.0锛氶敟褰紙SonicCone锛夌殑澶栬
         sonicBoom.sizeScale = Math.max(0.1, Math.min(10.0, TrailSettings.readDouble(boomJson, "size_scale", sonicBoom.sizeScale)));
         sonicBoom.apexOffset = Math.max(0.0, Math.min(4.0, TrailSettings.readDouble(boomJson, "apex_offset", sonicBoom.apexOffset)));
         sonicBoom.baseOffset = Math.max(-4.0, Math.min(0.0, TrailSettings.readDouble(boomJson, "base_offset", sonicBoom.baseOffset)));
         // 0.19.0: forward_offset removed (it was the 0.8.2 "4 blocks forward" tweak, zeroed in 0.12.0)
         // 0.18.0: 音爆云高度（世界 Y 偏移，正数向上），滑块范围一样是 ±32
         sonicBoom.heightOffset = Math.max(-32.0, Math.min(32.0, TrailSettings.readDouble(boomJson, "height_offset", sonicBoom.heightOffset)));
         // 0.19.1: preview-only forward compensation (blocks along the cone axis), see the field javadoc
         sonicBoom.previewForwardBias = Math.max(-8.0, Math.min(8.0, TrailSettings.readDouble(boomJson, "preview_forward_bias", sonicBoom.previewForwardBias)));
         sonicBoom.axialSteps = Math.max(2, Math.min(32, (int)TrailSettings.readDouble(boomJson, "axial_steps", (double)sonicBoom.axialSteps)));
         sonicBoom.alpha = Math.max(0, Math.min(255, (int)TrailSettings.readDouble(boomJson, "alpha", (double)sonicBoom.alpha)));
         // 0.8.6锛氭祿搴︾敱閿ュ皷鍒伴敟鍙ｅ彉娴?+ 澶栭儴缇藉寲
         sonicBoom.densityApex = Math.max(0.0, Math.min(1.0, TrailSettings.readDouble(boomJson, "density_apex", sonicBoom.densityApex)));
         sonicBoom.densityMouth = Math.max(0.0, Math.min(1.0, TrailSettings.readDouble(boomJson, "density_mouth", sonicBoom.densityMouth)));
         sonicBoom.featherLayers = Math.max(1, Math.min(12, (int)TrailSettings.readDouble(boomJson, "feather_layers", (double)sonicBoom.featherLayers)));
         sonicBoom.featherSpread = Math.max(0.0, Math.min(1.0, TrailSettings.readDouble(boomJson, "feather_spread", sonicBoom.featherSpread)));
         sonicBoom.featherFalloff = Math.max(0.0, Math.min(6.0, TrailSettings.readDouble(boomJson, "feather_falloff", sonicBoom.featherFalloff)));
         // 0.9.2锛氶敟鍙ｉ偅鏉″渾杈圭殑鏌斿寲甯︼紙涓嶈灏辨槸鏃ц鎰燂級
         sonicBoom.rimFade = Math.max(0.0, Math.min(0.6, TrailSettings.readDouble(boomJson, "rim_fade", sonicBoom.rimFade)));
         // 0.8.7锛氶敟闈㈡祦鍔紙閿ュ皷 鈫?鍦嗗彛杈圭紭锛夛紱0.8.9 璧锋槸鍣０椹卞姩锛宖low_waves 宸插簾寮冿紙鐣欏湪鏃ч厤缃噷涔熸棤瀹筹級
         sonicBoom.flowEnabled = TrailSettings.readBoolean(boomJson, "flow_enabled", sonicBoom.flowEnabled);
         sonicBoom.flowSpeed = Math.max(0.0, Math.min(20.0, TrailSettings.readDouble(boomJson, "flow_speed", sonicBoom.flowSpeed)));
         sonicBoom.flowNoiseScale = Math.max(0.5, Math.min(12.0, TrailSettings.readDouble(boomJson, "flow_noise_scale", sonicBoom.flowNoiseScale)));
         sonicBoom.flowAmount = Math.max(0.0, Math.min(1.0, TrailSettings.readDouble(boomJson, "flow_amount", sonicBoom.flowAmount)));
         sonicBoom.flowWobble = Math.max(0.0, Math.min(0.5, TrailSettings.readDouble(boomJson, "flow_wobble", sonicBoom.flowWobble)));
         // 0.8.9锛氭妸鍦嗛敟鍐呴儴濉弧锛堜綋绉眰锛?
         sonicBoom.volumeShells = Math.max(1, Math.min(20, (int)TrailSettings.readDouble(boomJson, "volume_shells", (double)sonicBoom.volumeShells)));
         sonicBoom.volumeShare = Math.max(0.0, Math.min(0.95, TrailSettings.readDouble(boomJson, "volume_share", sonicBoom.volumeShare)));
         sonicBoom.volumeFalloff = Math.max(0.0, Math.min(6.0, TrailSettings.readDouble(boomJson, "volume_falloff", sonicBoom.volumeFalloff)));
         sonicBoom.volumeInner = Math.max(0.0, Math.min(0.95, TrailSettings.readDouble(boomJson, "volume_inner", sonicBoom.volumeInner)));
         sonicBoom.colorEdge = TrailSettings.readColor(boomJson, "color_edge", sonicBoom.colorEdge);
         sonicBoom.colorCenter = TrailSettings.readColor(boomJson, "color_center", sonicBoom.colorCenter);
         // 0.9.0锛歠ade_start 宸插簾寮冿紙鏁存娣″嚭鎹㈡垚鎸夊尯鍧楁暎鎺夛級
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

      // 0.20.2: the smoker variant is derived from a finished profile, so it has to run after the loop above
      buildSmokerProfile();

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

   // ------------------------------------------------------------------
   // 0.20.2 smoker ("la yan qi") for the aerodynamic trail creator
   // ------------------------------------------------------------------

   /**
    * Builds the smoker variant of the aerodynamic profile.
    *
    * <p>It is a <b>copy</b> of the base profile (tip taper, length gradient, widths, colours, lifetime, ...)
    * with the {@code aerodynamic.smoker} block read on top, so the smoker can only add detail: puff clumps,
    * ribbon lumpiness and the spreading dissolve. Anything the block does not mention keeps the base value,
    * which is what keeps the pointed-nose / thick-tail silhouette identical.
    */
   private static void buildSmokerProfile() {
      smokerProfile = null;
      AeroSettings settings = aero;
      if (settings == null || settings.smoker == null || !settings.smoker.enabled || !settings.smoker.configured) {
         return;
      }

      String base = settings.smoker.profile == null || settings.smoker.profile.isBlank()
         ? settings.profile
         : settings.smoker.profile;
      TrailSettings source = base == null ? null : PROFILES.get(base);
      if (source == null) {
         TrailRework.LOGGER.warn("[trail_rework] aerodynamic.smoker references unknown profile '{}'", base);
         return;
      }

      TrailSettings derived = source.copy();
      try {
         if (settings.smoker.detail != null) {
            derived.read(settings.smoker.detail);
         }
      } catch (Throwable error) {
         TrailRework.LOGGER.warn("[trail_rework] aerodynamic.smoker block ignored ({})", error.toString());
      }

      derived.name = base + SMOKER_SUFFIX;
      PROFILES.put(derived.name, derived);
      smokerProfile = derived;
   }

   /** The profile name a aerodynamic sample of this emitter has to be pushed with. */
   public static String aeroProfileName(long key) {
      TrailSettings smoke = smokerProfile;
      return smoke != null && aeroSmoker(key) ? smoke.name : aero.profile;
   }

   /** True when this emitter pulls smoke. Off unless it was switched on, so nothing changes by accident. */
   public static boolean aeroSmoker(long key) {
      return Boolean.TRUE.equals(AERO_SMOKER.get(key));
   }

   /** True when the feature itself is available (config enabled + the base profile exists). */
   public static boolean aeroSmokerFeature() {
      return smokerProfile != null;
   }

   /** The derived smoker profile, or null when the feature is off. */
   public static TrailSettings aeroSmokerProfile() {
      return smokerProfile;
   }

   /** 0.21.0: extra blocks this emitter's smoke starts behind the generator (0 = not a smoker). */
   public static double aeroSmokerOffset(long key) {
      AeroSettings settings = aero();
      if (settings == null || settings.smoker == null || !settings.smoker.configured) {
         return 0.0;
      }

      return Boolean.TRUE.equals(AERO_SMOKER.get(key)) ? settings.smoker.trailOffsetExtra : 0.0;
   }

   public static int aeroSmokerCount() {
      int on = 0;
      for (Boolean value : AERO_SMOKER.values()) {
         if (Boolean.TRUE.equals(value)) {
            on++;
         }
      }

      return on;
   }

   /** Flips the toggle of one emitter and persists it; returns the new state. */
   public static boolean toggleAeroSmoker(long key) {
      boolean next = !aeroSmoker(key);
      if (AERO_SMOKER.size() > 512) {
         AERO_SMOKER.clear();
      }

      AERO_SMOKER.put(key, next);
      saveAeroSmoker();
      return next;
   }

   /**
    * Store key of one aerodynamic emitter: {@code sub level uuid ^ block pos}, exactly the key the takeover
    * in {@code AerodynamicTrailFxMixin} pushes its samples with (and therefore the key {@link TrailStore} uses).
    */
   public static long aeroKey(java.util.UUID id, net.minecraft.core.BlockPos pos) {
      return id.getMostSignificantBits()
         ^ Long.rotateLeft(id.getLeastSignificantBits(), 21)
         ^ Long.rotateLeft(pos.asLong(), 7);
   }

   private static void loadAeroSmoker() {
      try {
         aeroSmokerPath = FMLPaths.CONFIGDIR.get().resolve("trail_rework_aero_smoker.json");
         AERO_SMOKER.clear();
         if (!Files.exists(aeroSmokerPath)) {
            return;
         }

         String raw = new String(Files.readAllBytes(aeroSmokerPath), StandardCharsets.UTF_8);
         for (Map.Entry<String, JsonElement> entry : JsonParser.parseString(raw).getAsJsonObject().entrySet()) {
            try {
               AERO_SMOKER.put(Long.parseLong(entry.getKey()), entry.getValue().getAsBoolean());
            } catch (Throwable ignored) {
            }
         }
      } catch (Throwable ignored) {
      }
   }

   private static void saveAeroSmoker() {
      try {
         if (aeroSmokerPath == null) {
            aeroSmokerPath = FMLPaths.CONFIGDIR.get().resolve("trail_rework_aero_smoker.json");
         }

         JsonObject json = new JsonObject();
         for (Map.Entry<Long, Boolean> entry : AERO_SMOKER.entrySet()) {
            json.addProperty(Long.toString(entry.getKey()), entry.getValue());
         }

         Files.write(aeroSmokerPath, json.toString().getBytes(StandardCharsets.UTF_8));
      } catch (Throwable ignored) {
      }
   }

   public static TrailSettings profile(String name) {
      return PROFILES.get(name);
   }   public static Map<String, TrailSettings> profiles() {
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
      /** How far the generated ribbon is shifted behind the emitter, in blocks (1 block = 1 鏍?= 1 unit). */
      public double trailOffset = 0.0;
      /** First order low pass factor of the measured emitter speed (0.02 .. 1, higher = snappier). */
      public double speedSmoothing = 0.45;
      /** Below this fraction of the GUI threshold the trail stops immediately instead of holding. */
      public double speedHysteresis = 0.85;
      /** How many ticks a running trail survives inside the hysteresis band before it stops. */
      public int speedReleaseTicks = 4;
      /** 0.20.2 smoker ("la yan qi"): the detail block layered on top of the base profile. */
      public SmokerSettings smoker = new SmokerSettings();
   }

   /**
    * 0.20.2: the {@code aerodynamic.smoker} block.
    *
    * <p>{@code enabled} is the feature switch (false = the GUI row does nothing and no emitter can pull
    * smoke), {@code profile} is the profile whose shape is copied ("" = {@code aerodynamic.profile}) and
    * {@code detail} is the raw JSON, read onto that copy with the normal profile reader - so every key a
    * profile understands can be overridden here, and nothing else can be.
    */
   public static final class SmokerSettings {
      public boolean enabled = true;
      public String profile = "";
      public JsonObject detail = new JsonObject();
      /**
       * True when the config file actually carries an {@code aerodynamic.smoker} object.
       *
       * <p>A config written before 0.20.2 has none, and a missing block must mean "this build has no smoker"
       * rather than "smoker with all defaults" - otherwise the GUI row would offer a switch that changes
       * nothing. Delete the block to turn the whole feature off.
       */
      public boolean configured = false;
      /** 0.21.0: extra blocks this smoker's emission point is pushed back (added to aerodynamic.trail_offset). */
      public double trailOffsetExtra = 0.0;
   }

   public static final class TaovSettings {
      public boolean enabled = true;
      public String profile = "taov_rocket";
   }

   /**
    * 闊崇垎锛坽@link SonicBoom}锛夌殑澶栬鍙傛暟銆?
    *
    * <p>榛樿鍊煎叏閮ㄧ収鎶?Create: Flight Control 鐨?{@code SonicBoomConfig}锛堥偅涓?mod 鐨?{@code config/create_flight_control-common.toml}锛夛紝
    * 鎵€浠ユ妱杩囨潵鐨勬晥鏋滅涓€鐪煎氨璇ュ拰椋炴帶璁＄畻鏈轰笂鍕句簡闊崇垎鐨勯鏈轰竴妯′竴鏍凤紱瑕佹敼椋庢牸灏辨敼杩欓噷锛屼笉鐢ㄧ閭ｈ竟鐨勯厤缃€?
    */
   public static final class SonicBoomSettings {
      public boolean enabled = true;
      /** 瑙﹀彂閫熷害锛宮/s銆傚師鐗堥鎺ц绠楁満鐨勯粯璁ら槇鍊煎氨鏄?340锛堚増 闊抽€燂級銆?*/
      public double speedThreshold = 340.0;
      /**
       * 鍒ゅ畾鐢ㄧ殑骞冲潎绐楀彛锛坱ick锛夈€傞粯璁?5 = 0.25 绉掋€?
       *
       * <p>鏈嶅姟绔墿鐞嗘槸涓€ tick 涓€璺崇殑锛屽崟娆￠噰鏍烽噷鍙兘澶圭潃浼犻€佷慨姝ｃ€佸瓙姝ヨ烦鍙樸€佸揩鐓ф垚鎵瑰埌杈句箣绫荤殑灏栧嘲锛?
       * 鐢ㄦ椂闂寸獥鐨勪綅绉诲钩鍧囧氨鑳芥妸灏栧嘲鎽婃帀锛?40 m/s 鐨勪綋鍦?0.25 绉掗噷璧?85 鏍硷紝涓€涓?30 鏍肩殑灏栧嘲鍙€?
       * 0.35 椹但锛夛紝杩欐槸銆?.5 椹但涔熷搷銆嶉偅涓€杞棶棰樼殑鏍规不鍔炴硶銆傜獥鍙ｈ秺鐭秺璺熸墜锛堢牬闊抽€熼偅涓€涓嬫洿鍙婃椂锛夛紝
       * 瓒婇暱瓒婄ǔ锛涘皷宄扮殑棰濆闃叉姢锛堟竻绐?/ 杩炵画涓や釜绐楀彛锛変笉渚濊禆绐楀彛闀垮害銆?
       */
      public int averageTicks = 5;
      /** 鍚屼竴涓綋涓ゆ闊崇垎涔嬮棿鑷冲皯闅斿灏?tick銆?*/
      public int cooldownTicks = 40;
      /**
       * 缁撴瀯浠舵姂鍒讹細闄勮繎閭ｄ釜鏇村ぇ鐨勪綋涔熷湪瓒呴煶閫熸椂锛屽皬鐨勪綋涓嶅搷锛堢暀缁欑埗浣擄級銆?
       *
       * <p>鍘熺増闈?`璐ㄩ噺 > 1.35x 鎴?浣撶Н > 1.8x` 璁ょ埗浣擄紝瀹㈡埛绔嬁涓嶅埌璐ㄩ噺锛屽彧鐣欎綋绉繖涓€鏉°€?
       */
      public boolean suppressChildBodies = true;
      /** 瓒呰繃杩欎釜璺濈锛堟牸锛夌殑浣撲笉鍝嶃€?.9.3 璧烽粯璁?768锛屽拰姘斿姩灏捐抗鐨?render_distance 涓€鏍疯繙銆?*/
      public double maxDistance = 768.0;
      /**
       * 闊虫晥锛堥鎺ц绠楁満閭ｄ竴澹帮級鍙湪杩欎箞杩滀互鍐呮墠璇锋眰锛?.9.3锛夈€?
       *
       * <p>瑙嗚瑕併€岃秴瑙嗚窛鍙銆嶏紝浣嗗０闊虫病蹇呰鍦?700 鏍煎杩樿鏈嶅姟绔彂涓€娆?payload锛?
       * 鍒嗗紑涔嬪悗锛氫簯鑳界湅鍒?768 鏍硷紝澹伴煶杩樻槸鍘熸潵鐨?256 鏍笺€?
       */
      public double soundDistance = 256.0;
      /**
       * 杩滆窛绂绘斁澶э細{@code 1 + (distance - distance_min) 脳 distance_scale}锛屽皝椤?{@code distance_scale_max}锛?.9.3锛夈€?
       *
       * <p>鍜屾皵鍔ㄥ熬杩圭殑 {@code puff_distance_scale} 鏄悓涓€涓€濊矾锛氫竴涓?8 鏍煎鐨勯敟鍦?700 鏍煎鍙湁鍑犱釜鍍忕礌锛?
       * 涓嶆斁澶у氨鍙墿涓€涓€岀櫧鐐广€嶏紝鏀惧ぇ涔嬪悗鎵嶆湁杞粨鍙銆傝繎澶勶紙鈮?distance_min锛夊畬鍏ㄤ笉鍔ㄣ€?
       *
       * <p>0.14.0锛氫笂闄?3.5 鈫?**6.0**銆?.5 鍦?800 鏍煎垰濂藉埌椤讹紝鍐嶈繙灏卞張涓嶉暱澶т簡锛?.0 璁?1500 鏍煎
       * 锛? 鏍?鈫?48 鏍硷級杩樻槸涓€涓兘鐪嬭鐨勫洟 鈥斺€?銆屽儚姘斿姩灏捐抗閭ｆ牱瓒呰繙瑙嗚窛鍙銆嶉渶瑕佽繖涓€姝ャ€?
       */
      public double distanceScale = 0.0035;
      public double distanceScaleMax = 6.0;
      /** 浠庡灏戞牸寮€濮嬫斁澶э紙0.9.3锛夈€?6 鏍间互鍐呬繚鎸佺湡瀹炲昂瀵搞€?*/
      public double distanceMin = 96.0;
      /** 姣?tick 鏈€澶氭斁鍑犳锛岄槻姝竴鏁翠釜缂栭槦鍚屾椂鐮撮煶閫熸妸瀹㈡埛绔啿鍨€傚鍑烘潵鐨勪笅涓?tick 琛ャ€?*/
      public int maxPerTick = 2;
      /**
       * 鏈嶅姟绔潈濞佹椂瀹㈡埛绔€岃ˉ浜戙€嶇殑绛夊緟鏃堕棿锛坱ick锛?.11.1锛屽嚭鍘?10 = 0.5 绉掞級銆?
       *
       * <p>涓轰粈涔堥渶瑕侊細0.11.0 涓€鏀跺埌鏈嶅姟绔殑 {@code status(authoritative=1)} 灏辨妸瀹㈡埛绔嚜宸辩殑鍒ゅ畾鏁存鍏虫帀锛?
       * 鏈嶅姟绔彧瑕佹湁涓€涓幆鑺備笉鎴愮珛锛堜笓鐢ㄦ湇鍔″櫒涓?Sable 鐪嬩笉鍒扮墿鐞嗕綋銆佹湇鍔″櫒娌℃洿鏂?mod銆佸寘涓簡锛夛紝
       * 浜戝氨**褰诲簳**娌℃湁銆傜幇鍦ㄥ鎴风鐓у父娴嬮€燂紝鍙槸澶氱瓑杩欎箞涔咃細鏈嶅姟绔甯告椂瀹冪殑 {@code spawn} 涓€涓?RTT
       * 灏卞埌锛堚増2~6 tick锛夛紝杩欓噷姘歌繙杞笉鍒帮紱鏈嶅姟绔病鍙嶅簲鏃舵渶澶氭櫄 0.5 绉掞紝浜戣繕鏄細鍑虹幇銆?
       *
       * <p>{@code 0} = 绔嬪埢鑷繁琛ワ紙鏁堟灉鈮?.10.0 鐨勭函瀹㈡埛绔垽瀹氾紝鏈嶅姟绔殑浜戝彧鍋氳拷鍔狅級锛?
       * 璋冨ぇ = 鏇翠俊浠绘湇鍔＄锛堟瘮濡傝法娲嬫湇鍔″櫒 RTT 楂樸€佹垨鑰呮兂涓ユ牸鐢ㄦ湇鍔＄鐨勪綅濮匡級銆?
       */
      public int fallbackTicks = 10;
      /**
       * 鐗╃悊浣撶皣鐨勫垽瀹氶棿璺濓紙鏍硷紝0.8.4锛夈€?
       *
       * <p>銆岀皣銆? 鐢ㄧ數鏈恒€佺剨鎺ヨ繛鎴愪竴鍙版満鍣ㄧ殑閭ｄ簺鐗╃悊浣撱€傚鎴风鎷夸笉鍒版湇鍔＄鐨勭害鏉熷浘锛屾墍浠ユ寜鍑犱綍绠楋細
       * 涓や釜浣撶殑**澶栨帴鐩掗棿璺?*涓嶈秴杩囪繖涓€煎氨绠楄繛鍦ㄤ竴璧凤紙鐒婃帴鏄创鐫€鐨?= 0锛岀數鏈轰袱澶翠篃鍩烘湰璐寸潃锛夈€?
       * 璋冨皬鑳介槻姝袱鏋跺仠寰楄繎鐨勯鏈鸿骞舵垚涓€绨囷紙0 = 鍙苟鐩掑瓙鐪熺殑閲嶅彔鐨勶級锛岃皟澶у垯鏇村鏉俱€?
       */
      public double clusterLinkDistance = 2.5;
      /**
       * 缁撴瀯鎸囩汗鏌ユ壘锛?.10.0锛夛細璋冩暣鍣ㄨ皟鐨勫弬鏁板悓鏃舵寜銆岀皣鐨勫舰鐘躲€嶈涓€浠斤紝浜庢槸钃濆浘淇濆瓨/鏀剧疆銆?
       * 澶嶅埗绮樿创銆佹媶浜嗛噸鎷间箣鍚庝粛鐒舵帴寰椾笂锛圲UID 鍙樹簡锛屽舰鐘舵病鍙橈級銆?
       *
       * <p>{@code false} = 鍙寜 UUID 璁帮紙鑰佽涓猴細钃濆浘鏀惧嚭鏉ュ氨鍥炶惤鍒板叏灞€鍊硷級銆?
       */
      public boolean designProfiles = true;
      /** 銆岄煶鐖嗘晥鏋滆皟鏁村櫒銆嶆斁杩涘摢涓垱閫犳爮锛堟寜璧勬簮鍛藉悕绌洪棿鍖归厤锛岄鎺у鐨勭墿鍝侀兘鍦?create_flight_control 涓嬶級銆?*/
      public String adjusterTab = "create_flight_control";
      /** 閿ュ彛鍗婂緞 = 鏈€澶ц竟闀?脳 杩欎釜姣斾緥锛屽啀澶瑰湪 [min_radius, max_radius] 鍐呫€?*/
      public double radiusScale = 0.26;
      public double minRadius = 2.5;
      public double maxRadius = 14.0;
      // 0.19.0: size_multiplier removed - the factory cloud is the original cloud, the adjuster owns the size.
      /** 閿ラ暱 = 閿ュ彛鍗婂緞 脳 杩欎釜姣斾緥銆?*/
      public double lengthScale = 0.78;
      /**
       * 浜戦浘瀛樻椿鏃堕棿鐨勯殢鏈轰笅闄?/ 涓婇檺锛坱ick锛?.12.0锛夈€?
       *
       * <p>鍑哄巶 60鈥?00 tick = **3鈥? 绉?*锛?.12.0 璧烽煶鐖嗕簯鏄€岃法闊抽€熺灛闂寸殑閭ｄ竴鍥€嶁€斺€?
       * 鐮撮煶閫熸椂鍑虹幇锛?~5 绉掑悗鑷繁鏁ｆ帀锛?*鍗充娇鏈轰綋涓€鐩翠繚鎸佽秴闊抽€熶篃涓嶄細缁懡**锛?.9.0~0.11.x 鏄?10~15 绉?+
       * 瓒呴煶閫熸棤闄愮画鍛斤紝绛変簬銆屼竴鐩磋秴闊抽€熷氨涓€鐩存寕鐫€涓€鍥簯銆嶏紝閭ｄ笉鏄煶鐖嗕簯鑰屾槸鍙戝姩鏈哄熬鐒颁簡锛夈€?
       *
       * <p>杩?3~5 绉掗噷濡傛灉鏈轰綋鎺夊埌闊抽€熶互涓嬶紝浜戠珛鍒诲紑濮嬫暎锛坽@code dismiss_ticks}锛?.5 绉掞紝鎸変笉瑙勫垯鍖哄潡鏁ｅ畬锛夈€?
       * 鎯冲洖鍒拌€佽涓猴細鎶婅繖涓や釜鍊艰皟鍥?200/300锛堜絾娉ㄦ剰缁懡閫昏緫宸茬粡鍒犳帀浜嗭紝鎵€浠ヤ粛鐒舵槸涓€娆℃€у鍛斤級銆?
       */
      public int lifetimeMinTicks = 60;
      public int lifetimeMaxTicks = 100;
      /**
       * 闀垮嚭鏃堕棿锛坱ick锛?.9.0锛夛細鏁村洟浜戜笉鏄竴涓嬪嚭鐜帮紝鑰屾槸杩欎箞涔呬箣鍐?*涓€鍧椾竴鍧?*闀挎弧銆?
       *
       * <p>40 tick = 2 绉掋€傚お鐭紙&lt; 10 tick锛変細閲嶆柊鍙樻垚銆屽暘涓€涓嬪嚭鐜般€嶏紝澶暱锛?gt; 60锛変細鍍忓湪鎱㈡參鍑濈粨銆?
       */
      public int growTicks = 24;
      /** 鑷劧鍒板鏃剁殑鏁ｅ満鏃堕棿锛坱ick锛?.12.0锛夛細20 tick = 1 绉掞紝鎸変笉瑙勫垯鍖哄潡涓€鍧椾竴鍧楁帀涓嬪幓銆?*/
      public int shrinkTicks = 20;
      /**
       * 琚┏鍥烇紙鎺夊埌闊抽€熶互涓嬶級鏃剁殑鏁ｅ満鏃堕棿锛坱ick锛?.12.0锛夛細**姣旇嚜鐒跺埌瀵垮揩寰楀**銆?
       *
       * <p>鍑哄巶 10 tick = 0.5 绉?鈥斺€?闇€姹傛槸銆岃繖鏈熼棿鑻ラ鏈烘帀涓嬮煶閫燂紝闊崇垎浜戠珛鍗虫秷鏁ｃ€嶏紝0.5 绉掔殑涓嶈鍒欐暎寮€
       * 鏃㈣浣溿€岀珛鍒汇€嶏紝鍙堜笉浼氬儚鏁村洟鐬棿娑堝け閭ｆ牱绐佸厐銆? = 鐩存帴鏁村洟娑堝け銆?
       */
      public int dismissTicks = 10;
      /**
       * 鍑虹幇/娑堝け鏃跺尯鍧楄竟缂樼殑杞竟瀹藉害锛?.9.0锛夈€?
       *
       * <p>0.12 = 闃堝€间笂涓嬪悇 0.12 鐨勮繃娓″甫锛氬尯鍧楅暱澶?鏀剁缉鏃惰竟鐣屾槸鏌旂殑锛堢‖杈逛細鍍忚创鍥惧湪寮€鍏筹級銆?
       * 璋冨ぇ鍒?0.25 鏇存湨鑳э紙浣嗐€屼竴鍧椾竴鍧椼€嶄細涓嶆槑鏄撅級锛岃皟鍒?0.05 杈圭晫娓呮浣嗕細鏈夌焊鐗囨劅銆?
       */
      public double revealBand = 0.12;
      // ---- 0.13.0锛氬舰鐘舵瘡娆￠兘涓嶅悓 + 寮€灞€銆屾畫鍧楅棯涓€涓嬪啀鍚堟垚銆?---
      /**
       * 褰㈢姸闅忔満搴︼紙0.13.0锛夛細姣忔闊崇垎鐨?*澹抽棿璺濇姈鍔ㄣ€佸嚭鐜?娑堝け鍥惧潡銆佹椂闂磋酱闀跨煭**鎸夎繖涓瘮渚嬮殢鏈恒€?
       *
       * <p>0 = 姣忔瀹屽叏涓€鏍凤紙0.12.0 鐨勮涓猴紝鍙鐜帮級锛? = 鏈€澶ч殢鏈猴紙鍑哄巶锛夈€?
       * 褰卞搷鐨勬槸銆岃繖涓€鍥㈤暱浠€涔堟牱銆佹€庝箞闀垮嚭鏉ャ€佹€庝箞鏁ｆ帀銆嶏紝涓嶆敼灏哄/瀵垮懡鍖洪棿/娴撳害銆?
       */
      public double shapeVariety = 1.0;
      /**
       * 寮€灞€銆屾畫鍧楅棯涓€涓嬨€嶆寔缁灏?tick锛?.13.0锛夛細0 = 鍏虫帀锛堥€€鍥?0.12.0 鐨勬暣鍥㈡參鎱㈤暱锛夈€?
       *
       * <p>0.13.1 璧?12 tick = 0.6 绉掞紙0.13.0 鏄?8 tick锛夛細娈嬪潡瑕?*鍒嗘尝娆?*鍑虹幇
       * 锛? 鍧?/ 2 鍧?/ 3 鍧楋紝姣忔尝闂撮殧 2.6 tick = 130 ms锛夛紝8 tick 鍙湁 90 ms 闂撮殧锛岀溂鐫涘鏄撹鎴愪竴鏁翠笅銆?
       * 杩欐鏃堕棿閲岀敾鐨勬槸 {@code flicker_fragments} 鍧?*娈嬬己鐨勯敟鍧?*锛屾瘡鍧楅兘**闀垮湪閿ュ皷涓?*銆侀殢杩涘害寰€閿ュ彛鏂瑰悜寤朵几
       * 锛?.13.2锛夛紝鍦?20 Hz 鐨勯鐜囦笂闅忔満浜?鏆楋紙闂儊锛夛紱绐楀彛缁撴潫鏃跺畠浠秷澶便€?
       * 鏁村洟浜戝凡缁忔槸婊＄殑 鈥斺€?涔熷氨鏄€屽厛闂嚭鍑犲潡娈嬬己鐨勶紝鍐嶇粍鎴愬畬鏁寸殑銆嶃€傚繀椤昏繙灏忎簬 {@code grow_ticks}锛?
       * 鍚﹀垯鏁村洟浜戜細鍏堥暱婊″啀琚畫鍧楃洊浣忋€?
       */
      public int flickerTicks = 12;
      /** 鍚屾椂闂嚭鍑犲潡娈嬬己娈嬪潡锛?.13.0锛夈€? 鍧?= 3 娉紙1 / 2 / 3 鍧楋紝鍚勫湪鑷繁鐨勬柟浣嶅拰鏃跺埢鍑虹幇锛夈€?*/
      public int flickerFragments = 6;
      /**
       * 娈嬪潡绂绘渶缁堜綅缃殑妯悜鏁ｅ竷锛?.13.0锛屽崟浣?= 閿ュ彛鍗婂緞锛夛細鍑虹幇鏃舵暎寮€杩欎箞澶氾紝闅忓悎鎴愯繘搴︾嚎鎬ф敹鎷㈠埌 0銆?
       *
       * <p><b>0.13.2 璧峰嚭鍘?0</b>锛?.13.1 鏄?0.55锛夛細妯悜銆屼粠鏃佽竟椋炶繘鏉ャ€嶈璧锋潵灏辨槸銆屼粠澶栨部寰€鍐呴儴鏀躲€嶏紝
       * 鍜岄渶姹傝鐨勩€屾畫缂洪儴鍒嗕粠閿ュ皷澶勫舰鎴愩€佸悜澶栨部寤朵几銆嶆濂界浉鍙嶃€傛畫鍧楃幇鍦ㄦ敼涓?*闀垮湪閿ュ皷涓娿€佹部杞村悜澶栧欢浼?*
       * 锛堣 {@code SonicCone.fragment}锛夛紝杩欎釜閿彧鍦ㄦ兂棰濆鍔犱竴鐐逛晶鍚戝亸绉绘椂鎵嶇敤锛?.2~0.5 浼氶噸鏂板嚭鐜般€屾墤杩囨潵銆嶇殑瑙傛劅锛夈€?
       */
      public double flickerSpread = 0.0;
      /** 娈嬪潡鐨勭浉瀵逛笉閫忔槑搴︼紙0.13.0锛夛細0.80 姣旀暣鍥㈡贰涓€鐐癸紝闂儊鏃朵笉浼氱櫧寰楀埡鐪笺€?*/
      public double flickerAlpha = 0.8;
      /**
       * 姣忓潡娈嬪潡鍗犳暣鍥簯澶氬ぇ锛?.13.0锛?.1鈥?.0锛夛細鏂逛綅璺ㄥ害 = {@code 2蟺 脳 杩欎釜 脳 (0.55鈥?.0)}銆?
       *
       * <p>0.13.1 璧?0.40锛堚増 涓€鍧?80掳~145掳 鐨勯敟鍧楋級銆傝酱鍚戜笂 0.13.2 鏀规垚銆屼粠閿ュ皷寰€澶栭暱銆佹渶闀垮埌閿ラ暱鐨?55%~100%銆嶏紝
       * 鎵€浠ユ槸銆屾畫缂恒€嶈€屼笉鏄缉灏忕殑鏁村洟锛涙瘮 0.45 鏀朵竴鐐规槸涓轰簡璁╀笁涓尝娆＄殑鍒嗙晫鐪嬪緱鍑烘潵锛堜竴鍧椾笉浼氳嚜宸辩洊浣忓崐涓敟锛夈€?
       */
      public double flickerSize = 0.40;
      /**
       * 鏈嶅姟绔瘡闅斿灏?tick 缁欏鎴风鍙戜竴娆°€岃繖鍥簯鐨勪笘鐣屼綅濮裤€嶏紙0.14.0锛岄敋鐐?+ 鏈濆悜 + 閫熷害锛夈€?
       *
       * <p>涓轰粈涔堥渶瑕侊細浜戞槸鎸傚湪 Sable 鐗╃悊浣撲笂鐨勶紝鑰?*鍒汉鐨勯鏈?*鍦ㄥ嚑鐧炬牸澶栬繖涓鎴风鏍规湰鎷夸笉鍒扮墿鐞嗕綋
       * 锛圫able 鍙悓姝ラ檮杩戠殑浣擄級鈫?娌℃湁涓栫晫浣嶅Э灏辩敾涓嶅嚭鏉ワ紝杩欏氨鏄€岀湅涓嶅埌鍒汉闊崇垎浜戙€嶇殑鏍瑰洜銆?
       *
       * <p>2 = 10 Hz锛?40 m/s 鐨勯鏈轰袱 tick 椋?34 鏍硷紝瀹㈡埛绔寜鍖呴噷鐨勯€熷害澶栨帹锛堝抚鍐呰繕甯?partialTick锛夛紝
       * 鎵€浠ョ湅涓嶅嚭璺冲姩銆? = 姣?tick 鍙戯紙鏈€椤恒€佸寘閲忕炕鍊嶏級锛?~6 = 鐪佹祦閲忎絾杞集鏃朵細鏈夊嚑鏍肩殑婊炲悗銆?
       */
      public int poseTicks = 2;
      /** 閿ラ潰鍦嗗懆鍒嗘鏁帮紙鎴戜滑鑷繁鐨勯敟褰㈢敤瀹冿紱鍘熺増绮掑瓙浜戞槸澶瑰埌 60..68 鍦堢殑鍙︿竴绉嶅仛娉曪級銆?*/
      public int segments = 24;
      /** 闊虫晥锛氬熀纭€闊抽噺 + 姣忎釜鏈€澶ц竟闀挎牸鏁板姞涓€鐐癸紝灏侀《 max_volume銆?*/
      public double baseVolume = 6.0;
      public double volumePerBlock = 0.04;
      public double maxVolume = 10.0;

      // ---- 0.8.0锛氶敟褰㈡敼鐢ㄥ熬杩硅嚜宸辩殑娓叉煋灞傜敾锛堣 SonicCone锛夛紝涓嬮潰鏄畠鐨勫瑙?----
      /**
       * 鍘熺増鎶婇敟鍙ｅ崐寰勫拰閿ラ暱閮戒箻浜?1.1锛堝畠 {@code createCloudParticles} 閲岀殑 {@code scaledRadius} /
       * {@code scaledLength}锛夈€備繚鎸?1.1 灏辨槸銆屽ぇ灏忓拰鍘熺増涓€鏍枫€嶃€?
       */
      public double sizeScale = 1.1;
      /** 閿ュ皷鍦ㄩ敋鐐瑰墠鏂?= 閿ラ暱 脳 size_scale 脳 杩欎釜鍊硷紙鍘熺増 coneOffset 鐨?0.54锛夈€?*/
      public double apexOffset = 0.54;
      /** 閿ュ簳鍦ㄩ敋鐐瑰悗鏂?= 閿ラ暱 脳 size_scale 脳 杩欎釜鍊硷紙鍘熺増鏄?-0.46锛屼簬鏄€昏法搴︽濂?1.1 涓敟闀匡級銆?*/
      public double baseOffset = -0.46;
      // 0.19.0: forward_offset removed (0.8.2 shifted the cone 4 blocks forward, 0.12.0 zeroed it, 0.19.0 deleted it).
      // A cluster forward shift now comes from the adjuster only (SonicProfiles.Profile.forward, factory 0.0).
      /**
       * 0.18.0: world Y offset of the cloud anchor (blocks, positive = up).
       *
       * <p>Applied where the anchor is picked (server fire / client fire / adjuster preview), so the cloud can be
       * lifted or dropped without touching the cone geometry or the body pose. The adjuster slider stores the
       * per-cluster value in {@link SonicProfiles}; this one is the factory default for clusters nobody edited.
       */
      public double heightOffset = 0.0;
      /**
       * 0.19.1: preview-only forward compensation (blocks, along the cone axis, toward the tip).
       *
       * <p>This is a *rendering* nudge, not a cloud parameter. The real cloud's visible mass reads about two
       * blocks ahead of its anchor (the assembly animation grows the pieces out of the tip during the first
       * second), so a preview drawn exactly on the anchor looks like it sits behind the real cloud - which is
       * what the user measured. The value is added to the preview's forward shift ONLY: {@code SonicCone.spawn},
       * the server packet, the blueprint NBT and the per-cluster profile never read it, so it cannot move or
       * scale a real cloud, and it cannot leak into the save file.
       *
       * <p>0 = preview sits exactly on the anchor (0.18.0 behaviour). Negative pulls the preview backwards.
       */
      public double previewForwardBias = 2.0;
      /** 娌胯酱鍚戠殑鍦堟暟锛岃秺澶ч€忔槑搴?棰滆壊鐨勬笎鍙樿秺缁嗐€?*/
      public int axialSteps = 10;
      /** 閿ラ潰鍩虹涓嶉€忔槑搴?0..255锛堝師鐗堢矑瀛愮殑鍩哄噯灏辨槸 118锛夈€?.9.2 璧?236 = 娴撳害缈诲€嶃€?*/
      public int alpha = 236;
      // ---- 0.8.6锛氶敟闈㈡祿搴﹀垎甯?+ 澶栭儴缇藉寲锛堥棶棰樹簩 / 闂涓夛級----
      /** 閿ュ皷澶勶紙鏈€鍐咃級鐨勭浉瀵规祿搴︼紝1.0 = 鐢?alpha銆?*/
      public double densityApex = 1.0;
      /** 閿ュ彛 / 鍦嗛潰杈圭紭澶勶紙鏈€澶栵級鐨勭浉瀵规祿搴︼紝0.30 = 30%锛堝啀浣庤竟缂樹細鎻愬墠娑堝け锛岀湅璧锋潵鍍忛棯鐑侊級銆?*/
      public double densityMouth = 0.30;
      /**
       * 缇藉寲灞傛暟锛氱敱鍐呭埌澶栧彔鍑犲眰鍚岃酱閿ュ３銆?
       *
       * <p>1 = 鍗曞眰锛堟棤杩囨浮鐨勭焊鐗囨劅锛?.8.5 鍙婁互鍓嶅氨鏄繖鏍凤級锛? = 鏈夊帤搴︿笖杈圭紭鏌斿拰锛?.9.2 璧峰嚭鍘傚€硷級锛?
       * 5 浠ヤ笂鍑犱綍閲忕户缁炕鍊嶄絾鑲夌溂宸埆涓嶅ぇ銆?
       */
      public int featherLayers = 8;
      /**
       * 缇藉寲瀹藉害锛氭渶澶栧眰閿ュ彛姣旀牳蹇冨澶氬皯锛?.45 = 45% 鐨勯敟鍙ｅ崐寰勶紝20 鏍兼満浣撶害 1.9 鏍兼檿杈癸級銆?
       *
       * <p>0.9.2 浠?0.22 鍔犲鍒?0.45锛氬厜闈犮€屾湁娴撳害 鈫?娌℃祿搴︺€嶄竴鍒€鍒囨案杩滄湁纭竟锛?
       * 蹇呴』璁╂渶澶栭偅鍑犵骇鐨?alpha 灏忓埌鐪嬩笉瑙侊紝骞朵笖鎶婂彴闃堕摵鍦ㄨ冻澶熷鐨勫緞鍚戣寖鍥翠笂銆?
       */
      public double featherSpread = 0.35;
      /** 缇藉寲琛板噺锛氬灞?alpha 鏉冮噸鐨勬寚鏁帮紙1.5 鏃跺洓灞傛潈閲嶇害 0.47 / 0.31 / 0.17 / 0.06锛夈€?*/
      public double featherFalloff = 2.0;
      /**
       * 閿ュ彛閭ｆ潯**鍦嗚竟**鐨勬煍鍖栧甫锛?.9.2锛夛細娌胯酱鏈€鍚庤繖涓€娈垫妸 alpha 骞虫粦闄嶅埌 0銆?
       *
       * <p>鍘熸潵 {@code density_mouth = 0.30} 璁╅敟鍙ｈ繕鐣欑潃 30% 鐨勬祿搴︼紝鍑犱綍鍗村湪 t = 1 澶勬垱鐒惰€屾锛?
       * 浜庢槸閭ｆ潯鍦嗗舰杈圭晫鏄竴鏉＄‖绾匡紙浠庤儗鍚庣湅鏇存槑鏄撅細瑙嗙嚎鎿﹁繃閿ラ潰锛岃竟缂橀偅涓€鍦?alpha 鍙犲緱鏈€鍘氾級銆?
       * 0.18 = 鏈€鍚?18% 鐨勯敟闀垮仛娣″嚭锛?0 鏍兼満浣撶害 0.6 鏍硷級锛屽渾杈瑰氨鍖栧紑浜嗐€? = 涓嶆贰鍑猴紙鏃ц鎰燂級銆?
       */
      public double rimFade = 0.18;
      // ---- 0.8.7锛氶敟闈€屾祦鍔ㄣ€嶏紱0.8.9 鎹㈡垚鍣０锛堜笉鍐嶆湁姝ｅ鸡鐜甫锛?---
      /** 娴佸姩寮€鍏筹紙鍏虫帀 = 0.8.6 鐨勯潤鎬佹祿搴﹀垎甯冿紝鍑犱綍涔熶笉鍐嶆姈锛夈€?*/
      public boolean flowEnabled = true;
      /**
       * 娴佸姩閫熷害锛氭瘡绉掓部**姣嶇嚎**锛堥敟灏?鈫?搴曢潰鐐癸級鎺ㄨ繘鍑犱釜閿ラ暱銆?
       *
       * <p>0.8.7/0.8.8 杩欎釜閿殑鍚箟鏄€屾瘡绉掓壂杩囧嚑涓尝闀裤€嶏紙4.0锛夛紝鎹㈢畻鎴愭部閿ラ潰鎺ㄨ繘鏄?
       * 4.0 / 1.6 = 2.5 涓敟闀?绉掞紱0.8.9 鍘绘帀娉㈤暱涔嬪悗鐩存帴娌跨敤杩欎釜鎹㈢畻缁撴灉銆?
       * 0.9.2锛氱敤鎴峰珜 2.5 澶參 鈫?**7.5**锛堝啀蹇?3 鍊嶏級銆?0 鏍兼満浣撲竴涓敟闀?3.04 鏍?鈫?绾?23 鏍?绉掋€?
       */
      public double flowSpeed = 7.5;
      /**
       * 鍣０棰戠巼锛氭部閿ラ暱鏂瑰悜璺ㄥ嚑涓櫔澹版牸銆?
       *
       * <p>2.6 鈫?涓€涓?3 鏍奸暱鐨勯敟涓婃湁 2.6 涓捣浼忥紙鏍煎绾?1.2 鏍硷級锛岄厤鍚?default 鐨?18 鍦堥噰鏍?
       * 澶х害 7 涓噰鏍?鏍硷紝鏃笉浼氱硦鎴愪竴鐗囦篃涓嶄細闂儊銆傛柟浣嶅悜鏍兼暟鐢卞畠涔?4 鍐嶅す鍒?[6, 12]銆?
       */
      public double flowNoiseScale = 2.6;
      /**
       * 娴佸姩骞呭害锛氭祿搴﹀湪 {@code [1 - amount, 1 + amount]} 鍐呰捣浼忥紙鍧囧€间粛涓?1.0锛屾墍浠ヤ笉鏀规暣浣撴祿搴︼級銆?
       *
       * <p>0.9.0 璧烽粯璁?0.12锛?.65鈥?.35 澶姠鐪硷紝鐪嬬潃鍍忓湪姘翠笅鎵撶伅锛浡?2% 鍙槸銆屾湁涓滆タ鍦ㄥ姩銆嶇殑鏆楃ず锛夈€?
       */
      public double flowAmount = 0.12;
      /**
       * 鍑犱綍鎶栧姩骞呭害锛?.8.9锛夛細鍗婂緞涓庤酱鍚戜綅缃悇鎸夊櫔澹版姈 {@code 卤flow_wobble}銆?
       *
       * <p>鍙姈娴撳害鏄笉澶熺殑 鈥斺€?alpha 鐨勭瓑鍊肩嚎浼氭部鐫€瑙勫垯鐨勯敟闈㈣蛋锛岀湅涓婂幓杩樻槸涓€灞備竴灞傜殑鐜€?
       * 0.10 = 鍗婂緞 卤10%銆佽酱鍚?卤0.35 涓幆璺濓紝閿ョ殑杞粨鍙樻垚涓嶈鍒欎簯闆撅紝浣嗘暣浣撲粛鏄敟褰€? = 瀹屽叏瑙勫垯鐨勯敟銆?
       */
      public double flowWobble = 0.10;
      // ---- 0.8.9锛氭妸鍦嗛敟鍐呴儴濉弧锛堜綋绉眰 + 寰勫悜 娴呪啋娣扁啋娴咃級----
      /**
       * 浣撶Н灞傛暟锛氬渾閿ュ唴閮ㄥ彔鍑犲眰鍗婂緞閫掑噺鐨勫悓杞撮敟澹炽€?
       *
       * <p>1 = 鍏虫帀浣撶Н濉厖锛堥€€鍥?0.8.8 鐨勩€岀┖澹炽€嶏級锛? = 鍐呴儴濉弧涓旀牸鏁颁笉鐖嗭紱涓婇檺 12銆?
       * 杩欐槸鏈姛鑳藉敮涓€鐨勬€ц兘鏃嬮挳锛氶《鐐规暟 鈮?鍦堟暟 脳 娈垫暟 脳 (浣撶Н灞?+ 缇藉寲灞? 脳 4銆?
       */
      public int volumeShells = 14;
      /**
       * 浣撶Н灞傚崰鐢ㄥ灏?alpha 棰勭畻锛?鈥?.95锛夈€?
       *
       * <p>0.5 = 涓€鍗婇绠楃粰鍐呴儴銆佷竴鍗婄暀缁欓敟闈?+ 缇藉寲锛氭€讳笉閫忔槑搴︿笉鍙橈紙涓ゅ紶琛ㄧ殑鏉冮噸鍔犺捣鏉ヨ繕鏄?1.0锛夛紝
       * 鎵€浠ラ敟涓嶄細绐佺劧鍙樹寒鍙樻殫銆傝皟澶у唴閮ㄦ洿娴撱€侀敟闈㈡洿娣★紙杈圭紭鏇磋櫄锛夛紱璋冨皬鍒欑浉鍙嶃€?
       */
      public double volumeShare = 0.58;
      /** 寰勫悜娴撳害鏇茬嚎鐨勬寚鏁帮細{@code (1 - p虏)^falloff}锛岃秺澶с€岃创杞村績娴撱€佽创閿ラ潰钖勩€嶇殑鍙嶅樊瓒婂己銆?*/
      public double volumeFalloff = 1.5;
      /** 鏈€鍐呭眰浣撶Н澹崇殑鍗婂緞鍊嶇巼锛?.10 = 璺濊酱蹇?10% 鐨勯敟鍙ｅ崐寰勶紝閬垮厤鍦ㄨ酱蹇冮€€鍖栨垚涓€鏉＄嚎锛夈€?*/
      public double volumeInner = 0.05;
      /** 閿ュ彛澶勶紙杈圭紭锛夌殑棰滆壊锛孯GB銆?*/
      public int[] colorEdge = {226, 235, 238};
      /** 閿ュ績锛堜腑娈垫渶娴撳锛夌殑棰滆壊锛孯GB銆?*/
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
