package com.trailrework;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;

/**
 * One producer per missile, and the mark carries the missile's identity.
 *
 * <p>A round fired from the fire control panel is drawn by fire control's virtual exhaust, so the munition's
 * own trail particle must stay silent. A round fired directly has no virtual exhaust, so its own particle is
 * the only source and must never be blocked. Both halves are checked here, including the tail corridor (the
 * munition puffs from behind the warhead, not from the warhead itself).
 *
 * <p>0.6.0: the mark also remembers the 一级 ID of the missile it belongs to, so a particle that is not
 * blocked is attributed to that missile instead of being minted into a chain of its own.
 */
public final class VirtualMarkTest {
   private static final List<String> FAILURES = new ArrayList<>();
   private static final double RADIUS = 4.0;
   private static final int WINDOW = 3;

   public static void main(String[] args) {
      MissileTrailLink.clear();
      long round = MissileTrailLink.level1ForVisual(-11L);

      MissileTrailLink.markVirtual(new Vec3(0.0, 64.0, 100.0), new Vec3(0.0, 0.0, 3.0), 200L, round);

      // fire control owns this missile: a particle at / behind the tail is blocked
      System.out.println("  tail particle 3 blocks behind");
      check("a fire control round blocks its own particle", covered(0.0, 64.0, 97.0, 200L), 1.0);

      System.out.println("  warhead position itself");
      check("the warhead position is blocked too", covered(0.0, 64.0, 100.0, 200L), 1.0);

      System.out.println("  one tick late (jitter)");
      check("a late particle is still blocked", covered(0.0, 64.0, 96.0, 202L), 1.0);

      System.out.println("  mark too old");
      check("an old mark stops blocking", covered(0.0, 64.0, 97.0, 210L), 0.0);

      System.out.println("  30 blocks behind (far behind the tail)");
      check("the corridor has a finite reach", covered(0.0, 64.0, 70.0, 200L), 0.0);

      System.out.println("  6 blocks to the side");
      check("a neighbouring salvo round is not blocked", covered(6.0, 64.0, 99.0, 200L), 0.0);

      // the mark knows which missile it is, so a surviving particle joins THAT missile's chain
      System.out.println("  the mark carries the 一级 ID");
      check("the mark names its missile", (double)MissileTrailLink.markLevel1At(new Vec3(0.0, 64.0, 97.0), 200L), (double)round);
      check("no mark, no id", (double)MissileTrailLink.markLevel1At(new Vec3(40.0, 64.0, 97.0), 200L), 0.0);

      // a round fired directly: no mark, so the munition keeps its own trail
      MissileTrailLink.clear();
      System.out.println("  no mark at all (direct fire)");
      check("direct fire keeps the munition's own trail", covered(0.0, 64.0, 97.0, 200L), 0.0);

      // ---- one station per missile per tick -------------------------------------------------
      MissileTrailLink.clear();
      Vec3 point = new Vec3(0.0, 64.0, 99.6);
      List<MissileTrailLink.Pending> both = MissileTrailLink.dedupe(
         List.of(
            new MissileTrailLink.Pending(round, new Vec3(0.0, 64.0, 99.9), 200L, true),
            new MissileTrailLink.Pending(round, point, 200L, false)
         ),
         6.0
      );
      check("one station for one missile in one tick", (double)both.size(), 1.0);

      // ---- ... but never across two missiles ------------------------------------------------
      long neighbour = MissileTrailLink.level1ForVisual(-12L);
      List<MissileTrailLink.Pending> mixed = MissileTrailLink.dedupe(
         List.of(
            new MissileTrailLink.Pending(round, new Vec3(0.0, 64.0, 99.9), 200L, true),
            new MissileTrailLink.Pending(neighbour, point, 200L, false)
         ),
         6.0
      );
      check("the neighbour keeps its own station", (double)mixed.size(), 2.0);

      System.out.println();
      if (FAILURES.isEmpty()) {
         System.out.println("ALL VIRTUAL MARK CHECKS PASSED");
         return;
      }

      System.out.println(FAILURES.size() + " VIRTUAL MARK CHECK(S) FAILED");
      for (String failure : FAILURES) {
         System.out.println("  " + failure);
      }

      System.exit(1);
   }

   private static double covered(double x, double y, double z, long now) {
      return MissileTrailLink.covers(new Vec3(x, y, z), now, RADIUS, WINDOW) ? 1.0 : 0.0;
   }

   private static void check(String what, double actual, double expected) {
      boolean ok = Math.abs(actual - expected) < 1.0E-6;
      System.out.println("    " + (ok ? "ok  " : "FAIL") + " " + what + "  expected=" + expected + " actual=" + actual);
      if (!ok) {
         FAILURES.add(what + ": expected " + expected + ", got " + actual);
      }
   }
}
