package com.trailrework.mixin;

import com.trailrework.TrailApi;
import com.trailrework.TrailRework;
import com.trailrework.TrailConfig;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Takes over Create: Flight Control's aerodynamic trails, version 0.8.5 and newer.
 *
 * <p>0.8.5 replaced its old {@code SonicBoomClientEffects.sampleAerodynamicTrail(long, Vector3d, ...)}
 * entry point with a per-emitter sampler of its own:
 * {@code AerodynamicTrailClientEffects.sampleCreator(ClientSubLevel, Pose3dc, AerodynamicTrailCreatorBlockEntity, long)}.
 * The old mixin therefore stopped applying (the target class is gone, and an {@code @Pseudo} mixin for a missing
 * class is skipped without a word) - which is why the replacement silently stopped working.
 *
 * <p>Hooking {@code sampleCreator} is the closest possible takeover: it is the one place where a trail creator
 * block, the physical body it rides and the pose of that body are all in scope at once, so the emitter position
 * we push is {@code body.renderPose(partial) * localEmitter} - the same point the mod itself would have used.
 * Cancelling it leaves that mod's own {@code TRAILS} map empty, so its ribbon batch (a particle it adds every
 * tick) never gets anything to draw and no second trail appears behind ours.
 *
 * <p>Everything from the flight control side is reached reflectively ({@code @Coerce} parameters plus cached
 * method handles) because those classes are not on our compile classpath: the build must keep working with the
 * mod absent. Method handles are resolved once, and every failure path leaves the mod's own trail alone instead
 * of throwing inside its tick.
 */
@Pseudo
@Mixin(targets = "ace.flight.neoforge.client.sonic.AerodynamicTrailClientEffects", remap = false)
public abstract class AerodynamicTrailFxMixin {
   /** {@code AerodynamicTrailCreatorBlock.FACING}. */
   private static MethodHandle facingProperty;
   /** {@code AerodynamicTrailCreatorBlockEntity} getters, resolved once. */
   private static MethodHandle creatorActive;
   private static MethodHandle creatorLength;
   private static MethodHandle creatorThickness;
   private static MethodHandle creatorAlpha;
   private static MethodHandle creatorRed;
   private static MethodHandle creatorGreen;
   private static MethodHandle creatorBlue;
   private static MethodHandle creatorMinSpeed;
   private static MethodHandle blockEntityPos;
   private static MethodHandle blockEntityState;
   /** {@code BlockState.getValue(Property)} / {@code ClientSubLevel.getUniqueId()} / {@code Pose3dc.transformPosition}. */
   private static MethodHandle stateGetValue;
   private static MethodHandle subLevelId;
   private static MethodHandle poseTransform;
   private static boolean resolved;
   private static boolean unavailable;
   private static int takenOver;
   private static int failures;

   @Inject(method = "sampleCreator", at = @At("HEAD"), cancellable = true, require = 0)
   private static void trailrework$takeOverAerodynamicTrail(
      @Coerce Object body, @Coerce Object pose, @Coerce Object creator, long tick, CallbackInfo ci
   ) {
      TrailConfig.AeroSettings aero = TrailConfig.aero();
      if (aero == null || !aero.enabled) {
         return;
      }

      if (!resolve(body, creator)) {
         return;
      }

      Minecraft minecraft = Minecraft.getInstance();
      if (minecraft == null || minecraft.level == null) {
         return;
      }

      try {
         if (!(boolean)creatorActive.invoke(creator)) {
            return;
         }

         double thickness = (double)creatorThickness.invoke(creator);
         int alpha = (int)creatorAlpha.invoke(creator);
         int red = (int)creatorRed.invoke(creator);
         int green = (int)creatorGreen.invoke(creator);
         int blue = (int)creatorBlue.invoke(creator);
         double minSpeed = (double)creatorMinSpeed.invoke(creator);
         BlockPos pos = (BlockPos)blockEntityPos.invoke(creator);
         Object state = blockEntityState.invoke(creator);
         // 静态字段的 getter handle 是「零参数」的，传 null 会被当成一个实参 → WrongMethodTypeException
         Direction facing = (Direction)stateGetValue.invoke(state, facingProperty.invoke());
         UUID id = (UUID)subLevelId.invoke(body);

         // the mod's own "trailKey(body, pos)" - same key space, so one creator block is one trail
         long key = TrailConfig.aeroKey(id, pos);   // 0.20.2: one formula shared with AeroSmoker (the GUI computes the same key)

         Vector3d local = new Vector3d(
            (double)pos.getX() + 0.5 - (double)facing.getStepX() * 0.46875,
            (double)pos.getY() + 0.5 - (double)facing.getStepY() * 0.46875,
            (double)pos.getZ() + 0.5 - (double)facing.getStepZ() * 0.46875
         );
         Vector3d world = new Vector3d();
         poseTransform.invoke(pose, local, world);
         if (!world.isFinite()) {
            return;
         }

         float phase = framePhase();
         Vec3 point = new Vec3(world.x, world.y, world.z);
         boolean fastEnough = TrailConfig.aeroFastEnough(key, point.x, point.y, point.z, minSpeed, phase);
         TrailConfig.noteAeroTakeover();

         if (!fastEnough) {
            // 速度门关了：两条都不画（否则它会继续喷粒子、我们的带子却在收缩，看着像断尾）
            ci.cancel();
            TrailApi.markStopped(key);
            return;
         }

         double widthScale = thickness / aero.referenceThickness;
         // 0.20.1：方块 GUI 的 alpha 默认是 255，而 reference_alpha 是 118 —— 原样相除会得到 2.16 倍，
         // 于是整条气动尾迹被顶到 alpha 255（纯白不透明，看着像一根发光的管子）。这里只允许它「变淡」，
         // 不允许超过 profile 自己的 alpha_max；想更浓去调 profiles.aero.alpha_max。
         double alphaScale = Math.min(1.0, (double)alpha / aero.referenceAlpha);
         int color = (red & 0xFF) << 16 | (green & 0xFF) << 8 | (blue & 0xFF);
         double lifetime = TrailConfig.aeroLifetimeFor(key, point);

         Vec3 heading = TrailConfig.aeroTravelDirection(key);
         // 0.21.0: a smoker pushes its emission point further back, so its smoke starts behind the generator
         double trailOffset = aero.trailOffset + TrailConfig.aeroSmokerOffset(key);
         // 0.21.2: 尖端不再靠「最新采样 + 速度外推」。发射点按**体局部**坐标存下去，渲染时每帧用
         // body.renderPose(partialTick) 现算 —— 和飞控自己那条尾迹一模一样（反编译的
         // AerodynamicTrailMesh.build：trail.body.renderPose(partial).transformPosition(localEmitter, head)）。
         // 高速（340 m/s = 17 格/tick）时这就是「尖端严丝合缝贴在发生器上」和「一跳一跳」的区别。
         double[] dirLocal = new double[3];
         boolean attached;
         if (trailOffset != 0.0) {
            if (heading == null) {
               // 第一 tick 还没有航向：这一帧两边都不画，也别把它的采样吞掉（下一 tick 就有了）
               return;
            }

            // trailOffset 为正 = 往后（烟从发生器后面几格起），为负 = 往前（0.21.10：拉烟器往前 1 格）
            point = point.subtract(heading.scale(trailOffset));
            // 后退/前移的那几格也要按同一个位姿算，否则它跟着机体转，尖端会绕着发生器画圈
            attached = TrailApi.localDirection(pose, heading, dirLocal);
         } else {
            attached = true;
         }

         // 0.20.2：这台发生器开了「拉烟器」就换成派生 profile（aero+smoke）。基础形状仍然由 profiles.aero
         // 决定（尖头 / 到后方变粗），派生 profile 只加细节（烟团 / 凹凸 / 扩散消散）。
         String profile = TrailConfig.aeroProfileName(key);

         // 先推我们的采样，成功了才取消它的：任何一环失败，它自己的尾迹照旧（宁可重复也不双双消失）
         if (attached) {
            TrailApi.pushAttached(
               minecraft.level,
               key,
               profile,
               point,
               widthScale,
               alphaScale,
               -1.0,
               aero.useBlockColor ? color : -1,
               0.0,
               lifetime,
               phase,
               body,
               local.x,
               local.y,
               local.z,
               dirLocal[0],
               dirLocal[1],
               dirLocal[2],
               trailOffset
            );
         } else {
            TrailApi.pushInIdentity(
               minecraft.level,
               key,
               profile,
               point,
               widthScale,
               alphaScale,
               -1.0,
               aero.useBlockColor ? color : -1,
               0.0,
               lifetime,
               phase
            );
         }
         ci.cancel();
         takenOver++;
         if (takenOver == 1) {
            TrailRework.LOGGER.info(
               "[trail_rework] aero takeover active (create_flight_control 0.8.5 sampleCreator, key {}, profile {})",
               Long.toHexString(key),
               profile
            );
         }
      } catch (Throwable error) {
         // 飞控那边又改了：这一次以及之后都不再接管，让它自己的尾迹照旧画，并且只报一次
         unavailable = true;
         if (failures++ == 0) {
            TrailRework.LOGGER.warn(
               "[trail_rework] aero takeover gave up (its own trail is left alone from now on): {}", error.toString()
            );
         }
      }
   }

   /** Partial tick of the frame being rendered (same value the mod used to build its own emitter position). */
   private static float framePhase() {
      try {
         Minecraft minecraft = Minecraft.getInstance();
         return minecraft == null ? 0.0F : minecraft.getTimer().getGameTimeDeltaPartialTick(false);
      } catch (Throwable ignored) {
         return 0.0F;
      }
   }

   private static boolean resolve(Object body, Object creator) {
      if (resolved) {
         return !unavailable;
      }

      resolved = true;
      try {
         MethodHandles.Lookup lookup = MethodHandles.publicLookup();
         Class<?> creatorType = creator.getClass();
         creatorActive = bind(lookup, creatorType, "isActive");
         creatorLength = bind(lookup, creatorType, "length");
         creatorThickness = bind(lookup, creatorType, "thickness");
         creatorAlpha = bind(lookup, creatorType, "alpha");
         creatorRed = bind(lookup, creatorType, "red");
         creatorGreen = bind(lookup, creatorType, "green");
         creatorBlue = bind(lookup, creatorType, "blue");
         creatorMinSpeed = bind(lookup, creatorType, "minSpeedMetersPerSecond");
         blockEntityPos = bind(lookup, creatorType, "getBlockPos");
         blockEntityState = bind(lookup, creatorType, "getBlockState");

         Class<?> blockType = Class.forName("ace.flight.block.AerodynamicTrailCreatorBlock", false, creatorType.getClassLoader());
         facingProperty = lookup.unreflectGetter(blockType.getField("FACING"));

         Class<?> stateType = Class.forName("net.minecraft.world.level.block.state.BlockState", false, creatorType.getClassLoader());
         Class<?> propertyType = Class.forName("net.minecraft.world.level.block.state.properties.Property", false, creatorType.getClassLoader());
         stateGetValue = lookup.unreflect(stateType.getMethod("getValue", propertyType));

         subLevelId = bind(lookup, body.getClass(), "getUniqueId");
         Class<?> poseType = Class.forName("dev.ryanhcode.sable.companion.math.Pose3dc", false, creatorType.getClassLoader());
         poseTransform = lookup.unreflect(poseType.getMethod("transformPosition", org.joml.Vector3dc.class, Vector3d.class));
         return true;
      } catch (Throwable error) {
         unavailable = true;
         return false;
      }
   }

   /** Binds a no-argument getter by name; the return type comes from the method itself. */
   private static MethodHandle bind(MethodHandles.Lookup lookup, Class<?> owner, String name) throws Exception {
      for (java.lang.reflect.Method method : owner.getMethods()) {
         if (method.getName().equals(name) && method.getParameterCount() == 0) {
            return lookup.unreflect(method);
         }
      }

      throw new NoSuchMethodException(owner.getName() + "." + name + "()");
   }
}
