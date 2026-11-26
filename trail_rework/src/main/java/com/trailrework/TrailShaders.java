package com.trailrework;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;

/**
 * 尾迹自己的 core shader（{@code assets/trail_rework/shaders/core/smoke.{json,vsh,fsh}}）。
 *
 * <h2>为什么不能用 vanilla 的 {@code position_color}</h2>
 * OptiFine / Iris 是按 <b>vanilla 的 shader 供应器</b>做程序替换的：Iris 把
 * {@code GameRenderer.getPositionColorShader()} 的返回值换成了
 * {@code ShaderKey.BASIC_COLOR → ProgramId.Basic}，也就是光影包里的 <b>{@code gbuffers_basic}</b>。
 * 而 {@code gbuffers_basic} 在 deferred 光影包里一律是「不透明几何」通道，例如 Sundial Lite 的
 * {@code Basic.frag}：
 *
 * <pre>
 * if (color.w &lt; alphaTestRef) discard;      // 顶点 alpha &lt; 0.1 的软边被整段切掉
 * rawData.albedo = vec4(color.rgb, 1.0);    // alpha 被强制成 1
 * packUpGbufferDataSolid(rawData, ...);     // 写进 G-buffer，被 deferred 光照当成一块实体面
 * </pre>
 *
 * 再叠加 {@code shaders.properties} 里 {@code blend.gbuffers_basic = ONE ZERO ONE ZERO}（不混合），
 * 尾迹就变成「硬边、纯色、被场景光照照亮」的一块面——透明度和烟雾感全丢。这不是我们传错了 alpha，
 * 而是那个通道在设计上就不接受半透明顶点色几何（想改只能去改光影包，见工作区里的
 * {@code Sundial … (vertex-alpha v4).zip}）。
 *
 * <h2>为什么自己注册一份就能绕开</h2>
 * Iris 的替换发生在 vanilla 静态供应器那一层（{@code MixinGameRenderer} 只注入
 * {@code getPositionColorShader} / {@code getPositionTexShader} 这些 getter，见
 * {@code iris$overridePositionColorShader}）。这里注册的是<b>我们自己的</b> {@link ShaderInstance}，
 * {@code ShaderStateShard} 的供应器也是我们自己的方法引用，Iris 认不出来就不会替换它 ——
 * 于是尾迹和 vanilla 的粒子 / 雨雪一样：原版程序 + RenderType 自己的混合状态，直接画进当前绑定的场景缓冲，
 * 后续 composite 仍然会把它一起 bloom / tonemap。
 *
 * <p>没有光影包时这份 shader 与 {@code position_color} 逐行等价，所以观感不变；万一注册失败
 * （资源缺失 / 版本变动），{@link #shaderOrVanilla()} 会退回 vanilla 的那个，行为退化成
 * 0.6.1 的样子，不会崩、也不会把尾迹画没。
 */
public final class TrailShaders {
   /** {@code assets/trail_rework/shaders/core/smoke.json}。 */
   public static final ResourceLocation SMOKE = ResourceLocation.fromNamespaceAndPath(TrailRework.MOD_ID, "smoke");
   /** {@code assets/trail_rework/textures/effect/trail_smoke.png}：上半是软烟团，下半是纯白块。 */
   public static final ResourceLocation TEXTURE
      = ResourceLocation.fromNamespaceAndPath(TrailRework.MOD_ID, "textures/effect/trail_smoke.png");

   private static ShaderInstance smoke;
   private static String failure = "not registered yet";

   private TrailShaders() {
   }

   /** Mod 事件总线：{@code RegisterShadersEvent}。 */
   public static void onRegisterShaders(RegisterShadersEvent event) {
      try {
         event.registerShader(
            new ShaderInstance(event.getResourceProvider(), SMOKE, DefaultVertexFormat.POSITION_TEX_COLOR),
            loaded -> {
               smoke = loaded;
               failure = "ok";
               TrailRework.LOGGER.info("[trail_rework] core shader {} registered (independent of any shaderpack)", SMOKE);
            }
         );
      } catch (Throwable error) {
         failure = error.getClass().getSimpleName() + ": " + error.getMessage();
         TrailRework.LOGGER.warn("[trail_rework] could not register core shader {}, falling back to position_color: {}", SMOKE, failure);
      }
   }

   /** 已注册的 shader；注册前或注册失败时为 {@code null}。 */
   static ShaderInstance smoke() {
      return smoke;
   }

   /**
    * 交给 {@code ShaderStateShard} 的供应器。
    *
    * <p>绝不返回 null（供应器返回 null 会在 {@code setupRenderState} 里炸掉）：注册还没发生或注册失败时
    * 退回 vanilla 的 {@code position_color}，也就是“没有光影包时”完全一样的行为。
    */
   static ShaderInstance shaderOrVanilla() {
      ShaderInstance registered = smoke;
      return registered != null ? registered : net.minecraft.client.renderer.GameRenderer.getPositionTexColorShader();
   }

   /**
    * 现在是不是 Iris 的阴影通道（{@code shadowRenderPass}）。
    *
    * <p>0.16.0：尾迹改到 {@code AFTER_LEVEL} 之后，Iris 的阴影 pass 也会跑到那一层（它自己重放一遍关卡阶段事件），
    * 尾迹会以「投影物」的身份再画一遍，既多花一遍几何、又把深度写进 shadow map —— 面包的
    * {@code MissileExhaustShaders.shadowPass()} 就是为这个加的。这里照抄同一套反射：没装 Iris 时
    * {@code CHECK == null}，直接返回 false，一行开销都没有。
    */
   static boolean shadowPass() {
      MethodHandle check = IrisShadow.CHECK;
      if (check == null) {
         return false;
      }

      try {
         return (boolean)check.invokeExact();
      } catch (Throwable error) {
         return false;
      }
   }

   /** 只为了拿 {@code net.irisshaders.iris.api.v0.IrisApi#isRenderingShadowPass()} 的方法句柄。 */
   private static final class IrisShadow {
      private static final MethodHandle CHECK = bind();

      private IrisShadow() {
      }

      private static MethodHandle bind() {
         try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object instance = api.getMethod("getInstance").invoke(null);
            return MethodHandles.publicLookup()
               .findVirtual(api, "isRenderingShadowPass", MethodType.methodType(boolean.class))
               .bindTo(instance);
         } catch (LinkageError | ReflectiveOperationException ignored) {
            return null;
         }
      }
   }

   /** {@code ok} 表示尾迹用的是自己的 shader，否则是失败原因（显示在 {@code /trailrework status}）。 */
   static String status() {
      return failure;
   }

   /**
    * 光影状态，只用于日志：{@code iris: pack on} / {@code iris: no pack} / {@code no iris}。
    *
    * <p>反射读 Iris 的 {@code net.irisshaders.iris.api.v0.IrisApi#isShaderPackInUse()}，没装 Iris 就当没有光影。
    * 用于排查「开了光影但尾迹还是硬边」到底是哪一环：日志里这一行加上 {@code smoke quads use …}
    * 就能确认「包在生效 + 我们自己的 shader 也确实被用上了」。
    */
   static String shaderpackState() {
      try {
         Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
         Object instance = api.getMethod("getInstance").invoke(null);
         Object inUse = api.getMethod("isShaderPackInUse").invoke(instance);
         return "iris: pack " + (Boolean.TRUE.equals(inUse) ? "on" : "off");
      } catch (Throwable ignored) {
         return "no iris";
      }
   }
}
