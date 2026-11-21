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
      check("reference_alpha", var2.get("reference_alpha").getAsDouble(), 118.0);
      check("trail_offset blocks", var2.get("trail_offset").getAsDouble(), 4.0);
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
      check("alpha 118 -> 1.0x", 118.0 / var7, 1.0);
      check("alpha 59  -> 0.5x", 59.0 / var7, 0.5);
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
      check("offset puts the ribbon 4 blocks back", 20.0 - var13.z, 4.0);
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
