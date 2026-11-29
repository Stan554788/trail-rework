package com.trailrework;

import java.lang.reflect.Method;
import java.util.List;
import java.util.UUID;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * 客户端侧的 Sable 物理体（sub-level）读取桥。
 *
 * <p>trail_rework 一直只依赖 vanilla + NeoForge 的编译期 classpath（见 build-trail.ps1），Sable 是运行时才在的
 * 第三方 mod，所以这里不 import 它的任何类型，只用反射抓住少数几个入口；抓到之后剩下的全是 joml 的向量 /
 * 四元数运算（{@code Pose3dc.position() / orientation() / rotationPoint()} 的返回类型本来就在 vanilla 的
 * classpath 上）。
 *
 * <p>读三样东西：
 * <ul>
 *   <li>{@code SubLevelContainer.getContainer(level)} + {@code getAllSubLevels()}：本客户端已知的全部物理体；</li>
 *   <li>{@code subLevel.logicalPose()}：该体这一 tick 的位姿（插值后的位姿，客户端每 tick 更新一次）；</li>
 *   <li>{@code subLevel.boundingBox().toMojang()}：世界空间包围盒，直接转成 vanilla 的 {@link AABB}。</li>
 * </ul>
 *
 * <p>注意坐标约定（和 Create: Flight Control 自己的 SonicBoomPhysicsHandler 一致）：
 * {@code boundingBox()} 是**世界空间**的盒子，所以它的中心可以直接当成外接球心用；
 * 而音爆云雾要的是**体局部坐标**，转换公式是
 * {@code world = orientation * (local - rotationPoint) + position}，反过来即为
 * {@code local = orientation⁻¹ * (world - position) + rotationPoint}。
 */
final class SableSubLevels {
   /** 一个物理体在某一 tick 的只读快照。 */
   record Body(
      UUID id,
      Object subLevel,
      Object pose,
      double x,
      double y,
      double z,
      double cx,
      double cy,
      double cz,
      double sx,
      double sy,
      double sz
   ) {
      /** 最大边长（音爆半径就是按它算的）。 */
      double largest() {
         return Math.max(this.sx, Math.max(this.sy, this.sz));
      }

      /** 包围盒体积，只用来判断「谁是父体」。 */
      double volume() {
         return this.sx * this.sy * this.sz;
      }
   }

   private static boolean resolved;
   private static boolean present;
   private static boolean warned;
   private static Method getContainer;
   private static Method getAllSubLevels;
   private static Method isRemoved;
   private static Method getUniqueId;
   private static Method logicalPose;
   private static Method boundingBox;
   private static Method boxToMojang;
   private static Method posePosition;
   private static Method poseOrientation;
   private static Method poseRotationPoint;
   private static Method renderPoseMethod;
   private static Class<?> renderPoseOwner;
   /** 0.21.2：位姿对象的 {@code transformPosition(Vector3dc, Vector3d)}（按运行时类缓存）。 */
   private static Method positionTransform;
   private static Class<?> positionTransformOwner;
   private static Method getInterpolator;
   private static java.lang.reflect.Field bufferField;
   private static Method snapshotTick;
   private static Method snapshotPose;

   private SableSubLevels() {
   }

   /** Sable 在不在、反射抓到了没有。抓不到只会记一条日志，功能整体静默关掉。 */
   static boolean present() {
      return resolve();
   }

   private static boolean resolve() {
      if (resolved) {
         return present;
      }

      resolved = true;
      try {
         Class<?> container = Class.forName("dev.ryanhcode.sable.api.sublevel.SubLevelContainer");
         Class<?> subLevel = Class.forName("dev.ryanhcode.sable.sublevel.SubLevel");
         Class<?> pose = Class.forName("dev.ryanhcode.sable.companion.math.Pose3dc");
         Class<?> box = Class.forName("dev.ryanhcode.sable.companion.math.BoundingBox3dc");
         getContainer = container.getMethod("getContainer", Level.class);
         getAllSubLevels = container.getMethod("getAllSubLevels");
         isRemoved = subLevel.getMethod("isRemoved");
         getUniqueId = subLevel.getMethod("getUniqueId");
         logicalPose = subLevel.getMethod("logicalPose");
         boundingBox = subLevel.getMethod("boundingBox");
         boxToMojang = box.getMethod("toMojang");
         posePosition = pose.getMethod("position");
         poseOrientation = pose.getMethod("orientation");
         poseRotationPoint = pose.getMethod("rotationPoint");
         present = true;
      } catch (Throwable error) {
         if (!warned) {
            warned = true;
            TrailRework.LOGGER.info("[trail_rework] sonic boom needs Sable, which is not installed here ({})", error.toString());
         }
      }

      return present;
   }

   /**
    * 把这一 tick 的所有物理体灌进 {@code out}（0.11.0 起接受任意 {@link net.minecraft.world.level.Level}，
    * 所以服务端也能用同一段反射；{@code SubLevelContainer.getContainer(Level)} 本来就双端通用）。
    *
    * @return false = Sable 不在（调用方应该干脆别干活）；true = 正常采样（列表可能是空的）
    */
   static boolean snapshot(net.minecraft.world.level.Level level, List<Body> out) {
      out.clear();
      if (level == null || !resolve()) {
         return false;
      }

      try {
         Object container = getContainer.invoke(null, level);
         if (container == null) {
            return true;
         }

         List<?> bodies = (List<?>) getAllSubLevels.invoke(container);
         if (bodies == null) {
            return true;
         }

         for (Object body : bodies) {
            if (body == null || (Boolean) isRemoved.invoke(body)) {
               continue;
            }

            Object pose = logicalPose.invoke(body);
            if (pose == null) {
               continue;
            }

            Object box = boundingBox.invoke(body);
            if (box == null) {
               continue;
            }

            Vector3dc position = (Vector3dc) posePosition.invoke(pose);
            AABB bounds = (AABB) boxToMojang.invoke(box);
            if (position == null || bounds == null) {
               continue;
            }

            UUID id = (UUID) getUniqueId.invoke(body);
            if (id == null) {
               continue;
            }

            out.add(
               new Body(
                  id,
                  body,
                  pose,
                  position.x(),
                  position.y(),
                  position.z(),
                  bounds.getCenter().x,
                  bounds.getCenter().y,
                  bounds.getCenter().z,
                  bounds.getXsize(),
                  bounds.getYsize(),
                  bounds.getZsize()
               )
            );
         }

         return true;
      } catch (Throwable error) {
         if (!warned) {
            warned = true;
            TrailRework.LOGGER.warn("[trail_rework] reading Sable physics bodies failed, sonic boom disabled", error);
            present = false;
         }

         return false;
      }
   }

   /** 世界坐标 → 该体的局部坐标（结果写进 {@code out[0..2]}）。 */
   static boolean toLocal(Object pose, double wx, double wy, double wz, double[] out) {
      if (pose == null) {
         return false;
      }

      try {
         Vector3dc position = (Vector3dc) posePosition.invoke(pose);
         Quaterniondc orientation = (Quaterniondc) poseOrientation.invoke(pose);
         Vector3dc rotationPoint = (Vector3dc) poseRotationPoint.invoke(pose);
         inversePosition(
            orientation,
            position.x(),
            position.y(),
            position.z(),
            rotationPoint.x(),
            rotationPoint.y(),
            rotationPoint.z(),
            wx,
            wy,
            wz,
            out
         );
         return true;
      } catch (Throwable error) {
         return false;
      }
   }

   /** 世界方向 → 该体的局部方向（只转，不归一化；结果写进 {@code out[0..2]}）。 */
   static boolean directionToLocal(Object pose, double dx, double dy, double dz, double[] out) {
      if (pose == null) {
         return false;
      }

      try {
         inverseDirection((Quaterniondc) poseOrientation.invoke(pose), dx, dy, dz, out);
         return true;
      } catch (Throwable error) {
         return false;
      }
   }

   /** 体局部坐标 → 世界坐标（结果写进 {@code out[0..2]}）。 */
   static boolean toWorld(Object pose, double lx, double ly, double lz, double[] out) {
      if (pose == null) {
         return false;
      }

      try {
         Vector3dc position = (Vector3dc) posePosition.invoke(pose);
         Quaterniondc orientation = (Quaterniondc) poseOrientation.invoke(pose);
         Vector3dc rotationPoint = (Vector3dc) poseRotationPoint.invoke(pose);
         forwardPosition(
            orientation,
            position.x(),
            position.y(),
            position.z(),
            rotationPoint.x(),
            rotationPoint.y(),
            rotationPoint.z(),
            lx,
            ly,
            lz,
            out
         );
         return true;
      } catch (Throwable error) {
         return false;
      }
   }

   /**
    * 位姿**位置**的世界坐标（0.18.0）。
    *
    * <p>这个点就是 {@code rotationPoint} 在世界里的位置：{@code world = orientation * (local - rotationPoint) + position}
    * 里把 {@code local} 取成 {@code rotationPoint} 就得到 {@code position}。真实音爆的锚点用的就是它
    * （{@link SonicBoomServer} 的 {@code fire} → {@code toLocal(pose, body.x(), body.y(), body.z())}），
    * 调整器的预览必须用同一个点，否则预览会比真实的云靠前「包围盒中心到重心」那几格。
    */
   static boolean poseOrigin(Object pose, double[] out) {
      if (pose == null) {
         return false;
      }

      try {
         Vector3dc position = (Vector3dc) posePosition.invoke(pose);
         out[0] = position.x();
         out[1] = position.y();
         out[2] = position.z();
         return true;
      } catch (Throwable error) {
         return false;
      }
   }

   /** 体局部方向 → 世界方向（只转，不归一化；结果写进 {@code out[0..2]}）。 */
   static boolean directionToWorld(Object pose, double dx, double dy, double dz, double[] out) {
      if (pose == null) {
         return false;
      }

      try {
         forwardDirection((Quaterniondc) poseOrientation.invoke(pose), dx, dy, dz, out);
         return true;
      } catch (Throwable error) {
         return false;
      }
   }

   /**
    * 这一帧用来画东西的位姿。
    *
    * <p>必须用 {@code renderPose(partialTick)} 而不是每 tick 的 {@code logicalPose()}：物理体是按 tick 跳的
    * （340 m/s = 每 tick 17 格），拿逻辑位姿画锥形会看到锥子比机体慢一拍，视觉上直接脱开。
    */
   static Object renderPose(Object subLevel, float partialTick) {
      if (subLevel == null) {
         return null;
      }

      try {
         Class<?> type = subLevel.getClass();
         Method method = renderPoseMethod;
         if (method == null || renderPoseOwner != type) {
            method = type.getMethod("renderPose", float.class);
            renderPoseMethod = method;
            renderPoseOwner = type;
         }

         return method.invoke(subLevel, partialTick);
      } catch (Throwable error) {
         return null;
      }
   }

   /**
    * 0.21.2：位姿对象的 {@code transformPosition(Vector3dc, Vector3d)} —— 体局部点 → 世界点（写进 {@code out[0..2]}）。
    *
    * <p>为什么不用 {@link #toWorld}：那个要先 resolve 到 Sable 的 {@code Pose3dc} 才算得出来，而
    * {@code resolve()} 在 Sable 不在的环境（无头测试）里必然失败 —— 「尖端贴住发生器」这条就没法回归了。
    * {@code transformPosition} 是位姿对象自己的公开方法（飞控的 {@code AerodynamicTrailMesh} 也是这么调的，
    * 见反编译的 {@code Trail.body.renderPose(partial).transformPosition(localEmitter, head)}），
    * 按**运行时类**查一次缓存即可，真正的 Sable 和测试桩走同一条路。
    */
   static boolean transformPoint(Object pose, double x, double y, double z, double[] out) {
      if (pose == null || out == null || out.length < 3) {
         return false;
      }

      try {
         Class<?> type = pose.getClass();
         Method method = positionTransform;
         if (method == null || positionTransformOwner != type) {
            method = type.getMethod("transformPosition", Vector3dc.class, Vector3d.class);
            positionTransform = method;
            positionTransformOwner = type;
         }

         Vector3d local = new Vector3d(x, y, z);
         Vector3d world = new Vector3d();
         method.invoke(pose, local, world);
         if (!world.isFinite()) {
            return false;
         }

         out[0] = world.x;
         out[1] = world.y;
         out[2] = world.z;
         return true;
      } catch (Throwable error) {
         return false;
      }
   }

   /**
    * 取这个物理体**最新一条服务端快照**的位置（写进 {@code out[0..2]}，格）和它的 tick（{@code tickOut[0]}）。
    *
    * <p>0.8.1 的关键修正：以前用 {@code logicalPose()} 每 tick 差分，可那是**插值**位姿——快照断档时
    * {@code getSampleAt} 会用 {@code 1.0 + fraction} 做**外推**（Sable 的
    * {@code SubLevelSnapshotInterpolator.getSampleAt}），一次外推就能让 0.5 马赫的体测出 1 马赫以上，
    * 于是出现「0.5 / 0.73 / 0.89 / 1.0 马赫接连响」。
    *
    * <p>现在只读它每 tick 收到的**服务端快照**（{@code SubLevelSnapshotInterpolator.buffer}）的原始位置，
    * 差分和平均都由 {@link SonicBoom.Track} 在时间窗里做（默认 0.5 秒），和飞控计算机在服务端用
    * {@code handle.getLinearVelocity()} 得到的是同一个量级，不再有插值/外推的放大。
    */
   static boolean newestSnapshot(Object subLevel, double[] out, int[] tickOut) {
      if (subLevel == null || !resolve()) {
         return false;
      }

      try {
         if (getInterpolator == null) {
            getInterpolator = Class.forName("dev.ryanhcode.sable.sublevel.ClientSubLevel").getMethod("getInterpolator");
            Class<?> interpolator = Class.forName("dev.ryanhcode.sable.network.client.SubLevelSnapshotInterpolator");
            bufferField = interpolator.getField("buffer");
            Class<?> snapshot = Class.forName("dev.ryanhcode.sable.network.client.SubLevelSnapshotInterpolator$Snapshot");
            snapshotTick = snapshot.getMethod("gameTick");
            snapshotPose = snapshot.getMethod("pose");
         }

         Object interpolator = getInterpolator.invoke(subLevel);
         if (interpolator == null) {
            return false;
         }

         List<?> buffer = (List<?>)bufferField.get(interpolator);
         if (buffer == null) {
            return false;
         }

         Object newest;
         synchronized (buffer) {
            int size = buffer.size();
            if (size < 1) {
               return false;
            }

            newest = buffer.get(size - 1);
         }

         Vector3dc position = (Vector3dc)posePosition.invoke(snapshotPose.invoke(newest));
         if (position == null) {
            return false;
         }

         out[0] = position.x();
         out[1] = position.y();
         out[2] = position.z();
         tickOut[0] = (Integer)snapshotTick.invoke(newest);
         return true;
      } catch (Throwable error) {
         if (!warned) {
            warned = true;
            TrailRework.LOGGER.warn("[trail_rework] reading Sable snapshot positions failed, sonic boom has no speed", error);
         }

         return false;
      }
   }

   // -------------------------------------------------------------------------------------------
   // 纯数学部分：单独拆出来，好让它能在无头测试里对着自己算（见 SonicBoomMathTest）
   // -------------------------------------------------------------------------------------------

   /** {@code local = orientation⁻¹ * (world - position) + rotationPoint}。 */
   static void inversePosition(
      Quaterniondc orientation,
      double px,
      double py,
      double pz,
      double rx,
      double ry,
      double rz,
      double wx,
      double wy,
      double wz,
      double[] out
   ) {
      Vector3d local = new Vector3d(wx - px, wy - py, wz - pz);
      orientation.transformInverse(local);
      out[0] = local.x + rx;
      out[1] = local.y + ry;
      out[2] = local.z + rz;
   }

   /** 方向只需要转，不要平移。 */
   static void inverseDirection(Quaterniondc orientation, double dx, double dy, double dz, double[] out) {
      Vector3d local = new Vector3d(dx, dy, dz);
      orientation.transformInverse(local);
      out[0] = local.x;
      out[1] = local.y;
      out[2] = local.z;
   }

   /** {@code world = orientation * (local - rotationPoint) + position}。 */
   static void forwardPosition(
      Quaterniondc orientation,
      double px,
      double py,
      double pz,
      double rx,
      double ry,
      double rz,
      double lx,
      double ly,
      double lz,
      double[] out
   ) {
      Vector3d world = new Vector3d(lx - rx, ly - ry, lz - rz);
      orientation.transform(world);
      out[0] = world.x + px;
      out[1] = world.y + py;
      out[2] = world.z + pz;
   }

   static void forwardDirection(Quaterniondc orientation, double dx, double dy, double dz, double[] out) {
      Vector3d world = new Vector3d(dx, dy, dz);
      orientation.transform(world);
      out[0] = world.x;
      out[1] = world.y;
      out[2] = world.z;
   }
}
