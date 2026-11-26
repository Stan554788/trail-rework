package com.trailrework;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.google.gson.JsonArray;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource.BufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;

/**
 * Draws every live trail as one continuous, camera facing, alpha graded ribbon.
 *
 * <p>The ribbon is built per <em>sample</em> rather than per segment: every sample owns a single side
 * vector derived from its smoothed tangent, and the two quads that meet there reuse it. That is what
 * keeps the surface continuous instead of showing the banded "caterpillar" look you get when each
 * segment picks its own orientation and its own random secondary alpha.
 *
 * <p>The newest piece is special: it is drawn from the last sample to the emitter's <em>current</em>
 * position, so the tip sits exactly on the projectile / trail creator on every frame instead of
 * jumping one tick behind it.
 */
public final class TrailRenderer {
   private static final double MAX_SECONDARY_DISTANCE_SQUARED = 65536.0;

   private TrailRenderer() {
   }

   public static void onRenderLevelStage(RenderLevelStageEvent event) {
      // 0.16.0：和火控 / 面包的导弹尾迹同一条通道 —— 关卡画完之后（AFTER_LEVEL）再画，
      // 那时半透明几何已经全部提交，我们的片元不会被后面的云 / 天气 / 粒子重新覆盖。
      if (event.getStage() != Stage.AFTER_LEVEL) {
         return;
      }

      // Iris 的阴影通道也会重放关卡阶段事件：尾迹在里面再画一遍既多花一遍几何，又把深度写进 shadow map。
      // 面包的 MissileExhaustShaders.shadowPass() 就是干这个的，这里照抄（没装 Iris 时零开销）。
      if (TrailShaders.shadowPass()) {
         return;
      }

      if (renderThroughParticles()) {
         // 0.15.0 的退化路径：整层尾迹改由一个粒子在粒子通道里画（光影包才认），这里什么都不用做。
         return;
      }

      Minecraft minecraft = Minecraft.getInstance();
      ClientLevel level = minecraft.level;
      if (level == null || (TrailStore.view().isEmpty() && !SonicCone.hasAny())) {
         return;
      }

      Vec3 camera = event.getCamera().getPosition();
      float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
      double now = (float)level.getGameTime() + partial;

      // 0.16.0：把 ModelViewMat 压平成单位矩阵，相机变换改由 CPU 侧的 event.getModelViewMatrix() 承担。
      // 这样「GPU 上此刻残留的是谁的 modelview」就与尾迹无关了 —— 光影包 / Sodium 在关卡阶段末尾留下的
      // 任何矩阵都不可能再把尾迹推歪。这一步与面包的 renderExhaust 完全一致。
      boolean flatten = TrailConfig.flattenModelView();
      Matrix4fStack modelView = RenderSystem.getModelViewStack();
      if (flatten) {
         modelView.pushMatrix().identity();
         RenderSystem.applyModelViewMatrix();
      }

      Matrix4f matrix = flatten
         ? new Matrix4f(event.getModelViewMatrix()).translate((float)(-camera.x), (float)(-camera.y), (float)(-camera.z))
         : new Matrix4f().translation((float)(-camera.x), (float)(-camera.y), (float)(-camera.z));
      texturedVertices = SmokeRenderType.textured();

      try {
         drawCameraRelative(minecraft, level, camera, now, partial, matrix);
      } finally {
         if (flatten) {
            modelView.popMatrix();
            RenderSystem.applyModelViewMatrix();
         }
      }
   }

   /** 每一层尾迹的实际绘制；顶点坐标是绝对世界坐标，{@code matrix} 负责减去相机位置。 */
   private static void drawCameraRelative(
      Minecraft minecraft, ClientLevel level, Vec3 camera, double now, float partial, Matrix4f matrix
   ) {
      BufferSource buffers = minecraft.renderBuffers().bufferSource();

      // 烟层：测深度、不写深度。测试让尾迹被地形 / 实体 / Sable 物理体挡住，不写深度让它不自我遮挡、
      // 也不给光影包留一份「尾迹的深度」（Photon 反色的根因）。
      RenderType smokeType = SmokeRenderType.smoke();
      VertexConsumer consumer = buffers.getBuffer(smokeType);

      for (TrailStore.Trail trail : TrailStore.view().values()) {
         if (trail.shadowed()) {
            // the same exhaust is already drawn by another ribbon of this profile
            continue;
         }

         renderTrail(matrix, consumer, trail, camera, now, partial);
      }

      // 音爆锥（0.8.0）：和烟迹同一个批次、同一个 RenderType —— 一样测深度、不写深度，一样被地形挡住。
      SonicCone.render(matrix, consumer, camera, SonicBoom.live(), partial);

      buffers.endBatch(smokeType);

      // 闪光留在不测深度的老层：那颗星画在闪光弹实体自己的位置上，测深度会被实体模型啃掉。
      // 兜底构建时两层是同一个 RenderType，那就一起画。
      RenderType glowType = SmokeRenderType.glow();
      RenderType flareLayer = glowType == smokeType ? smokeType : glowType;
      VertexConsumer flare = buffers.getBuffer(flareLayer);
      renderFlareGlows(matrix, flare, level, camera, now);
      buffers.endBatch(flareLayer);

      // 深度写掩码是我们自己关的，不还给后面的阶段（云、天气、粒子）会连累它们。
      RenderSystem.enableDepthTest();
      RenderSystem.depthMask(true);
   }

   /** Our own orange flicker at the flare body, replacing the fire control mod's sparkle particles. */
   private static void renderFlareGlows(Matrix4f matrix, VertexConsumer consumer, ClientLevel level, Vec3 camera, double now) {
      TrailConfig.FlareGlowSettings glow = TrailConfig.flareGlow();
      if (glow == null || !glow.enabled) {
         return;
      }

      int red = glow.color[0];
      int green = glow.color[1];
      int blue = glow.color[2];
      int base = red << 16 | green << 8 | blue;

      for (Entity entity : level.entitiesForRendering()) {
         if (!isFlare(entity)) {
            continue;
         }

         sparkle(matrix, consumer, entity.position(), camera, now, entity.getId() * 1.7, glow, base);
      }

      // fire control draws "virtual" countermeasures without a real entity, so their flare only exists
      // as a ribbon; put the star at the newest sample of every flare ribbon as well.
      for (TrailStore.Trail trail : TrailStore.view().values()) {
         if (!"flare".equals(trail.settings().name)) {
            continue;
         }

         TrailStore.Sample newest = trail.samples().peekLast();
         if (newest == null) {
            continue;
         }

         sparkle(matrix, consumer, newest.renderPosition(now), camera, now, System.identityHashCode(trail) * 0.37, glow, base);
      }
   }

   private static void sparkle(
      Matrix4f matrix,
      VertexConsumer consumer,
      Vec3 position,
      Vec3 camera,
      double now,
      double seed,
      TrailConfig.FlareGlowSettings glow,
      int base
   ) {
      double flicker = 0.55 + 0.30 * Math.abs(Math.sin(now * 0.85 + seed)) + 0.15 * Math.abs(Math.sin(now * 2.9 + seed * 0.7));
      // a distant flare has to stay a readable star, so the spike length also grows with distance
      double distance = Math.sqrt(camera.distanceToSqr(position));
      double growth = Math.max(1.0, Math.min(glow.distanceScaleMax, 1.0 + distance * glow.distanceScale));
      double size = glow.size * growth * (0.85 + 0.25 * Math.sin(now * 2.2 + seed * 0.4));
      int alpha = (int)Math.round(Math.max(0.0, Math.min(255.0, glow.alpha * flicker)));
      star(matrix, consumer, position, camera, size, base, alpha, glow);
   }

   private static boolean isFlare(Entity entity) {
      ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
      return key != null && key.getPath().contains("countermeasure");
   }

   /** Four pointed sparkle: two crossed rhombi with transparent tips and a bright core. */
   private static void star(
      Matrix4f matrix, VertexConsumer consumer, Vec3 center, Vec3 camera, double size, int color, int alpha, TrailConfig.FlareGlowSettings glow
   ) {
      Vec3 look = camera.subtract(center);
      if (look.lengthSqr() < 1.0E-6 || alpha <= 0) {
         return;
      }

      Vec3 forward = look.normalize();
      // 粒子管线一定有深度测试（旧的光晕层是 NO_DEPTH_TEST）：把星点朝相机挪十几厘米，免得它被闪光弹
      // 自己的模型啃掉半边。0.25 格在几十格的视距上根本看不出来。
      if (uvEnabled) {
         center = center.add(forward.scale(0.25 + size * 0.15));
      }
      Vec3 right = forward.cross(new Vec3(0.0, 1.0, 0.0));
      if (right.lengthSqr() < 1.0E-6) {
         right = forward.cross(new Vec3(1.0, 0.0, 0.0));
      }

      right = right.normalize();
      Vec3 up = right.cross(forward).normalize();
      double length = size * glow.spikeLength;
      double thickness = size * glow.spikeThickness;

      Vec3 leftTip = center.subtract(right.scale(length));
      Vec3 rightTip = center.add(right.scale(length));
      Vec3 upThick = center.add(up.scale(thickness));
      Vec3 downThick = center.subtract(up.scale(thickness));
      quad(matrix, consumer, leftTip, color, 0, upThick, color, alpha, rightTip, color, 0, downThick, color, alpha);

      Vec3 upTip = center.add(up.scale(length));
      Vec3 downTip = center.subtract(up.scale(length));
      Vec3 rightThin = center.add(right.scale(thickness * 0.85));
      Vec3 leftThin = center.subtract(right.scale(thickness * 0.85));
      quad(matrix, consumer, upTip, color, 0, rightThin, color, alpha, downTip, color, 0, leftThin, color, alpha);

      billboard(matrix, consumer, center, camera, size * 0.75, color, Math.min(255, alpha));
   }

   /**
    * A soft round smoke puff: a fan of wedges whose alpha falls from the centre to the rim.
    *
    * <p>A plain billboard quad carries the same alpha in all four corners, so at missile scale it reads as
    * a chip of paper rather than smoke - that is the "made of flat faces" look. Two rings of wedges keep
    * the same visual weight in the middle while the boundary goes to zero, so a plume reads as a column of
    * cotton wool. Six sectors is the smallest count at which the six fold symmetry of the ramp disappears
    * behind the falloff it describes.
    */
   private static void puffBlob(Matrix4f matrix, VertexConsumer consumer, Vec3 center, Vec3 camera, double size, int color, int alpha) {
      Vec3 look = camera.subtract(center);
      if (look.lengthSqr() < 1.0E-6 || alpha <= 0 || size < 1.0E-3) {
         return;
      }

      Vec3 forward = look.normalize();
      Vec3 right = forward.cross(new Vec3(0.0, 1.0, 0.0));
      if (right.lengthSqr() < 1.0E-6) {
         right = forward.cross(new Vec3(1.0, 0.0, 0.0));
      }

      right = right.normalize();
      Vec3 up = right.cross(forward).normalize();

      int ringAlpha = (int)Math.round(alpha * 0.82);
      if (ringAlpha <= 1) {
         return;
      }

      final int sectors = 6;
      final double innerRadius = 0.58;
      double radius = size * 0.5;
      double step = Math.PI * 2.0 / (double)sectors;
      for (int sector = 0; sector < sectors; sector++) {
         double first = sector * step;
         double second = (sector + 1) * step;
         Vec3 dirFirst = right.scale(Math.cos(first)).add(up.scale(Math.sin(first)));
         Vec3 dirSecond = right.scale(Math.cos(second)).add(up.scale(Math.sin(second)));
         Vec3 innerFirst = center.add(dirFirst.scale(radius * innerRadius));
         Vec3 innerSecond = center.add(dirSecond.scale(radius * innerRadius));
         Vec3 rimFirst = center.add(dirFirst.scale(radius));
         Vec3 rimSecond = center.add(dirSecond.scale(radius));

         // solid core: centre -> inner ring
         quad(matrix, consumer, center, color, alpha, innerFirst, color, ringAlpha, innerSecond, color, ringAlpha, center, color, alpha);
         // soft skirt: inner ring -> transparent rim
         quad(matrix, consumer, innerFirst, color, ringAlpha, rimFirst, color, 0, rimSecond, color, 0, innerSecond, color, ringAlpha);
      }
   }

   private static void billboard(Matrix4f matrix, VertexConsumer consumer, Vec3 center, Vec3 camera, double size, int color, int alpha) {
      Vec3 look = camera.subtract(center);
      if (look.lengthSqr() < 1.0E-6 || alpha <= 0) {
         return;
      }

      Vec3 forward = look.normalize();
      Vec3 right = forward.cross(new Vec3(0.0, 1.0, 0.0));
      if (right.lengthSqr() < 1.0E-6) {
         right = forward.cross(new Vec3(1.0, 0.0, 0.0));
      }

      right = right.normalize();
      Vec3 up = right.cross(forward).normalize();
      Vec3 rightOffset = right.scale(size * 0.5);
      Vec3 upOffset = up.scale(size * 0.5);
      Vec3 bottomLeft = center.subtract(rightOffset).subtract(upOffset);
      Vec3 bottomRight = center.add(rightOffset).subtract(upOffset);
      Vec3 topRight = center.add(rightOffset).add(upOffset);
      Vec3 topLeft = center.subtract(rightOffset).add(upOffset);
      quad(matrix, consumer, bottomLeft, color, alpha, bottomRight, color, alpha, topRight, color, alpha, topLeft, color, alpha);
   }

   private static void renderTrail(
      Matrix4f matrix, VertexConsumer consumer, TrailStore.Trail trail, Vec3 camera, double now, float partial
   ) {
      renderTrail(matrix, consumer, trail, camera, now, partial, null);
   }

   /**
    * Renders one layer of a trail: {@code override == null} is the profile itself, otherwise the nested
    * core ribbon drawn from exactly the same samples.
    *
    * <p>Two layers from one sample stream is what "the smooth streak plus the white smoke" needs: the
    * plume may fade out over ten seconds while the core stays a thin, unbroken line inside it, and both
    * follow the same emitter, so they can never drift apart or be counted as two missiles.
    */
   private static void renderTrail(
      Matrix4f matrix, VertexConsumer consumer, TrailStore.Trail trail, Vec3 camera, double now, float partial,
      TrailSettings override
   ) {
      TrailStore.Sample[] samples = trail.samples().toArray(new TrailStore.Sample[0]);
      int count = samples.length;
      if (count < 1) {
         return;
      }

      TrailSettings settings = override != null ? override : trail.settings();
      boolean byLength = settings.extent == TrailSettings.Extent.LENGTH;
      boolean byLengthGradient = settings.gradient == TrailSettings.Gradient.LENGTH;
      double length = Math.max(1.0E-4, trail.maxLength());
      // arc length travelled up to the newest sample, in blocks. Valid for both modes: the per sample
      // cumulative distance is absolute, so "distance behind the emitter" never depends on the clock.
      double totalDistance = samples[count - 1].cumulativeDistance();
      double lifetime = Math.max(1.0, trail.lifetimeTicks());
      double maxDistanceSquared = settings.renderDistance * settings.renderDistance;
      double ramp = Math.max(0.5, settings.rampLength);

      // The whole ribbon ease in is a *time* ramp, so a length graded profile must not use it: the width and
      // density there come from the distance behind the emitter alone.
      double grow = byLengthGradient ? 1.0 : trail.grow(now);

      Vec3[] positions = new Vec3[count];
      Vec3[] tangents = new Vec3[count];
      Vec3[] sides = new Vec3[count];
      double[] parameters = new double[count];
      double[] ages = new double[count];
      double[] widthFactors = new double[count];
      double[] alphaFactors = new double[count];

      for (int index = 0; index < count; index++) {
         positions[index] = samples[index].renderPosition(now);
         ages[index] = Math.max(0.0, now - samples[index].createdAt());
         if (byLengthGradient) {
            // 0 at the emitter, 1 at ramp_length blocks behind it, 1 beyond (smooth clamp, no jump).
            // The exponent shapes the approach: above 1 the first blocks stay a thin faint thread and only
            // what has fallen further behind thickens, so a fresh trail is pulled out thin and grows from
            // the back instead of a fully formed cone appearing at once.
            double behind = Math.max(0.0, totalDistance - samples[index].cumulativeDistance());
            double u = Math.min(1.0, behind / ramp);
            parameters[index] = Math.pow(u, Math.max(0.1, settings.rampExponent));
            // the tail dissolves: density falls while the smoke spreads (width grows), both smooth
            double lifeFraction = ages[index] / lifetime;
            alphaFactors[index] = settings.lifeFade(lifeFraction);
            // taper: 0 at the generation point, 1 once `taper_length` blocks behind it -> pointed start that
            // joins the 40 block gradient without a step
            widthFactors[index] = settings.dissolveWiden(lifeFraction) * settings.taper(behind);
         } else {
            parameters[index] = parameter(settings, samples[index], totalDistance, length, lifetime, now);
            double neck = settings.neck(ages[index]);
            widthFactors[index] = grow * (0.35 + 0.65 * neck);
            alphaFactors[index] = grow * (0.55 + 0.45 * neck);
         }
      }

      // Density may only fade towards the tail. Past ramp_length the length shape is exactly 1, so
      // clamping the factor there clamps the final alpha: no curve combination can make an older sample
      // denser than a newer one, i.e. the smoke can never dissolve and then flash back.
      if (settings.monotoneFade) {
         enforceMonotoneFade(alphaFactors, parameters, count);
      }

      for (int index = 0; index < count; index++) {
         if (index > 0 && samples[index].breakBefore()) {
            tangents[index] = null;
            sides[index] = null;
            continue;
         }

         tangents[index] = tangentAt(samples, positions, index);
         sides[index] = sideFor(tangents[index], positions[index], camera);
      }

      for (int index = 1; index < count; index++) {
         if (samples[index].breakBefore()) {
            continue;
         }

         Vec3 sideA = sides[index - 1];
         Vec3 sideB = sides[index];
         if (sideA == null || sideB == null) {
            continue;
         }

         Vec3 a = positions[index - 1];
         Vec3 b = positions[index];
         double distanceSquared = a.add(b).scale(0.5).distanceToSqr(camera);
         if (distanceSquared > maxDistanceSquared) {
            continue;
         }

         emitResampled(
            matrix,
            consumer,
            trail,
            a,
            b,
            sideA,
            sideB,
            parameters[index - 1],
            parameters[index],
            ages[index - 1],
            ages[index],
            widthFactors[index - 1],
            widthFactors[index],
            alphaFactors[index - 1],
            alphaFactors[index],
            1.0,
            settings.resampleStep
         );

         if (settings.secondaryRibbon && distanceSquared <= MAX_SECONDARY_DISTANCE_SQUARED) {
            Vec3 crossA = crossSide(tangents[index - 1], sideA);
            Vec3 crossB = crossSide(tangents[index], sideB);
            if (crossA != null && crossB != null) {
               // constant alpha: the old per segment random value was the main source of banding
               emitResampled(
                  matrix,
                  consumer,
                  trail,
                  a,
                  b,
                  crossA,
                  crossB,
                  parameters[index - 1],
                  parameters[index],
                  ages[index - 1],
                  ages[index],
                  widthFactors[index - 1],
                  widthFactors[index],
                  alphaFactors[index - 1],
                  alphaFactors[index],
                  settings.secondaryAlpha,
                  settings.resampleStep
               );
            }
         }
      }

      renderHead(matrix, consumer, trail, camera, now, partial, samples, positions, sides, parameters, widthFactors, alphaFactors, count);
      renderPuffs(matrix, consumer, trail, camera, now, samples, positions, sides, parameters, ages, alphaFactors, widthFactors, count, settings);

      if (override == null) {
         TrailSettings core = trail.settings().core();
         if (core != null) {
            // the same samples drawn a second time, thinner and denser: the continuous streak inside the plume
            renderTrail(matrix, consumer, trail, camera, now, partial, core);
         }
      }
   }

   /**
    * Clumpy smoke puffs stuck to the ribbon: each sample spawns a random number of camera facing blobs of
    * random size around the trail line, so the band reads as a volume of smoke instead of a flat strip.
    *
    * <p>Everything is derived from the sample's own hash, so a puff never moves between frames, and its
    * alpha follows the sample's fade, meaning the whole cluster disappears with the configured lifetime.
    */
   private static void renderPuffs(
      Matrix4f matrix,
      VertexConsumer consumer,
      TrailStore.Trail trail,
      Vec3 camera,
      double now,
      TrailStore.Sample[] samples,
      Vec3[] positions,
      Vec3[] sides,
      double[] parameters,
      double[] ages,
      double[] alphaFactors,
      double[] widthFactors,
      int count,
      TrailSettings settings
   ) {
      if (settings.puffDensity <= 0.0) {
         return;
      }

      double maxDistanceSquared = settings.renderDistance * settings.renderDistance;
      for (int index = 0; index < count; index++) {
         if (sides[index] == null) {
            continue;
         }

         Vec3 center = positions[index];
         if (center.distanceToSqr(camera) > maxDistanceSquared) {
            continue;
         }

         int alpha = settings.alpha(parameters[index], ages[index], alphaFactors[index] * trail.alphaScale());
         if (alpha <= 4) {
            continue;
         }

         long seed = Double.doubleToLongBits(samples[index].createdAt()) ^ ((long)samples[index].position().x * 0x9E37_79B9_7F4A_7C15L);
         int puffs = basePuffs(seed, settings.puffDensity);
         if (puffs <= 0) {
            continue;
         }

         int color = trail.solidColor() >= 0 ? trail.solidColor() : settings.color(parameters[index]);
         // a slightly darker tint keeps each blob readable against the ribbon; -1 = same colour
         int puffColor = settings.puffColor >= 0 ? settings.puffColor : color;
         Vec3 side = sides[index];
         // the plume opens up with age: compact right behind the emitter, clouds in the tail. The gradient
         // parameter is 0 at the emitter and 1 once the sample is ramp_length blocks behind it.
         double growth = 1.0 + settings.puffSizeGrowth * parameters[index];
         // a wide ribbon swallows a few absolute blocks of scatter, so optionally spread across its width
         double halfWidth = settings.width(parameters[index]) * widthFactors[index];
         double spread = settings.puffSpread * (1.0 + settings.puffSpreadGrowth * parameters[index])
            + settings.puffWidthFraction * halfWidth;
         double sizeFloor = settings.puffSizeFraction * halfWidth;
         // a two block puff is sub pixel at 800 blocks: grow the far ones so the smoke survives at range
         double distance = Math.sqrt(center.distanceToSqr(camera));
         double rangeScale = 1.0;
         if (settings.puffDistanceScale > 0.0 && distance > settings.puffDistanceMin) {
            rangeScale = Math.min(settings.puffDistanceScaleMax, 1.0 + (distance - settings.puffDistanceMin) * settings.puffDistanceScale);
         }
         for (int puff = 0; puff < puffs; puff++) {
            long puffSeed = mix(seed + puff * 0x9E37_79B9L);
            double alongOffset = unit(puffSeed) * spread - spread * 0.5;
            double lateralOffset = unit(mix(puffSeed)) * spread - spread * 0.5;
            double verticalOffset = unit(mix(puffSeed * 31L)) * spread * 0.7 - spread * 0.35;
            double size = (settings.puffSizeMin + unit(mix(puffSeed * 17L)) * (settings.puffSizeMax - settings.puffSizeMin)) * growth
               + sizeFloor * (0.6 + 0.8 * unit(mix(puffSeed * 53L)));
            size *= rangeScale;
            int puffAlpha = (int)Math.round(alpha * settings.puffAlpha * (0.55 + 0.45 * unit(mix(puffSeed * 7919L))));
            if (puffAlpha <= 3) {
               continue;
            }

            Vec3 at = center
               .add(side.scale(lateralOffset))
               .add(0.0, alongOffset + verticalOffset, 0.0);
            // a wedge fan, not a quad: the rim fades to nothing, so a plume has no square edges
            puffBlob(matrix, consumer, at, camera, size, puffColor, Math.min(255, puffAlpha));
         }
      }
   }

   private static int basePuffs(long seed, double density) {
      double value = unit(seed) * Math.max(0.0, density);
      int whole = (int)Math.floor(density);
      int extra = value < density - whole ? 1 : 0;
      return whole + extra;
   }

   private static long mix(long value) {
      long state = value;
      state ^= state >>> 33;
      state *= 0xFF51_AFD7_ED55_8CCDL;
      state ^= state >>> 33;
      state *= 0xC4CE_B9FE_1A85_EC53L;
      state ^= state >>> 33;
      return state;
   }

   private static double unit(long value) {
      return (double)(mix(value) >>> 11) / (double)(1L << 53);
   }

   /**
    * Draws the piece between the newest sample and the emitter's live position.
    *
    * <p>A projectile entity is taken from its own interpolated position (exactly where it is rendered),
    * a block emitter from its last tick's motion. Either way the ribbon tip is glued to the generator
    * on every frame, which is what removes the flickering, one tick late tip.
    */
   /**
    * Density may only fade towards the tail, never come back.
    *
    * <p>A sample alpha is {@code alphaMax * shape(parameter) * factor}. Past {@code ramp_length} the shape
    * is exactly 1, so clamping the factor is the same as clamping the final alpha: an older sample can
    * never be denser than a newer one whatever mix of curve, drift, scale and lifetime produced it.
    *
    * <p>The head is deliberately excluded: between the emitter and {@code ramp_length} blocks the density
    * rises from {@code head_alpha_fraction} to full, which is what makes a fresh trail a thin thread.
    */
   static void enforceMonotoneFade(double[] alphaFactors, double[] parameters, int count) {
      for (int index = count - 1; index > 0; index--) {
         if (parameters[index - 1] < 1.0) {
            continue;
         }

         alphaFactors[index - 1] = Math.min(alphaFactors[index - 1], alphaFactors[index]);
      }
   }

   private static void renderHead(
      Matrix4f matrix,
      VertexConsumer consumer,
      TrailStore.Trail trail,
      Vec3 camera,
      double now,
      float partial,
      TrailStore.Sample[] samples,
      Vec3[] positions,
      Vec3[] sides,
      double[] parameters,
      double[] widthFactors,
      double[] alphaFactors,
      int count
   ) {
      if (count < 1) {
         return;
      }

      TrailStore.Sample last = samples[count - 1];
      if (last.breakBefore() || sides[count - 1] == null) {
         return;
      }

      Vec3 head = trail.headPosition();
      if (head == null) {
         return;
      }

      // Ticks since the emitter position was captured. The sample time is tick + phase, not the tick
      // boundary: the mod captures the emitter at renderPose(partialTick), so ignoring the phase would put
      // the tip up to a whole tick in front of the generator for the rest of that tick.
      double lateness = now - trail.headTime();
      if (lateness < 0.0) {
         lateness = 0.0;
      }

      double retract = Math.max(0.5, TrailConfig.tipRetractTicks());
      double sinceTick = now - (double)trail.headTick();
      if (sinceTick > 1.0 + retract) {
         return;
      }

      // No sample arrived for this game tick -> the emitter is no longer producing, retract smoothly. In the
      // normal case the sample is taken at the first frame of the tick, so sinceTick stays below 1 and the
      // reach is never damped (which is what keeps the tip glued instead of breathing every tick).
      double decay = 1.0;
      if (!trail.headLive()) {
         decay = 1.0 - smoothstep(0.0, retract, Math.max(0.0, lateness));
      } else if (sinceTick >= 1.0) {
         decay = 1.0 - smoothstep(1.0, 1.0 + retract, sinceTick);
      }

      // frac = how far into the (one tick long) interval between two samples we are; never above 1
      double frac = Math.min(1.0, lateness);

      Vec3 base = positions[count - 1];
      Vec3 tip;
      Entity emitter = trail.emitter();
      if (emitter != null && !emitter.isRemoved()) {
         // exact same interpolation the entity renderer uses, so the tip sits on the projectile
         tip = new Vec3(
            Mth.lerp(partial, emitter.xOld, emitter.getX()),
            Mth.lerp(partial, emitter.yOld, emitter.getY()),
            Mth.lerp(partial, emitter.zOld, emitter.getZ())
         );
      } else {
         Vec3 velocity = trail.headReachVelocity();
         if (velocity == null) {
            return;
         }

         double speed = velocity.length();
         if (speed < 1.0E-4) {
            return;
         }

         // reach = travel implied by the filtered velocity, scaled below 1.0 so the tip always stays at or
         // behind the emitter; when the samples stop, the reach is retracted smoothly instead of popping
         double reach = Math.min(32.0, frac * speed * TrailConfig.tipReachScale() * decay);
         tip = head.add(velocity.normalize().scale(reach));
      }

      double distance = base.distanceTo(tip);
      if (distance < 1.0E-4 || distance > 96.0) {
         return;
      }

      TrailSettings settings = trail.settings();
      if (tip.distanceToSqr(camera) > settings.renderDistance * settings.renderDistance) {
         return;
      }

      double tipAge = Math.min(1.0, lateness);
      boolean byLengthGradient = settings.gradient == TrailSettings.Gradient.LENGTH;
      double tipLife = tipAge / Math.max(1.0, trail.lifetimeTicks());
      // the tip is at distance 0, so its width / density come from the length gradient alone (u = 0 -> the
      // thinnest, faintest end), with the same dissolve / taper factors as the rest of the ribbon. The taper
      // factor at distance 0 is 0, i.e. the ribbon really ends in a point at the generation position.
      double factor = byLengthGradient
         ? settings.dissolveWiden(tipLife) * settings.taper(0.0)
         : 0.35 + 0.65 * settings.neck(tipAge);
      double alphaFactor = byLengthGradient ? settings.lifeFade(tipLife) : 0.55 + 0.45 * settings.neck(tipAge);
      double grow = byLengthGradient ? 1.0 : trail.grow(now);
      emit(
         matrix,
         consumer,
         trail,
         base,
         tip,
         sides[count - 1],
         sides[count - 1],
         parameters[count - 1],
         parameters[count - 1],
         tipAge,
         tipAge,
         grow * factor,
         grow * factor,
         grow * alphaFactor,
         grow * alphaFactor,
         1.0
      );
   }

   private static double smoothstep(double edge0, double edge1, double value) {
      double t = Math.max(0.0, Math.min(1.0, (value - edge0) / Math.max(1.0E-6, edge1 - edge0)));
      return t * t * (3.0 - 2.0 * t);
   }

   /** Smoothed tangent: central difference where possible, one sided at the ends. */
   private static Vec3 tangentAt(TrailStore.Sample[] samples, Vec3[] positions, int index) {
      int count = samples.length;
      boolean hasPrevious = index > 0 && !samples[index].breakBefore();
      boolean hasNext = index + 1 < count && !samples[index + 1].breakBefore();

      if (hasPrevious && hasNext) {
         Vec3 tangent = positions[index + 1].subtract(positions[index - 1]);
         if (tangent.lengthSqr() > 1.0E-8) {
            return tangent.normalize();
         }
      }

      if (hasNext) {
         Vec3 tangent = positions[index + 1].subtract(positions[index]);
         if (tangent.lengthSqr() > 1.0E-8) {
            return tangent.normalize();
         }
      }

      if (hasPrevious) {
         Vec3 tangent = positions[index].subtract(positions[index - 1]);
         if (tangent.lengthSqr() > 1.0E-8) {
            return tangent.normalize();
         }
      }

      return null;
   }

   private static Vec3 sideFor(Vec3 tangent, Vec3 position, Vec3 camera) {
      if (tangent == null) {
         return null;
      }

      Vec3 side = tangent.cross(camera.subtract(position));
      if (side.lengthSqr() < 1.0E-8) {
         side = tangent.cross(new Vec3(0.0, 1.0, 0.0));
      }

      if (side.lengthSqr() < 1.0E-8) {
         side = tangent.cross(new Vec3(1.0, 0.0, 0.0));
      }

      return side.lengthSqr() < 1.0E-8 ? null : side.normalize();
   }

   private static Vec3 crossSide(Vec3 tangent, Vec3 side) {
      if (tangent == null || side == null) {
         return null;
      }

      Vec3 cross = tangent.cross(side);
      return cross.lengthSqr() < 1.0E-8 ? null : cross.normalize();
   }

   /** 0 at the newest sample, 1 at the oldest. */
   private static double parameter(TrailSettings settings, TrailStore.Sample sample, double totalDistance, double length, double lifetime, double now) {
      if (settings.extent == TrailSettings.Extent.LENGTH) {
         return Math.max(0.0, Math.min(1.0, (totalDistance - sample.cumulativeDistance()) / length));
      }

      double age = Math.max(0.0, now - sample.createdAt());
      return Math.max(0.0, Math.min(1.0, age / lifetime));
   }

   /**
    * Emits a segment split into pieces of roughly {@code step} blocks.
    *
    * <p>Even length quads are what stops the surface reading as a chain of bulges: with raw samples
    * the quad length jumps between particles, which the eye picks up as banding along the ribbon.
    */
   private static void emitResampled(
      Matrix4f matrix,
      VertexConsumer consumer,
      TrailStore.Trail trail,
      Vec3 start,
      Vec3 end,
      Vec3 startSide,
      Vec3 endSide,
      double startT,
      double endT,
      double startAge,
      double endAge,
      double startWidthFactor,
      double endWidthFactor,
      double startAlphaFactor,
      double endAlphaFactor,
      double alphaScale,
      double step
   ) {
      double length = start.distanceTo(end);
      int pieces = step > 1.0E-4 ? (int)Math.min(24.0, Math.max(1.0, Math.ceil(length / step))) : 1;
      Vec3 previousPoint = start;
      Vec3 previousSide = startSide;
      double previousT = startT;
      double previousAge = startAge;
      double previousWidth = startWidthFactor;
      double previousAlpha = startAlphaFactor;

      for (int piece = 1; piece <= pieces; piece++) {
         double t = (double)piece / (double)pieces;
         Vec3 point = piece == pieces ? end : start.add(end.subtract(start).scale(t));
         Vec3 side = piece == pieces ? endSide : startSide.add(endSide.subtract(startSide).scale(t)).normalize();
         double parameter = startT + (endT - startT) * t;
         double age = startAge + (endAge - startAge) * t;
         double widthFactor = startWidthFactor + (endWidthFactor - startWidthFactor) * t;
         double alphaFactor = startAlphaFactor + (endAlphaFactor - startAlphaFactor) * t;
         emit(
            matrix,
            consumer,
            trail,
            previousPoint,
            point,
            previousSide,
            side,
            previousT,
            parameter,
            previousAge,
            age,
            previousWidth,
            widthFactor,
            previousAlpha,
            alphaFactor,
            alphaScale
         );
         previousPoint = point;
         previousSide = side;
         previousT = parameter;
         previousAge = age;
         previousWidth = widthFactor;
         previousAlpha = alphaFactor;
      }
   }

   private static void emit(
      Matrix4f matrix,
      VertexConsumer consumer,
      TrailStore.Trail trail,
      Vec3 start,
      Vec3 end,
      Vec3 startSide,
      Vec3 endSide,
      double startT,
      double endT,
      double startAge,
      double endAge,
      double startWidthFactor,
      double endWidthFactor,
      double startAlphaFactor,
      double endAlphaFactor,
      double alphaScale
   ) {
      TrailSettings settings = trail.settings();
      double startWidth = settings.width(startT) * trail.widthScale() * startWidthFactor;
      double endWidth = settings.width(endT) * trail.widthScale() * endWidthFactor;
      Vec3 startOffset = startSide.scale(startWidth);
      Vec3 endOffset = endSide.scale(endWidth);
      Vec3 startLeft = start.subtract(startOffset);
      Vec3 startRight = start.add(startOffset);
      Vec3 endLeft = end.subtract(endOffset);
      Vec3 endRight = end.add(endOffset);
      int startColor = trail.solidColor() >= 0 ? trail.solidColor() : settings.color(startT);
      int endColor = trail.solidColor() >= 0 ? trail.solidColor() : settings.color(endT);
      int startAlpha = settings.alpha(startT, startAge, startAlphaFactor * alphaScale * trail.alphaScale());
      int endAlpha = settings.alpha(endT, endAge, endAlphaFactor * alphaScale * trail.alphaScale());

      // edges are fully transparent, the centre line carries the opacity: that is what makes it soft
      quad(matrix, consumer, startLeft, startColor, 0, start, startColor, startAlpha, end, endColor, endAlpha, endLeft, endColor, 0);
      quad(matrix, consumer, start, startColor, startAlpha, startRight, startColor, 0, endRight, endColor, 0, end, endColor, endAlpha);
   }

   static void quad(
      Matrix4f matrix,
      VertexConsumer consumer,
      Vec3 first,
      int firstColor,
      int firstAlpha,
      Vec3 second,
      int secondColor,
      int secondAlpha,
      Vec3 third,
      int thirdColor,
      int thirdAlpha,
      Vec3 fourth,
      int fourthColor,
      int fourthAlpha
   ) {
      vertex(matrix, consumer, first, firstColor, firstAlpha);
      vertex(matrix, consumer, second, secondColor, secondAlpha);
      vertex(matrix, consumer, third, thirdColor, thirdAlpha);
      vertex(matrix, consumer, fourth, fourthColor, fourthAlpha);
   }

   /**
    * 同 {@link #quad}，但四个角直接用 double 坐标。
    *
    * <p>音爆云（{@link SonicCone}）逐顶点带噪声抖动，每帧要写几万个点；走 {@link Vec3} 的话
    * 每个点都得 new 一个对象，一秒就是几十万垃圾对象。这里只是把同一段顶点写入展开成 double 入参。
    */
   static void quad(
      Matrix4f matrix,
      VertexConsumer consumer,
      double x0,
      double y0,
      double z0,
      int color0,
      int alpha0,
      double x1,
      double y1,
      double z1,
      int color1,
      int alpha1,
      double x2,
      double y2,
      double z2,
      int color2,
      int alpha2,
      double x3,
      double y3,
      double z3,
      int color3,
      int alpha3
   ) {
      vertex(matrix, consumer, x0, y0, z0, color0, alpha0);
      vertex(matrix, consumer, x1, y1, z1, color1, alpha1);
      vertex(matrix, consumer, x2, y2, z2, color2, alpha2);
      vertex(matrix, consumer, x3, y3, z3, color3, alpha3);
   }

   private static void vertex(Matrix4f matrix, VertexConsumer consumer, Vec3 position, int color, int alpha) {
      vertex(matrix, consumer, position.x, position.y, position.z, color, alpha);
   }

   private static void vertex(Matrix4f matrix, VertexConsumer consumer, double x, double y, double z, int color, int alpha) {
      VertexConsumer vertex = consumer.addVertex(matrix, (float)x, (float)y, (float)z);
      frameVertices++;
      vertex.setColor(color >> 16 & 0xFF, color >> 8 & 0xFF, color & 0xFF, alpha);
      if (uvEnabled) {
         vertex.setUv(TrailParticles.centerU(), TrailParticles.centerV()).setLight(currentLight);
      } else if (texturedVertices) {
         // 0.16.0：POSITION_TEX_COLOR 每个顶点都要 UV0。贴图是 16x16 的纯白块，所有顶点采同一个点，
         // 乘出来等于 1 —— alpha 依旧来自顶点色，观感和 0.14.x 的自绘层完全一致。
         vertex.setUv(0.5F, 0.5F);
      }
   }

   /** 自定义 RenderType 建成功了吗：没成功时顶点格式是 {@code POSITION_COLOR}，不能写 UV。 */
   private static boolean texturedVertices;

   // ------------------------------------------------------------ 粒子管线（0.15.0）

   /** 本帧用的 lightmap；粒子管线会把 {@link net.minecraft.client.renderer.LightTexture} 的值写进顶点。 */
   private static int currentLight = LightTexture.FULL_BRIGHT;
   /** 粒子管线里顶点要带 UV + lightmap；旧的自绘 RenderType 是 {@code POSITION_COLOR}，写了会抛异常。 */
   private static boolean uvEnabled;

   static void setLight(int light) {
      currentLight = light;
   }

   /** 走粒子管线吗：配置开着、精灵图已经就绪、且这条路径没有在运行时抛过异常。 */
   static boolean renderThroughParticles() {
      return !particlesBroken && TrailConfig.renderViaParticles() && TrailParticles.ready();
   }

   /** 粒子管线抛过一次就整层退回自绘路径：宁可「光影下不好看」，也不能整层尾迹消失。 */
   private static boolean particlesBroken;
   /** 本帧写出的顶点数：粒子管线如果一直是 0，说明这条路根本没画东西，得自动退回。 */
   private static int frameVertices;
   private static int emptyFrames;
   private static int particleFrames;

   /**
    * 每客户端 tick 往 {@code ParticleEngine} 塞一个 {@link TrailBatchParticle}：它活一 tick，画整层尾迹。
    *
    * <p>为什么不在渲染事件里塞：{@code ParticleEngine.render} 正在遍历粒子队列时改队列是未定义行为。
    * tick 末尾塞进去、下一个 tick 的 {@code ParticleEngine.tick} 里它自己 {@code remove()}，于是任何
    * 时刻都只有一个，且每帧都按当前 {@code partialTick} 重算 —— 这就是三家模组都用过的写法。
    */
   public static void pumpBatchParticle() {
      if (!renderThroughParticles()) {
         return;
      }

      Minecraft minecraft = Minecraft.getInstance();
      ClientLevel level = minecraft == null ? null : minecraft.level;
      if (level == null) {
         return;
      }

      if (TrailStore.view().isEmpty() && !SonicCone.hasAny() && !flareGlowEnabled()) {
         return;
      }

      minecraft.particleEngine.add(new TrailBatchParticle(level));
   }

   private static boolean flareGlowEnabled() {
      TrailConfig.FlareGlowSettings glow = TrailConfig.flareGlow();
      return glow != null && glow.enabled;
   }

   /** 世界坐标处的 lightmap（拿不到就全亮，绝不因为光照查询出错而丢整层尾迹）。 */
   static int lightAt(ClientLevel level, Vec3 position) {
      if (level == null || position == null) {
         return LightTexture.FULL_BRIGHT;
      }

      try {
         return LevelRenderer.getLightColor(level, BlockPos.containing(position));
      } catch (Throwable ignored) {
         return LightTexture.FULL_BRIGHT;
      }
   }

   /** 粒子管线里的唯一绘制入口（{@link TrailBatchParticle#render} 调它）。 */
   static void renderAsParticle(VertexConsumer consumer, Camera camera, float partial) {
      Minecraft minecraft = Minecraft.getInstance();
      ClientLevel level = minecraft == null ? null : minecraft.level;
      if (level == null) {
         return;
      }

      Vec3 cameraPos = camera.getPosition();
      // 粒子渲染时 ModelViewMat 已经是「相机旋转」，顶点必须是相机相对坐标 —— 和原版粒子一模一样。
      Matrix4f matrix = new Matrix4f().translation((float)(-cameraPos.x), (float)(-cameraPos.y), (float)(-cameraPos.z));
      double now = (double)level.getGameTime() + (double)partial;
      frameVertices = 0;
      boolean previous = uvEnabled;
      uvEnabled = true;
      try {
         for (TrailStore.Trail trail : TrailStore.view().values()) {
            if (trail.shadowed()) {
               continue;
            }

            TrailStore.Sample head = trail.samples().peekLast();
            setLight(head == null ? LightTexture.FULL_BRIGHT : lightAt(level, head.renderPosition(now)));
            renderTrail(matrix, consumer, trail, cameraPos, now, partial);
         }

         // 音爆云很大，光取相机位置的足够（云在天上，天光主导）
         setLight(lightAt(level, cameraPos));
         SonicCone.render(matrix, consumer, cameraPos, SonicBoom.live(), partial);

         setLight(lightAt(level, cameraPos));
         renderFlareGlows(matrix, consumer, level, cameraPos, now);
         if (frameVertices == 0 && (!TrailStore.view().isEmpty() || SonicCone.hasAny())) {
            if (++emptyFrames == 60) {
               particlesBroken = true;
               TrailRework.LOGGER.warn("[trail_rework] particle trail path drew nothing for 60 frames, using the self drawn layer");
            }
         } else if (frameVertices > 0) {
            emptyFrames = 0;
         }
      } finally {
         uvEnabled = previous;
         currentLight = LightTexture.FULL_BRIGHT;
      }
   }
}
