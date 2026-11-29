package com.trailrework;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

/** Public entry point for trail producers that are not plain entities. */
public final class TrailApi {
   private TrailApi() {
   }

   public static void push(long key, String profile, Vec3 position, double widthScale, double alphaScale) {
      ClientLevel level = Minecraft.getInstance().level;
      if (level != null) {
         pushIn(level, key, profile, position, widthScale, alphaScale, -1.0, -1, -1.0, -1.0);
      }
   }

   /**
    * A sample of a particle fed chain: it draws a ribbon but it does not claim the particles around it.
    */
   public static void pushIn(
      ClientLevel level,
      long key,
      String profile,
      Vec3 position,
      double widthScale,
      double alphaScale,
      double maxLength,
      int solidColor,
      double minSpeed,
      double lifetimeOverride
   ) {
      push(level, key, profile, position, widthScale, alphaScale, maxLength, solidColor, minSpeed, lifetimeOverride, false, -1, 0.0F, false);
   }

   /**
    * A sample that belongs to one projectile / emitter.
    *
    * <p>The key is the emitter's identity, so a ribbon built from this projectile's own particles can never
    * run next to it as a second trail: both producers push under the same key, which is one ribbon.
    */
   public static void pushInIdentity(
      ClientLevel level,
      long key,
      String profile,
      Vec3 position,
      double widthScale,
      double alphaScale,
      double maxLength,
      int solidColor,
      double minSpeed,
      double lifetimeOverride
   ) {
      push(level, key, profile, position, widthScale, alphaScale, maxLength, solidColor, minSpeed, lifetimeOverride, true, -1, 0.0F, false);
   }

   /** Identity sample that also knows its entity, so the rendered tip can follow it exactly. */
   public static void pushInIdentity(
      ClientLevel level,
      long key,
      String profile,
      Vec3 position,
      double widthScale,
      double alphaScale,
      double maxLength,
      int solidColor,
      double minSpeed,
      double lifetimeOverride,
      int entityId
   ) {
      push(level, key, profile, position, widthScale, alphaScale, maxLength, solidColor, minSpeed, lifetimeOverride, true, entityId, 0.0F, false);
   }

   /**
    * Identity sample of an emitter that is not an entity (trail creator block).
    *
    * @param phase partial tick of the frame the position was captured at, so the tip can be placed on the
    *              same timeline as the position instead of one tick in front of it
    */
   public static void pushInIdentity(
      ClientLevel level,
      long key,
      String profile,
      Vec3 position,
      double widthScale,
      double alphaScale,
      double maxLength,
      int solidColor,
      double minSpeed,
      double lifetimeOverride,
      float phase
   ) {
      push(level, key, profile, position, widthScale, alphaScale, maxLength, solidColor, minSpeed, lifetimeOverride, true, -1, phase, false);
   }

   /**
    * 0.21.2：挂在**物理体**上的发生器（气动/拉烟尾迹发生器）的采样。
    *
    * <p>{@code position} 还是这一 tick 的世界点（历史采样、条带都用它），另外把「体局部发射点 + 体局部航向 +
    * 沿航向后退的距离」一起存进这条带子：渲染时每帧用 {@code renderPose(partialTick)} 现算尖端，
    * 和飞控自己的尾迹完全一个做法（{@code AerodynamicTrailMesh.build} 里
    * {@code body.renderPose(partial).transformPosition(localEmitter, head)}）。
    *
    * <p>为什么必须这样：发生器每 tick 才采样一次，高速时（340 m/s = 17 格/tick）两个采样点之间隔 17 格，
    * 靠「最新采样 + 速度 × frac」去补尖端，速度和方向只要有一点误差就是肉眼可见的一跳一跳；而
    * {@code renderPose(partial)} 正是渲染机体用的那条插值位姿，尖端和发生器在同一个坐标系里连续移动。
    */
   public static void pushAttached(
      ClientLevel level,
      long key,
      String profile,
      Vec3 position,
      double widthScale,
      double alphaScale,
      double maxLength,
      int solidColor,
      double minSpeed,
      double lifetimeOverride,
      float phase,
      Object subLevel,
      double localX,
      double localY,
      double localZ,
      double dirX,
      double dirY,
      double dirZ,
      double offset
   ) {
      // 0.21.6：这一 tick 的发射点**留到下一 tick 才入历史**（lag = true）。这就是反编译的
      // AerodynamicTrailClientEffects.Trail.sample 里 `this.active.append(this.previous, ...)` 那一句：
      // 历史只到「上一 tick 的位置」，而每帧画的尖端（renderPose(partial)，在 lastPose 和 logicalPose
      // 之间插值）永远在历史前面，中间那一格才是本 tick 连续长出来的段。原来立刻入历史，尖端反而落在
      // 历史后面 —— 尖端那一段是倒着画的，长度正好是一 tick 的位移，所以飞得越快这段越长、看起来一段段拼。
      push(level, key, profile, position, widthScale, alphaScale, maxLength, solidColor, minSpeed, lifetimeOverride, true, -1, phase, true);
      TrailStore.attachHead(key, subLevel, new double[] {localX, localY, localZ}, new double[] {dirX, dirY, dirZ}, offset);
   }

   private static void push(
      ClientLevel level,
      long key,
      String profile,
      Vec3 position,
      double widthScale,
      double alphaScale,
      double maxLength,
      int solidColor,
      double minSpeed,
      double lifetimeOverride,
      boolean identity,
      int entityId,
      float phase,
      boolean lagOneTick
   ) {
      if (level == null || position == null) {
         return;
      }

      TrailSettings settings = TrailConfig.profile(profile);
      if (settings == null) {
         return;
      }

      TrailStore.push(
         level,
         key,
         position,
         settings,
         level.getGameTime(),
         clamp(widthScale),
         clamp(alphaScale),
         maxLength,
         solidColor,
         minSpeed >= 0.0 ? minSpeed : settings.minSpeed,
         lifetimeOverride,
         identity,
         entityId,
         phase,
         lagOneTick
      );
   }

   public static void detach(long key) {
      TrailStore.Trail trail = TrailStore.view().get(key);
      if (trail != null) {
         trail.detach();
      }
   }

   /**
    * 0.21.2：把世界航向换成**体局部**航向（尖端贴住发生器要用的那一步）。
    *
    * <p>{@link SableSubLevels} 是包内可见的，mixin 包用不了，所以在这里开一个口子；Sable 不在或者位姿
    * 拿不到位姿朝向时返回 false，调用方直接退回「最新采样 + 速度外推」那条老路径。
    */
   public static boolean localDirection(Object pose, Vec3 worldDirection, double[] out) {
      if (pose == null || worldDirection == null || out == null || out.length < 3) {
         return false;
      }

      return SableSubLevels.directionToLocal(pose, worldDirection.x, worldDirection.y, worldDirection.z, out);
   }

   /**
    * Tells the store that this emitter stopped emitting (speed gate closed, block turned off, ...).
    *
    * <p>The tip then retracts to the last sample over a couple of ticks instead of continuing to reach
    * forward, which is what makes stopping the trail invisible instead of a pop.
    */
   public static void markStopped(long key) {
      TrailStore.markStopped(key);
   }

   private static double clamp(double value) {
      return Math.max(0.0, Math.min(64.0, value));
   }
}
