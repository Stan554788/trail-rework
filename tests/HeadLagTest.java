package com.trailrework;

import com.trailrework.TrailStore.Sample;
import com.trailrework.TrailStore.Trail;
import java.util.HashSet;
import net.minecraft.world.phys.Vec3;

/**
 * 0.21.6: the aero history is appended <b>one tick late</b>, so it can never run ahead of the drawn tip.
 *
 * <p>0.21.2 glued the tip to {@code renderPose(partialTick)} - the pose the contraption itself is drawn with.
 * That pose lerps {@code lastPose()} into {@code logicalPose()}, so while tick n is being rendered the tip is
 * still on its way towards the position the generator reports for tick n. Appending that capture immediately
 * (the old behaviour, exercised by the {@code lag = false} half of this test) therefore leaves the newest
 * sample up to a whole tick of travel <em>in front of</em> the tip, and the ribbon's head piece - the one drawn
 * from the newest sample to the tip - runs <b>backwards</b> over ground the ribbon has already covered. Its
 * length is exactly one tick of travel, which is why it looked like "a piece is laid down at a time" and why
 * the piece got longer the faster the aircraft flew.
 *
 * <p>The flight control mod never has that problem because it appends the <em>previous</em> capture
 * ({@code AerodynamicTrailClientEffects.Trail.sample}:
 * {@code this.active.append(this.previous, this.previousLight)}) and keeps the current one for the next tick.
 * This test drives the production store the same way and measures the two arrangements.
 */
public final class HeadLagTest {
   /** 340 m/s = 17 blocks per tick: the speed the user calls "高速". */
   private static final double PER_TICK = 17.0;
   private static final long LAGGED = 0x51ED2AL;
   private static final long PLAIN = 0x51ED3BL;
   private static int failed;

   public static void main(String[] args) {
      TrailSettings settings = TrailSettings.defaults("aero");

      // ---- 1. 这一 tick 的点留到下一 tick：第二次 push 放进去的是上一次的点 -------------------------------
      TrailStore.clear();
      push(settings, LAGGED, 100L, 0.0, true);
      Trail lagged = TrailStore.view().get(LAGGED);
      check("the first capture is not held back (the ribbon must never be empty)", samples(lagged), 1.0);

      // 0.21.7 的回归：TrailStore.tick 里那条清理是 `!attached && samples.isEmpty() -> remove`，而气动尾迹的
      // key 永远不在 SEEN 里，所以「第一个 tick 没有历史」会被当成陈旧带子删掉 —— 建一个删一个，尾迹整条消失。
      TrailStore.tick(100L, new HashSet<Long>());
      check("the store keeps a trail that was sampled this tick", TrailStore.view().get(LAGGED) == null ? 0.0 : 1.0, 1.0);

      push(settings, LAGGED, 101L, PER_TICK, true);
      check("the history lags one tick (it holds the capture of tick 100)", newestZ(lagged), 0.0);

      push(settings, LAGGED, 102L, 2.0 * PER_TICK, true);
      push(settings, LAGGED, 103L, 3.0 * PER_TICK, true);
      push(settings, LAGGED, 104L, 4.0 * PER_TICK, true);
      check("the history lags one tick (it stops at tick 103)", newestZ(lagged), 3.0 * PER_TICK);
      check("the tip is ahead of the newest sample by one tick", lagged.headPosition().z - newestZ(lagged), PER_TICK);
      check("there are four samples behind the tip", samples(lagged), 4.0);

      // ---- 2. 尖端弧长跨 tick 连续：这一 tick 末尾 = 下一 tick 开头 ---------------------------------------
      // 弧长 = 最新采样的累计距离 + 它到尖端的距离。延迟之后这一 tick 是 3*17 + 17 = 68，
      // 下一 tick 一开头最新采样就是 68、尖端也在 68 → 还是 68。旧顺序是 68 + 17 = 85 掉回 85 - 17 = 68。
      double arcBefore = arcAtTip(lagged, 1.0);
      push(settings, LAGGED, 105L, 5.0 * PER_TICK, true);
      double arcAfter = arcAtTip(lagged, 0.0);
      check("the arc at the tip does not jump across a tick boundary", Math.abs(arcBefore - arcAfter), 0.0);

      // ---- 3. 停烟：留到下一 tick 的那个点要补上，尾迹不能短一 tick -------------------------------------
      TrailStore.markStopped(LAGGED);
      check("a stopped generator still appends its last capture", newestZ(lagged), 5.0 * PER_TICK);

      // ---- 4. 对照：旧顺序（lag = false）里最新的采样一直在画出来的尖端**前面** ---------------------------
      TrailStore.clear();
      for (int tick = 0; tick <= 5; tick++) {
         push(settings, PLAIN, 200L + tick, tick * PER_TICK, false);
      }

      Trail plain = TrailStore.view().get(PLAIN);
      check("without the lag every capture is appended at once", samples(plain), 6.0);
      // 画出来的尖端在 renderPose(0) 上，也就是上一 tick 的发射点；最新采样却在“这一 tick”
      check("the old order puts the newest sample one tick in front of the tip", newestZ(plain) - secondNewestZ(plain), PER_TICK);

      System.out.println();
      if (failed == 0) {
         System.out.println("ALL HEAD LAG CHECKS PASSED");
      } else {
         System.out.println(failed + " HEAD LAG CHECK(S) FAILED");
         System.exit(1);
      }
   }

   /**
    * Arc length of the ribbon up to the drawn tip, the quantity every "blocks behind the emitter" gradient is
    * measured from: the newest sample's cumulative distance plus the gap this frame adds on top of it.
    */
   private static double arcAtTip(Trail trail, double partial) {
      Sample newest = trail.samples().peekLast();
      double gap = trail.headPosition().z - newest.position().z;
      return newest.cumulativeDistance() + gap * partial;
   }

   private static void push(TrailSettings settings, long key, long tick, double z, boolean lag) {
      TrailStore.push(null, key, new Vec3(0.0, 0.0, z), settings, tick, 1.0, 1.0, -1.0, -1, 0.0, -1.0, true, -1, 0.0F, lag);
   }

   private static double samples(Trail trail) {
      return trail == null ? -1.0 : (double)trail.samples().size();
   }

   private static double newestZ(Trail trail) {
      if (trail == null || trail.samples().isEmpty()) {
         return Double.NaN;
      }

      return trail.samples().peekLast().position().z;
   }

   private static double secondNewestZ(Trail trail) {
      if (trail == null || trail.samples().size() < 2) {
         return Double.NaN;
      }

      int skip = trail.samples().size() - 2;
      int index = 0;
      for (Sample sample : trail.samples()) {
         if (index++ == skip) {
            return sample.position().z;
         }
      }

      return Double.NaN;
   }

   private static void check(String name, double actual, double expected) {
      boolean ok = Math.abs(actual - expected) < 1.0E-6;
      System.out.println("  " + (ok ? "ok  " : "FAIL") + " " + name + "  expected=" + expected + " actual=" + actual);
      if (!ok) {
         failed++;
      }
   }
}
