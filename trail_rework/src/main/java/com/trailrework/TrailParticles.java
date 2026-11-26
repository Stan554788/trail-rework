package com.trailrework;

import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.Registries;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * The particle type our whole trail layer is drawn through (0.15.0).
 *
 * <p>为什么要把尾迹改成「一个粒子」：Iris / Oculus 只对<b>它认识的原版程序</b>做接管，而
 * {@code ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT} 走的是 {@code GameRenderer.getParticleShader()}，
 * 光影包会把它当成粒子通道处理 —— 吃到 lightmap、雾、曝光、云的合成顺序，也就是玩家说的「和场景融合」。
 * 我们自己的 core shader（{@link SmokeRenderType}）虽然不会被光影包改名，但也正因如此<b>什么后处理都吃不到</b>，
 * 开光影时看着发亮、像塑料片。
 *
 * <p>同一套做法在三个模组里都出现了：Create: Fire Control 的导弹尾迹、Mianbao 2.7.1 的 ribbon 烟雾、
 * Create: Flight Control 0.8.5 的气动尾迹，全部改成「一个带精灵图的 {@code Particle}」来画。
 *
 * <p>贴图两格（{@code assets/trail_rework/particles/batch.json}）：{@code trail_soft} 是中心到边缘渐隐的
 * 圆斑（烟团/羽化用），{@code trail_flat} 是纯白当底色用。
 */
public final class TrailParticles {
   /** {@code trail_rework:batch}：整层尾迹的载体，每 tick 加一个，画完即 remove。 */
   private static final DeferredRegister<ParticleType<?>> TYPES = DeferredRegister.create(Registries.PARTICLE_TYPE, "trail_rework");
   private static final DeferredHolder<ParticleType<?>, SimpleParticleType> BATCH = TYPES.register("batch", TrailBatchType::new);

   /** {@code SimpleParticleType} 的构造器是 {@code protected}，所以要一个自己的子类（也顺便给它一个名字）。 */
   static final class TrailBatchType extends SimpleParticleType {
      TrailBatchType() {
         super(true);
      }
   }

   /** 精灵表（由 {@link RegisterParticleProvidersEvent} 注入，资源重载后会重新给）。 */
   private static volatile SpriteSet sprites;

   private TrailParticles() {
   }

   public static void register(IEventBus modBus) {
      TYPES.register(modBus);
      modBus.addListener(TrailParticles::onRegisterProviders);
   }

   private static void onRegisterProviders(RegisterParticleProvidersEvent event) {
      event.registerSpriteSet(BATCH.get(), TrailParticles::accept);
   }

   private static ParticleProvider<SimpleParticleType> accept(SpriteSet set) {
      sprites = set;
      // 我们不通过 ParticleType 生成粒子（TrailRenderer 直接 new 一个塞进 ParticleEngine），
      // provider 只是拿精灵表的入口，返回 null 的工厂即可。
      return (type, level, x, y, z, dx, dy, dz) -> null;
   }

   /** 精灵表是否已经就绪；没就绪时整层退回旧的自绘 RenderType。 */
   static boolean ready() {
      return sprite(sprites, 0) != null;
   }

   /** 圆斑精灵中心 U（常量 UV = 不改变现有几何的取色）。 */
   static float centerU() {
      TextureAtlasSprite sprite = sprite(sprites, 0);
      return sprite == null ? 0.5F : (sprite.getU0() + sprite.getU1()) * 0.5F;
   }

   static float centerV() {
      TextureAtlasSprite sprite = sprite(sprites, 0);
      return sprite == null ? 0.5F : (sprite.getV0() + sprite.getV1()) * 0.5F;
   }

   private static TextureAtlasSprite sprite(SpriteSet set, int index) {
      if (set == null) {
         return null;
      }

      try {
         return set.get(index, 1);
      } catch (Throwable ignored) {
         return null;
      }
   }

   /** 供状态命令用：{@code ok} 或原因。 */
   static String status() {
      return sprites == null ? "no sprites yet" : "ok";
   }

   /** 判断一个粒子类型是否是我们自己的 batch（避免被 {@code ParticleEngineMixin} 误吞）。 */
   static boolean isBatch(ParticleType<?> type) {
      return type == BATCH.get();
   }
}
