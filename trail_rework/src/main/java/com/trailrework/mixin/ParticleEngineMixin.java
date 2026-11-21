package com.trailrework.mixin;

import com.trailrework.TrailConfig;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Second choke point, for the mods that do not go through {@code LevelRenderer} at all.
 *
 * <p>create-fire-control builds its beyond-visual-range missile, explosion and countermeasure visuals by
 * asking the {@code ParticleEngine} directly ({@code ParticleEngine.createParticle} / {@code makeParticle}
 * / {@code ParticleEngine.add}), because it needs the sprite and a late start time. Those particles never
 * reach {@code LevelRenderer.addParticle}, so they have to be filtered here as well.
 *
 * <p>{@code MathMissileVisuals}, {@code BeamMissileParticles} and {@code RocketExplosionVisual} all go
 * through {@code makeParticle}; returning {@code null} makes them skip the particle (they already handle a
 * null particle) while the configured trail sources still feed the ribbon through the same filter.
 */
@Mixin(ParticleEngine.class)
public abstract class ParticleEngineMixin {
   @Inject(
      method = "makeParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)Lnet/minecraft/client/particle/Particle;",
      at = @At("HEAD"),
      cancellable = true
   )
   private void trailrework$filter(
      ParticleOptions options, double x, double y, double z, double vx, double vy, double vz, CallbackInfoReturnable<Particle> cir
   ) {
      if (options != null && TrailConfig.interceptParticle(options.getType(), x, y, z)) {
         cir.setReturnValue(null);
      }
   }
}
