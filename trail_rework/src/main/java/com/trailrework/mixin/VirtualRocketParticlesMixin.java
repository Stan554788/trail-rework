package com.trailrework.mixin;

import com.trailrework.TrailConfig;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * create-fire-control's "virtual" visuals: particles it builds itself from a sprite set instead of
 * spawning a particle type, which is why filtering particle ids alone never removed them.
 *
 * <p>{@code trail} and {@code countermeasure} are the beyond-visual-range missile / flare trails, and
 * {@code explosion} is the virtual warhead burst. All three are redirected into trail_rework's own ribbon,
 * star and CBC blast so the fire control mod's look disappears completely.
 */
@Pseudo
@Mixin(targets = "com.hooya.stabilizedturret.client.VirtualRocketParticles", remap = false)
public abstract class VirtualRocketParticlesMixin {
   @Inject(method = "trail", at = @At("HEAD"), cancellable = true)
   private static void trailrework$trail(ClientLevel level, Vec3 position, Vec3 velocity, Vec3 camera, CallbackInfo ci) {
      TrailConfig.onVirtualMissileTrail(level, position, velocity);
      ci.cancel();
   }

   @Inject(method = "countermeasure", at = @At("HEAD"), cancellable = true)
   private static void trailrework$countermeasure(ClientLevel level, Vec3 position, Vec3 camera, CallbackInfo ci) {
      TrailConfig.onVirtualCountermeasure(level, position);
      ci.cancel();
   }

   @Inject(method = "explosion", at = @At("HEAD"), cancellable = true)
   private static void trailrework$explosion(
      ClientLevel level, double x, double y, double z, double dx, double dy, double dz, CallbackInfoReturnable<Boolean> cir
   ) {
      TrailConfig.onVirtualExplosion(x, y, z);
      cir.setReturnValue(true);
   }
}
