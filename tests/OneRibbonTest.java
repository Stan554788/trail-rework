package com.trailrework;

import com.trailrework.TrailStore.Trail;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;

public final class OneRibbonTest {
   private static final List<String> FAILURES = new ArrayList<>();
   private static final List<String> EXEMPT = new ArrayList<>(List.of("flare"));

   public static void main(String[] var0) {
      sameExhaust();
      salvoStaysApart();
      differentProfileStays();
      flareIsExempt();
      tooShortToJudge();
      hiddenRibbonKeepsItsSamples();
      System.out.println();
      if (FAILURES.isEmpty()) {
         System.out.println("ALL ONE-RIBBON CHECKS PASSED");
      } else {
         System.out.println(FAILURES.size() + " ONE-RIBBON CHECK(S) FAILED");

         for (String var2 : FAILURES) {
            System.out.println("  " + var2);
         }

         System.exit(1);
      }
   }

   private static void sameExhaust() {
      TrailStore.clear();
      fill(1L, "missile", new Vec3(0.0, 64.0, 0.0), 14, 0.0);
      fill(2L, "missile", new Vec3(0.0, 64.0, 0.0), 14, 0.4);
      int var0 = TrailStore.hideDuplicateRibbons(2.5, 2.0, 4, EXEMPT);
      System.out.println("one missile, two exhausts  hidden=" + var0 + "  ribbons=" + TrailStore.view().size());
      check("one missile, two exhausts hides one", var0, 1.0);
      check("both ribbons still exist", TrailStore.view().size(), 2.0);
      check("exactly one is hidden", TrailStore.shadowedTrails(), 1.0);
   }

   private static void salvoStaysApart() {
      TrailStore.clear();
      fill(1L, "missile", new Vec3(0.0, 64.0, 0.0), 14, 0.0);
      fill(2L, "missile", new Vec3(6.0, 64.0, 0.0), 14, 0.0);
      int var0 = TrailStore.hideDuplicateRibbons(2.5, 2.0, 4, EXEMPT);
      System.out.println("salvo 6 blocks apart        hidden=" + var0);
      check("a salvo keeps both ribbons", var0, 0.0);
      check("a salvo keeps both visible", TrailStore.shadowedTrails(), 0.0);
   }

   private static void differentProfileStays() {
      TrailStore.clear();
      fill(1L, "missile", new Vec3(0.0, 64.0, 0.0), 14, 0.0);
      fill(2L, "rocket", new Vec3(0.0, 64.0, 0.0), 14, 0.2);
      int var0 = TrailStore.hideDuplicateRibbons(2.5, 2.0, 4, EXEMPT);
      System.out.println("missile + rocket same path  hidden=" + var0);
      check("different profiles never collapse", var0, 0.0);
   }

   private static void flareIsExempt() {
      TrailStore.clear();
      fill(1L, "flare", new Vec3(0.0, 64.0, 0.0), 14, 0.0);
      fill(2L, "flare", new Vec3(0.0, 64.0, 0.0), 14, 0.3);
      int var0 = TrailStore.hideDuplicateRibbons(2.5, 2.0, 4, EXEMPT);
      System.out.println("flare pair                  hidden=" + var0);
      check("flares are exempt", var0, 0.0);
   }

   private static void tooShortToJudge() {
      TrailStore.clear();
      fill(1L, "missile", new Vec3(0.0, 64.0, 0.0), 14, 0.0);
      fill(2L, "missile", new Vec3(0.0, 64.0, 0.0), 3, 0.2);
      int var0 = TrailStore.hideDuplicateRibbons(2.5, 2.0, 4, EXEMPT);
      System.out.println("new ribbon, 3 samples       hidden=" + var0);
      check("a fresh ribbon is not hidden yet", var0, 0.0);
   }

   private static void hiddenRibbonKeepsItsSamples() {
      TrailStore.clear();
      fill(1L, "missile", new Vec3(0.0, 64.0, 0.0), 12, 0.0);
      fill(2L, "missile", new Vec3(0.0, 64.0, 6.0), 6, 0.3);
      TrailStore.hideDuplicateRibbons(2.5, 2.0, 4, EXEMPT);
      int var0 = 0;
      int var1 = 0;

      for (Trail var3 : TrailStore.view().values()) {
         var0 += var3.samples().size();
         if (var3.shadowed()) {
            var1 += var3.samples().size();
         }
      }

      System.out.println("hidden ribbon keeps samples samples=" + var1 + "  of " + var0);
      check("samples of both ribbons survive", var0, 18.0);
      check("the sparse ribbon is the hidden one", var1, 6.0);
   }

   private static void fill(long var0, String var2, Vec3 var3, int var4, double var5) {
      TrailSettings var7 = TrailSettings.defaults(var2);
      var7.maxSamples = 200;
      var7.interpolationStep = 0.0;
      var7.driftHorizontalMin = 0.0;
      var7.driftHorizontalMax = 0.0;
      var7.driftVerticalMin = 0.0;
      var7.driftVerticalMax = 0.0;

      for (int var8 = 0; var8 < var4; var8++) {
         Vec3 var9 = var3.add(var5, 0.0, var8);
         TrailStore.push(null, var0, var9, var7, var8, 1.0, 1.0, -1.0, -1, 0.0, -1.0);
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
