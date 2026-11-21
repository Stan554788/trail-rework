package com.trailrework.mixin;

import com.trailrework.SonicBoomBridge;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 认领飞控计算机**自己**判定出来的音爆（0.8.1）。
 *
 * <p>为什么需要这条：装了飞控计算机、又勾了「音爆效果」的物理体，判定权在它的服务端
 * {@code SonicBoomPhysicsHandler}（用真实物理速度，正好在 1 马赫响）。我们既然要把画面换成自己的锥，
 * 就得知道「它刚刚响了」——否则那种体上会出现「有声音没锥」，或者我们这边又补一次（双份）。
 *
 * <p>挂点是 {@code SonicBoomCloudPayload.read(RegistryFriendlyByteBuf)}：这是**客户端解包**的入口
 * （服务端只 write、不 read），而且它是唯一一个「不把 payload 类型写进方法签名就能拿到 payload 对象」
 * 的位置——{@code @At("RETURN")} + {@code CallbackInfoReturnable} 的返回值就是那条记录。
 *
 * <p>解包发生在网络线程，所以下一句就 {@code minecraft.execute(...)} 丢回渲染线程再动渲染状态。
 * {@code require = 0}：对方改签名时这条链静默失效（只是不再认领它的音爆），不至于开不了机。
 */
@Pseudo
@Mixin(targets = "ace.flight.network.SonicBoomCloudPayload", remap = false)
public abstract class SonicBoomCloudPayloadMixin {
   @Inject(
      method = "read(Lnet/minecraft/network/RegistryFriendlyByteBuf;)Lace/flight/network/SonicBoomCloudPayload;",
      at = @At("RETURN"),
      require = 0
   )
   private static void trailrework$claimCloud(CallbackInfoReturnable<Object> cir) {
      Object payload = cir.getReturnValue();
      if (payload == null) {
         return;
      }

      Minecraft minecraft = Minecraft.getInstance();
      if (minecraft == null) {
         return;
      }

      minecraft.execute(() -> SonicBoomBridge.observePayload(payload));
   }
}
