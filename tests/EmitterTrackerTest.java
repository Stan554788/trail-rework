package com.trailrework;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;

/**
 * 铸造一级 ID 的那套判定（{@link EmitterTracker}）——它只给“没有任何身份”的采样流发 id，从不挑选链。
 *
 * <p>1. One stream that reports every tick keeps its id, so its dashes continue one chain.
 * <p>2. A stream that only reports every few ticks keeps its id too (the store interpolates the gap).
 * <p>3. Two streams flying in formation keep two ids: the 横向 tolerance is what separates them, and it is the
 *      only thing standing between an id-less salvo and one woven ribbon.
 * <p>4. Opposite headings are different streams even if they pass through the same point.
 * <p>5. A stale id is never reused.
 *
 * <p>火控虚拟弹（有 proxy 身份）和实体弹（有实体 id）<b>不走这里</b>，所以这些几何判定永远碰不到它们。
 */
public final class EmitterTrackerTest {
   private static final List<String> FAILURES = new ArrayList<>();
   private static final double BOOTSTRAP = 24.0;

   public static void main(String[] args) {
      EmitterTracker.clear();

      // ---- 1. one missile, reported every tick, keeps one id -------------------------------
      long first = EmitterTracker.identify(new Vec3(0.0, 64.0, 0.0), new Vec3(0.0, 0.0, 3.0), 100L, BOOTSTRAP);
      long second = EmitterTracker.identify(new Vec3(0.0, 64.0, 3.0), new Vec3(0.0, 0.0, 3.0), 101L, BOOTSTRAP);
      long third = EmitterTracker.identify(new Vec3(0.0, 64.0, 6.0), new Vec3(0.0, 0.0, 3.0), 102L, BOOTSTRAP);
      System.out.println("  per tick id: 0x" + Long.toHexString(first));
      check("one missile keeps its id", (first == second && second == third) ? 1.0 : 0.0, 1.0);

      // ---- 2. a missile that only reports every 4 ticks keeps the same id -------------------
      EmitterTracker.clear();
      long sparseFirst = EmitterTracker.identify(new Vec3(10.0, 64.0, 0.0), new Vec3(0.0, 0.0, 4.0), 200L, BOOTSTRAP);
      long sparseLater = EmitterTracker.identify(new Vec3(10.0, 64.0, 8.0), new Vec3(0.0, 0.0, 4.0), 202L, BOOTSTRAP);
      System.out.println("  intermittent id: 0x" + Long.toHexString(sparseFirst));
      check("a gap does not create a new emitter", (sparseFirst == sparseLater) ? 1.0 : 0.0, 1.0);

      // ---- 3. two streams flying in formation stay apart -----------------------------------
      EmitterTracker.clear();
      long left = EmitterTracker.identify(new Vec3(0.0, 64.0, 0.0), new Vec3(0.0, 0.0, 3.0), 300L, BOOTSTRAP);
      long right = EmitterTracker.identify(new Vec3(6.0, 64.0, 0.0), new Vec3(0.0, 0.0, 3.0), 300L, BOOTSTRAP);
      long leftNext = EmitterTracker.identify(new Vec3(0.0, 64.0, 3.0), new Vec3(0.0, 0.0, 3.0), 301L, BOOTSTRAP);
      long rightNext = EmitterTracker.identify(new Vec3(6.0, 64.0, 3.0), new Vec3(0.0, 0.0, 3.0), 301L, BOOTSTRAP);
      System.out.println("  formation ids: 0x" + Long.toHexString(left) + " / 0x" + Long.toHexString(right));
      check("a salvo gets two ids", (left != right) ? 1.0 : 0.0, 1.0);
      check("left keeps its own id", (leftNext == left) ? 1.0 : 0.0, 1.0);
      check("right keeps its own id", (rightNext == right) ? 1.0 : 0.0, 1.0);

      // ---- 4. a head on pass is not the same emitter ---------------------------------------
      EmitterTracker.clear();
      long north = EmitterTracker.identify(new Vec3(0.0, 64.0, 0.0), new Vec3(0.0, 0.0, 4.0), 400L, BOOTSTRAP);
      long south = EmitterTracker.identify(new Vec3(0.2, 64.0, 12.0), new Vec3(0.0, 0.0, -4.0), 401L, BOOTSTRAP);
      System.out.println("  crossing ids: 0x" + Long.toHexString(north) + " / 0x" + Long.toHexString(south));
      check("opposite headings are different emitters", (north != south) ? 1.0 : 0.0, 1.0);

      // ---- 5. an old id is not reused after it disappears ----------------------------------
      EmitterTracker.clear();
      long before = EmitterTracker.identify(new Vec3(0.0, 64.0, 0.0), Vec3.ZERO, 500L, BOOTSTRAP);
      long after = EmitterTracker.identify(new Vec3(0.0, 64.0, 0.0), Vec3.ZERO, 700L, BOOTSTRAP);
      System.out.println("  reuse: 0x" + Long.toHexString(before) + " -> 0x" + Long.toHexString(after));
      check("a stale emitter gets a fresh id", (before != after) ? 1.0 : 0.0, 1.0);

      // ---- 6. a bare particle stream (no velocity at all) still gets followed ---------------
      EmitterTracker.clear();
      long particleFirst = EmitterTracker.identify(new Vec3(0.0, 70.0, 0.0), null, 600L, BOOTSTRAP);
      long particleNext = EmitterTracker.identify(new Vec3(0.0, 70.0, 2.0), null, 601L, BOOTSTRAP);
      long particleThird = EmitterTracker.identify(new Vec3(0.0, 70.0, 4.0), null, 602L, BOOTSTRAP);
      System.out.println("  bare particle stream: 0x" + Long.toHexString(particleFirst));
      check("a bare stream keeps one id", (particleFirst == particleNext && particleNext == particleThird) ? 1.0 : 0.0, 1.0);

      // ---- 7. two puffs inside one tick are one station, not a bogus motion ----------------
      EmitterTracker.clear();
      long puffA = EmitterTracker.identify(new Vec3(0.0, 80.0, 0.0), null, 700L, BOOTSTRAP);
      long puffB = EmitterTracker.identify(new Vec3(0.5, 80.0, 0.5), null, 700L, BOOTSTRAP);
      long puffNext = EmitterTracker.identify(new Vec3(0.0, 80.0, 3.0), null, 701L, BOOTSTRAP);
      check("same tick puffs share the id", (puffA == puffB) ? 1.0 : 0.0, 1.0);
      check("... and the next tick still continues it", (puffNext == puffA) ? 1.0 : 0.0, 1.0);

      // ---- 8. a hard turning round keeps its id for the whole flight ------------------------
      // 20 blocks/tick and 20 degrees of turn every tick: this is the "first few segments connect, the
      // rest come out as dashes" case - the prediction has to follow the turn, not the old heading.
      EmitterTracker.clear();
      Vec3 at = new Vec3(0.0, 64.0, 0.0);
      Vec3 fly = new Vec3(0.0, 0.0, 20.0);
      long turnId = EmitterTracker.identify(at, fly, 800L, BOOTSTRAP);
      long kept = 1L;
      for (int tick = 1; tick <= 24; tick++) {
         double angle = Math.toRadians(20.0 * tick);
         Vec3 next = new Vec3(Math.sin(angle), 0.0, Math.cos(angle)).scale(20.0);
         at = at.add(next);
         if (EmitterTracker.identify(at, next, 800L + tick, BOOTSTRAP) != turnId) {
            kept = 0L;
         }
      }

      System.out.println("  turning round kept its id: " + (kept == 1L ? "yes" : "no"));
      check("a hard turning round keeps one id", (double)kept, 1.0);
      check("... and it was not counted as a split", EmitterTracker.splits() == 0 ? 1.0 : 0.0, 1.0);

      check("tracker is alive", EmitterTracker.size() > 0 ? 1.0 : 0.0, 1.0);

      System.out.println();
      if (FAILURES.isEmpty()) {
         System.out.println("ALL EMITTER TRACKER CHECKS PASSED");
         return;
      }

      System.out.println(FAILURES.size() + " EMITTER TRACKER CHECK(S) FAILED");
      for (String failure : FAILURES) {
         System.out.println("  " + failure);
      }

      System.exit(1);
   }

   private static void check(String what, double actual, double expected) {
      boolean ok = Math.abs(actual - expected) < 1.0E-9;
      System.out.println("  " + (ok ? "ok  " : "FAIL") + " " + what + "  expected=" + expected + " actual=" + actual);
      if (!ok) {
         FAILURES.add(what + ": expected " + expected + ", got " + actual);
      }
   }
}
