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
   /** 0.20.7: safety cap for the blobs one segment may get (see {@link #puffCount}). */
   private static final int MAX_PUFFS_PER_SEGMENT = 48;
   /** 0.21.3: safety cap for the arc grid of one plume (see {@link #renderPuffStations}). */
   private static final int MAX_PUFF_STATIONS = 4096;
   /** 0.21.3: 上一帧弧长布点的覆盖范围（诊断 / 无头测试用，每帧只写几个 double）。 */
   static int lastStations;
   static double lastStationFrom = Double.NaN;
   static double lastStationTo = Double.NaN;
   static double lastStationHead = Double.NaN;
   static double lastStationTail = Double.NaN;
   /** 0.21.3: 上一帧真正画出来的弧长（顺序 = 从尖头往尾巴）；无头测试用它验证「只增不减、从不改位置」。 */
   static final double[] lastArcs = new double[MAX_PUFF_STATIONS];
   static int lastArcCount;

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
      // as a ribbon; put the star at the newest sample of every flare ribbon that owns an identity. The
      // identity-less fallback ribbons are one short ribbon per sample, and a star on each of them would
      // be a field of stars, so they are skipped on purpose.
      for (TrailStore.Trail trail : TrailStore.view().values()) {
         if (!"flare".equals(trail.settings().name) || !trail.identity()) {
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
   /**
    * A soft smoke puff: a fan of wedges whose alpha falls from the centre to the rim.
    *
    * <p>A plain billboard quad carries the same alpha in all four corners, so at missile scale it reads as
    * a chip of paper rather than smoke - that is the "made of flat faces" look. Two rings of wedges keep
    * the same visual weight in the middle while the boundary goes to zero, so a plume reads as a column of
    * cotton wool. Six sectors is the smallest count at which the six fold symmetry of the ramp disappears
    * behind the falloff it describes.
    *
    * <p>0.20.8: {@code shape} (profiles.*.puff_shape, 0 = off) breaks that regularity for every blob: the fan is
    * rotated, squashed on two independent billboard axes, the inner ring ratio moves, and every vertex is pushed
    * around a little in angle and radius. All of it comes from {@code shapeSeed}, so one blob keeps its own
    * silhouette on every frame of its life while no two blobs look alike. At 0 the rotation, both squash factors
    * and every vertex offset collapse back to the old regular hexagon, bit for bit.
    */
   private static void puffBlob(
      Matrix4f matrix,
      VertexConsumer consumer,
      double x,
      double y,
      double z,
      Vec3 camera,
      double size,
      int color,
      int alpha,
      long shapeSeed,
      double shape
   ) {
      double lx = camera.x - x;
      double ly = camera.y - y;
      double lz = camera.z - z;
      double lookSquared = lx * lx + ly * ly + lz * lz;
      if (lookSquared < 1.0E-6 || alpha <= 0 || size < 1.0E-3) {
         return;
      }

      double inverse = 1.0 / Math.sqrt(lookSquared);
      double fx = lx * inverse;
      double fy = ly * inverse;
      double fz = lz * inverse;
      // right = forward x (0,1,0); a vertical look direction falls back to forward x (1,0,0)
      double rx = -fz;
      double ry = 0.0;
      double rz = fx;
      double rightLength = Math.sqrt(rx * rx + rz * rz);
      if (rightLength < 1.0E-3) {
         rx = 0.0;
         ry = fz;
         rz = -fy;
         rightLength = Math.sqrt(ry * ry + rz * rz);
         if (rightLength < 1.0E-3) {
            return;
         }
      }

      rx /= rightLength;
      ry /= rightLength;
      rz /= rightLength;
      // up = right x forward
      double ux = ry * fz - rz * fy;
      double uy = rz * fx - rx * fz;
      double uz = rx * fy - ry * fx;
      double upLength = Math.sqrt(ux * ux + uy * uy + uz * uz);
      if (upLength < 1.0E-3) {
         return;
      }

      ux /= upLength;
      uy /= upLength;
      uz /= upLength;

      int ringAlpha = (int)Math.round(alpha * 0.82);
      if (ringAlpha <= 1) {
         return;
      }

      final int sectors = 6;
      double radius = size * 0.5;
      double rotation = 0.0;
      double squashX = 1.0;
      double squashY = 1.0;
      double innerRatio = 0.58;
      if (shape > 0.0) {
         rotation = shape * Math.PI * 2.0 * unit(shapeSeed * 7L);
         squashX = 1.0 + shape * (0.34 * unit(shapeSeed * 11L) - 0.12);
         squashY = 1.0 + shape * (0.34 * unit(shapeSeed * 13L) - 0.12);
         innerRatio = 0.58 + shape * (0.20 * unit(shapeSeed * 17L) - 0.10);
      }

      for (int sector = 0; sector < sectors; sector++) {
         // per VERTEX values, shared by the two sectors that meet there, so the silhouette stays closed
         double angleFirst = puffVertexAngle(shapeSeed, sector, sectors, rotation, shape);
         double angleSecond = puffVertexAngle(shapeSeed, sector + 1, sectors, rotation, shape);
         double rimFirst = radius * puffVertexRadius(shapeSeed, sector, shape);
         double rimSecond = radius * puffVertexRadius(shapeSeed, sector + 1, shape);
         double innerFirst = rimFirst * innerRatio;
         double innerSecond = rimSecond * innerRatio;
         double cosFirst = Math.cos(angleFirst) * squashX;
         double sinFirst = Math.sin(angleFirst) * squashY;
         double cosSecond = Math.cos(angleSecond) * squashX;
         double sinSecond = Math.sin(angleSecond) * squashY;
         // direction on the billboard: right * cos + up * sin
         double dirFirstX = rx * cosFirst + ux * sinFirst;
         double dirFirstY = ry * cosFirst + uy * sinFirst;
         double dirFirstZ = rz * cosFirst + uz * sinFirst;
         double dirSecondX = rx * cosSecond + ux * sinSecond;
         double dirSecondY = ry * cosSecond + uy * sinSecond;
         double dirSecondZ = rz * cosSecond + uz * sinSecond;

         // solid core: centre -> inner ring
         quad(
            matrix,
            consumer,
            x,
            y,
            z,
            color,
            alpha,
            x + dirFirstX * innerFirst,
            y + dirFirstY * innerFirst,
            z + dirFirstZ * innerFirst,
            color,
            ringAlpha,
            x + dirSecondX * innerSecond,
            y + dirSecondY * innerSecond,
            z + dirSecondZ * innerSecond,
            color,
            ringAlpha,
            x,
            y,
            z,
            color,
            alpha
         );
         // soft skirt: inner ring -> transparent rim
         quad(
            matrix,
            consumer,
            x + dirFirstX * innerFirst,
            y + dirFirstY * innerFirst,
            z + dirFirstZ * innerFirst,
            color,
            ringAlpha,
            x + dirFirstX * rimFirst,
            y + dirFirstY * rimFirst,
            z + dirFirstZ * rimFirst,
            color,
            0,
            x + dirSecondX * rimSecond,
            y + dirSecondY * rimSecond,
            z + dirSecondZ * rimSecond,
            color,
            0,
            x + dirSecondX * innerSecond,
            y + dirSecondY * innerSecond,
            z + dirSecondZ * innerSecond,
            color,
            ringAlpha
         );
      }
   }

   /** 0.20.8: angle of one vertex of a puff fan (random rotation plus a per vertex jitter when shape > 0). */
   private static double puffVertexAngle(long seed, int vertex, int sectors, double rotation, double shape) {
      double step = Math.PI * 2.0 / (double)sectors;
      double jitter = shape <= 0.0 ? 0.0 : (unit(seed * 0x9E37_79B1L + vertex * 0xC2B2_AE35L) - 0.5) * step * 0.70 * shape;
      return vertex * step + rotation + jitter;
   }

   /** 0.20.8: radius multiplier of one vertex of a puff fan (exactly 1.0 when shape is 0). */
   private static double puffVertexRadius(long seed, int vertex, double shape) {
      return shape <= 0.0 ? 1.0 : 1.0 + shape * (0.60 * unit(seed * 0x85EB_CA6BL + vertex * 0x27D4_EB2DL) - 0.30);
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
      double lifetime = Math.max(1.0, trail.lifetimeTicks());
      double maxDistanceSquared = settings.renderDistance * settings.renderDistance;
      double ramp = Math.max(0.5, settings.rampLength);

      // The whole ribbon ease in is a *time* ramp, so a length graded profile must not use it: the width and
      // density there come from the distance behind the emitter alone.
      double grow = byLengthGradient ? 1.0 : trail.grow(now);

      // one extra slot (the live tip) is used by the puff field, see the "sub tick sample" block below
      int slots = count + 1;
      Vec3[] positions = new Vec3[slots];
      Vec3[] tangents = new Vec3[slots];
      Vec3[] sides = new Vec3[slots];
      // 0.20.5: camera facing side of every puff (see the puff placement below)
      double[] puffSides = new double[slots * 3];
      double[] parameters = new double[slots];
      double[] ages = new double[slots];
      double[] widthFactors = new double[slots];
      double[] alphaFactors = new double[slots];
      // 0.20.2: per ribbon salt for the width lumpiness (ribbon_wobble). Exactly 1.0 for profiles that keep it
      // at 0, so the smooth aero / missile / flare ribbons are bit for bit what they were.
      long lumpSalt = trail.key();

      for (int index = 0; index < count; index++) {
         positions[index] = samples[index].renderPosition(now);
      }

      // 0.21.0: rendering LOD by distance. A one block blob is subpixel a few hundred blocks out, so past
      // puff_lod_start the blobs are spaced further apart (and drawn correspondingly bigger, so coverage is
      // unchanged) and the ribbon resamples in longer pieces. Inside puff_lod_start lod is exactly 1, i.e. the
      // near field is bit for bit what it was before this change.
      Vec3 tailPoint = positions[count - 1];
      double cameraDistance = Math.sqrt(tailPoint.distanceToSqr(camera));
      double lod = lodFactor(settings, cameraDistance);
      double resampleStep = settings.resampleStep * lod;

      // 0.21.6: tangents / sides only need the positions, so they are built before the gradients — the live
      // head needs the newest side, and the gradients need the live head's arc (see just below).
      for (int index = 0; index < count; index++) {
         if (index > 0 && samples[index].breakBefore()) {
            tangents[index] = null;
            sides[index] = null;
            continue;
         }

         tangents[index] = tangentAt(samples, positions, index);
         sides[index] = sideFor(tangents[index], positions[index], camera);
         // 0.20.5: keep the camera facing side of the puff offset here, as doubles: the puff loop must not
         // build Vec3 objects for six hundred blobs every frame (that was costing more than the drawing)
         storePuffSide(puffSides, index, tangents[index], positions[index], camera);
      }

      Live live = computeLive(trail, camera, now, partial, samples, positions, sides, count, settings, lifetime);

      // 0.21.6: "blocks behind the emitter" is measured from the *live* head, not from the newest sample.
      // On a lagged (aero / smoker) trail the newest sample is one tick of travel behind the head, so using it
      // as the zero point shifted the whole width / transparency / puff size ramp back by one tick of travel
      // and — worse — let that shift jump back to zero every time a sample arrived, twenty times a second.
      double totalDistance = live != null && trail.lagged() ? live.arc : samples[count - 1].cumulativeDistance();

      for (int index = 0; index < count; index++) {
         ages[index] = Math.max(0.0, now - samples[index].createdAt());
         if (byLengthGradient) {
            // 0 at the emitter, 1 at ramp_length blocks behind it, 1 beyond (smooth clamp, no jump).
            // The exponent shapes the approach: above 1 the first blocks stay a thin faint thread and only
            // what has fallen further behind thickens, so a fresh trail is pulled out thin and grows from
            // the back instead of a fully formed cone appearing at once.
            double behind = Math.max(0.0, totalDistance - samples[index].cumulativeDistance());
            double u;
            if (settings.rampTicks > 0.0) {
               // 0.20.4: the ramp runs on the sample's own AGE, so the plume widens with time instead of with
               // how far the emitter has dragged it behind itself. A sample is thin when it was just emitted
               // and reaches full width ramp_ticks later, wherever it happens to be.
               u = Math.min(1.0, ages[index] / settings.rampTicks);
            } else {
               u = Math.min(1.0, behind / ramp);
            }

            parameters[index] = Math.pow(u, Math.max(0.1, settings.rampExponent));
            // the tail dissolves: density falls while the smoke spreads (width grows), both smooth
            double lifeFraction = ages[index] / lifetime;
            alphaFactors[index] = settings.lifeFade(lifeFraction);
            // taper: 0 at the generation point, 1 once `taper_length` blocks behind it -> pointed start that
            // joins the 40 block gradient without a step
            widthFactors[index] = settings.dissolveWiden(lifeFraction)
               * settings.taper(behind)
               * settings.ribbonLump(samples[index].createdAt(), lumpSalt);
         } else {
            parameters[index] = parameter(settings, samples[index], totalDistance, length, lifetime, now);
            double neck = settings.neck(ages[index]);
            // 0.20.0: a *time* graded plume also spreads while it dissolves (that is what the flare tail
            // needs). dissolve_spread = 0 keeps this an exact 1.0, so every other profile stays identical.
            widthFactors[index] = grow
               * (0.35 + 0.65 * neck)
               * settings.dissolveWiden(ages[index] / lifetime)
               * settings.ribbonLump(samples[index].createdAt(), lumpSalt);
            alphaFactors[index] = grow * (0.55 + 0.45 * neck);
         }
      }

      // Density may only fade towards the tail. Past ramp_length the length shape is exactly 1, so
      // clamping the factor there clamps the final alpha: no curve combination can make an older sample
      // denser than a newer one, i.e. the smoke can never dissolve and then flash back.
      if (settings.monotoneFade) {
         enforceMonotoneFade(alphaFactors, parameters, count);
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

         // 0.21.0: a fully faded tail still costs vertices for something the eye cannot see; the puffs already
         // skip below alpha 4, the ribbon did not
         int alphaA = settings.alpha(parameters[index - 1], ages[index - 1], alphaFactors[index - 1] * trail.alphaScale());
         if (alphaA <= 4) {
            int alphaB = settings.alpha(parameters[index], ages[index], alphaFactors[index] * trail.alphaScale());
            if (alphaB <= 4) {
               continue;
            }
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
            resampleStep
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
                  resampleStep
               );
            }
         }
      }

      // 0.20.7: the live tip is a *sub tick* sample. The newest sample only arrives once per game tick, so at
      // flying speed the smoke field used to end up to a full tick of travel behind the aircraft and a whole
      // band of new blobs appeared at once, twenty times a second - that is the "refreshes in steps" look.
      // Everything below works on count + 1 slots: slot `count` is the interpolated head, filled a few lines
      // further down and used by the puffs only (the ribbon has its own head segment, renderHead).
      // Only profiles that ask for a distance based puff layout take part (puff_step / puff_fade_blocks), so the
      // missile and flare clouds keep exactly the field they had before this round.
      int total = count;
      double headDistance = samples[count - 1].cumulativeDistance();
      if (live != null && (settings.puffStep > 0.0 || settings.puffFadeBlocks > 0.0)) {
         Vec3 previous = positions[count - 1];
         Vec3 tangent = live.tip.subtract(previous);
         tangent = tangent.lengthSqr() > 1.0E-8 ? tangent.normalize() : tangents[count - 1];
         positions[count] = live.tip;
         ages[count] = live.age;
         parameters[count] = live.parameter;
         widthFactors[count] = live.widthFactor;
         alphaFactors[count] = live.alphaFactor;
         tangents[count] = tangent;
         sides[count] = sideFor(tangent, live.tip, camera);
         storePuffSide(puffSides, count, tangent, live.tip, camera);
         headDistance = live.arc;
         total = count + 1;
      }

      double[] behind = new double[total];
      for (int index = 0; index < count; index++) {
         behind[index] = Math.max(0.0, headDistance - samples[index].cumulativeDistance());
      }

      if (total > count) {
         behind[count] = 0.0;
      }

      renderHead(matrix, consumer, trail, positions, sides, parameters, widthFactors, alphaFactors, count, live);
      // the puff loop reads a Sample (own hash seed, break flag), so the live tip gets a synthetic one
      TrailStore.Sample liveSample = live == null
         ? null
         : new TrailStore.Sample(live.tip, Vec3.ZERO, trail.headTime(), false, headDistance);
      renderPuffs(
         matrix, consumer, trail, camera, samples, liveSample, positions, puffSides, parameters, ages, alphaFactors, widthFactors, behind, count, total, headDistance, live, lod, settings
      );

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
    *
    * <p>0.20.5: the group of one sample is spread along the segment that sample closes, and each puff gets the
    * age that belongs to its own spot. Before that all puffs of a sample sat on the sample point, so at flying
    * speed the cloud was a row of clusters one tick of travel apart with nothing in between, and a fresh
    * cluster popped in at full size twenty times a second - a slideshow. Now the puffs tile the trail
    * continuously, and {@link TrailSettings#puffFade} fades each one in and out over a few ticks.
    */
   private static void renderPuffs(
      Matrix4f matrix,
      VertexConsumer consumer,
      TrailStore.Trail trail,
      Vec3 camera,
      TrailStore.Sample[] samples,
      TrailStore.Sample live,
      Vec3[] positions,
      double[] puffSides,
      double[] parameters,
      double[] ages,
      double[] alphaFactors,
      double[] widthFactors,
      double[] behind,
      int count,
      int total,
      double headDistance,
      Live liveTip,
      double lod,
      TrailSettings settings
   ) {
      if (settings.puffDensity <= 0.0 && settings.puffStep <= 0.0) {
         return;
      }

      double lifetime = Math.max(1.0, trail.lifetimeTicks());
      double maxDistanceSquared = settings.renderDistance * settings.renderDistance;
      // 0.21.3: 有 puff_step 的 profile（拉烟器）走「按弧长布点」这条路 —— 每颗团子钉在**世界**上固定的一处，
      // 只随年龄/距离淡入淡出。原来那套是按每个采样段铺一层，段长每 tick 变一次、种子还带进尖端的世界坐标，
      // 于是尖头那一带每帧都在重新洗牌，跨 tick 还会整段换一套 —— 看起来就是 tick 级的闪动。
      if (settings.puffStep > 0.0) {
         renderPuffStations(
            matrix,
            consumer,
            trail,
            camera,
            samples,
            positions,
            parameters,
            ages,
            alphaFactors,
            widthFactors,
            count,
            headDistance,
            liveTip,
            lod,
            settings,
            lifetime,
            maxDistanceSquared
         );
         return;
      }

      for (int index = 0; index < total; index++) {
         if (!hasPuffSide(puffSides, index)) {
            continue;
         }

         // slot `count` is the live tip (see renderTrail), every other slot is a real sample
         TrailStore.Sample sample = index < count ? samples[index] : live;

         Vec3 center = positions[index];
         if (center.distanceToSqr(camera) > maxDistanceSquared) {
            continue;
         }

         int alpha = settings.alpha(parameters[index], ages[index], alphaFactors[index] * trail.alphaScale());
         if (alpha <= 4) {
            continue;
         }

         long seed = Double.doubleToLongBits(sample.createdAt()) ^ ((long)sample.position().x * 0x9E37_79B9_7F4A_7C15L);
         // the segment this sample closes: the oldest sample (or a break) has no predecessor, then the whole
         // group stays on the sample point as before
         boolean linked = index > 0 && !sample.breakBefore() && hasPuffSide(puffSides, index - 1);
         double segment = linked ? center.distanceTo(positions[index - 1]) : 0.0;
         int puffs = puffCount(settings, seed, segment, lod);
         if (puffs <= 0) {
            continue;
         }

         // 0.20.0: low frequency lumpiness — a whole group of neighbouring blobs reads big or small, which is
         // what makes the silhouette uneven instead of a smooth tube with per-puff white noise on it
         double clump = 1.0 + settings.puffClump * (2.0 * unit(mix(seed * 0x27D4_EB2DL)) - 1.0);
         // a two block puff is sub pixel at 800 blocks: grow the far ones so the smoke survives at range
         double distance = Math.sqrt(center.distanceToSqr(camera));
         double rangeScale = 1.0;
         if (settings.puffDistanceScale > 0.0 && distance > settings.puffDistanceMin) {
            rangeScale = Math.min(settings.puffDistanceScaleMax, 1.0 + (distance - settings.puffDistanceMin) * settings.puffDistanceScale);
         }

         double fromX = linked ? positions[index - 1].x : center.x;
         double fromY = linked ? positions[index - 1].y : center.y;
         double fromZ = linked ? positions[index - 1].z : center.z;
         double fromAge = linked ? ages[index - 1] : ages[index];
         double fromParameter = linked ? parameters[index - 1] : parameters[index];
         double fromWidth = linked ? widthFactors[index - 1] : widthFactors[index];
         double fromAlphaFactor = linked ? alphaFactors[index - 1] : alphaFactors[index];
         // 0.20.7: where this segment sits relative to the live tip, in blocks (0 at the tip). The birth fade
         // of a blob can be driven by this distance instead of the clock, see TrailSettings.puffFade
         double fromBehind = index > 0 ? behind[index - 1] : behind[index];
         double sideX = puffSides[index * 3];
         double sideY = puffSides[index * 3 + 1];
         double sideZ = puffSides[index * 3 + 2];

         for (int puff = 0; puff < puffs; puff++) {
            long puffSeed = mix(seed + puff * 0x9E37_79B9L);
            // where along the segment this blob belongs: the group tiles it, so consecutive samples fill the
            // gaps between each other instead of stacking on their own point
            double along = (puff + 0.5) / puffs + (unit(puffSeed) - 0.5) * (0.6 / puffs);
            along = Math.max(0.0, Math.min(1.0, along));
            double puffAge = fromAge + (ages[index] - fromAge) * along;
            double parameter = fromParameter + (parameters[index] - fromParameter) * along;
            double widthFactor = fromWidth + (widthFactors[index] - fromWidth) * along;
            double alphaFactor = fromAlphaFactor + (alphaFactors[index] - fromAlphaFactor) * along;
            double lifeFraction = Math.max(0.0, Math.min(1.0, puffAge / lifetime));

            int color = trail.solidColor() >= 0 ? trail.solidColor() : settings.color(parameter);
            // a slightly darker tint keeps each blob readable against the ribbon; -1 = same colour
            int puffColor = settings.puffColor >= 0 ? settings.puffColor : color;
            // 0.20.0: the tail also drifts in colour while it dissolves (only when dissolve_mix > 0)
            puffColor = settings.dissolveTint(puffColor, lifeFraction);
            // 0.20.1: same dimming as the ribbon (1.0 = untouched, so only the aero profile changes)
            puffColor = settings.dim(puffColor);
            // the plume opens up with age: fresh samples stay compact, old ones are clouds
            double growth = 1.0 + settings.puffSizeGrowth * parameter;
            // 0.20.0: puffs swell while they dissolve (puff_dissolve_growth 2.0 = up to 3x at the very end)
            growth *= settings.puffDissolveWiden(lifeFraction);
            double halfWidth = settings.width(parameter) * widthFactor;
            double spread = settings.puffSpread * (1.0 + settings.puffSpreadGrowth * parameter)
               + settings.puffWidthFraction * halfWidth;
            double sizeFloor = settings.puffSizeFraction * halfWidth;
            double alongOffset = unit(mix(puffSeed * 11L)) * spread - spread * 0.5;
            double lateralOffset = unit(mix(puffSeed)) * spread - spread * 0.5;
            double verticalOffset = unit(mix(puffSeed * 31L)) * spread * 0.7 - spread * 0.35;
            double jitter = 1.0 + settings.puffSizeJitter * (2.0 * unit(mix(puffSeed * 0x9E37_79B1L)) - 1.0);
            // 0.20.5: the envelope also grows the blob in, so it cannot appear as a finished disc
            // 0.20.7: and the fade in can be measured in blocks behind the tip (puff_fade_blocks), which is what
            // keeps the smoke right behind the emitter at any speed instead of a few ticks of travel behind it
            double behindAt = fromBehind + (behind[index] - fromBehind) * along;
            double fade = settings.puffFade(puffAge, lifetime, behindAt);
            if (fade <= 0.0) {
               continue;
            }

            double size = ((settings.puffSizeMin + unit(mix(puffSeed * 17L)) * (settings.puffSizeMax - settings.puffSizeMin)) * growth
               + sizeFloor * (0.6 + 0.8 * unit(mix(puffSeed * 53L)))) * clump * jitter;
            // 0.21.0: at range a blob is drawn bigger while there are fewer of them, so coverage is preserved
            int puffAlpha = (int)Math.round(settings.alpha(parameter, puffAge, alphaFactor * trail.alphaScale())
               * settings.puffAlpha * (0.55 + 0.45 * unit(mix(puffSeed * 7919L))) * fade);
            if (puffAlpha <= 3) {
               continue;
            }

            // a wedge fan, not a quad: the rim fades to nothing, so a plume has no square edges
            // 0.20.8: the fan itself is deformed per blob (puff_shape), seeded so it never jitters between frames
            puffBlob(
               matrix,
               consumer,
               fromX + (center.x - fromX) * along + sideX * lateralOffset,
               fromY + (center.y - fromY) * along + sideY * lateralOffset + alongOffset + verticalOffset,
               fromZ + (center.z - fromZ) * along + sideZ * lateralOffset,
               camera,
               size,
               puffColor,
               Math.min(255, puffAlpha),
               puffSeed,
               settings.puffShape
            );
         }
      }
   }

   /**
    * 0.21.3: the puff field of a distance stepped profile ({@code puff_step} &gt; 0), laid out on a FIXED arc grid.
    *
    * <p>Why not per sample segments (0.20.5 .. 0.21.2 did that): a segment's length is only known once its sample
    * arrives, the blob count is {@code round(length / step)}, and the blobs are spread by {@code (index + 0.5) /
    * count}. So every new sample re-laid out that whole group, and the live head band - whose length grows from
    * zero to one tick of travel - re-shuffled its blobs on every single frame (its hash seed even carried the
    * moving tip position). At 17 blocks per tick that reads as a boiling head that blinks once per tick, and no
    * amount of tip smoothing can hide it.
    *
    * <p>Now a blob belongs to station {@code k} at arc {@code (k + 0.5) * puff_step} from the start of the ribbon:
    * its position, shape seed, size, offsets and lumpiness never change for the life of the ribbon - only its
    * distance behind the live tip does, i.e. only its fade. Stations appear at the head already faded out, and a
    * tick boundary does not move a single existing station: the cloud is static, the trail grows through it.
    *
    * <p>Distance LOD thins the grid by SKIPPING stations (every 2nd / 3rd ...) instead of moving them, so the
    * survivors stay exactly where they are; the size gets the same {@code 1 + (n-1) * 0.35} boost the segment
    * path used for range blobs, which keeps the coverage.
    */
   private static void renderPuffStations(
      Matrix4f matrix,
      VertexConsumer consumer,
      TrailStore.Trail trail,
      Vec3 camera,
      TrailStore.Sample[] samples,
      Vec3[] positions,
      double[] parameters,
      double[] ages,
      double[] alphaFactors,
      double[] widthFactors,
      int count,
      double headDistance,
      Live live,
      double lod,
      TrailSettings settings,
      double lifetime,
      double maxDistanceSquared
   ) {
      double step = Math.max(1.0E-3, settings.puffStep);
      int stride = Math.max(1, (int)Math.round(Math.max(1.0, lod)));
      double sizeBoost = 1.0 + (stride - 1) * 0.35;
      double tailArc = Math.max(0.0, samples[0].cumulativeDistance());
      long baseSeed = trail.key() * 0x9E37_79B9_7F4A_7C15L;
      int segment = count - 1;
      int drawn = 0;
      lastStations = 0;
      lastArcCount = 0;
      lastStationFrom = Double.NaN;
      lastStationTo = Double.NaN;
      lastStationHead = headDistance;
      lastStationTail = tailArc;
      // walk from the head backwards, so a very long plume loses its oldest (almost invisible) blobs, not the head
      for (long station = (long)Math.floor(headDistance / step); station >= 0L; station--) {
         double arc = ((double)station + 0.5) * step;
         if (arc <= tailArc) {
            break;
         }

         if (stride > 1 && station % (long)stride != 0L) {
            continue;
         }

         while (segment > 1 && samples[segment - 1].cumulativeDistance() > arc) {
            segment--;
         }

         Vec3 previous;
         Vec3 next;
         double from;
         double to;
         double age;
         double parameter;
         double widthFactor;
         double alphaFactor;
         if (arc > samples[count - 1].cumulativeDistance()) {
            // the live band between the newest sample and the tip: interpolated exactly like the ribbon head
            if (live == null) {
               continue;
            }

            from = samples[count - 1].cumulativeDistance();
            to = headDistance;
            previous = positions[count - 1];
            next = live.tip;
            age = live.age;
            parameter = live.parameter;
            widthFactor = live.widthFactor;
            alphaFactor = live.alphaFactor;
         } else {
            if (segment < 1 || segment >= count || samples[segment].breakBefore()) {
               continue;
            }

            from = samples[segment - 1].cumulativeDistance();
            to = samples[segment].cumulativeDistance();
            previous = positions[segment - 1];
            next = positions[segment];
            age = ages[segment];
            parameter = parameters[segment];
            widthFactor = widthFactors[segment];
            alphaFactor = alphaFactors[segment];
         }

         if (to - from <= 1.0E-9) {
            continue;
         }

         double along = Math.max(0.0, Math.min(1.0, (arc - from) / (to - from)));
         double x = previous.x + (next.x - previous.x) * along;
         double y = previous.y + (next.y - previous.y) * along;
         double z = previous.z + (next.z - previous.z) * along;
         double dx = x - camera.x;
         double dy = y - camera.y;
         double dz = z - camera.z;
         if (dx * dx + dy * dy + dz * dz > maxDistanceSquared) {
            continue;
         }

         double behind = headDistance - arc;
         double fade = settings.puffFade(age, lifetime, behind);
         if (fade <= 0.0) {
            continue;
         }

         // one blob per station: everything about it comes from the station index, so it keeps its identity for life
         long seed = mix(baseSeed + station * 0x9E37_79B9L);
         double lifeFraction = Math.max(0.0, Math.min(1.0, age / lifetime));
         int color = trail.solidColor() >= 0 ? trail.solidColor() : settings.color(parameter);
         int puffColor = settings.puffColor >= 0 ? settings.puffColor : color;
         puffColor = settings.dissolveTint(puffColor, lifeFraction);
         puffColor = settings.dim(puffColor);
         double growth = (1.0 + settings.puffSizeGrowth * parameter) * settings.puffDissolveWiden(lifeFraction);
         // low frequency lumpiness: four neighbouring stations read big or small together
         double clump = 1.0 + settings.puffClump * (2.0 * unit(mix(baseSeed + station / 4L * 0x27D4_EB2DL)) - 1.0);
         double halfWidth = settings.width(parameter) * widthFactor;
         double spread = settings.puffSpread * (1.0 + settings.puffSpreadGrowth * parameter)
            + settings.puffWidthFraction * halfWidth;
         double sizeFloor = settings.puffSizeFraction * halfWidth;
         double alongOffset = unit(mix(seed * 11L)) * spread - spread * 0.5;
         double lateralOffset = unit(mix(seed)) * spread - spread * 0.5;
         double verticalOffset = unit(mix(seed * 31L)) * spread * 0.7 - spread * 0.35;
         double jitter = 1.0 + settings.puffSizeJitter * (2.0 * unit(mix(seed * 0x9E37_79B1L)) - 1.0);
         // 0.21.5: 出生时只允许最小尺寸；带宽随「粗度」一起打开（puff_size_band = 1 时 0.45 → 0.45..3.0）
         double band = settings.puffSizeMin
            + unit(mix(seed * 17L)) * (settings.puffSizeMax - settings.puffSizeMin) * settings.puffSizeBandFactor(parameter);
         double size = (band * growth
            + sizeFloor * (0.6 + 0.8 * unit(mix(seed * 53L)))) * clump * jitter * sizeBoost;
         int puffAlpha = (int)Math.round(settings.alpha(parameter, age, alphaFactor * trail.alphaScale())
            * settings.puffAlpha * (0.55 + 0.45 * unit(mix(seed * 7919L))) * fade);
         if (puffAlpha <= 3) {
            continue;
         }

         Vec3 direction = next.subtract(previous);
         Vec3 side = direction.lengthSqr() > 1.0E-8 ? sideFor(direction.normalize(), new Vec3(x, y, z), camera) : null;
         double sideX = side == null ? 0.0 : side.x;
         double sideY = side == null ? 0.0 : side.y;
         double sideZ = side == null ? 0.0 : side.z;
         puffBlob(
            matrix,
            consumer,
            x + sideX * lateralOffset,
            y + sideY * lateralOffset + alongOffset + verticalOffset,
            z + sideZ * lateralOffset,
            camera,
            size,
            puffColor,
            Math.min(255, puffAlpha),
            seed,
            settings.puffShape
         );

         // 0.21.11 小型团状烟：一部分站位再冒一颗小球，把烟堆的「颗粒感」补上（大团子负责体积，小球负责细节）。
         // 只在近场加（stride == 1，即 puff_lod_start 以内）：远处的站位数量正比于整条烟柱长度，近场最多
         // puff_lod_start / puff_step ≈ 300 站位，所以最坏情况也就多 300 颗球（≈1.4 万顶点），远场一个顶点都不多。
         if (settings.puffSmallChance > 0.0 && stride == 1) {
            long smallSeed = mix(seed ^ 0x5DEECE66DL);
            if (unit(mix(smallSeed * 61L)) < settings.puffSmallChance) {
               double smallSpread = spread * 0.55;
               double smallLateral = unit(mix(smallSeed)) * smallSpread - smallSpread * 0.5;
               double smallAlong = unit(mix(smallSeed * 11L)) * smallSpread - smallSpread * 0.5;
               double smallVertical = unit(mix(smallSeed * 31L)) * smallSpread * 0.7 - smallSpread * 0.35;
               double smallJitter = 1.0 + settings.puffSizeJitter * (2.0 * unit(mix(smallSeed * 0x9E37_79B1L)) - 1.0);
               double smallSize = settings.puffSmallSize
                  * (0.8 + 0.4 * unit(mix(smallSeed * 17L)))
                  * settings.puffDissolveWiden(lifeFraction)
                  * clump
                  * smallJitter
                  * sizeBoost;
               int smallAlpha = (int)Math.round(puffAlpha * (0.7 + 0.3 * unit(mix(smallSeed * 7919L))));
               if (smallAlpha > 3) {
                  puffBlob(
                     matrix,
                     consumer,
                     x + sideX * smallLateral,
                     y + sideY * smallLateral + smallAlong + smallVertical,
                     z + sideZ * smallLateral,
                     camera,
                     smallSize,
                     puffColor,
                     Math.min(255, smallAlpha),
                     smallSeed,
                     settings.puffShape
                  );
               }
            }
         }

         if (++drawn >= MAX_PUFF_STATIONS) {
            break;
         }

         lastStationFrom = Double.isNaN(lastStationFrom) ? arc : Math.min(lastStationFrom, arc);
         lastStationTo = Double.isNaN(lastStationTo) ? arc : Math.max(lastStationTo, arc);
         if (lastArcCount < lastArcs.length) {
            lastArcs[lastArcCount++] = arc;
         }
      }

      lastStations = drawn;
   }

   /** 0.20.5: packs the camera facing side of one puff offset (zero length = no side, puffs skipped). */
   private static void storePuffSide(double[] target, int index, Vec3 tangent, Vec3 position, Vec3 camera) {      Vec3 side = sideFor(tangent, position, camera);
      target[index * 3] = side == null ? 0.0 : side.x;
      target[index * 3 + 1] = side == null ? 0.0 : side.y;
      target[index * 3 + 2] = side == null ? 0.0 : side.z;
   }

   private static boolean hasPuffSide(double[] packed, int index) {
      int base = index * 3;
      return packed[base] != 0.0 || packed[base + 1] != 0.0 || packed[base + 2] != 0.0;
   }
   /**
    * 0.20.5: how many blobs this segment gets.
    *
    * <p>{@code puff_step} (blocks per group) makes the count follow the DISTANCE, so a fast emitter does not
    * stretch the same three blobs over ten blocks and leave holes. 0.20.7 raised the per segment cap from 8 to
    * {@link #MAX_PUFFS_PER_SEGMENT}: with a step of 0.26 blocks a five block tick already needs nineteen blobs,
    * and the cap is only there so a teleporting trail cannot explode the vertex count.
    */
   private static int puffCount(TrailSettings settings, long seed, double segment, double lod) {
      if (settings.puffStep > 0.0 && segment > 0.0) {
         // 0.21.0: at range the blobs are spaced further apart (and drawn bigger), so the vertex count falls
         double step = Math.max(1.0E-3, settings.puffStep * Math.max(1.0, lod));
         return Math.max(1, Math.min(MAX_PUFFS_PER_SEGMENT, (int)Math.round(segment / step)));
      }

      return basePuffs(seed, settings.puffDensity);
   }
   /**
    * 0.21.0: geometry thinning factor for a trail this far from the camera (1.0 up close, up to 6 at range).
    *
    * <p>Only the invisible part is dropped: past puff_lod_start a blob is a couple of pixels, so the same coverage
    * needs far fewer, slightly bigger blobs. The ribbon resamples in longer pieces for the same reason.
    */
   private static double lodFactor(TrailSettings settings, double distance) {
      if (settings.puffLodStart <= 0.0 || distance <= settings.puffLodStart) {
         return 1.0;
      }

      double span = Math.max(64.0, settings.puffLodStart);
      return Math.min(6.0, 1.0 + (distance - settings.puffLodStart) / span);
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

   /** 0.20.7: the sub tick head of a ribbon: where the generator is right now, plus the factors that belong there. */
   private static final class Live {
      final Vec3 tip;
      final double age;
      final double parameter;
      final double widthFactor;
      final double alphaFactor;
      /** 0.21.6: arc length of the ribbon up to the tip, i.e. the zero point of "blocks behind the emitter". */
      final double arc;

      Live(Vec3 tip, double age, double parameter, double widthFactor, double alphaFactor, double arc) {
         this.tip = tip;
         this.age = age;
         this.parameter = parameter;
         this.widthFactor = widthFactor;
         this.alphaFactor = alphaFactor;
         this.arc = arc;
      }
   }

   /**
    * 0.21.2：尖端贴住发生器的那条路 —— 每帧用 {@code renderPose(partialTick)} 现算，不再靠速度外推。
    *
    * <p>照抄 Create: Flight Control 自己的做法（反编译的 {@code AerodynamicTrailMesh.build}）：
    * <pre>
    * if (candidate.live) {
    *    trail.body.renderPose(partial).transformPosition(trail.localEmitter, this.head);
    *    double extension = this.head.distance(last.position);
    *    if (extension &gt; 0.001 &amp;&amp; extension &lt; 64.0) { ... 把 head 作为一个 station 补上去 }
    * }
    * </pre>
    * 它的事件采样也是每 tick 一个点，但**画出来的尖端**是「按 partialTick 插值后的位姿」变换出来的点，
    * 所以 5 格/tick 还是 17 格/tick 都一样：尖端每帧正好落在发生器上，沿一条连续轨迹移动。
    * 我们原来用「最新采样 + 平滑速度 × frac」，速度和方向一有误差，高速下就是一跳一跳。
    *
    * @param base 最新一个采样的世界位置（只为判断「体没了 / 传送了」：差 64 格以上就不贴）
    * @return 尖端世界坐标；null = 这条带子没挂物理体，或位姿取不到（调用方退回速度外推）
    */
   static Vec3 gluedHead(TrailStore.Trail trail, Vec3 base, float partial) {
      Object body = trail.headBody();
      double[] local = trail.headLocal();
      if (body == null || local == null || base == null) {
         return null;
      }

      // 速度门关了 / 发生器不再产烟：立刻松手，让尖端走「收尖」那条老路，否则会一直挂在最后的位姿上
      if (!trail.headLive()) {
         return null;
      }

      Object pose = SableSubLevels.renderPose(body, partial);
      if (pose == null) {
         return null;
      }

      double[] point = new double[3];
      if (!SableSubLevels.transformPoint(pose, local[0], local[1], local[2], point)) {
         return null;
      }

      Vec3 tip = new Vec3(point[0], point[1], point[2]);
      double offset = trail.headLocalOffset();
      double[] dirLocal = trail.headLocalDir();
      if (offset != 0.0 && dirLocal != null) {
         // 变换 local+dir 再和 local 相减求世界方向：只用到 transformPosition 一个方法，
         // 不依赖位姿对象有没有 transformDirection，写成什么朝向都不会算错
         // 0.21.10：offset 允许为负（烟从发生器前面起），同一个式子：tip = 发生器点 − 方向 × offset
         double[] ahead = new double[3];
         if (SableSubLevels.transformPoint(
            pose, local[0] + dirLocal[0], local[1] + dirLocal[1], local[2] + dirLocal[2], ahead
         )) {
            Vec3 direction = new Vec3(ahead[0] - point[0], ahead[1] - point[1], ahead[2] - point[2]);
            if (direction.lengthSqr() > 1.0E-6) {
               tip = tip.subtract(direction.normalize().scale(offset));
            }
         }
      }

      // 体被移走 / 传送时不要把烟拖到几公里外（飞控那边也是同一个 64 格的门）
      return tip.distanceTo(base) > 64.0 ? null : tip;
   }

   /**
    * Works out the piece between the newest sample and the emitter's live position.
    *
    * <p>A projectile entity is taken from its own interpolated position (exactly where it is rendered),
    * a block emitter from its last tick's motion. Either way the tip is glued to the generator on every frame,
    * which is what removes the flickering, one tick late tip.
    *
    * <p>0.20.7: the same value is also handed to the puff field, so the smoke reaches the generator instead of
    * stopping one tick of travel behind it (see the sub tick block in renderTrail).
    */
   private static Live computeLive(
      TrailStore.Trail trail,
      Vec3 camera,
      double now,
      float partial,
      TrailStore.Sample[] samples,
      Vec3[] positions,
      Vec3[] sides,
      int count,
      TrailSettings settings,
      double lifetime
   ) {
      if (count < 1) {
         return null;
      }

      TrailStore.Sample last = samples[count - 1];
      if (last.breakBefore() || sides[count - 1] == null) {
         return null;
      }

      Vec3 head = trail.headPosition();
      if (head == null) {
         return null;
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
         return null;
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
      // 0.21.2: 挂在物理体上的发生器（气动 / 拉烟）尖端按这一帧的位姿现算，和飞控自己那条尾迹同一套做法
      Vec3 glued = gluedHead(trail, base, partial);
      Entity emitter = trail.emitter();
      if (glued != null) {
         tip = glued;
      } else if (emitter != null && !emitter.isRemoved()) {
         // exact same interpolation the entity renderer uses, so the tip sits on the projectile
         tip = new Vec3(
            Mth.lerp(partial, emitter.xOld, emitter.getX()),
            Mth.lerp(partial, emitter.yOld, emitter.getY()),
            Mth.lerp(partial, emitter.zOld, emitter.getZ())
         );
      } else {
         Vec3 velocity = trail.headReachVelocity();
         if (velocity == null) {
            return null;
         }

         double speed = velocity.length();
         if (speed < 1.0E-4) {
            return null;
         }

         // reach = travel implied by the filtered velocity, scaled below 1.0 so the tip always stays at or
         // behind the emitter; when the samples stop, the reach is retracted smoothly instead of popping
         double reach = Math.min(32.0, frac * speed * TrailConfig.tipReachScale() * decay);
         tip = head.add(velocity.normalize().scale(reach));
      }

      // 0.20.9: the raw target lands in jumps (the generator is sampled once per tick and its pose only advances at
      // the body's own rate), so the drawn tip is a critically damped follower of it: it keeps gliding across a jump
      // and rides a constant motion with no lag at all. 0 = off (the tip is exactly the raw target).
      // 0.21.2: 贴附住的 tip（glued）本身已经是连续的，再套一层弹簧只会引入滞后，所以那里用 tau = 0。
      double tau = glued != null ? 0.0 : TrailConfig.tipSmoothTicks() / 20.0;
      if (tau > 0.0) {
         Vec3 feed = trail.headReachVelocity();
         tip = trail.smoothTip(tip, feed == null ? null : feed.scale(20.0), tau, System.nanoTime());
         // never let the glide put the tip behind the newest sample: keep a small segment forward of it
         if (count >= 2) {
            Vec3 step = positions[count - 1].subtract(positions[count - 2]);
            if (step.lengthSqr() > 1.0E-8) {
               Vec3 forward = step.normalize();
               if (tip.subtract(base).dot(forward) < 0.05) {
                  tip = base.add(forward.scale(0.05));
               }
            }
         }
      }
      double distance = base.distanceTo(tip);
      if (distance < 1.0E-4 || distance > 96.0) {
         return null;
      }

      if (tip.distanceToSqr(camera) > settings.renderDistance * settings.renderDistance) {
         return null;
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
      // the blobs at the tip use the very start of the gradient (u = 0 for a length graded profile). A time
      // graded profile only asks for the age of the newest sample, which is what parameter() returns there.
      double parameter = byLengthGradient
         ? 0.0
         : Math.max(0.0, Math.min(1.0, Math.max(0.0, now - last.createdAt()) / Math.max(1.0, lifetime)));
      // 0.21.6: the arc of the tip, measured along the same polyline the ribbon uses. This is the zero point
      // every "blocks behind the emitter" gradient is measured from - the newest sample is NOT that point.
      double arc = samples[count - 1].cumulativeDistance() + distance;
      return new Live(tip, tipAge, parameter, grow * factor, grow * alphaFactor, arc);
   }

   /**
    * Draws the ribbon piece between the newest sample and the live tip (zero width at the nose, as before).
    *
    * <p>0.21.6: on a lagged trail (aero / smoker) the newest sample sits one tick of travel <em>behind</em> the
    * tip, and this piece is what grows back into that gap, so it has to start at the ribbon's own width.
    * Forcing both ends to the tip's width factor made the whole quad degenerate for any profile with a
    * non zero {@code taper_length} (the aero profile has 2 blocks), i.e. invisible - the ribbon's front then
    * stayed on the newest sample and jumped one tick of travel at a time. Time graded profiles (missile, flare)
    * keep exactly the shape they had.
    */
   private static void renderHead(
      Matrix4f matrix,
      VertexConsumer consumer,
      TrailStore.Trail trail,
      Vec3[] positions,
      Vec3[] sides,
      double[] parameters,
      double[] widthFactors,
      double[] alphaFactors,
      int count,
      Live live
   ) {
      if (live == null) {
         return;
      }

      boolean fromSample = trail.lagged();
      emit(
         matrix,
         consumer,
         trail,
         positions[count - 1],
         live.tip,
         sides[count - 1],
         sides[count - 1],
         parameters[count - 1],
         fromSample ? live.parameter : parameters[count - 1],
         live.age,
         live.age,
         fromSample ? widthFactors[count - 1] : live.widthFactor,
         live.widthFactor,
         fromSample ? alphaFactors[count - 1] : live.alphaFactor,
         live.alphaFactor,
         1.0
      );
   }

   /**
    * Draws only the head piece of a trail, straight from the trail (the way the regression tests measure the tip).
    *
    * <p>Same result as the pair renderTrail uses: work out the live tip, then draw the one segment from the newest
    * sample to it.
    */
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
      Live live = computeLive(
         trail,
         camera,
         now,
         partial,
         samples,
         positions,
         sides,
         count,
         trail.settings(),
         Math.max(1.0, trail.lifetimeTicks())
      );
      renderHead(matrix, consumer, trail, positions, sides, parameters, widthFactors, alphaFactors, count, live);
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
      // 0.20.0: the ribbon drifts in colour while it dissolves, same rule as the puffs (0 = untouched)
      startColor = settings.dissolveTint(startColor, startT);
      endColor = settings.dissolveTint(endColor, endT);
      // 0.20.1: an unlit ribbon at full white reads as a light source; the aero profile dims itself here
      startColor = settings.dim(startColor);
      endColor = settings.dim(endColor);
      // 0.20.4: ribbon_alpha scales the band only (the puffs take their alpha from the profile value, not from
      // here), so a smoker can leave the puffs as the visible trail and keep the band as a hint. 1.0 = unchanged.
      double ribbonScale = alphaScale * trail.alphaScale() * settings.ribbonAlpha;
      int startAlpha = settings.alpha(startT, startAge, startAlphaFactor * ribbonScale);
      int endAlpha = settings.alpha(endT, endAge, endAlphaFactor * ribbonScale);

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
