package com.trailrework.mixin;

import com.trailrework.TrailConfig;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Single choke point for every client side particle spawn.
 *
 * <p>{@code LevelRenderer} has two {@code addParticle} overloads and both of them matter:
 * <pre>
 *   Level.addParticle(...)                -> addParticle(ParticleOptions, boolean, d,d,d, d,d,d)
 *   Level.addAlwaysVisibleParticle(...)   -> addParticle(ParticleOptions, boolean, boolean, d,d,d, d,d,d)
 * </pre>
 * Optimisation mods batch their particles through the first one, while create-fire-control and
 * firecontrolcompat draw their missile trails (and every beyond-visual-range visual) with
 * {@code addAlwaysVisibleParticle}, i.e. the second one. Hooking only the first overload silently
 * leaves those trails untouched, so both are intercepted here.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererParticleMixin {
   @Inject(method = "addParticle(Lnet/minecraft/core/particles/ParticleOptions;ZDDDDDD)V", at = @At("HEAD"), cancellable = true)
   private void trailrework$intercept(
      ParticleOptions particle, boolean forceAlwaysRender, double x, double y, double z, double vx, double vy, double vz, CallbackInfo ci
   ) {
      if (particle != null && TrailConfig.interceptParticle(particle.getType(), x, y, z)) {
         ci.cancel();
      }
   }

   @Inject(method = "addParticle(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)V", at = @At("HEAD"), cancellable = true)
   private void trailrework$interceptAlwaysVisible(
      ParticleOptions particle, boolean forceAlwaysRender, boolean force, double x, double y, double z, double vx, double vy, double vz, CallbackInfo ci
   ) {
      if (particle != null && TrailConfig.interceptParticle(particle.getType(), x, y, z)) {
         ci.cancel();
      }
   }
}
