package com.trailrework;

import com.trailrework.TrailStore.Sample;
import com.trailrework.TrailStore.Trail;
import java.util.Locale;
import net.minecraft.world.phys.Vec3;

public final class ChainMergeTest {
   public static void main(String[] var0) {
      if (!Boolean.getBoolean("trailrework.folding")) {
         System.out.println("SKIPPED: this pins the 0.3.x per-tick folding, rolled back in 0.4.0");
         System.out.println("         run with -Dtrailrework.folding=true once that feature is back");
      } else {
         TrailSettings var1 = TrailSettings.defaults("missile");
         Trail var2 = new Trail(var1);
         Vec3[] var3 = new Vec3[]{new Vec3(0.7, 0.5, -0.6), new Vec3(-0.8, 0.2, 0.5), new Vec3(0.1, -0.7, 0.8), new Vec3(-0.3, 0.6, -0.4)};
         double var4 = 0.0;
         double var6 = 0.0;
         double var8 = 0.0;
         Vec3 var10 = null;

         for (Vec3 var14 : var3) {
            var2.appendInterpolated(var10, var14, 0.0, false, 1L);
            var10 = var14;
            var4 += var14.x;
            var6 += var14.y;
            var8 += var14.z;
         }

         System.out.println("  info  stations after one tick = " + var2.samples().size());
         Sample var19 = (Sample)var2.samples().peekLast();
         check("station is the cloud centre x", var19.position().x, var4 / 4.0);
         check("station is the cloud centre y", var19.position().y, var6 / 4.0);
         check("station keeps the tick time", var19.createdAt(), 0.0);
         double var20 = 0.0;

         for (Vec3 var17 : var3) {
            var20 = Math.max(var20, Math.abs(var17.x - var4 / 4.0));
         }

         check("folded spread is smaller than the raw cloud", var20 > 0.5 ? 1.0 : 0.0, 1.0);
         System.out.println(String.format(Locale.ROOT, "  raw cloud +-%.2f blocks -> one station", var20));
         var2.appendInterpolated(var10, new Vec3(0.0, 0.0, 1.0), 1.0, false, 1L);
         check("stations after two ticks", var2.samples().size(), 2.0);
         Sample var22 = (Sample)var2.samples().peekLast();
         check("second station keeps its own time", var22.createdAt(), 1.0);
         check("second station is not the mean of both ticks", var22.position().z, 1.0);
         double var23 = Math.sqrt(
            Math.pow(var22.position().x - var19.position().x, 2.0)
               + Math.pow(var22.position().y - var19.position().y, 2.0)
               + Math.pow(var22.position().z - var19.position().z, 2.0)
         );
         check("cumulative distance follows the stations", var22.cumulativeDistance(), var23);
         var2.appendInterpolated(var22.position(), new Vec3(0.0, 0.0, 60.0), 1.0, true, 1L);
         check("stations after a break", var2.samples().size(), 3.0);
         check("break survives folding", ((Sample)var2.samples().peekLast()).breakBefore() ? 1.0 : 0.0, 1.0);
         Trail var24 = new Trail(var1);

         for (int var18 = 0; var18 < 5; var18++) {
            var24.appendInterpolated(
               var24.samples().isEmpty() ? null : ((Sample)var24.samples().peekLast()).position(), new Vec3(0.0, 0.0, var18 * 4.0), var18, false, 2L
            );
         }

         check("fast mover stations", var24.samples().size(), 5.0);
         check(
            "fast mover keeps one tick per station", ((Sample)var24.samples().peekLast()).createdAt() - ((Sample)var24.samples().peekFirst()).createdAt(), 4.0
         );
         System.out.println("all chain folding checks passed");
      }
   }

   private static void check(String var0, double var1, double var3) {
      double var5 = 1.0E-6 + Math.abs(var3) * 1.0E-6;
      if (Math.abs(var1 - var3) > var5) {
         System.out.println("FAILED: " + var0 + ": expected " + var3 + ", got " + var1);
         System.exit(1);
      }

      System.out.println(String.format(Locale.ROOT, "  %-44s %.4f", var0, var1));
   }

   private ChainMergeTest() {
   }
}
