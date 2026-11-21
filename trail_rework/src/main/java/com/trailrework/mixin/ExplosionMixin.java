package com.trailrework.mixin;

import com.trailrework.TrailConfig;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Reads the real power of every detonation the client is told about.
 *
 * <p>{@code ClientboundExplodePacket} carries the final explosion power, and by the time the client
 * builds the {@code Explosion} that value has already been rewritten by warhead tuning mods such as
 * mianbao-performance ({@code finalValues = "missile=50/200"}). That number is the blast radius in
 * blocks, so it is exactly what the replacement particle cloud has to match.
 */
@Mixin(Explosion.class)
public abstract class ExplosionMixin {
   @Shadow
   @Final
   private Level level;

   @Inject(method = "finalizeExplosion(Z)V", at = @At("HEAD"))
   private void trailrework$capturePower(boolean spawnParticles, CallbackInfo ci) {
      try {
         if (this.level == null || !this.level.isClientSide()) {
            return;
         }

         Explosion self = (Explosion)(Object)this;
         net.minecraft.world.phys.Vec3 center = self.center();
         TrailConfig.onVanillaExplosion(self.radius(), center.x, center.y, center.z);
      } catch (Throwable ignored) {
      }
   }
}
