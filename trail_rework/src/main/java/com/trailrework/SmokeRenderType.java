package com.trailrework;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.lang.reflect.Method;
import net.minecraft.client.renderer.RenderType;

/**
 * The quad types every trail in this mod is drawn with.
 *
 * <p>深度处理是这类颜色的全部难点，正确的组合只有一个：
 *
 * <ul>
 *    <li><b>测深度 + 写深度</b>（{@code debugQuads()} 的默认行为）：同一团烟的四边形互相遮挡，边缘被啃成硬边；
 *        Photon / Sundial 一类光影包还会把尾迹写进去的前层深度当成不透明几何的深度去合成，
 *        淡水、云雾与淡烟叠加时反色。</li>
 *    <li><b>不测也不写</b>（0.6.4 的写法）：硬边和反色都没了，代价是尾迹穿过所有地形和 Sable 物理体。</li>
 *    <li><b>测深度、不写深度</b>（0.6.5 起）：四边形之间画完就结束（不互相遮挡，没有硬边），
 *        但会被深度缓冲里已有的地形 / 实体 / 物理体挡住；一个像素都没写深度，
 *        光影包拿不到「尾迹的深度」，合成时也就不会把水和烟搅在一起。</li>
 * </ul>
 *
 * <p>所以烟层用 {@code LEQUAL_DEPTH_TEST + COLOR_WRITE}；闪光层保持 0.6.4 的
 * {@code NO_DEPTH_TEST + COLOR_WRITE}，因为那颗星就画在闪光弹实体自己的位置上，测深度会被实体模型啃掉。
 *
 * <p>写掩码必须写进 {@code CompositeState}：只在 {@code getBuffer()} 前调 {@code RenderSystem.depthMask(false)}
 * 会被渲染层自己的 {@code setupRender()} 覆盖掉，靠调用顺序不可靠。
 *
 * <p>每一步都有兜底：任何一环拿不到（版本改名、访问被拒）就退回 {@code debugStructureQuads()}
 * （测深度、不写深度，正好是烟层要的形状），并只记一次日志，画面降级而不是崩游戏。
 */
final class SmokeRenderType {
   private static final String SMOKE_NAME = "trail_rework_smoke";
   private static final String GLOW_NAME = "trail_rework_glow";
   /** 拿不到自定义层时的退路：测深度、不写深度，正好符合烟层的要求。 */
   private static final RenderType FALLBACK = RenderType.debugStructureQuads();

   private static RenderType smoke;
   private static RenderType glow;
   private static boolean resolved;
   private static String failure = "not built yet";

   private SmokeRenderType() {
   }

   /** 烟层：保留深度测试（被地形挡住），不写深度（不自我遮挡、不给光影包留深度）。 */
   static RenderType smoke() {
      resolve();
      return smoke;
   }

   /** 闪光层：既不测也不写深度（星星和实体位置重合，测深度会被实体自己挡掉）。 */
   static RenderType glow() {
      resolve();
      return glow;
   }

   /** {@code "ok"} 或失败原因，加上当前用的 core shader。 */
   static String status() {
      resolve();
      return failure + " / shader " + TrailShaders.status();
   }

   private static void resolve() {
      if (resolved) {
         return;
      }

      resolved = true;
      try {
         build();
      } catch (Throwable error) {
         Throwable cause = error.getCause() == null ? error : error.getCause();
         failure = cause.getClass().getSimpleName() + ": " + cause.getMessage();
         TrailRework.LOGGER.warn("[trail_rework] custom smoke type unavailable ({}), using {}", failure, FALLBACK);
         smoke = FALLBACK;
         glow = FALLBACK;
      }
   }

   private static void build() throws Exception {
      Class<?> shard = Class.forName("net.minecraft.client.renderer.RenderStateShard");
      Object shader = trailShader(shard);
      Object transparency = staticField(shard, "TRANSLUCENT_TRANSPARENCY");
      Object cull = staticField(shard, "NO_CULL");
      Object tested = staticField(shard, "LEQUAL_DEPTH_TEST");
      Object untested = staticField(shard, "NO_DEPTH_TEST");
      Object colourOnly = staticField(shard, "COLOR_WRITE");

      smoke = create(SMOKE_NAME, shader, transparency, cull, tested, colourOnly);
      glow = create(GLOW_NAME, shader, transparency, cull, untested, colourOnly);
      failure = "ok";
      TrailRework.LOGGER.info(
         "[trail_rework] smoke type {} keeps the depth test and drops the depth write; flare glow {} stays depth free",
         SMOKE_NAME,
         GLOW_NAME
      );
   }

   private static RenderType create(
      String name, Object shader, Object transparency, Object cull, Object depthTest, Object writeMask
   ) throws Exception {
      Class<?> composite = Class.forName("net.minecraft.client.renderer.RenderType$CompositeState");
      Method builderMethod = composite.getDeclaredMethod("builder");
      builderMethod.setAccessible(true);
      Object builder = builderMethod.invoke(null);
      Class<?> builderClass = builder.getClass();

      builder = chain(builderClass, builder, "setShaderState", shader);
      builder = chain(builderClass, builder, "setTransparencyState", transparency);
      builder = chain(builderClass, builder, "setCullState", cull);
      builder = chain(builderClass, builder, "setDepthTestState", depthTest);
      builder = chain(builderClass, builder, "setWriteMaskState", writeMask);

      Object state = first(builderClass, "createCompositeState").invoke(builder, Boolean.FALSE);
      Method create = null;

      for (Method method : RenderType.class.getDeclaredMethods()) {
         if (method.getName().equals("create") && method.getParameterCount() == 7) {
            create = method;
            break;
         }
      }

      if (create == null) {
         throw new NoSuchMethodException("RenderType.create(7)");
      }

      create.setAccessible(true);
      return (RenderType)create.invoke(
         null, name, DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.QUADS, 1536, Boolean.FALSE, Boolean.TRUE, state
      );
   }

   private static Object staticField(Class<?> owner, String name) throws Exception {
      java.lang.reflect.Field field = owner.getDeclaredField(name);
      field.setAccessible(true);
      return field.get(null);
   }

   /**
    * 尾迹自己的 shader 石英；拼不出来时退回 vanilla 的 {@code position_color}。
    *
    * <p>这一步是光影兼容的关键（理由见 {@link TrailShaders}）：用 vanilla 的 {@code POSITION_COLOR_SHARD}
    * 会被 Iris 换成光影包的 {@code gbuffers_basic}（不透明通道），换成我们自己的
    * {@link net.minecraft.client.renderer.ShaderInstance} 就不会被替换。
    */
   private static Object trailShader(Class<?> shard) {
      if (!TrailConfig.ownSmokeShader()) {
         TrailRework.LOGGER.info("[trail_rework] own_smoke_shader=false, smoke quads use vanilla position_color");
         return vanillaShader(shard);
      }

      try {
         Class<?> shaderShard = Class.forName("net.minecraft.client.renderer.RenderStateShard$ShaderStateShard");
         java.lang.reflect.Constructor<?> constructor = shaderShard.getDeclaredConstructor(java.util.function.Supplier.class);
         constructor.setAccessible(true);
         Object custom = constructor.newInstance(
            (java.util.function.Supplier<net.minecraft.client.renderer.ShaderInstance>)TrailShaders::shaderOrVanilla
         );
         TrailRework.LOGGER.info(
            "[trail_rework] smoke quads use {} instead of position_color ({}, shader {})",
            TrailShaders.SMOKE,
            TrailShaders.shaderpackState(),
            TrailShaders.status()
         );
         return custom;
      } catch (Throwable error) {
         TrailRework.LOGGER.warn(
            "[trail_rework] could not build a shader shard for {}, using position_color: {}", TrailShaders.SMOKE, error.toString()
         );
      }

      return vanillaShader(shard);
   }

   /** vanilla 的 {@code position_color} 石英；拿不到就返回 null（外层会退到 {@code debugStructureQuads}）。 */
   private static Object vanillaShader(Class<?> shard) {
      try {
         return staticField(shard, "POSITION_COLOR_SHADER");
      } catch (Throwable error) {
         return null;
      }
   }

   private static Object chain(Class<?> builderClass, Object builder, String setter, Object value) throws Exception {
      Method method = first(builderClass, setter);
      return method.invoke(builder, value);
   }

   private static Method first(Class<?> owner, String name) throws NoSuchMethodException {
      for (Method method : owner.getDeclaredMethods()) {
         if (method.getName().equals(name)) {
            method.setAccessible(true);
            return method;
         }
      }

      throw new NoSuchMethodException(owner.getName() + "." + name);
   }
}
