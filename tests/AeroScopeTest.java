package com.trailrework;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;

public final class AeroScopeTest {
   private static final List<String> FAILURES = new ArrayList<>();

   public static void main(String[] var0) throws Exception {
      JsonObject var1 = JsonParser.parseString(Files.readString(configPath(), StandardCharsets.UTF_8)).getAsJsonObject();
      JsonObject var2 = var1.getAsJsonObject("aerodynamic");
      JsonObject var3 = var1.getAsJsonObject("profiles").getAsJsonObject("aero");
      check("aerodynamic.enabled", var2.get("enabled").getAsBoolean() ? 1.0 : 0.0, 1.0);
      check("aerodynamic.profile", "aero".equals(var2.get("profile").getAsString()) ? 1.0 : 0.0, 1.0);
      check("use_block_color", var2.get("use_block_color").getAsBoolean() ? 1.0 : 0.0, 1.0);
      check("reference_thickness", var2.get("reference_thickness").getAsDouble(), 0.2);
      check("reference_alpha", var2.get("reference_alpha").getAsDouble(), 255.0);
      check("trail_offset blocks", var2.get("trail_offset").getAsDouble(), 0.0);
      check("speed_smoothing", var2.get("speed_smoothing").getAsDouble(), 0.45);
      check("speed_hysteresis", var2.get("speed_hysteresis").getAsDouble(), 0.85);
      check("speed_release_ticks", var2.get("speed_release_ticks").getAsDouble(), 4.0);
      check("aero width_start", var3.get("width_start").getAsDouble(), 0.08);
      check("aero width_end", var3.get("width_end").getAsDouble(), 0.62);
      check("aero alpha_max", var3.get("alpha_max").getAsDouble(), 120.0);
      check("aero lifetime_ticks", var3.get("lifetime_ticks").getAsDouble(), 200.0);
      check("aero render_distance", var3.get("render_distance").getAsDouble(), 8192.0);
      boolean var4 = false;

      for (JsonElement var6 : var1.getAsJsonObject("one_ribbon").getAsJsonArray("exempt_profiles")) {
         if ("aero".equals(var6.getAsString())) {
            var4 = true;
         }
      }

      check("aero is exempt from the one-ribbon sweep", var4 ? 1.0 : 0.0, 1.0);
      double var23 = var2.get("reference_thickness").getAsDouble();
      double var7 = var2.get("reference_alpha").getAsDouble();
      check("thickness 0.2 -> width 1.0x", 0.2 / var23, 1.0);
      check("thickness 0.4 -> width 2.0x", 0.4 / var23, 2.0);
      check("thickness 0.05 -> width 0.25x", 0.05 / var23, 0.25);
      // 0.21.9: 方块 GUI 的 alpha 是 0..255，界面按 0..100% 显示，所以参考值取 255 =
      // 滑条 1:1 线性。以前是 118（= 界面 46%），46% 以上全被钳在 1.0x，滑条等于死的。
      check("alpha reference is the full slider", var7, 255.0);
      check("alpha 255 (the GUI 100%) -> 1.0x", 255.0 / var7, 1.0);
      check("alpha 76 (the GUI 30%) -> 0.30x", 76.0 / var7, 76.0 / 255.0);
      check("alpha 128 (the GUI 50%) -> 0.50x", 128.0 / var7, 128.0 / 255.0);
      check("alpha 0 (the GUI 0%) -> 0", Math.min(1.0, 0.0 / var7), 0.0);
      // 单调：滑条往右拉，烟只能更浓（这条是「滑条生效」的可测形式）
      double previousAlphaScale = -1.0;
      double alphaMonotone = 1.0;

      for (int guiPercent = 0; guiPercent <= 100; guiPercent++) {
         double scale = Math.min(1.0, guiPercent * 2.55 / var7);
         if (scale < previousAlphaScale - 1.0E-9) {
            alphaMonotone = 0.0;
         }

         previousAlphaScale = scale;
      }

      check("every percent step of the slider opens the smoke up", alphaMonotone, 1.0);
      long var9 = 2415919105L;
      check("tick 1 (no history) is gated", TrailConfig.aeroFastEnough(var9, 0.0, 0.0, 0.0, 20.0, 0.0F) ? 1.0 : 0.0, 0.0);
      boolean var11 = false;

      for (int var12 = 1; var12 <= 8; var12++) {
         var11 = TrailConfig.aeroFastEnough(var9, 0.0, 0.0, 1.2 * var12, 20.0, 0.0F);
      }

      check("24 m/s passes a 20 m/s gate", var11 ? 1.0 : 0.0, 1.0);
      check("filtered speed is reported", TrailConfig.aeroSpeed() > 20.0 ? 1.0 : 0.0, 1.0);
      Vec3 var24 = TrailConfig.aeroTravelDirection(var9);
      check("heading is +z", var24 == null ? -1.0 : Math.round(var24.z), 1.0);
      Vec3 var13 = new Vec3(0.0, 0.0, 20.0).subtract(var24.scale(var2.get("trail_offset").getAsDouble()));
      check("the ribbon starts right on the generator (no offset)", 20.0 - var13.z, 0.0);
      long var14 = 2415919106L;
      TrailConfig.aeroFastEnough(var14, 0.0, 0.0, 0.0, 20.0, 0.0F);
      boolean var16 = true;

      for (int var17 = 1; var17 <= 12; var17++) {
         var16 = TrailConfig.aeroFastEnough(var14, 0.0, 0.0, 0.05 * var17, 20.0, 0.0F);
      }

      check("1 m/s fails a 20 m/s gate", var16 ? 1.0 : 0.0, 0.0);
      long var25 = 2415919107L;
      check("min speed 0 always passes", TrailConfig.aeroFastEnough(var25, 0.0, 0.0, 0.0, 0.0, 0.0F) ? 1.0 : 0.0, 1.0);
      long var19 = 4242L;
      check("retention default", TrailConfig.aeroLifetimeAt(var19, 200), 200.0);
      TrailConfig.cycleAeroLifetime(var19, 10, 200);
      check("retention +10 ticks", TrailConfig.aeroLifetimeAt(var19, 200), 210.0);
      TrailConfig.cycleAeroLifetime(var19, -20, 200);
      check("retention -20 ticks", TrailConfig.aeroLifetimeAt(var19, 200), 190.0);
      System.out.println();
      // -------------------------------------------------------------------------------------------
      // 0.20.4 smoker (la yan qi): the smoke is the flare's, the spread stops at 1.5x, the band is faint
      // -------------------------------------------------------------------------------------------
      JsonObject smokerJson = var2.getAsJsonObject("smoker");
      JsonObject flareJson = var1.getAsJsonObject("profiles").getAsJsonObject("flare");
      check("smoker.enabled", smokerJson.get("enabled").getAsBoolean() ? 1.0 : 0.0, 1.0);
      // 0.21.12: 旧配置文件里没有 aerodynamic.smoker 时，用 jar 里默认配置的那一块顶上（否则界面上显示「停用」）
      JsonObject oldConfigAero = var2.deepCopy();
      oldConfigAero.remove("smoker");
      JsonObject fallback = TrailConfig.smokerBlock(oldConfigAero);
      check("an old config without a smoker block still gets one", fallback == null ? 0.0 : 1.0, 1.0);
      check("the fallback block is enabled", fallback != null && fallback.get("enabled").getAsBoolean() ? 1.0 : 0.0, 1.0);
      check("the fallback keeps the shipped puff_step", fallback == null ? -1.0 : fallback.get("puff_step").getAsDouble(), 0.65);
      check("a config with its own block keeps it", TrailConfig.smokerBlock(var2).get("puff_step").getAsDouble(), 0.65);
      JsonObject disabledAero = var2.deepCopy();
      disabledAero.getAsJsonObject("smoker").addProperty("enabled", false);
      check("an explicitly disabled block is not replaced", TrailConfig.smokerBlock(disabledAero).get("enabled").getAsBoolean() ? 1.0 : 0.0, 0.0);
      check("smoker follows aerodynamic.profile", smokerJson.get("profile").getAsString().isEmpty() ? 1.0 : 0.0, 1.0);
      check("smoker puff_density (config)", smokerJson.get("puff_density").getAsDouble(), 3.0);
      // 0.21.3/0.21.4: 2/5 the count, the top of the size band doubled (0.45..1.5 every 0.26 -> 0.45..3.0 every 0.65)
      check("smoker puff_size_min (config)", smokerJson.get("puff_size_min").getAsDouble(), 0.45);
      check("smoker puff_size_max (config)", smokerJson.get("puff_size_max").getAsDouble(), 3.0);
      // 0.21.5: 出生时只给最小尺寸，大团子要等烟被拉到后面才出现
      check("smoker puff_size_band (config)", smokerJson.get("puff_size_band").getAsDouble(), 1.0);
      check("smoker puff_spread (config)", smokerJson.get("puff_spread").getAsDouble(), 0.6);
      check("smoker puff_alpha (config)", smokerJson.get("puff_alpha").getAsDouble(), 0.75);
      check("smoker puff_size_growth (config)", smokerJson.get("puff_size_growth").getAsDouble(), 0.5);
      check("smoker puff_spread_growth (config)", smokerJson.get("puff_spread_growth").getAsDouble(), 1.5);
      check("smoker puff_size_jitter (config)", smokerJson.get("puff_size_jitter").getAsDouble(), 0.35);
      check("smoker puff_clump (config)", smokerJson.get("puff_clump").getAsDouble(), 0.35);
      // 0.20.8: the blobs are irregular now, not identical hexagons
      check("smoker puff_shape (config)", smokerJson.get("puff_shape").getAsDouble(), 1.0);
      // 0.21.0: the emission point of a smoker sat two blocks further back than the plain aero offset
      // 0.21.8: the plain aero offset is gone; 0.21.10: the smoker starts one block IN FRONT of the generator
      check("smoker trail_offset_extra (config)", smokerJson.get("trail_offset_extra").getAsDouble(), -1.0);
      check("aero puff_lod_start (config)", var3.get("puff_lod_start").getAsDouble(), 192.0);
      check("a profile without puff_shape keeps regular blobs", TrailSettings.defaults("plain").puffShape, 0.0);
      // 0.20.9: the drawn tip is a damped follower, so a jump of the raw target cannot land in one frame
      long smoothKey = 0x7A11L;
      TrailStore.push(null, smoothKey, new net.minecraft.world.phys.Vec3(0.0, 0.0, 0.0), TrailSettings.defaults("aero"), 1L, 1.0, 1.0, -1.0, -1, 0.0, -1.0, true, -1, 0.0F);
      TrailStore.Trail smoothTrail = TrailStore.view().get(smoothKey);
      net.minecraft.world.phys.Vec3 stop = net.minecraft.world.phys.Vec3.ZERO;
      check(
         "tip smoothing: tau 0 follows the raw target",
         smoothTrail.smoothTip(new net.minecraft.world.phys.Vec3(0.0, 0.0, 5.0), stop, 0.0, 1_000_000_000L).z,
         5.0
      );
      smoothTrail.smoothTip(new net.minecraft.world.phys.Vec3(0.0, 0.0, 0.0), stop, 0.075, 1_010_000_000L);
      double afterJump = smoothTrail.smoothTip(new net.minecraft.world.phys.Vec3(0.0, 0.0, 10.0), stop, 0.075, 1_060_000_000L).z;
      double nextFrame = smoothTrail.smoothTip(new net.minecraft.world.phys.Vec3(0.0, 0.0, 10.0), stop, 0.075, 1_110_000_000L).z;
      long nanos = 1_110_000_000L;
      double settled = nextFrame;
      for (int step = 0; step < 30; step++) {
         nanos += 50_000_000L;
         settled = smoothTrail.smoothTip(new net.minecraft.world.phys.Vec3(0.0, 0.0, 10.0), stop, 0.075, nanos).z;
      }

      check("tip smoothing: a 10 block jump does not land in one frame", afterJump < 9.0 ? 1.0 : 0.0, 1.0);
      check("tip smoothing: the tip keeps moving towards the target", nextFrame > afterJump ? 1.0 : 0.0, 1.0);
      check("tip smoothing: settles on the target", Math.abs(settled - 10.0) < 0.05 ? 1.0 : 0.0, 1.0);
      check("tip smoothing: never overshoots the target", settled <= 10.001 ? 1.0 : 0.0, 1.0);
      System.out.println("  tip after a 10 block jump = " + afterJump + " then " + nextFrame + " settled " + settled);
      // the density knob: one group every 0.65 blocks, i.e. 8 groups inside one 5 block tick of travel
      check("smoker puff_step (config)", smokerJson.get("puff_step").getAsDouble(), 0.65);
      check(
         "smoker places 8 groups per 5 block tick",
         Math.round(5.0 / Math.max(1.0E-6, smokerJson.get("puff_step").getAsDouble())),
         8.0
      );
      // 0.21.3: 2/5 of the 0.21.2 density (0.21.2 was one group every 0.26 blocks, i.e. 5x the 0.20.6 value)
      check("smoker density is 2x the 0.20.6 value", 1.3 / smokerJson.get("puff_step").getAsDouble(), 2.0);
      check("smoker puff_fade_blocks (config)", smokerJson.get("puff_fade_blocks").getAsDouble(), 1.2);
      check(
         "smoker blobs stay under the flare size",
         smokerJson.get("puff_size_max").getAsDouble() < flareJson.get("puff_size_max").getAsDouble() ? 1.0 : 0.0,
         1.0
      );
      check(
         "smoker blobs are denser than the flare ones",
         smokerJson.get("puff_step").getAsDouble() < 2.0 ? 1.0 : 0.0,
         1.0
      );
      check("smoker keeps absolute puff sizes (size_fraction 0)", smokerJson.get("puff_size_fraction").getAsDouble(), 0.0);
      check("smoker keeps absolute scatter (width_fraction 0)", smokerJson.get("puff_width_fraction").getAsDouble(), 0.0);
      check("smoker ribbon_wobble (config)", smokerJson.get("ribbon_wobble").getAsDouble(), 0.45);
      check("smoker ribbon_alpha (config)", smokerJson.get("ribbon_alpha").getAsDouble(), 0.5);
      check("smoker puff_fade_ticks (config)", smokerJson.get("puff_fade_ticks").getAsDouble(), 6.0);
      check("smoker dissolve_spread is 1.5x (config)", smokerJson.get("dissolve_spread").getAsDouble(), 0.5);
      check("smoker puff_dissolve_growth is 1.5x (config)", smokerJson.get("puff_dissolve_growth").getAsDouble(), 0.5);
      // 0.20.4 的锥度按时间算；0.21.8 改回按距离：圆锥的形状（锥角 + 轴向长度）不再随速度和时间变化
      check("aero ramp is distance based (config)", var3.get("ramp_ticks").getAsDouble(), 0.0);
      check("aero generatrix exponent (config)", var3.get("ramp_exponent").getAsDouble(), 0.8);
      check("aero dissolve spread is 1.5x (config)", var3.get("dissolve_spread").getAsDouble(), 0.5);
      // since 0.20.6 the smoker only shares the flare MECHANISM, not its numbers: these five keys are the ones
      // that still have to match the flare exactly (the puffs are still born, faded and tinted the same way)
      String[] smokeKeys = {
         "puff_density",
         "puff_spread_growth",
         "puff_alpha",
         "life_fade_start",
         "dissolve_mix"
      };
      int copied = 0;

      for (String key : smokeKeys) {
         if (Math.abs(smokerJson.get(key).getAsDouble() - flareJson.get(key).getAsDouble()) < 1.0E-9) {
            copied++;
         }
      }

      check("smoker copies every smoke key of the flare", copied, smokeKeys.length);
      // ... and the size / scatter keys must NOT drift back to the flare values: that would be the "too big" look.
      // 0.21.3 之后烟团放大到 3.0（热诱弹 3.8），两者只差 0.8 —— 门限从 1.0 放宽到 0.5，仍然能抓住「照抄热诱弹」那一步。
      check(
         "smoker no longer copies the flare size",
         Math.abs(smokerJson.get("puff_size_max").getAsDouble() - flareJson.get("puff_size_max").getAsDouble()) > 0.5
            ? 1.0
            : 0.0,
         1.0
      );
      check(
         "smoker no longer copies the flare scatter",
         Math.abs(smokerJson.get("puff_spread").getAsDouble() - flareJson.get("puff_spread").getAsDouble()) > 0.1
            ? 1.0
            : 0.0,
         1.0
      );
      // the two spread keys are the deliberate exception since 0.20.4: same mechanism, capped at 1.5x
      check("smoker spread is the flare one scaled down", smokerJson.get("dissolve_spread").getAsDouble(), 0.5);
      check(
         "smoker copies the flare dissolve colour",
         Math.abs(smokerJson.getAsJsonArray("dissolve_color_rgb").get(0).getAsInt()
            - flareJson.getAsJsonArray("dissolve_color_rgb").get(0).getAsInt()),
         0.0
      );
      check(
         "smoker copies the flare dissolve colour (blue)",
         Math.abs(smokerJson.getAsJsonArray("dissolve_color_rgb").get(2).getAsInt()
            - flareJson.getAsJsonArray("dissolve_color_rgb").get(2).getAsInt()),
         0.0
      );
      // the derived profile exactly the way TrailConfig.buildSmokerProfile() builds it: a copy of the base
      // profile with the smoker block read on top
      TrailSettings baseProfile = TrailSettings.defaults("aero");
      baseProfile.read(var3);
      TrailSettings smokerProfile = baseProfile.copy();
      smokerProfile.read(smokerJson);
      check("smoker keeps width_start", smokerProfile.widthStart, 0.08);
      check("smoker keeps width_end", smokerProfile.widthEnd, 0.62);
      check("smoker keeps taper_length", smokerProfile.taperLength, 2.0);
      check("smoker keeps ramp_length", smokerProfile.rampLength, 40.0);
      check("smoker keeps ramp_exponent", smokerProfile.rampExponent, 0.8);
      check("smoker keeps the distance ramp", smokerProfile.rampTicks, 0.0);
      check("smoker keeps ribbon_alpha", smokerProfile.ribbonAlpha, 0.5);
      // 0.21.5: 尺寸带宽 = 1 - band + band * 粗度进度；出生 0 → 只剩最小尺寸，拉出后 1 → 整个 0.45..3.0 都可用
      check("the size band is closed at the emitter", smokerProfile.puffSizeBandFactor(0.0), 0.0);
      check("the size band is half open halfway up the ramp", smokerProfile.puffSizeBandFactor(0.5), 0.5);
      check("the size band is fully open once the plume is thick", smokerProfile.puffSizeBandFactor(1.0), 1.0);
      check("a profile without puff_size_band keeps the whole band from birth", TrailSettings.defaults("plain").puffSizeBandFactor(0.0), 1.0);
      check("puff fade is inert at 0", TrailSettings.defaults("plain").puffFade(0.0, 200.0), 1.0);
      check("puff fade starts at zero", smokerProfile.puffFade(0.0, 200.0), 0.0);
      check("puff fade is full in the middle", smokerProfile.puffFade(100.0, 200.0), 1.0);
      check("puff fade ends at zero", smokerProfile.puffFade(200.0, 200.0), 0.0);
      // 0.20.7: with puff_fade_blocks the birth fade is measured in blocks behind the live tip, not on the clock
      check("birth fade is zero at the live tip", smokerProfile.puffFade(0.0, 200.0, 0.0), 0.0);
      check("birth fade is full two blocks behind the tip", smokerProfile.puffFade(0.0, 200.0, 2.0), 1.0);
      check("birth fade ignores the clock when blocks are set", smokerProfile.puffFade(0.5, 200.0, 3.0), 1.0);
      check("death fade still runs on the clock", smokerProfile.puffFade(199.0, 200.0, 50.0) < 0.2 ? 1.0 : 0.0, 1.0);
      check("a profile without blocks keeps the tick fade", TrailSettings.defaults("plain").puffFade(0.0, 200.0, 5.0), 1.0);
      System.out.println("  puff fade at birth+2 = " + smokerProfile.puffFade(2.0, 200.0));
      System.out.println("  puff fade at birth+6 = " + smokerProfile.puffFade(6.0, 200.0));
      check("smoker keeps the length gradient", smokerProfile.gradient == TrailSettings.Gradient.LENGTH ? 1.0 : 0.0, 1.0);
      check("smoker keeps the time fade", smokerProfile.extent == TrailSettings.Extent.TIME ? 1.0 : 0.0, 1.0);
      check("smoker keeps head_alpha_fraction", smokerProfile.headAlphaFraction, 0.58);
      // 0.21.11: 尖端加深 —— head_alpha_fraction 就是 `alpha = alpha_max × (hAF + (1−hAF) × shape)` 里那个 hAF。
      // 0.12 时尖端只有 alpha 14（几乎看不见），现在气动 0.45 / 拉烟器 0.58。
      check("the aero head alpha fraction is much denser now", baseProfile.headAlphaFraction, 0.45);
      check("the aero tip is no longer nearly transparent", baseProfile.alpha(0.0, 0.0, 1.0), 54.0);
      check("the smoker tip is denser still", smokerProfile.alpha(0.0, 0.0, 1.0), 70.0);
      // 尖端 -> 后方必须单调变浓（不能出现「尖端比后面淡」那种断层）
      double tipAlphaGradient = 1.0;
      double previousTipAlpha = -1.0;
      for (int behind = 0; behind <= 60; behind++) {
         double u = Math.min(1.0, behind / Math.max(0.5, smokerProfile.rampLength));
         double value = smokerProfile.alpha(Math.pow(u, smokerProfile.rampExponent), 0.0, 1.0);
         if (value < previousTipAlpha - 1.0E-9) {
            tipAlphaGradient = 0.0;
         }

         previousTipAlpha = value;
      }

      check("the smoke gets denser from the tip to the back", tipAlphaGradient, 1.0);
      // 0.21.11: 小型团状烟 —— 只在近场加，最坏情况被 puff_lod_start / puff_step 卡住
      check("smoker puff_small_chance (config)", smokerProfile.puffSmallChance, 0.7);
      check("smoker puff_small_size (config)", smokerProfile.puffSmallSize, 0.5);
      double nearStations = Math.ceil(smokerProfile.puffLodStart / Math.max(1.0E-3, smokerProfile.puffStep));
      check("the extra small blobs are bounded by the near field", nearStations * smokerProfile.puffSmallChance, 207.2);
      check("the small blobs are much smaller than the big band", smokerProfile.puffSmallSize < smokerProfile.puffSizeMax ? 1.0 : 0.0, 1.0);
      check("another profile gets no extra blobs", TrailSettings.defaults("plain").puffSmallChance, 0.0);
      check("smoker keeps the density curve", "fade_in".equals(smokerProfile.alphaCurve) ? 1.0 : 0.0, 1.0);
      check("smoker keeps alpha_max", smokerProfile.alphaMax, 120.0);
      check("smoker keeps lifetime_ticks", smokerProfile.lifetimeTicks, 200.0);
      check("smoker keeps brightness", smokerProfile.brightness, 0.62);
      check("smoker tip is still a point", smokerProfile.taper(0.0), 0.0);
      check("smoker tail is wider than the tip", smokerProfile.width(1.0) > smokerProfile.width(0.0) ? 1.0 : 0.0, 1.0);
      // the cone envelope (width * taper against distance behind the emitter) must never shrink: that is the
      // "pointed nose, thickening tail" shape, and the wobble is only a multiplier on top of it.
      // 0.21.8: 圆锥是**刚性**的 —— 形状只由「离尖端多少格」决定，跟年龄、速度、停不停都没关系
      // （0.20.4~0.21.7 走的是按年龄的 ramp：一减速、一停烟，同样几格处就变成满宽，圆锥被压成圆柱）
      double envelopeMonotone = 1.0;
      double previousEnvelope = -1.0;
      double tipEnvelope = -1.0;
      double tailEnvelope = -1.0;
      for (int step = 0; step <= 80; step++) {
         double behind = step * 1.0;
         double envelope = coneEnvelope(smokerProfile, behind, 0.0);
         if (envelope < previousEnvelope - 1.0E-9) {
            envelopeMonotone = 0.0;
         }

         if (step == 0) {
            tipEnvelope = envelope;
         }

         previousEnvelope = envelope;
         tailEnvelope = envelope;
      }

      check("smoker keeps the cone envelope (tip -> thick tail)", envelopeMonotone, 1.0);
      check("smoker envelope starts at zero", tipEnvelope, 0.0);
      check("smoker envelope reaches the full width", tailEnvelope, 0.62);
      // 0.21.8: 同样 20 格处，17 格/tick 和 2 格/tick 的形状必须一模一样；停烟（年龄一直涨、位置不动）也一样
      double coneFast = coneEnvelope(smokerProfile, 20.0, 20.0 / 17.0);
      double coneSlow = coneEnvelope(smokerProfile, 20.0, 20.0 / 2.0);
      double coneStopped = coneEnvelope(smokerProfile, 20.0, 800.0);
      check("the cone is the same 20 blocks behind the tip at any speed", Math.abs(coneFast - coneSlow), 0.0);
      check("the cone keeps its shape when the generator stops", Math.abs(coneFast - coneStopped), 0.0);
      // 对照组：按年龄算的老公式在 2 格/tick 下早就把 20 格处顶到满宽（1.0），17 格/tick 下才 0.147
      double oldSlow = Math.min(1.0, (20.0 / 2.0) / 8.0);
      double oldFast = Math.min(1.0, (20.0 / 17.0) / 8.0);
      check("the age based ramp used to collapse the cone at low speed", oldSlow - oldFast, 1.0 - (20.0 / 17.0) / 8.0);
      // wobble: exactly inert at 0, a bounded band at 0.45, smooth, and never able to invert the cone
      TrailSettings plainProfile = TrailSettings.defaults("plain");
      check("no wobble means exactly 1.0", plainProfile.ribbonLump(1234.5, 42L), 1.0);
      double wobbleLow = Double.MAX_VALUE;
      double wobbleHigh = -Double.MAX_VALUE;
      double wobbleStep = 0.0;
      double previousLump = smokerProfile.ribbonLump(0.0, 7L);
      for (int step = 0; step < 4000; step++) {
         double lump = smokerProfile.ribbonLump(step * 0.1, 7L);
         wobbleLow = Math.min(wobbleLow, lump);
         wobbleHigh = Math.max(wobbleHigh, lump);
         wobbleStep = Math.max(wobbleStep, Math.abs(lump - previousLump));
         previousLump = lump;
      }

      check("wobble low edge is inside the band", wobbleLow >= 1.0 - smokerProfile.ribbonWobble ? 1.0 : 0.0, 1.0);
      check("wobble high edge is inside the band", wobbleHigh <= 1.0 + smokerProfile.ribbonWobble ? 1.0 : 0.0, 1.0);
      check("wobble actually varies", wobbleHigh - wobbleLow > 0.2 ? 1.0 : 0.0, 1.0);
      // continuity: 0.1 of a tick apart the value may only creep (a per sample random value would jump)
      check("wobble has no step between neighbouring samples", wobbleStep < 0.06 ? 1.0 : 0.0, 1.0);
      check("wobble depends on the emitter", Math.abs(smokerProfile.ribbonLump(99.25, 7L) - smokerProfile.ribbonLump(99.25, 8L)) > 1.0E-4 ? 1.0 : 0.0, 1.0);
      System.out.println("  wobble at 99.25 ticks = " + smokerProfile.ribbonLump(99.25, 7L));
      System.out.println("  wobble max step per 0.1 tick = " + wobbleStep);
      // dissolve: the flare mechanism since 0.20.0, capped at 1.5x since 0.20.4
      check("smoker ribbon spreads to 1.5x", smokerProfile.dissolveWiden(1.0), 1.5);
      check("smoker puffs spread to 1.5x", smokerProfile.puffDissolveWiden(1.0), 1.5);
      check("smoker spreading waits for life_fade_start", smokerProfile.dissolveWiden(smokerProfile.lifeFadeStart), 1.0);
      check("smoker tail drifts in colour", smokerProfile.dissolveMix > 0.0 ? 1.0 : 0.0, 1.0);
      // 0.20.4: the generatrix must bulge OUTWARD (convex), i.e. halfway up the ramp the ribbon is already wider
      // than the straight line between the tip width and the tail width - the old 2.0 exponent sat far below it
      double halfRamp = Math.pow(0.5, smokerProfile.rampExponent);
      double bulged = smokerProfile.width(halfRamp);
      double straight = 0.5 * (smokerProfile.width(0.0) + smokerProfile.width(1.0));
      check("generatrix bulges outward (convex)", bulged > straight ? 1.0 : 0.0, 1.0);
      System.out.println("  half ramp width = " + bulged + " (straight would be " + straight + ")");
      // and the band is drawn quieter than the puffs (ribbon_alpha only touches the ribbon)
      check("band is half alpha, puffs untouched", smokerProfile.ribbonAlpha, 0.5);
      check("a profile without ribbon_alpha is untouched", TrailSettings.defaults("plain").ribbonAlpha, 1.0);
      // the shared emitter key: the GUI toggle (AeroSmoker) and the takeover must compute the same value
      java.util.UUID smokerId = new java.util.UUID(0x1234_5678_9ABC_DEF0L, 0x0FED_CBA9_8765_4321L);
      net.minecraft.core.BlockPos smokerPos = new net.minecraft.core.BlockPos(11, 64, -7);
      long smokerKey = TrailConfig.aeroKey(smokerId, smokerPos);
      long expectedKey = smokerId.getMostSignificantBits()
         ^ Long.rotateLeft(smokerId.getLeastSignificantBits(), 21)
         ^ Long.rotateLeft(smokerPos.asLong(), 7);
      check("smoker key matches the takeover formula", smokerKey == expectedKey ? 1.0 : 0.0, 1.0);
      check("an untouched emitter does not pull smoke", TrailConfig.aeroSmoker(smokerKey) ? 1.0 : 0.0, 0.0);
      check("toggling switches the smoker on", TrailConfig.toggleAeroSmoker(smokerKey) ? 1.0 : 0.0, 1.0);
      check("a toggled emitter reports on", TrailConfig.aeroSmoker(smokerKey) ? 1.0 : 0.0, 1.0);
      check("toggling again switches it off", TrailConfig.toggleAeroSmoker(smokerKey) ? 1.0 : 0.0, 0.0);
      System.out.println();
      if (FAILURES.isEmpty()) {
         System.out.println("ALL AERO SCOPE CHECKS PASSED");
      } else {
         System.out.println(FAILURES.size() + " AERO SCOPE CHECK(S) FAILED");

         for (String var22 : FAILURES) {
            System.out.println("  " + var22);
         }

         System.exit(1);
      }
   }

   /**
    * The cone envelope exactly the way {@code TrailRenderer} builds it: width(parameter) * taper(blocks behind).
    *
    * <p>0.21.8: {@code parameter} comes from the distance behind the emitter ({@code ramp_length}) instead of from
    * the sample's age ({@code ramp_ticks}), so the shape cannot change with speed, time or a stopped generator.
    */
   private static double coneEnvelope(TrailSettings settings, double behind, double age) {
      double u = settings.rampTicks > 0.0
         ? Math.min(1.0, age / Math.max(1.0E-6, settings.rampTicks))
         : Math.min(1.0, behind / Math.max(0.5, settings.rampLength));
      return settings.width(Math.pow(u, settings.rampExponent)) * settings.taper(behind);
   }

   private static Path configPath() {
      String var0 = System.getProperty("trailrework.config");
      if (var0 != null && !var0.isBlank()) {
         return Path.of(var0);
      } else {
         throw new IllegalStateException("pass -Dtrailrework.config=<trail_rework.default.json>");
      }
   }

   private static void check(String var0, double var1, double var3) {
      boolean var5 = Math.abs(var1 - var3) < 1.0E-6;
      System.out.println("  " + (var5 ? "ok  " : "FAIL") + " " + var0 + "  expected=" + var3 + " actual=" + var1);
      if (!var5) {
         FAILURES.add(var0 + ": expected " + var3 + ", got " + var1);
      }
   }
}
