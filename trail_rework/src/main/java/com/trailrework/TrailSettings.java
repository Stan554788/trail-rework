package com.trailrework;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Locale;

/** One tunable trail look. */
public final class TrailSettings {
   /** How the visible trail is bounded. */
   public enum Extent {
      /** Fades out after {@code lifetimeTicks} regardless of speed. */
      TIME,
      /** Always spans {@code maxLength} blocks of travelled path. */
      LENGTH
   }

   /**
    * What the width / density gradient is a function of.
    *
    * <p>{@link #TIME} is the original behaviour: {@code t = age / lifetime}, so a sample gets thicker as it
    * ages. {@link #LENGTH} drives it from the travelled distance behind the emitter instead, which is a
    * stable quantity (it never resets, is never re-scaled and does not care about the frame clock).
    */
   public enum Gradient {
      TIME,
      LENGTH
   }

   public String name = "profile";
   public Extent extent = Extent.TIME;
   public Gradient gradient = Gradient.TIME;
   /** Length in blocks (1 block = 1 格) at which a {@link Gradient#LENGTH} trail reaches full width / density. */
   public double rampLength = 40.0;
   /**
    * Shape of the length ramp, applied to {@code u = distance / ramp_length} before width / density.
    *
    * <p>1.0 is linear. Above 1 the near field stays a thin faint thread for the first blocks and only the
    * part that has fallen further behind grows thick, which is what makes a fresh trail look like it is
    * pulled out thin and then thickens from the back instead of a fully formed cone popping up.
    */
   public double rampExponent = 1.0;
   /**
    * 0.20.4: length of the width / density ramp in <b>ticks</b> instead of blocks (0 = use
    * {@link #rampLength} as before).
    *
    * <p>A length ramp makes the plume a fixed cone extruded behind the emitter: a sample only gets thick
    * once it has fallen {@code ramp_length} blocks behind, so the shape is tied to how far the emitter has
    * travelled. A time ramp ages instead: a sample is thin when it was just emitted and reaches full width
    * {@code ramp_ticks} later wherever it is, which is how smoke actually diffuses. The visual length of the
    * cone then follows the speed (8 ticks is 40 blocks at 5 blocks/tick) instead of the other way round.
    */
   public double rampTicks = 0.0;
   /** Extra width the tail gains while it dissolves, as a fraction of the full width (smoke spreading). */
   public double dissolveSpread = 0.0;
   /**
    * Length in blocks over which a {@link Gradient#LENGTH} ribbon tapers to a point at the emitter.
    *
    * <p>0 keeps the blunt end. A positive value turns the start into a needle: the width goes to zero exactly
    * at the generation point and grows smoothly back to the normal length gradient within this many blocks,
    * so there is no step or seam between the tip and the 40 block gradient.
    */
   public double taperLength = 0.0;
   /** Density kept at the very tip of a length graded ribbon, as a fraction of the maximum (0 = invisible tip). */
   public double headAlphaFraction = 0.0;
   /** Fraction of the life after which a length graded ribbon starts to dissolve (1 = never). */
   public double lifeFadeStart = 0.75;
   public double lifetimeTicks = 100.0;
   public double maxLength = 80.0;
   public double fadeInTicks = 3.0;
   /** The newest part of the ribbon is pulled in over this many ticks, so the tip melts into the emitter. */
   public double neckTicks = 2.0;
   /** "fade_out" (default), "fade_in" or "rise_fall" (faint -> dense -> quick tail fade). */
   public String alphaCurve = "fade_out";
   public double alphaMax = 205.0;
   public double fadeExponent = 1.35;
   public double widthStart = 0.11;
   public double widthEnd = 1.26;
   /** Optional multi stop gradient: {t, r, g, b} entries sorted by t. */
   public java.util.List<double[]> colorStops = new java.util.ArrayList<>();
   public int[] colorStart = {104, 104, 104};
   public int[] colorEnd = {68, 68, 68};
   public boolean secondaryRibbon = true;
   public double secondaryAlpha = 0.28;
   public double secondaryAlphaJitter = 0.08;
   public double driftHorizontalMin = 0.0015;
   public double driftHorizontalMax = 0.005;
   public double driftVerticalMin = 0.004;
   public double driftVerticalMax = 0.008;
   public int maxSamples = 128;
   /** Clumpy smoke stuck to the ribbon: average puffs per sample (0 = off). */
   public double puffDensity = 0.0;
   public double puffSizeMin = 0.5;
   public double puffSizeMax = 1.8;
   public double puffSpread = 0.6;
   public double puffAlpha = 0.55;
   /**
    * Extra puff size by the end of the gradient, as a fraction of the puff size band.
    *
    * <p>0 keeps every puff inside {@code puff_size_min .. puff_size_max} (what a flare wants). A positive
    * value multiplies a puff's size by {@code 1 + puff_size_growth * t}, so the smoke right behind the
    * projectile stays compact while the older part of the plume opens up into clouds.
    */
   public double puffSizeGrowth = 0.0;
   /**
    * 0.21.5: how much of the random size band is held back until the plume has finished thickening.
    *
    * <p>0 = every puff draws its whole {@code puff_size_min .. puff_size_max} range the moment it is born (the
    * old behaviour: a fresh blob next to the emitter could already be the biggest one). 1 = a newborn blob is
    * exactly {@code puff_size_min}, and the band opens with the same progress the ribbon thickness uses
    * ({@code ramp_ticks} / {@code ramp_length}), so the big blobs only show up once the smoke has been dragged
    * out behind the emitter.
    */
   public double puffSizeBand = 0.0;
   /** Same idea for {@link #puffSpread}: how far puffs scatter off the ribbon line, opened up with age. */
   public double puffSpreadGrowth = 0.0;
   /**
    * Extra lateral scatter as a fraction of the ribbon's own half width.
    *
    * <p>A narrow ribbon (1 block) is filled by a handful of puff blocks, but a missile plume nine blocks
    * across swallows them completely: every puff ends up inside the band and the clumps are invisible. This
    * spreads the puffs across the ribbon instead of along its centre line, so 1.0 means "as wide as the
    * ribbon". 0 keeps the old absolute behaviour, which is what the flare wants.
    */
   public double puffWidthFraction = 0.0;
   /** Extra puff size as a fraction of the ribbon's half width (0 = only {@code puff_size_*}). */
   public double puffSizeFraction = 0.0;
   /**
    * Grow a puff with distance so a far plume still reads as smoke.
    *
    * <p>A three block puff is sub pixel beyond a few hundred blocks: the ribbon is still there (it is nine
    * blocks wide) but the smoke disappears, which is exactly what "no smoke at beyond visual range" looked
    * like. The factor is {@code 1 + (distance - puff_distance_min) * scale}, capped by
    * {@link #puffDistanceScaleMax}, so near smoke is untouched and far smoke keeps a usable screen size.
    */
   public double puffDistanceScale = 0.0;
   public double puffDistanceScaleMax = 6.0;
   /** Distance in blocks beyond which {@link #puffDistanceScale} starts to apply. */
   public double puffDistanceMin = 80.0;
   /**
    * Optional packed 0xRRGGBB tint for the puffs, -1 = use the ribbon colour.
    *
    * <p>White puffs on a white ribbon are invisible: they blend into the band and the plume reads as one
    * smooth sheet. A slightly darker tone makes each blob show as volume without looking like dirt.
    */
   public int puffColor = -1;
   /** Per-puff size variation on top of {@code puff_size_min/max}: 0 = off, 0.6 = +/-60%. */
   public double puffSizeJitter = 0.0;
   /** Low frequency (per sample) size variation so whole clumps read big / small instead of white noise. */
   public double puffClump = 0.0;
   /**
    * 0.20.8: how far one puff's outline may wander away from the regular six sector fan (0 = exactly the old
    * hexagon, 1 = fully irregular).
    *
    * <p>The fan of a blob is rotated, squashed on two independent axes and every vertex is pushed around in angle
    * and radius, all from the blob's own hash. So a blob keeps its silhouette frame after frame (no flicker) while
    * the plume stops looking like it is made of identical hexagons. Everything is exactly inert at 0, so the
    * missile and flare clouds are bit for bit what they were.
    */
   public double puffShape = 0.0;
   /**
    * 0.21.0: distance (blocks) past which the puff field starts to thin out, 0 = never.
    *
    * <p>Past a few hundred blocks a one block blob is a couple of pixels, so shipping every one of them costs
    * vertices for something the eye cannot resolve. Beyond this distance the blob step grows with distance and the
    * blobs grow with it, so coverage stays the same while the vertex count falls (up to 6x at long range). Inside
    * this distance nothing changes at all.
    */
   public double puffLodStart = 192.0;
   /**
    * 0.21.11: chance (0..1) that a station also spawns one extra SMALL blob, 0 = off.
    *
    * <p>The big blobs carry the volume, these little ones give it a grainy edge. They are only emitted in the near
    * field (inside {@link #puffLodStart}), where the station count is bounded by {@code puff_lod_start / puff_step},
    * so the worst case is a few hundred extra blobs - the far field, where most stations of a long plume live, does
    * not spend a single extra vertex.
    */
   public double puffSmallChance = 0.0;
   /** Size of that extra small blob in blocks (jittered by {@code puff_size_jitter}). */
   public double puffSmallSize = 0.5;
   /** Puffs keep growing while the smoke dissolves: 2.0 = up to 3x its own size at the very end. */
   public double puffDissolveGrowth = 0.0;
   /** Colour the smoke drifts towards while it dissolves (-1 = keep the profile colour). */
   public int dissolveColor = -1;
   /** How far towards {@link #dissolveColor} the tail drifts at the end of its life (0 = off). */
   public double dissolveMix = 0.0;
   /**
    * 0.20.1: multiplier on the RGB of this profile (1.0 = unchanged).
    *
    * <p>The ribbons are drawn unlit (vertex colour only, no lightmap), so a pure white ribbon reads as if it
    * emitted light, especially at night. The aerodynamic trail takes its colour straight from the generator
    * block, whose colour defaults to white, so it read as a glowing tube. Lowering this dims the colour towards
    * smoke without touching alpha, width or shape. Only profiles that set it are affected.
    */
   public double brightness = 1.0;
   /**
    * 0.20.2: lumpiness of the ribbon itself, as a fraction of the local width (0 = off).
    *
    * <p>Multiplicative on top of the width the gradient already computed, so it can never change the overall
    * shape: the tip still tapers to a point and the tail still opens up to {@code width_end}. 0.45 makes the
    * edge wander +/-45% around the gradient, which is what turns a smooth extruded tube into a smoke line
    * with bulges. Inert at 0.0 (exactly 1.0, no rounding), so every profile that does not set it is untouched.
    */
   public double ribbonWobble = 0.0;
   /**
    * 0.20.4: multiplier on the ribbon's own alpha (1.0 = unchanged), puffs unaffected.
    *
    * <p>The smoker wants the puffs to be the trail and the band behind them only a hint, and the band's
    * opacity is also what the puffs take their alpha from - so this scales the ribbon only (applied in
    * {@code TrailRenderer.emit}), leaving the puff alpha on the full profile value.
    */
   public double ribbonAlpha = 1.0;
   /**
    * 0.20.5: how many ticks a single puff takes to fade in (and out again at the end of its life). 0 = off.
    *
    * <p>Puffs are created in groups of {@code puff_density} per sample, i.e. twenty times a second, so without
    * an envelope every group pops into existence at full size and pops out again when its sample is trimmed -
    * that is what reads as a slideshow. Inside a window of a few ticks a puff swells in and leaves the
    * {@code alpha <= 4} cut-off smoothly instead.
    */
   public double puffFadeTicks = 0.0;
   /**
    * 0.20.7: how many BLOCKS behind the live tip a puff needs to fade in (0 = use {@link #puffFadeTicks}).
    *
    * <p>Fading in on the clock ties the birth window to speed: at twelve blocks per tick six ticks of fade put
    * the first visible smoke seventy blocks behind the aircraft, so the head looked like it was being filled in
    * once per tick. With a distance the smoke appears a fixed short way behind the emitter at any speed.
    */
   public double puffFadeBlocks = 0.0;
   /**
    * 0.20.5: one puff group every this many blocks (0 = off, one group per sample as before).
    *
    * <p>{@link #puffDensity} counts groups per sample, so the number of blobs per block follows the speed: a
    * fast emitter got the same three groups spread over ten blocks and left holes between them. With a step the
    * count follows the distance instead, so the cloud stays even at any speed (the group is capped, see
    * {@code TrailRenderer.renderPuffs}).
    */
   public double puffStep = 0.0;

   /**
    * Clamp the tail density so it can only fade, never brighten (see TrailRenderer.enforceMonotoneFade).
    *
    * <p>Opt in per profile: the missile plume needs it, while the aerodynamic and flare ribbons are tuned
    * around their own curves and must not be altered by it.
    */
   public boolean monotoneFade = false;
   /**
    * Optional second ribbon drawn from the same samples, with its own settings.
    *
    * <p>One emitter, two layers: the smoke plume (this profile) plus a thin, crisp, unbroken core line
    * inside it. Null = single layer. The nested block is parsed with the same reader, so it accepts
    * every key a normal profile does (width, alpha, gradient, lifetime, ...).
    */
   private TrailSettings core;

   /** The nested core ribbon, or null when this profile draws one layer only. */
   public TrailSettings core() {
      return this.core;
   }
   public double renderDistance = 768.0;
   /** Emit nothing slower than this (blocks per tick). 0 = always emit. */
   public double minSpeed = 0.0;
   /** Fill the gap between two samples with extra points this far apart (blocks). 0 = off. */
   public double interpolationStep = 0.0;
   /** Re-split every segment into pieces this long so quads are uniform (0 = off). */
   public double resampleStep = 0.6;
   public int interpolationMax = 6;

   public static TrailSettings defaults(String name) {
      TrailSettings settings = new TrailSettings();
      settings.name = name;
      return settings;
   }

   public TrailSettings copy() {
      TrailSettings other = new TrailSettings();
      other.name = this.name;
      other.extent = this.extent;
      other.lifetimeTicks = this.lifetimeTicks;
      other.maxLength = this.maxLength;
      other.fadeInTicks = this.fadeInTicks;
      other.gradient = this.gradient;
      other.rampLength = this.rampLength;
      other.rampExponent = this.rampExponent;
      other.rampTicks = this.rampTicks;
      other.dissolveSpread = this.dissolveSpread;
      other.taperLength = this.taperLength;
      other.headAlphaFraction = this.headAlphaFraction;
      other.lifeFadeStart = this.lifeFadeStart;
      other.neckTicks = this.neckTicks;
      other.alphaCurve = this.alphaCurve;
      other.alphaMax = this.alphaMax;
      other.fadeExponent = this.fadeExponent;
      other.widthStart = this.widthStart;
      other.widthEnd = this.widthEnd;
      other.colorStops = new java.util.ArrayList<>(this.colorStops);
      other.colorStart = this.colorStart.clone();
      other.colorEnd = this.colorEnd.clone();
      other.secondaryRibbon = this.secondaryRibbon;
      other.puffDensity = this.puffDensity;
      other.puffSizeMin = this.puffSizeMin;
      other.puffSizeMax = this.puffSizeMax;
      other.puffSizeBand = this.puffSizeBand;
      other.puffSpread = this.puffSpread;
      other.puffAlpha = this.puffAlpha;
      other.puffSizeGrowth = this.puffSizeGrowth;
      other.puffSpreadGrowth = this.puffSpreadGrowth;
      other.puffWidthFraction = this.puffWidthFraction;
      other.puffSizeFraction = this.puffSizeFraction;
      other.puffDistanceScale = this.puffDistanceScale;
      other.puffDistanceScaleMax = this.puffDistanceScaleMax;
      other.puffDistanceMin = this.puffDistanceMin;
      other.puffColor = this.puffColor;
      other.puffSizeJitter = this.puffSizeJitter;
      other.puffClump = this.puffClump;
      other.puffShape = this.puffShape;
      other.puffSmallChance = this.puffSmallChance;
      other.puffSmallSize = this.puffSmallSize;
      other.puffLodStart = this.puffLodStart;
      other.puffDissolveGrowth = this.puffDissolveGrowth;
      other.dissolveColor = this.dissolveColor;
      other.dissolveMix = this.dissolveMix;
      other.brightness = this.brightness;
      other.ribbonWobble = this.ribbonWobble;
      other.ribbonAlpha = this.ribbonAlpha;
      other.puffFadeTicks = this.puffFadeTicks;
      other.puffFadeBlocks = this.puffFadeBlocks;
      other.puffStep = this.puffStep;
      other.core = this.core == null ? null : this.core.copy();
      other.monotoneFade = this.monotoneFade;
      other.secondaryAlpha = this.secondaryAlpha;
      other.secondaryAlphaJitter = this.secondaryAlphaJitter;
      other.driftHorizontalMin = this.driftHorizontalMin;
      other.driftHorizontalMax = this.driftHorizontalMax;
      other.driftVerticalMin = this.driftVerticalMin;
      other.driftVerticalMax = this.driftVerticalMax;
      other.maxSamples = this.maxSamples;
      other.renderDistance = this.renderDistance;
      other.minSpeed = this.minSpeed;
      other.interpolationStep = this.interpolationStep;
      other.resampleStep = this.resampleStep;
      other.interpolationMax = this.interpolationMax;
      return other;
   }

   public void read(JsonObject json) {
      String mode = json.has("extent_mode") ? json.get("extent_mode").getAsString().trim().toLowerCase(Locale.ROOT) : "";
      if (mode.equals("length")) {
         this.extent = Extent.LENGTH;
      } else if (mode.equals("time")) {
         this.extent = Extent.TIME;
      }

      String gradientMode = json.has("gradient_mode") ? json.get("gradient_mode").getAsString().trim().toLowerCase(Locale.ROOT) : "";
      if (gradientMode.equals("length")) {
         this.gradient = Gradient.LENGTH;
      } else if (gradientMode.equals("time")) {
         this.gradient = Gradient.TIME;
      }

      this.rampLength = Math.max(0.5, readDouble(json, "ramp_length", this.rampLength));
      this.rampExponent = clamp(readDouble(json, "ramp_exponent", this.rampExponent), 0.1, 6.0);
      this.rampTicks = Math.max(0.0, readDouble(json, "ramp_ticks", this.rampTicks));
      this.dissolveSpread = Math.max(0.0, readDouble(json, "dissolve_spread", this.dissolveSpread));
      this.taperLength = Math.max(0.0, readDouble(json, "taper_length", this.taperLength));
      this.headAlphaFraction = clamp(readDouble(json, "head_alpha_fraction", this.headAlphaFraction), 0.0, 1.0);
      this.lifeFadeStart = clamp(readDouble(json, "life_fade_start", this.lifeFadeStart), 0.0, 1.0);
      this.lifetimeTicks = Math.max(1.0, readDouble(json, "lifetime_ticks", this.lifetimeTicks));
      this.maxLength = Math.max(1.0, readDouble(json, "max_length", this.maxLength));
      this.fadeInTicks = Math.max(0.0, readDouble(json, "fade_in_ticks", this.fadeInTicks));
      this.neckTicks = Math.max(0.0, readDouble(json, "neck_ticks", this.neckTicks));
      if (json.has("alpha_curve")) {
         this.alphaCurve = json.get("alpha_curve").getAsString();
      }
      this.alphaMax = clamp(readDouble(json, "alpha_max", this.alphaMax), 0.0, 255.0);
      this.fadeExponent = Math.max(0.05, readDouble(json, "fade_exponent", this.fadeExponent));
      this.widthStart = Math.max(0.0, readDouble(json, "width_start", this.widthStart));
      this.widthEnd = Math.max(0.0, readDouble(json, "width_end", this.widthEnd));
      this.colorStops = readStops(json, "color_stops", this.colorStops);
      this.colorStart = readColor(json, "color_start_rgb", this.colorStart);
      this.colorEnd = readColor(json, "color_end_rgb", this.colorEnd);
      this.secondaryRibbon = readBoolean(json, "secondary_ribbon", this.secondaryRibbon);
      this.secondaryAlpha = clamp(readDouble(json, "secondary_alpha", this.secondaryAlpha), 0.0, 1.0);
      this.secondaryAlphaJitter = clamp(readDouble(json, "secondary_alpha_jitter", this.secondaryAlphaJitter), 0.0, 1.0);
      this.driftHorizontalMin = readDouble(json, "drift_horizontal_min", this.driftHorizontalMin);
      this.driftHorizontalMax = readDouble(json, "drift_horizontal_max", this.driftHorizontalMax);
      this.driftVerticalMin = readDouble(json, "drift_vertical_min", this.driftVerticalMin);
      this.driftVerticalMax = readDouble(json, "drift_vertical_max", this.driftVerticalMax);
      this.maxSamples = Math.max(2, (int)readDouble(json, "max_samples", (double)this.maxSamples));
      this.puffDensity = Math.max(0.0, readDouble(json, "puff_density", this.puffDensity));
      this.puffSizeMin = Math.max(0.02, readDouble(json, "puff_size_min", this.puffSizeMin));
      this.puffSizeMax = Math.max(this.puffSizeMin, readDouble(json, "puff_size_max", this.puffSizeMax));
      this.puffSizeBand = Math.max(0.0, Math.min(1.0, readDouble(json, "puff_size_band", this.puffSizeBand)));
      this.puffSpread = Math.max(0.0, readDouble(json, "puff_spread", this.puffSpread));
      this.puffAlpha = Math.max(0.0, readDouble(json, "puff_alpha", this.puffAlpha));
      this.puffSizeGrowth = Math.max(0.0, readDouble(json, "puff_size_growth", this.puffSizeGrowth));
      this.puffSpreadGrowth = Math.max(0.0, readDouble(json, "puff_spread_growth", this.puffSpreadGrowth));
      if (json.has("core") && json.get("core").isJsonObject()) {
         TrailSettings nested = defaults(this.name + "_core");
         nested.read(json.getAsJsonObject("core"));
         this.core = nested;
      }
      this.monotoneFade = readBoolean(json, "monotone_fade", this.monotoneFade);
      this.puffWidthFraction = Math.max(0.0, readDouble(json, "puff_width_fraction", this.puffWidthFraction));
      this.puffSizeFraction = Math.max(0.0, readDouble(json, "puff_size_fraction", this.puffSizeFraction));
      this.puffDistanceScale = Math.max(0.0, readDouble(json, "puff_distance_scale", this.puffDistanceScale));
      this.puffDistanceScaleMax = Math.max(1.0, readDouble(json, "puff_distance_scale_max", this.puffDistanceScaleMax));
      this.puffDistanceMin = Math.max(0.0, readDouble(json, "puff_distance_min", this.puffDistanceMin));
      if (json.has("puff_color_rgb")) {
         JsonArray rgb = json.getAsJsonArray("puff_color_rgb");
         if (rgb != null && rgb.size() >= 3) {
            this.puffColor = (rgb.get(0).getAsInt() & 0xFF) << 16 | (rgb.get(1).getAsInt() & 0xFF) << 8 | (rgb.get(2).getAsInt() & 0xFF);
         }
      }
      this.puffSizeJitter = clamp(readDouble(json, "puff_size_jitter", this.puffSizeJitter), 0.0, 1.0);
      this.puffClump = clamp(readDouble(json, "puff_clump", this.puffClump), 0.0, 1.0);
      this.puffShape = clamp(readDouble(json, "puff_shape", this.puffShape), 0.0, 1.0);
      this.puffSmallChance = clamp(readDouble(json, "puff_small_chance", this.puffSmallChance), 0.0, 1.0);
      this.puffSmallSize = Math.max(0.05, readDouble(json, "puff_small_size", this.puffSmallSize));
      this.puffLodStart = clamp(readDouble(json, "puff_lod_start", this.puffLodStart), 0.0, 8192.0);
      this.puffDissolveGrowth = Math.max(0.0, readDouble(json, "puff_dissolve_growth", this.puffDissolveGrowth));
      if (json.has("dissolve_color_rgb")) {
         JsonArray rgb = json.getAsJsonArray("dissolve_color_rgb");
         if (rgb != null && rgb.size() >= 3) {
            this.dissolveColor = (rgb.get(0).getAsInt() & 0xFF) << 16 | (rgb.get(1).getAsInt() & 0xFF) << 8 | (rgb.get(2).getAsInt() & 0xFF);
         }
      }
      this.dissolveMix = clamp(readDouble(json, "dissolve_mix", this.dissolveMix), 0.0, 1.0);
      this.brightness = clamp(readDouble(json, "brightness", this.brightness), 0.05, 1.5);
      this.ribbonWobble = clamp(readDouble(json, "ribbon_wobble", this.ribbonWobble), 0.0, 1.0);
      this.ribbonAlpha = clamp(readDouble(json, "ribbon_alpha", this.ribbonAlpha), 0.0, 1.0);
      this.puffFadeTicks = clamp(readDouble(json, "puff_fade_ticks", this.puffFadeTicks), 0.0, 20.0);
      this.puffFadeBlocks = clamp(readDouble(json, "puff_fade_blocks", this.puffFadeBlocks), 0.0, 64.0);
      this.puffStep = clamp(readDouble(json, "puff_step", this.puffStep), 0.0, 16.0);
      this.renderDistance = Math.max(16.0, readDouble(json, "render_distance", this.renderDistance));
      this.minSpeed = Math.max(0.0, readDouble(json, "min_speed", this.minSpeed));
      this.interpolationStep = Math.max(0.0, readDouble(json, "interpolation_step", this.interpolationStep));
      this.resampleStep = Math.max(0.0, readDouble(json, "resample_step", this.resampleStep));
      this.interpolationMax = Math.max(0, Math.min(32, (int)readDouble(json, "interpolation_max", (double)this.interpolationMax)));
   }

   public JsonObject toJson() {
      JsonObject json = new JsonObject();
      json.addProperty("extent_mode", this.extent == Extent.LENGTH ? "length" : "time");
      json.addProperty("gradient_mode", this.gradient == Gradient.LENGTH ? "length" : "time");
      json.addProperty("ramp_length", this.rampLength);
      json.addProperty("ramp_exponent", this.rampExponent);
      json.addProperty("ramp_ticks", this.rampTicks);
      json.addProperty("dissolve_spread", this.dissolveSpread);
      json.addProperty("taper_length", this.taperLength);
      json.addProperty("head_alpha_fraction", this.headAlphaFraction);
      json.addProperty("life_fade_start", this.lifeFadeStart);
      json.addProperty("lifetime_ticks", this.lifetimeTicks);
      json.addProperty("max_length", this.maxLength);
      json.addProperty("fade_in_ticks", this.fadeInTicks);
      json.addProperty("neck_ticks", this.neckTicks);
      json.addProperty("alpha_curve", this.alphaCurve);
      json.addProperty("alpha_max", this.alphaMax);
      json.addProperty("fade_exponent", this.fadeExponent);
      json.addProperty("width_start", this.widthStart);
      json.addProperty("width_end", this.widthEnd);
      if (!this.colorStops.isEmpty()) {
         JsonArray stops = new JsonArray();
         for (double[] stop : this.colorStops) {
            JsonObject entry = new JsonObject();
            entry.addProperty("at", stop[0]);
            entry.add("rgb", colorArray(new int[]{(int)stop[1], (int)stop[2], (int)stop[3]}));
            stops.add(entry);
         }
         json.add("color_stops", stops);
      }
      json.add("color_start_rgb", colorArray(this.colorStart));
      json.add("color_end_rgb", colorArray(this.colorEnd));
      json.addProperty("secondary_ribbon", this.secondaryRibbon);
      json.addProperty("secondary_alpha", this.secondaryAlpha);
      json.addProperty("secondary_alpha_jitter", this.secondaryAlphaJitter);
      json.addProperty("drift_horizontal_min", this.driftHorizontalMin);
      json.addProperty("drift_horizontal_max", this.driftHorizontalMax);
      json.addProperty("drift_vertical_min", this.driftVerticalMin);
      json.addProperty("drift_vertical_max", this.driftVerticalMax);
      json.addProperty("max_samples", this.maxSamples);
      json.addProperty("render_distance", this.renderDistance);
      json.addProperty("min_speed", this.minSpeed);
      json.addProperty("interpolation_step", this.interpolationStep);
      json.addProperty("resample_step", this.resampleStep);
      json.addProperty("interpolation_max", this.interpolationMax);
      json.addProperty("puff_density", this.puffDensity);
      json.addProperty("puff_size_min", this.puffSizeMin);
      json.addProperty("puff_size_max", this.puffSizeMax);
      json.addProperty("puff_size_band", this.puffSizeBand);
      json.addProperty("puff_size_growth", this.puffSizeGrowth);
      json.addProperty("puff_spread", this.puffSpread);
      json.addProperty("puff_spread_growth", this.puffSpreadGrowth);
      json.addProperty("monotone_fade", this.monotoneFade);
      json.addProperty("puff_alpha", this.puffAlpha);
      if (this.core != null) {
         json.add("core", this.core.toJson());
      }
      json.addProperty("puff_width_fraction", this.puffWidthFraction);
      json.addProperty("puff_size_fraction", this.puffSizeFraction);
      json.addProperty("puff_distance_scale", this.puffDistanceScale);
      json.addProperty("puff_distance_scale_max", this.puffDistanceScaleMax);
      json.addProperty("puff_distance_min", this.puffDistanceMin);
      if (this.puffColor >= 0) {
         json.add("puff_color_rgb", colorArray(new int[]{(this.puffColor >> 16) & 0xFF, (this.puffColor >> 8) & 0xFF, this.puffColor & 0xFF}));
      }
      json.addProperty("puff_size_jitter", this.puffSizeJitter);
      json.addProperty("puff_clump", this.puffClump);
      json.addProperty("puff_shape", this.puffShape);
      json.addProperty("puff_small_chance", this.puffSmallChance);
      json.addProperty("puff_small_size", this.puffSmallSize);
      json.addProperty("puff_lod_start", this.puffLodStart);
      json.addProperty("puff_dissolve_growth", this.puffDissolveGrowth);
      if (this.dissolveColor >= 0) {
         json.add("dissolve_color_rgb", colorArray(new int[]{(this.dissolveColor >> 16) & 0xFF, (this.dissolveColor >> 8) & 0xFF, this.dissolveColor & 0xFF}));
      }
      json.addProperty("dissolve_mix", this.dissolveMix);
      json.addProperty("brightness", this.brightness);
      json.addProperty("ribbon_wobble", this.ribbonWobble);
      json.addProperty("ribbon_alpha", this.ribbonAlpha);
      json.addProperty("puff_fade_ticks", this.puffFadeTicks);
      json.addProperty("puff_fade_blocks", this.puffFadeBlocks);
      json.addProperty("puff_step", this.puffStep);
      return json;
   }

   public double width(double t) {
      double clamped = clamp(t, 0.0, 1.0);
      return this.widthStart + clamped * (this.widthEnd - this.widthStart);
   }

   /**
    * Growth of a whole trail: 0 when the emitter just started, 1 after {@code fade_in_ticks}.
    *
    * <p>Applied to the ribbon width as well as to its alpha, so a trail eases in from a thin light line
    * to its full thickness and density instead of appearing fully formed the instant the gate opens.
    * The ramp is driven by the trail's age, never by the age of a single sample: a per sample ramp would
    * leave the newest metre of the ribbon invisible and read as a gap behind the emitter.
    */
   public double appear(double trailAge) {
      if (this.fadeInTicks <= 0.0) {
         return 1.0;
      }

      return smoothstep(0.0, 1.0, clamp(Math.max(0.0, trailAge) / this.fadeInTicks, 0.0, 1.0));
   }

   /** 0 at the very tip, 1 once a sample is {@code neck_ticks} old: the thin neck at the emitter. */
   public double neck(double sampleAge) {
      if (this.neckTicks <= 0.0) {
         // disabled: a length graded ribbon is already thinnest at the tip, and this factor is driven by a
         // sample's age, which is exactly the kind of input that must not touch the look any more
         return 1.0;
      }

      return smoothstep(0.0, 1.0, clamp(Math.max(0.0, sampleAge) / this.neckTicks, 0.0, 1.0));
   }

   /**
    * Width multiplier that turns the emitter end of a ribbon into a point.
    *
    * @param behind distance behind the generation point, in blocks (1 block = 1 格)
    */
   public double taper(double behind) {
      if (this.taperLength <= 0.0) {
         return 1.0;
      }

      return smoothstep(0.0, this.taperLength, Math.max(0.0, behind));
   }

   /**
    * Width multiplier of one sample from {@link #ribbonWobble} (exactly 1.0 while it is off).
    *
    * <p>Two octaves of value noise along the sample's own creation time: samples arrive once per game tick,
    * so a period of a few ticks becomes bulges several blocks long at flying speed (and shorter ones when the
    * emitter is slow), which is how a smoke line actually lumps. The input is the sample's own timestamp and
    * never its index in the queue, so a bulge stays where it was created instead of crawling along the ribbon
    * as the old samples are trimmed away.
    *
    * @param createdAt creation time of the sample in ticks ({@code TrailStore.Sample.createdAt()})
    * @param salt      per ribbon salt, so two emitters do not wobble in phase
    */
   public double ribbonLump(double createdAt, long salt) {
      if (this.ribbonWobble <= 0.0) {
         return 1.0;
      }

      double coarse = valueNoise(createdAt / 2.5, salt);
      double fine = valueNoise(createdAt / 6.5, salt ^ 0x9E37_79B9_7F4A_7C15L);
      double mixed = 0.72 * coarse + 0.28 * fine;
      return 1.0 + this.ribbonWobble * (2.0 * mixed - 1.0);
   }

   /**
    * 0..1 envelope of one puff over its life: 0 at birth, 1 in the middle, 0 at the very end.
    *
    * <p>Exactly 1.0 while {@link #puffFadeTicks} is 0, so profiles that do not set it keep popping in and out
    * the way they always did.
    *
    * @param age      ticks since the puff was created
    * @param lifetime ticks the puff lives (the sample's lifetime)
    */
   public double puffFade(double age, double lifetime) {
      return this.puffFade(age, lifetime, age);
   }

   /**
    * 0.20.7: same envelope, but the fade in can be driven by the distance behind the live tip instead of by the
    * clock, so the smoke appears right behind the emitter at any speed.
    *
    * @param age      ticks since the puff was created
    * @param lifetime ticks the puff lives (the sample's lifetime)
    * @param behind   blocks between this puff and the live tip (only read when {@link #puffFadeBlocks} is set)
    */
   public double puffFade(double age, double lifetime, double behind) {
      double rise;
      if (this.puffFadeBlocks > 0.0) {
         rise = smoothstep(0.0, this.puffFadeBlocks, Math.max(0.0, behind));
      } else if (this.puffFadeTicks > 0.0) {
         rise = smoothstep(0.0, this.puffFadeTicks, Math.max(0.0, age));
      } else {
         rise = 1.0;
      }

      double fall = this.puffFadeTicks > 0.0 ? smoothstep(0.0, this.puffFadeTicks, Math.max(0.0, lifetime - age)) : 1.0;
      return rise * fall;
   }
   /**
    * 0.21.5: the fraction of the random size band a puff of this progress may use (0 = only the smallest, 1 = the
    * whole {@code puff_size_min .. puff_size_max} range). Progress is the same 0..1 value the ribbon thickness uses.
    */
   public double puffSizeBandFactor(double progress) {
      double clamped = Math.max(0.0, Math.min(1.0, progress));
      return 1.0 - this.puffSizeBand + this.puffSizeBand * clamped;
   }
   /** Smooth 0..1 value noise: one hash per integer cell, smoothstep in between (no visible steps). */
   private static double valueNoise(double x, long salt) {
      double cell = Math.floor(x);
      double fraction = x - cell;
      long index = (long)cell;
      double from = unitHash(index * 0x2545_F491_4F6C_DD1DL + salt);
      double to = unitHash((index + 1L) * 0x2545_F491_4F6C_DD1DL + salt);
      double eased = fraction * fraction * (3.0 - 2.0 * fraction);
      return from + (to - from) * eased;
   }

   /** Same hash the store uses, kept local so this class stays free of client only references. */
   private static double unitHash(long value) {
      long mixed = value ^ value >>> 33;
      mixed *= -49064778989728563L;
      mixed ^= mixed >>> 33;
      mixed *= -4265267296055464877L;
      mixed ^= mixed >>> 33;
      return (double)(mixed >>> 11 & 9007199254740991L) * 1.1102230246251565E-16;
   }

   /**
    * Dissolve progress of a sample: 0 while it is still part of the solid ribbon, 1 at the very end of its
    * life (where it has to be invisible already, so trimming it away is not a visible cut).
    */
   public double dissolve(double lifeFraction) {
      if (this.lifeFadeStart >= 1.0) {
         return 0.0;
      }

      return smoothstep(this.lifeFadeStart, 1.0, clamp(lifeFraction, 0.0, 1.0));
   }

   /**
    * Density of an old sample: the smoke thins out as it dissolves.
    *
    * @param lifeFraction age / frozen lifetime, only used to dissolve the tail at the end of its life
    */
   public double lifeFade(double lifeFraction) {
      return 1.0 - dissolve(lifeFraction);
   }

   /**
    * Width multiplier of an old sample: while it dissolves the smoke also <em>spreads</em>.
    *
    * <p>Without this the ribbon kept its full width while its alpha went to zero, so the tail read as a
    * uniformly thick line that is being deleted from the back instead of smoke fading away.
    */
   public double dissolveWiden(double lifeFraction) {
      if (this.dissolveSpread <= 0.0) {
         return 1.0;
      }

      // pow < 1 so the cloud starts billowing a touch before its density is gone
      return 1.0 + this.dissolveSpread * Math.pow(dissolve(lifeFraction), 0.75);
   }

   /**
    * Growth of a puff while the smoke dissolves (0 = off, 2.0 = up to 3x its own size).
    *
    * <p>Same shape as {@link #dissolveWiden}: the blobs start swelling a little before the density is gone,
    * so the tail reads as "the puff spread out and thinned" instead of "the puff was deleted".
    */
   public double puffDissolveWiden(double lifeFraction) {
      if (this.puffDissolveGrowth <= 0.0) {
         return 1.0;
      }

      return 1.0 + this.puffDissolveGrowth * Math.pow(dissolve(lifeFraction), 0.75);
   }

   /**
    * Colour of a sample while it dissolves: blends towards {@code dissolve_color} so the tail fades in
    * colour as well as in alpha (a white puff going transparent reads as "erased"; a puff drifting towards
    * a dimmer grey reads as thinning smoke).
    *
    * @param color         the profile colour for this sample
    * @param lifeFraction  age / lifetime
    */
   public int dissolveTint(int color, double lifeFraction) {
      if (this.dissolveMix <= 0.0 || this.dissolveColor < 0) {
         return color;
      }

      double amount = clamp(this.dissolveMix * dissolve(lifeFraction), 0.0, 1.0);
      int red = lerp((color >> 16) & 0xFF, (this.dissolveColor >> 16) & 0xFF, amount);
      int green = lerp((color >> 8) & 0xFF, (this.dissolveColor >> 8) & 0xFF, amount);
      int blue = lerp(color & 0xFF, this.dissolveColor & 0xFF, amount);
      return red << 16 | green << 8 | blue;
   }

   /**
    * Multiplies an RGB by {@link #brightness} (1.0, the default, returns the colour untouched).
    *
    * <p>This is the "do not look like a light source" knob: our ribbons are unlit, so a white ribbon is as
    * bright as the shader allows. The aerodynamic trail copies the generator block's colour (white by default),
    * which is why only that profile sets this below 1.0.
    */
   public int dim(int color) {
      if (this.brightness >= 0.999) {
         return color;
      }

      int red = channel(((color >> 16) & 0xFF) * this.brightness);
      int green = channel(((color >> 8) & 0xFF) * this.brightness);
      int blue = channel((color & 0xFF) * this.brightness);
      return red << 16 | green << 8 | blue;
   }

   private static int channel(double value) {
      return (int)Math.max(0.0, Math.min(255.0, Math.round(value)));
   }

   public int alpha(double t, double age, double scale) {
      double clamped = clamp(t, 0.0, 1.0);
      double shape = this.shape(clamped);
      if (this.gradient == Gradient.LENGTH) {
         // never fully transparent at the tip, otherwise the ribbon appears to start a few blocks behind
         // the generator even though it is drawn right up to it
         shape = this.headAlphaFraction + (1.0 - this.headAlphaFraction) * shape;
      }

      double value = this.alphaMax * shape * scale;
      return (int)Math.round(clamp(value, 0.0, 255.0));
   }

   private double shape(double t) {
      switch (this.alphaCurve) {
         case "fade_in" -> {
            return Math.pow(t, this.fadeExponent);
         }
         case "rise_fall" -> {
            // faint right after ejection, densest while it falls, then a quick dissolve
            double rise = Math.pow(t, this.fadeExponent);
            double tail = 1.0 - smoothstep(0.82, 1.0, t);
            return rise * tail;
         }
         default -> {
            return Math.pow(1.0 - t, this.fadeExponent);
         }
      }
   }

   private static double smoothstep(double edge0, double edge1, double x) {
      double t = clamp((x - edge0) / Math.max(1.0E-6, edge1 - edge0), 0.0, 1.0);
      return t * t * (3.0 - 2.0 * t);
   }

   public int color(double t) {
      double clamped = clamp(t, 0.0, 1.0);

      if (!this.colorStops.isEmpty()) {
         double[] previous = this.colorStops.get(0);
         if (clamped <= previous[0]) {
            return packColor(previous);
         }

         for (int index = 1; index < this.colorStops.size(); index++) {
            double[] next = this.colorStops.get(index);
            if (clamped <= next[0]) {
               double span = Math.max(1.0E-6, next[0] - previous[0]);
               double u = smoothstep(0.0, 1.0, (clamped - previous[0]) / span);
               return packColor(previous, next, u);
            }

            previous = next;
         }

         return packColor(previous);
      }

      // two stop gradient, eased so the transition reads as a smooth ramp instead of a linear wipe
      double eased = smoothstep(0.0, 1.0, clamped);
      return lerp(this.colorStart[0], this.colorEnd[0], eased) << 16
         | lerp(this.colorStart[1], this.colorEnd[1], eased) << 8
         | lerp(this.colorStart[2], this.colorEnd[2], eased);
   }

   private static int packColor(double[] stop) {
      return packColor(stop, stop, 1.0);
   }

   private static int packColor(double[] from, double[] to, double u) {
      return lerp((int)from[1], (int)to[1], u) << 16 | lerp((int)from[2], (int)to[2], u) << 8 | lerp((int)from[3], (int)to[3], u);
   }

   static java.util.List<double[]> readStops(JsonObject json, String key, java.util.List<double[]> fallback) {
      try {
         JsonElement element = json.get(key);
         if (element == null || !element.isJsonArray()) {
            return fallback;
         }

         java.util.List<double[]> out = new java.util.ArrayList<>();
         for (JsonElement item : element.getAsJsonArray()) {
            if (!item.isJsonObject()) {
               continue;
            }

            JsonObject stop = item.getAsJsonObject();
            double at = clamp(readDouble(stop, "at", 0.0), 0.0, 1.0);
            int[] rgb = readColor(stop, "rgb", new int[]{255, 255, 255});
            out.add(new double[]{at, rgb[0], rgb[1], rgb[2]});
         }

         out.sort(java.util.Comparator.comparingDouble(entry -> entry[0]));
         return out.isEmpty() ? fallback : out;
      } catch (Throwable ignored) {
         return fallback;
      }
   }

   private static int lerp(int start, int end, double t) {
      int value = (int)Math.round(start + (end - start) * t);
      return Math.max(0, Math.min(255, value));
   }

   private static JsonArray colorArray(int[] color) {
      JsonArray array = new JsonArray();
      array.add(color[0]);
      array.add(color[1]);
      array.add(color[2]);
      return array;
   }

   static double readDouble(JsonObject json, String key, double fallback) {
      try {
         JsonElement element = json.get(key);
         return element == null || element.isJsonNull() ? fallback : element.getAsDouble();
      } catch (Throwable ignored) {
         return fallback;
      }
   }

   static boolean readBoolean(JsonObject json, String key, boolean fallback) {
      try {
         JsonElement element = json.get(key);
         return element == null || element.isJsonNull() ? fallback : element.getAsBoolean();
      } catch (Throwable ignored) {
         return fallback;
      }
   }

   static int[] readColor(JsonObject json, String key, int[] fallback) {
      try {
         JsonElement element = json.get(key);
         if (element == null || !element.isJsonArray()) {
            return fallback;
         }

         JsonArray array = element.getAsJsonArray();
         if (array.size() < 3) {
            return fallback;
         }

         int[] out = new int[3];
         for (int index = 0; index < 3; index++) {
            out[index] = Math.max(0, Math.min(255, array.get(index).getAsInt()));
         }

         return out;
      } catch (Throwable ignored) {
         return fallback;
      }
   }

   private static double clamp(double value, double min, double max) {
      return Math.max(min, Math.min(max, value));
   }

   @Override
   public String toString() {
      return String.format(
         Locale.ROOT,
         "%s[%s life=%.0f width=%.2f->%.2f alpha=%.0f rgb=%s->%s]",
         this.name,
         this.extent,
         this.lifetimeTicks,
         this.widthStart,
         this.widthEnd,
         this.alphaMax,
         java.util.Arrays.toString(this.colorStart),
         java.util.Arrays.toString(this.colorEnd)
      );
   }
}
