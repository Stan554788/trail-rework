package com.trailrework;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;

/**
 * One missile, two exhaust samples in the same tick: the munition's own trail particle and fire control's
 * virtual exhaust.
 *
 * <p>Feeding both built two chains and printed two ribbons on top of each other, so the dedupe has to keep
 * exactly one station per tick - and only ever compare samples of <em>one</em> missile (一级 ID). Since 0.6.0
 * the comparison is per id as well: a virtual sample may only swallow a particle of its own missile, never a
 * neighbour's, which is what let two clusters weave together before.
 */
public final class VirtualDedupeTest {
   private static final List<String> FAILURES = new ArrayList<>();
   private static final double RADIUS = 6.0;
   private static final long A = MissileTrailLink.level1ForVisual(-21L);
   private static final long B = MissileTrailLink.level1ForVisual(-22L);

   public static void main(String[] args) {
      MissileTrailLink.clear();

      sameTickOneStation();
      nextTickIsKept();
      farApartStaysTwo();
      twoParticlesStayTwo();
      neighbourIsNotSwallowed();
      radiusZeroDisables();
      counterCounts();

      System.out.println();
      if (FAILURES.isEmpty()) {
         System.out.println("ALL VIRTUAL DEDUPE CHECKS PASSED");
         return;
      }

      System.out.println(FAILURES.size() + " VIRTUAL DEDUPE CHECK(S) FAILED");
      for (String failure : FAILURES) {
         System.out.println("  " + failure);
      }

      System.exit(1);
   }

   private static void sameTickOneStation() {
      MissileTrailLink.Pending virtual = pending(A, 10.0, 10.0, 0.0, 5L, true);
      MissileTrailLink.Pending particle = pending(A, 10.0, 10.0, 0.0, 5L, false);

      List<MissileTrailLink.Pending> kept = MissileTrailLink.dedupe(List.of(virtual, particle), RADIUS);
      System.out.println("same tick, one missile        kept=" + kept.size() + "  virtual=" + kept.get(0).virtual());
      check("one tick, one station", (double)kept.size(), 1.0);
      check("the virtual sample wins", kept.get(0).virtual() ? 1.0 : 0.0, 1.0);
   }

   /** The next tick's sample is a real station: dropping it would stall the ribbon. */
   private static void nextTickIsKept() {
      MissileTrailLink.Pending virtual = pending(A, 0.0, 0.0, 0.0, 5L, true);
      MissileTrailLink.Pending particle = pending(A, 0.0, 0.0, 3.0, 6L, false);

      List<MissileTrailLink.Pending> kept = MissileTrailLink.dedupe(List.of(virtual, particle), RADIUS);
      System.out.println("next tick, 3 blocks ahead     kept=" + kept.size());
      check("a new tick always survives", (double)kept.size(), 2.0);
   }

   private static void farApartStaysTwo() {
      MissileTrailLink.Pending virtual = pending(A, 0.0, 0.0, 0.0, 5L, true);
      MissileTrailLink.Pending particle = pending(A, 9.0, 0.0, 0.0, 5L, false);

      List<MissileTrailLink.Pending> kept = MissileTrailLink.dedupe(List.of(virtual, particle), RADIUS);
      System.out.println("same tick, 9 blocks apart     kept=" + kept.size());
      check("outside the radius nothing is dropped", (double)kept.size(), 2.0);
   }

   /** Two munitions of one salvo: both are particles, so nothing may swallow either of them. */
   private static void twoParticlesStayTwo() {
      MissileTrailLink.Pending left = pending(A, 0.0, 0.0, 0.0, 5L, false);
      MissileTrailLink.Pending right = pending(B, 0.4, 0.0, 0.0, 5L, false);

      List<MissileTrailLink.Pending> kept = MissileTrailLink.dedupe(List.of(left, right), RADIUS);
      System.out.println("two missiles, 0.4 apart       kept=" + kept.size());
      check("a salvo keeps both streams", (double)kept.size(), 2.0);
   }

   /** 0.6.0: the dedupe is scoped to one 一级 ID, so a virtual sample never eats a neighbour's particle. */
   private static void neighbourIsNotSwallowed() {
      MissileTrailLink.Pending virtual = pending(A, 0.0, 0.0, 0.0, 5L, true);
      MissileTrailLink.Pending particle = pending(B, 0.4, 0.0, 0.2, 5L, false);

      List<MissileTrailLink.Pending> kept = MissileTrailLink.dedupe(List.of(virtual, particle), RADIUS);
      System.out.println("neighbour 0.4 blocks away     kept=" + kept.size());
      check("a neighbour's particle is never dropped", (double)kept.size(), 2.0);
   }

   private static void radiusZeroDisables() {
      MissileTrailLink.Pending virtual = pending(A, 0.0, 0.0, 0.0, 5L, true);
      MissileTrailLink.Pending particle = pending(A, 0.2, 0.0, 0.0, 5L, false);

      List<MissileTrailLink.Pending> kept = MissileTrailLink.dedupe(List.of(virtual, particle), 0.0);
      System.out.println("dedupe_radius 0               kept=" + kept.size());
      check("radius 0 means off", (double)kept.size(), 2.0);
   }

   private static void counterCounts() {
      int before = MissileTrailLink.dedupedSamples();
      MissileTrailLink.dedupe(
         List.of(pending(A, 0.0, 0.0, 0.0, 5L, true), pending(A, 1.0, 0.0, 0.0, 5L, false)), RADIUS
      );
      int after = MissileTrailLink.dedupedSamples();
      System.out.println("counter                      before=" + before + " after=" + after);
      check("/status counts the drop", (double)(after - before), 1.0);
   }

   private static MissileTrailLink.Pending pending(long level1, double x, double y, double z, long tick, boolean virtual) {
      return new MissileTrailLink.Pending(level1, new Vec3(x, y, z), tick, virtual);
   }

   private static void check(String what, double actual, double expected) {
      boolean ok = Math.abs(actual - expected) < 1.0E-6;
      System.out.println("  " + (ok ? "ok  " : "FAIL") + " " + what + "  expected=" + expected + " actual=" + actual);
      if (!ok) {
         FAILURES.add(what + ": expected " + expected + ", got " + actual);
      }
   }
}
