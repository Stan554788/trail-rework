package com.trailrework;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.world.phys.AABB;

/**
 * The one particle that draws the whole trail layer (0.15.0).
 *
 * <p>它在客户端 tick 末尾被加进 {@code ParticleEngine}，{@link #tick()} 立刻把自己删掉，所以同一时刻只有
 * 一个实例活着，每个渲染帧都会被画一次 —— 位置、朝向、透明度全部由 {@link TrailRenderer} 用当前帧的
 * {@code partialTick} 现算，因此逐帧平滑，不是每 tick 一顿。
 *
 * <p>用 {@code PARTICLE_SHEET_TRANSLUCENT} 而不是我们自己的 RenderType，是为了让光影包接管：
 * 这个类型走 {@code GameRenderer.getParticleShader()}，Iris 会把它落进粒子通道（吃到 lightmap / 雾 /
 * 曝光 / 云的合成顺序）。{@code getRenderBoundingBox} 必须是无限大，否则整层尾迹会被粒子的视锥剔除掉。
 */
final class TrailBatchParticle extends Particle {
   TrailBatchParticle(ClientLevel level) {
      super(level, 0.0, 0.0, 0.0);
      this.lifetime = 1;
      this.setParticleSpeed(0.0, 0.0, 0.0);
   }

   public ParticleRenderType getRenderType() {
      return ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT;
   }

   public AABB getRenderBoundingBox(float partialTick) {
      return AABB.INFINITE;
   }

   public void tick() {
      this.remove();
   }

   public void render(VertexConsumer consumer, Camera camera, float partialTick) {
      TrailRenderer.renderAsParticle(consumer, camera, partialTick);
   }
}
