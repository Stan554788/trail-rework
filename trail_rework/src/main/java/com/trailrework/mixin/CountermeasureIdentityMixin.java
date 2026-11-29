package com.trailrework.mixin;

import com.trailrework.CountermeasureFeed;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 把火控虚拟热诱弹（countermeasure）的<b>身份</b>交给 trail_rework。
 *
 * <p>火控的虚拟热诱弹在客户端没有实体：{@code MissileLongRangeEffects.acceptCountermeasureSalvo} 只建一个 proxy
 * 实体（{@code type.create(level)} + {@code setId(nextProxyId--)}），而且因为
 * {@code detachedFromClientChunks = ... || isCountermeasure(proxy)} 恒为真，这个 proxy
 * <b>从不进入 {@code level} 的实体表</b>。真正画尾迹的调用是
 * {@code VirtualRocketParticles.countermeasure(level, position, camera)} —— 签名里只有坐标，没有 id。
 *
 * <p>0.16.2 及更早只能拿坐标去猜「这颗烟是哪一颗干扰弹的」：「本 tick 还没被占用的最近链」。一次投放的几颗
 * 干扰弹彼此只隔一两格，最近匹配没有信息量 —— 这一 tick A 的样本给了 B 的链，下一 tick 再换回来，带子就在
 * 两颗弹之间来回跳（互串 / 回头路）；投放散开时又会各自另起一条（并轨）。
 *
 * <p>但它的调用者 {@code renderCountermeasureTrail(Entity countermeasure)} <b>手里就有那颗 proxy 实体</b>，
 * 而且就在 {@code countermeasure(...)} 前几行。这就是火控作者替换导弹尾迹时的同一个做法
 * （{@code @Local(argsOnly = true) Entity missile} + 按实体存尾迹）：在生成点拿实体身份，而不是在消费点猜坐标。
 *
 * <p>本 mixin 只在方法头上记一笔「这颗 proxy 现在在这个位置」，紧接着 {@code VirtualRocketParticlesMixin}
 * 消费掉它（{@link CountermeasureFeed#take}），不改原方法的任何行为：位置、相机距离门、
 * {@code LAST_TRAIL_TICK} 限流全部照旧，本地（非 remote）那颗干扰弹自己撒的粒子也照旧由粒子过滤器处理。
 * 它只影响热诱弹这一条路。
 *
 * <p>{@code require = 0}：这段注不进去也不报错（火控版本变了 / 方法改名），此时
 * {@link CountermeasureFeed} 会自动退化成「每颗粒子独立成条」，功能只会退化，不会崩。
 */
@Pseudo
@Mixin(targets = "com.hooya.stabilizedturret.client.MissileLongRangeEffects", remap = false)
public abstract class CountermeasureIdentityMixin {
   @Inject(method = "renderCountermeasureTrail(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), require = 0)
   private static void trailrework$rememberCountermeasure(Entity countermeasure, CallbackInfo ci) {
      if (countermeasure == null) {
         return;
      }

      ClientLevel level = Minecraft.getInstance().level;
      if (level == null) {
         return;
      }

      CountermeasureFeed.remember(countermeasure.getId(), countermeasure.position(), level.getGameTime());
   }
}
