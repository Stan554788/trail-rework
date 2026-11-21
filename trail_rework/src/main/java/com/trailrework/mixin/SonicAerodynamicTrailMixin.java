package com.trailrework.mixin;

import com.trailrework.TrailApi;
import com.trailrework.TrailConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Takes over Create: Flight Control's aerodynamic trails.
 *
 * <p>{@code sampleAerodynamicTrail(long key, Vector3d worldEmitter, double length, double thickness,
 * int r, int g, int b, int a, double minSpeedMps, int densityPercent)} is that mod's single trail
 * sampling entry point. We keep its colour / thickness / minimum-speed settings, ignore its length
 * (the ribbon now fades on time instead) and cancel the call so its own particle spray stops.
 *
 * <p>Two details matter for the tip:
 * <ul>
 *   <li>the emitter position is {@code subLevel.renderPose(partialTick)}, i.e. it is captured at the
 *       <em>frame's</em> partial tick while the mod only samples once per game tick - so the sample carries
 *       a variable phase that has to travel with it, otherwise the rendered tip sits in front of the
 *       generator for the rest of the tick;</li>
 *   <li>the distance between two such samples is {@code 1 + p - p_prev} ticks of travel, so that is what
 *       the speed gate has to divide by (see {@link TrailConfig#aeroFastEnough}).</li>
 * </ul>
 */
@Pseudo
@Mixin(targets = "ace.flight.neoforge.client.sonic.SonicBoomClientEffects", remap = false)
public abstract class SonicAerodynamicTrailMixin {
   @Inject(method = "sampleAerodynamicTrail(JLorg/joml/Vector3d;DDIIIIDI)V", at = @At("HEAD"), cancellable = true)
   private static void trailrework$takeOverAerodynamicTrail(
      long key,
      Vector3d position,
      double length,
      double thickness,
      int red,
      int green,
      int blue,
      int alpha,
      double minSpeedMetersPerSecond,
      int densityPercent,
      CallbackInfo ci
   ) {
      TrailConfig.AeroSettings aero = TrailConfig.aero();
      if (aero == null || !aero.enabled || position == null) {
         return;
      }

      float phase = framePhase();
      // reproduce the block's own minimum speed gate on a filtered signal; the store level gate is left at
      // 0 so the two cannot disagree
      Vec3 world = new Vec3(position.x, position.y, position.z);
      boolean fastEnough = TrailConfig.aeroFastEnough(key, world.x, world.y, world.z, minSpeedMetersPerSecond, phase);
      TrailConfig.noteAeroTakeover();
      ci.cancel();
      if (!fastEnough) {
         // the gate closed: let the tip retract smoothly instead of reaching on after the generator
         TrailApi.markStopped(key);
         return;
      }

      double widthScale = thickness / aero.referenceThickness;
      double alphaScale = (double)alpha / aero.referenceAlpha;
      int color = (red & 0xFF) << 16 | (green & 0xFF) << 8 | (blue & 0xFF);
      // the GUI override wins over the profile value; cached per emitter so it cannot flap while flying
      double lifetime = TrailConfig.aeroLifetimeFor(key, world);

      // Shift the generated ribbon backwards along its own direction of travel (1 world unit = 1 block =
      // 1 格). The heading is only known once the emitter has moved, so the very first tick of a brand new
      // trail is skipped rather than drawing a stub back to the emitter; nothing is visible yet at that
      // point anyway (one sample, tapered tip).
      Vec3 heading = TrailConfig.aeroTravelDirection(key);
      if (aero.trailOffset > 0.0) {
         if (heading == null) {
            return;
         }

         world = world.subtract(heading.scale(aero.trailOffset));
      }

      TrailApi.pushInIdentity(
         Minecraft.getInstance().level,
         key,
         aero.profile,
         world,
         widthScale,
         alphaScale,
         -1.0,
         aero.useBlockColor ? color : -1,
         0.0,
         lifetime,
         phase
      );
   }

   /**
    * The partial tick of the frame we are rendering.
    *
    * <p>{@code sampleAerodynamicTrail} is called from a {@code RenderLevelStageEvent}, so this is exactly
    * the value the mod used to build the emitter position: the right phase for the sample.
    */
   private static float framePhase() {
      try {
         Minecraft minecraft = Minecraft.getInstance();
         return minecraft == null ? 0.0F : minecraft.getTimer().getGameTimeDeltaPartialTick(false);
      } catch (Throwable ignored) {
         return 0.0F;
      }
   }
}
