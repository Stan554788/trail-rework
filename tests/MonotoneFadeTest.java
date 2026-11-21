package com.trailrework;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class MonotoneFadeTest {
   private static final List<String> FAILURES = new ArrayList<>();

   public static void main(String[] var0) throws Exception {
      JsonObject var1 = JsonParser.parseString(Files.readString(configPath(), StandardCharsets.UTF_8))
         .getAsJsonObject()
         .getAsJsonObject("profiles")
         .getAsJsonObject("missile");
      TrailSettings var2 = TrailSettings.defaults("missile");
      var2.read(var1);
      System.out
         .println(
            "lifetime = " + var2.lifetimeTicks + " ticks (" + String.format("%.1f", var2.lifetimeTicks / 20.0) + " s), fade start = " + var2.lifeFadeStart
         );
      double var3 = 1.0;
      double var5 = 0.0;

      for (int var7 = 0; var7 <= 400; var7++) {
         double var8 = var7 / 400.0;
         double var10 = var2.lifeFade(var8);
         var5 = Math.max(var5, var10 - var3);
         var3 = var10;
      }

      check("life fade never rises", var5, 0.0, 1.0E-9);
      check("life fade ends at zero", var2.lifeFade(1.0), 0.0, 1.0E-6);
      int var23 = Integer.MAX_VALUE;
      int var24 = 0;
      int var9 = 0;
      int var25 = 0;

      for (double var11 = 0.0; var11 <= var2.lifetimeTicks; var11++) {
         double var13 = var2.lifeFade(var11 / var2.lifetimeTicks);
         int var15 = var2.alpha(1.0, var11, var13);
         var9 = Math.max(var9, var15);
         if (var15 > var23) {
            var24++;
         }

         var23 = var15;
         var25 = var15;
      }

      check("tail alpha steps that go up", var24, 0.0, 0.0);
      check("head alpha is dense", var2.alpha(0.0, 0.0, 1.0) >= 200.0 ? 1.0 : 0.0, 1.0, 1.0E-9);
      check("tail alpha ends at zero", var25, 0.0, 6.0);
      double[] var26 = new double[]{0.4, 1.0, 1.0, 1.0, 1.0, 1.0};
      double[] var12 = new double[]{0.3, 0.9, 0.2, 0.85, 0.4, 0.1};
      TrailRenderer.enforceMonotoneFade(var12, var26, var12.length);
      double var27 = 0.0;
      StringBuilder var28 = new StringBuilder();

      for (int var16 = 0; var16 < var12.length; var16++) {
         var28.append(String.format("%.2f ", var12[var16]));
         if (var16 > 0 && var26[var16] >= 1.0 && var12[var16] > var12[var16 - 1] + 1.0E-9) {
            var27++;
         }
      }

      System.out.println("  clamped factors: " + var28.toString().trim());
      check("no rise left in the tail", var27, 0.0, 0.0);
      check("the newest tail sample is untouched", var12[var12.length - 1], 0.1, 1.0E-9);
      check("the head is left alone", var12[0], 0.3, 1.0E-9);
      check("lifetime is 10 s", var2.lifetimeTicks, 200.0, 1.0E-9);
      double var29 = 1.0E9;
      double var18 = 0.0;

      for (int var20 = 0; var20 <= 200; var20++) {
         double var21 = var2.alpha(var20 / 200.0, 0.0, 1.0);
         if (var21 > var29) {
            var18++;
         }

         var29 = var21;
      }

      System.out.println("  curve = " + var2.alphaCurve + ", alpha(0)=" + var2.alpha(0.0, 0.0, 1.0) + ", alpha(1)=" + var2.alpha(1.0, 0.0, 1.0));
      check("along-trail density is monotone", var18, 0.0, 0.0);
      System.out.println("  tail alpha at t=1 is " + var25 + " (the spatial fade ends the plume)");
      check("max_length covers the whole fade", var2.maxLength >= 1200.0 ? 1.0 : 0.0, 1.0, 0.0);
      System.out.println();
      if (FAILURES.isEmpty()) {
         System.out.println("ALL MONOTONE FADE CHECKS PASSED");
      } else {
         System.out.println(FAILURES.size() + " MONOTONE FADE CHECK(S) FAILED");

         for (String var31 : FAILURES) {
            System.out.println("  " + var31);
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

   private static void check(String var0, double var1, double var3, double var5) {
      boolean var7 = Math.abs(var1 - var3) <= var5;
      System.out.println("  " + (var7 ? "ok  " : "FAIL") + " " + var0 + "  expected=" + var3 + " actual=" + var1);
      if (!var7) {
         FAILURES.add(var0 + ": expected " + var3 + ", got " + var1);
      }
   }
}
