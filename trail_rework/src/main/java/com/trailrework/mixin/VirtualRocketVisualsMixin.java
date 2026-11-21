package com.trailrework.mixin;

import com.trailrework.MissileTrailLink;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 把火控虚拟弹的<b>身份</b>交给 trail_rework。
 *
 * <p>fire control 的 BVR 弹在客户端没有实体：{@code VirtualRocketVisuals} 为每一发弹建一个 proxy 实体和一个
 * {@code Visual}，然后每 tick 调一次 {@code VirtualRocketParticles.trail(level, pos, velocity, camera)}。那个调用
 * 的参数里没有任何 id，所以 0.6.0 之前只能靠“预测位置 + 横向容差”去猜每一团烟该归到哪一发——同一次齐射的两发弹
 * 挨得近了就会被猜成同一发，两条尾迹于是被串成一条（簇间互串的根因）。
 *
 * <p>proxy 实体就是那一发弹的身份：{@code setId(nextId--)} 每发唯一、{@code setUUID(state.id())} 就是服务端的弹体
 * UUID。它在 {@code render} 里就在 {@code trail(...)} 前一条指令处被读出来（{@code proxy.getDeltaMovement()} 正是
 * 传给 trail 的 velocity），所以这里重定向那一次读取，顺手把 id 记下来，紧接着 {@link MissileTrailLink} 消费它。
 *
 * <p>{@code require = 0}：这段注不进去也不报错，{@link MissileTrailLink} 会退回“实体 → 铸造”的兜底身份，功能只会
 * 退化到 0.6.0 之前的识别强度，不会崩。
 */
@Pseudo
@Mixin(targets = "com.hooya.stabilizedturret.client.VirtualRocketVisuals", remap = false)
public abstract class VirtualRocketVisualsMixin {
   @Redirect(
      method = "render",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getDeltaMovement()Lnet/minecraft/world/phys/Vec3;"),
      require = 0,
      remap = false
   )
   private static Vec3 trailrework$captureProxy(Entity proxy) {
      if (proxy == null) {
         return Vec3.ZERO;
      }

      MissileTrailLink.rememberVisual(proxy.getId());
      return proxy.getDeltaMovement();
   }
}
