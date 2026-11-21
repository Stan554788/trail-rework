package com.trailrework.mixin;

import com.trailrework.TrailApi;
import com.trailrework.TrailConfig;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Re-routes TaoV Weapons' rocket smoke through this mod's ribbon engine, without touching its jar.
 *
 * <p>{@code begin/append/detach} are the only public entry points its rocket client behaviour uses,
 * and all their argument types are public, so intercepting them keeps the original implementation
 * dormant (its trail map simply stays empty) while we draw the ribbon with configurable width,
 * lifetime and colour.
 */
@Pseudo
@Mixin(targets = "com.verr1.taov.weapons.munitions.client.rocket.RocketTrailClientService", remap = false)
public abstract class TaovRocketTrailMixin {
   private static long trailrework$key(long projectileId) {
      return 0x2000_0000_0000_0000L | projectileId;
   }

   @Inject(method = "begin(Lnet/minecraft/client/multiplayer/ClientLevel;JLnet/minecraft/world/phys/Vec3;)V", at = @At("HEAD"), cancellable = true)
   private static void trailrework$begin(ClientLevel level, long projectileId, Vec3 position, CallbackInfo ci) {
      TrailConfig.TaovSettings taov = TrailConfig.taov();
      if (taov == null || !taov.enabled) {
         return;
      }

      TrailApi.pushInIdentity(level, trailrework$key(projectileId), taov.profile, position, 1.0, 1.0, -1.0, -1, -1.0, -1.0);
      TrailConfig.noteTaovTakeover();
      ci.cancel();
   }

   @Inject(
      method = "append(Lnet/minecraft/client/multiplayer/ClientLevel;JLnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;)V",
      at = @At("HEAD"),
      cancellable = true
   )
   private static void trailrework$append(ClientLevel level, long projectileId, Vec3 previousPosition, Vec3 position, CallbackInfo ci) {
      TrailConfig.TaovSettings taov = TrailConfig.taov();
      if (taov == null || !taov.enabled) {
         return;
      }

      TrailApi.pushInIdentity(level, trailrework$key(projectileId), taov.profile, position, 1.0, 1.0, -1.0, -1, -1.0, -1.0);
      ci.cancel();
   }

   @Inject(method = "detach(Lnet/minecraft/client/multiplayer/ClientLevel;J)V", at = @At("HEAD"), cancellable = true)
   private static void trailrework$detach(ClientLevel level, long projectileId, CallbackInfo ci) {
      TrailConfig.TaovSettings taov = TrailConfig.taov();
      if (taov == null || !taov.enabled) {
         return;
      }

      TrailApi.detach(trailrework$key(projectileId));
      ci.cancel();
   }
}
