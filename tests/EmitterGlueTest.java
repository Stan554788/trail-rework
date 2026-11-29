package com.trailrework;

import com.trailrework.TrailStore.Trail;
import java.lang.reflect.Field;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * 0.21.2: the aero tip is glued to its generator the way Create: Flight Control does it.
 *
 * <p>The generator is sampled once per client tick, so the ribbon's history is (and stays) one world point per
 * tick. What the eye looks at is the <b>tip</b>, and the flight control mod evaluates that one from
 * {@code body.renderPose(partialTick)} at render time - the same interpolated pose the contraption itself is
 * drawn with (decompiled {@code AerodynamicTrailMesh.build}: {@code trail.body.renderPose(partial)
 * .transformPosition(trail.localEmitter, this.head)}). At 340 m/s (17 blocks per tick) that is the difference
 * between a tip that sits on the generator on every frame and a tip that is extrapolated from the last sample
 * and therefore flickers once per tick.
 *
 * <p>This test drives the real production path - {@link SableSubLevels#renderPose}, {@link
 * SableSubLevels#transformPoint} and {@link TrailRenderer#gluedHead} - with a stub body that only has to
 * implement {@code renderPose(float)} and a stub pose that only has to implement
 * {@code transformPosition(Vector3dc, Vector3d)}. That is exactly the duck typing the game path uses, so no
 * Sable jar is needed here.
 */
public final class EmitterGlueTest {
   /** 340 m/s = 17 blocks per tick: the speed the user calls "高速". */
   private static final double PER_TICK = 17.0;
   private static int failed;

   public static void main(String[] args) throws Exception {
      // ---- 1. 一个 tick 之内：尖端就是 renderPose(partial) 变换出来的那个点 -------------------------------
      for (double partial : new double[] {0.0, 0.25, 0.5, 0.75, 1.0}) {
         Trail trail = trail(new LinearBody(PER_TICK, 0.0), new double[] {0.0, 0.0, 0.0}, new double[] {0.0, 0.0, 1.0}, 0.0);
         check("glued head at partial " + String.format("%.2f", partial) + " (17 blocks/tick)", headZ(trail, partial), PER_TICK * partial);
      }

      // ---- 2. 位姿在 tick 内加速时，尖端跟着位姿走，而不是跟着「上一步 × frac」 -----------------------------
      // pose(p) = 17p + 3p^2：半步处位姿是 8.5+0.75 = 9.25，而「最新采样 + 速度×0.5」只有 8.5。
      // 差的那 0.75 格就是原来每 tick 都要被丢掉一次的量 —— 边界上一跳，看起来就是一闪。
      Trail accel = trail(new LinearBody(PER_TICK, 3.0), new double[] {0.0, 0.0, 0.0}, new double[] {0.0, 0.0, 1.0}, 0.0);
      check("half a tick into an accelerating pose", headZ(accel, 0.5), 9.25);
      check("the extrapolation it replaced would say", PER_TICK * 0.5, 8.5);
      check("so the tip follows the pose, not the step", headZ(accel, 1.0) - headZ(accel, 0.5), 10.75);

      // ---- 3. 后退量在体坐标系里加：机体转向时 4 格一直在正后方 -------------------------------------------
      Trail yawed = trail(new YawBody(), new double[] {0.0, 0.0, 1.0}, new double[] {0.0, 0.0, 1.0}, 4.0);
      Vec3 offsetTip = TrailRenderer.gluedHead(yawed, new Vec3(0.0, 0.0, 0.0), 0.0F);
      check("offset rotates with the body (x)", offsetTip == null ? Double.NaN : offsetTip.x, -3.0);
      check("offset rotates with the body (z)", offsetTip == null ? Double.NaN : offsetTip.z, 0.0);
      check("offset keeps its length", offsetTip == null ? Double.NaN : offsetTip.distanceTo(new Vec3(1.0, 0.0, 0.0)), 4.0);

      // ---- 3b. 0.21.10：负的偏移 = 往前（拉烟器的烟从发生器前面一格起）-------------------------------
      Trail forward = trail(new LinearBody(PER_TICK, 0.0), new double[] {0.0, 0.0, 0.0}, new double[] {0.0, 0.0, 1.0}, -1.0);
      check("a negative offset moves the tip one block ahead", headZ(forward, 0.0), 1.0);
      check("a negative offset still follows the pose", headZ(forward, 1.0), PER_TICK + 1.0);
      Trail forwardYawed = trail(new YawBody(), new double[] {0.0, 0.0, 1.0}, new double[] {0.0, 0.0, 1.0}, -1.0);
      Vec3 forwardTip = TrailRenderer.gluedHead(forwardYawed, new Vec3(0.0, 0.0, 0.0), 0.0F);
      // 局部 (0,0,1) 在转 90° 的体上就是世界 (1,0,0)，再往前 1 格 → x = 2
      check("a negative offset rotates with the body too (x)", forwardTip == null ? Double.NaN : forwardTip.x, 2.0);

      // ---- 4. 各种「贴不住」的情况都必须退回速度外推，绝不把烟拖过去 --------------------------------------
      Trail teleported = trail(new FarBody(), new double[] {0.0, 0.0, 0.0}, new double[] {0.0, 0.0, 1.0}, 0.0);
      check("a body 200 blocks away is not glued", TrailRenderer.gluedHead(teleported, new Vec3(0.0, 0.0, 0.0), 0.0F) == null ? 1.0 : 0.0, 1.0);

      Trail bare = new Trail(TrailSettings.defaults("aero"));
      set(bare, "headLive", true);
      check("no body attached, no glue", TrailRenderer.gluedHead(bare, new Vec3(0.0, 0.0, 0.0), 0.0F) == null ? 1.0 : 0.0, 1.0);

      Trail stopped = trail(new LinearBody(PER_TICK, 0.0), new double[] {0.0, 0.0, 0.0}, new double[] {0.0, 0.0, 1.0}, 0.0);
      set(stopped, "headLive", false);
      check("a stopped generator is not glued", TrailRenderer.gluedHead(stopped, new Vec3(0.0, 0.0, 0.0), 0.0F) == null ? 1.0 : 0.0, 1.0);

      Trail detached = trail(new LinearBody(PER_TICK, 0.0), new double[] {0.0, 0.0, 0.0}, new double[] {0.0, 0.0, 1.0}, 0.0);
      detached.detach();
      check("detach drops the glue", TrailRenderer.gluedHead(detached, new Vec3(0.0, 0.0, 0.0), 0.0F) == null ? 1.0 : 0.0, 1.0);

      System.out.println();
      if (failed == 0) {
         System.out.println("ALL EMITTER GLUE CHECKS PASSED");
      } else {
         System.out.println(failed + " EMITTER GLUE CHECK(S) FAILED");
         System.exit(1);
      }
   }

   // ------------------------------------------------------------------------------------------
   // 生产代码拿到的输入：一条挂上发生器的带子
   // ------------------------------------------------------------------------------------------

   private static Trail trail(Object body, double[] local, double[] direction, double offset) throws Exception {
      Trail trail = new Trail(TrailSettings.defaults("aero"));
      set(trail, "headLive", true);
      trail.attachHead(body, local, direction, offset);
      return trail;
   }

   private static double headZ(Trail trail, double partial) {
      Vec3 tip = TrailRenderer.gluedHead(trail, new Vec3(0.0, 0.0, 0.0), (float)partial);
      return tip == null ? Double.NaN : tip.z;
   }

   private static void set(Object target, String name, Object value) throws Exception {
      Field field = target.getClass().getDeclaredField(name);
      field.setAccessible(true);
      field.set(target, value);
   }

   private static void check(String name, double actual, double expected) {
      boolean ok = Math.abs(actual - expected) < 1.0E-6;
      System.out.println("  " + (ok ? "ok  " : "FAIL") + " " + name + "  expected=" + expected + " actual=" + actual);
      if (!ok) {
         failed++;
      }
   }

   // ------------------------------------------------------------------------------------------
   // 桩：物理体只要 renderPose(float)，位姿只要 transformPosition(Vector3dc, Vector3d)
   // ------------------------------------------------------------------------------------------

   /** 匀速直线：pose(p) = z 方向前进 {@code speed*p + curve*p*p} 格。 */
   public static final class LinearBody {
      private final double speed;
      private final double curve;

      public LinearBody(double speed, double curve) {
         this.speed = speed;
         this.curve = curve;
      }

      public Object renderPose(float partial) {
         double p = (double)partial;
         return new LinearPose(this.speed * p + this.curve * p * p);
      }
   }

   public static final class LinearPose {
      private final double shift;

      public LinearPose(double shift) {
         this.shift = shift;
      }

      public void transformPosition(Vector3dc local, Vector3d out) {
         out.set(local.x(), local.y(), local.z() + this.shift);
      }
   }

   /** 机体转了 90°：(x, y, z) -> (z, y, -x)，于是体局部的 +z 在世界里是 +x。 */
   public static final class YawBody {
      public Object renderPose(float partial) {
         return new YawPose();
      }
   }

   public static final class YawPose {
      public void transformPosition(Vector3dc local, Vector3d out) {
         out.set(local.z(), local.y(), -local.x());
      }
   }

   /** 被传送走的体：这一帧的位姿在 200 格外。 */
   public static final class FarBody {
      public Object renderPose(float partial) {
         return new LinearPose(200.0);
      }
   }
}
