package com.trailrework;

import java.util.ArrayList;

public final class BlastScopeTest {
   private static int failures;

   public static void main(String[] var0) {
      loneParticleWithHintIsABlast();
      loneParticleWithoutHintIsAMarker();
      multiParticleBurstIsABlast();
      emptyBurstIsNothing();
      markersOfOneStreamMerge();
      System.out.println(failures == 0 ? "ALL BLAST-SCOPE CHECKS PASSED" : failures + " BLAST-SCOPE CHECK(S) FAILED");
      if (failures != 0) {
         System.exit(1);
      }
   }

   private static void loneParticleWithHintIsABlast() {
      check("lone particle + hint", true, ExplosionFx.isDetonation(1, 14.0, 3, true));
   }

   private static void loneParticleWithoutHintIsAMarker() {
      check("lone particle, no hint", false, ExplosionFx.isDetonation(1, 0.0, 3, true));
      check("lone particle + hint, feature off", false, ExplosionFx.isDetonation(1, 14.0, 3, false));
   }

   private static void multiParticleBurstIsABlast() {
      check("3 particles, no hint", true, ExplosionFx.isDetonation(3, 0.0, 3, true));
      check("12 particles, no hint", true, ExplosionFx.isDetonation(12, 0.0, 3, true));
   }

   private static void emptyBurstIsNothing() {
      check("0 particles", false, ExplosionFx.isDetonation(0, 40.0, 3, true));
   }

   private static void markersOfOneStreamMerge() {
      ArrayList var0 = new ArrayList();
      var0.add(new double[]{100.0, 64.0, 100.0, 14.0, 10.0});
      checkIndex("marker 20 blocks further", 0, ExplosionFx.streamIndex(var0, 120.0, 64.0, 100.0, 96.0));
      checkIndex("marker 90 blocks further", 0, ExplosionFx.streamIndex(var0, 190.0, 64.0, 100.0, 96.0));
      checkIndex("marker 200 blocks away", -1, ExplosionFx.streamIndex(var0, 300.0, 64.0, 100.0, 96.0));
      var0.add(new double[]{900.0, 64.0, 900.0, 14.0, 10.0});
      checkIndex("second stream found by index", 1, ExplosionFx.streamIndex(var0, 905.0, 64.0, 900.0, 96.0));
   }

   private static void check(String var0, boolean var1, boolean var2) {
      boolean var3 = var1 == var2;
      if (!var3) {
         failures++;
      }

      System.out.println((var3 ? "ok   " : "FAIL ") + var0 + "  expected=" + var1 + " actual=" + var2);
   }

   private static void checkIndex(String var0, int var1, int var2) {
      boolean var3 = var1 == var2;
      if (!var3) {
         failures++;
      }

      System.out.println((var3 ? "ok   " : "FAIL ") + var0 + "  expected=" + var1 + " actual=" + var2);
   }
}
