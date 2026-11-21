package com.trailrework.mixin;

import com.trailrework.TrailConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 掐掉 Create: Flight Control 的音爆云雾粒子（0.8.0）。
 *
 * <p>音爆的锥形改由我们自己画（{@link com.trailrework.SonicCone}，和尾迹同一套渲染层），所以它原本
 * 按锥面撒的那 3000+ 个 {@code create_flight_control:sonic_cloud_particle} 必须一个都不出现。
 *
 * <p>为什么掐的是 {@code spawnNativeCloudParticles} 而不是整个 {@code addCloud}：
 * <ul>
 *   <li>{@code addCloud} 里是「先撒粒子、再 playBoomSound」，整个取消会把音爆声也一起取消；</li>
 *   <li>只掐撒粒子这一步，音效（含驾驶舱内那一版）原样保留；</li>
 *   <li>它的粒子参数是塞在一个私有队列 {@code PENDING_CLOUD_PARTICLES} 里、由粒子类型取走的，
 *       如果只是「让粒子创建失败」，那个队列会每响一次多留下 3000 多条永远取不出来的数据——
 *       直接从入口掐掉，队列根本不会被填。</li>
 * </ul>
 *
 * <p>只在 {@code sonic_boom.enabled = true} 时阻断：把这个功能关掉就退回原版表现（原版粒子回来），
 * 这样出问题时有一步可回退。
 *
 * <p>{@code require = 0}：对方升级后万一改了这个方法，本 mixin 静默不生效（原版粒子会回来）
 * 而不是让游戏开不了机。升级对方 mod 后请先跑 {@code tools/check-sonic-contract.ps1}，它会检查这个描述符。
 */
@Pseudo
@Mixin(targets = "ace.flight.neoforge.client.sonic.SonicBoomClientEffects", remap = false)
public abstract class SonicCloudParticleBlockMixin {
   @Inject(
      method = "spawnNativeCloudParticles(Lnet/minecraft/client/Minecraft;Ljava/util/UUID;Lace/flight/neoforge/client/sonic/SonicBoomClientEffects$ClientCloud;)V",
      at = @At("HEAD"),
      cancellable = true,
      require = 0
   )
   private static void trailrework$blockSonicCloudParticles(CallbackInfo ci) {
      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      if (settings == null || !settings.enabled) {
         return;
      }

      ci.cancel();
   }
}
