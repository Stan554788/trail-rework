package com.trailrework;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * 0.20.5: the smoke must tile the trail, not come in clusters one tick of travel apart.
 *
 * <p>Before 0.20.5 every sample placed its whole puff group on the sample point, and samples arrive once per
 * game tick - so a trail flown at 5 blocks/tick was a row of clusters every 5 blocks with holes in between,
 * and each cluster popped into existence at full size twenty times a second (the "slideshow" look).
 *
 * <p>This test renders a straight trail, keeps only the puff geometry (everything further from the centre line
 * than the needle thin ribbon can reach) and measures the widest 1 block slice along the trail that holds no
 * puff vertex. The old placement leaves 2..6 block holes; the new one leaves at most one block at 5 blocks per
 * tick and at most two at 12 (the ring of a blob has twelve vertices, so a single slice can fall between them).
 */
public final class SmokeSmoothnessTest {
   private static final List<double[]> VERTS = new ArrayList<>();
   private static final List<String> FAILURES = new ArrayList<>();
   /** Must be larger than the ribbon half width used below, so ribbon vertices never count as puffs. */
   private static final double PUFF_ONLY = 0.60;
   /** 0.21.3: 一颗团子的顶点数（6 扇区 × 2 四边形），用来把顶点流切回一颗一颗的团子。 */
   private static final int VERTICES_PER_BLOB = 48;
   private static float pendingX;
   private static float pendingY;
   private static float pendingZ;

   public static void main(String[] args) throws Exception {
      TrailSettings settings = smokerSettings();
      // isolate the puffs: fat blobs and a needle thin ribbon
      settings.widthStart = 0.05;
      settings.widthEnd = 0.05;
      settings.puffSizeMin = 3.0;
      settings.puffSizeMax = 3.0;
      settings.puffSizeJitter = 0.0;
      settings.puffClump = 0.0;
      settings.puffSizeGrowth = 0.0;
      settings.puffDissolveGrowth = 0.0;
      settings.ribbonWobble = 0.0;
      // the tiling is a near field property: measure it without the distance LOD
      settings.puffLodStart = 0.0;
      settings.puffDistanceScale = 0.0;
      settings.driftHorizontalMin = 0.0;
      settings.driftHorizontalMax = 0.0;
      settings.driftVerticalMin = 0.0;
      settings.driftVerticalMax = 0.0;

      int slowHole = longestHole(settings, 5.0, "5 blocks/tick");
      check("the smoke tiles the trail at 5 blocks/tick", slowHole <= 1 ? 1.0 : 0.0, 1.0);
      int fastHole = longestHole(settings, 12.0, "12 blocks/tick");
      check("the smoke tiles the trail at 12 blocks/tick", fastHole <= 2 ? 1.0 : 0.0, 1.0);
      // 0.20.7: the field is laid out up to the live tip every frame, i.e. it must reach PAST the newest sample
      // (that gap - up to one whole tick of travel - is what used to be refilled in one go twenty times a second)
      double reach = puffTip(settings, 5.0);
      double lastSample = 60.0 * 5.0;
      System.out.println("  newest sample at z = " + lastSample + "  furthest puff vertex z = " + reach);
      check("the smoke reaches past the newest sample", reach - lastSample >= 2.5 ? 1.0 : 0.0, 1.0);
      check("the smoke stops at the interpolated tip", reach - lastSample <= 6.5 ? 1.0 : 0.0, 1.0);

      // 0.21.3: 团子按**绝对弧长**布点：尖端往前走，只会在尖头多出新的站位；已经在的那一颗永远不动、不换种子。
      // 原来那套是按采样段铺的 —— 段长一变就整组重铺，跨 tick 再换一整套，那就是 tick 级闪动的来源。
      List<Double> frameA = stationArcs(settings, 60, 17.0, 60.3, 0.3F);
      List<Double> frameB = stationArcs(settings, 60, 17.0, 60.7, 0.7F);
      List<Double> nextTick = stationArcs(settings, 61, 17.0, 61.0, 0.0F);
      int lostFrame = frameA.size() - matched(frameA, frameB, 1.0E-6);
      int lostTick = frameA.size() - matched(frameA, nextTick, 1.0E-6);
      System.out.println(
         "  stations " + frameA.size() + " / " + frameB.size() + " / " + nextTick.size()
            + "  stations that moved or vanished: frame = " + lostFrame + "  across a tick = " + lostTick
      );
      check("existing stations stay when the tip advances", lostFrame == 0 ? 1.0 : 0.0, 1.0);
      check("existing stations stay across a tick boundary", lostTick == 0 ? 1.0 : 0.0, 1.0);

      System.out.println();
      if (FAILURES.isEmpty()) {
         System.out.println("ALL SMOKE SMOOTHNESS CHECKS PASSED");
      } else {
         System.out.println(FAILURES.size() + " SMOKE SMOOTHNESS CHECK(S) FAILED");

         for (String failure : FAILURES) {
            System.out.println("  " + failure);
         }

         System.exit(1);
      }
   }

   /** Renders one straight trail at {@code speed} blocks/tick and returns the furthest puff vertex along z. */
   private static double puffTip(TrailSettings settings, double speed) throws Exception {
      int ticks = 60;
      TrailStore.clear();
      long key = 987654321L;

      for (int tick = 0; tick <= ticks; tick++) {
         TrailStore.push(null, key, new Vec3(0.0, 0.0, tick * speed), settings, tick, 1.0, 1.0, -1.0, -1, 0.0, -1.0, true, -1, 0.0F);
         TrailStore.tick(tick, null);
      }

      TrailStore.Trail trail = TrailStore.view().get(key);
      if (trail == null) {
         throw new IllegalStateException("no trail was created");
      }

      VERTS.clear();
      // 0.9 of a tick past the last sample: the tip is 90% of the way from the newest sample to the emitter
      render(trail, ticks + 0.9, 0.9F, ticks * speed * 0.5);
      double furthest = -Double.MAX_VALUE;
      for (double[] vertex : VERTS) {
         if (Math.max(Math.abs(vertex[0]), Math.abs(vertex[1])) <= PUFF_ONLY) {
            continue;
         }

         furthest = Math.max(furthest, vertex[2]);
      }

      return furthest;
   }

   /** Renders one straight trail at {@code speed} blocks/tick and returns the widest empty 1 block slice. */
   private static int longestHole(TrailSettings settings, double speed, String label) throws Exception {
      int ticks = 120;
      TrailStore.clear();
      long key = 987654321L;

      for (int tick = 0; tick <= ticks; tick++) {
         TrailStore.push(null, key, new Vec3(0.0, 0.0, tick * speed), settings, tick, 1.0, 1.0, -1.0, -1, 0.0, -1.0, true, -1, 0.0F);
         TrailStore.tick(tick, null);
      }

      TrailStore.Trail trail = TrailStore.view().get(key);
      if (trail == null) {
         throw new IllegalStateException("no trail was created");
      }

      VERTS.clear();
      render(trail, ticks + 0.5, 0.5F, ticks * speed * 0.5);
      System.out.println(
         "  " + label + ": samples = " + trail.samples().size()
            + "  max_length = " + String.format("%.1f", trail.maxLength())
            + "  max_samples = " + settings.maxSamples
            + "  arcs = " + String.format("%.1f", trail.samples().peekFirst().cumulativeDistance())
            + " .. " + String.format("%.1f", trail.samples().peekLast().cumulativeDistance())
            + "  stations = " + TrailRenderer.lastStations
            + String.format(
               "  drawn arcs %.1f .. %.1f (head %.1f tail %.1f)",
               TrailRenderer.lastStationFrom,
               TrailRenderer.lastStationTo,
               TrailRenderer.lastStationHead,
               TrailRenderer.lastStationTail
            )
      );
      // only the part that is still fully opaque: the very tail fades out on purpose
      int slices = (int)Math.floor(ticks * speed - 60.0);
      int hole = 0;
      int run = 0;
      double spanFrom = Double.MAX_VALUE;
      double spanTo = -Double.MAX_VALUE;
      for (int slice = 0; slice < slices; slice++) {
         boolean hit = false;
         for (double[] vertex : VERTS) {
            if (Math.max(Math.abs(vertex[0]), Math.abs(vertex[1])) <= PUFF_ONLY) {
               continue;
            }

            spanFrom = Math.min(spanFrom, vertex[2]);
            spanTo = Math.max(spanTo, vertex[2]);
            if (vertex[2] >= slice && vertex[2] < slice + 1.0) {
               hit = true;
            }
         }

         if (hit) {
            run = 0;
         } else {
            run++;
            hole = Math.max(hole, run);
         }
      }

      System.out.println(
         "  " + label + ": slices = " + slices + "  puffs span " + Math.round(spanFrom) + " .. " + Math.round(spanTo)
            + "  longest hole = " + hole + " blocks"
      );
      return hole;
   }

   private static TrailSettings smokerSettings() throws Exception {
      String raw = Files.readString(configPath(), StandardCharsets.UTF_8);
      var root = JsonParser.parseString(raw).getAsJsonObject();
      TrailSettings settings = TrailSettings.defaults("aero");
      settings.read(root.getAsJsonObject("profiles").getAsJsonObject("aero"));
      settings.read(root.getAsJsonObject("aerodynamic").getAsJsonObject("smoker"));
      return settings;
   }

   private static Path configPath() {
      String path = System.getProperty("trailrework.config");
      if (path != null && !path.isBlank()) {
         return Path.of(path);
      }

      throw new IllegalStateException("pass -Dtrailrework.config=<trail_rework.default.json>");
   }

   private static void render(TrailStore.Trail trail, double now, float partial, double midZ) throws Exception {
      VertexConsumer consumer = (VertexConsumer)Proxy.newProxyInstance(
         SmokeSmoothnessTest.class.getClassLoader(), new Class[]{VertexConsumer.class}, new SmokeSmoothnessTest.H()
      );
      Method method = Class.forName("com.trailrework.TrailRenderer")
         .getDeclaredMethod("renderTrail", Matrix4f.class, VertexConsumer.class, TrailStore.Trail.class, Vec3.class, double.class, float.class);
      method.setAccessible(true);
      // the camera sits high above the middle of the trail: every billboard then faces -Y and spans Z, so a
      // blob really covers its slice instead of being seen edge on
      method.invoke(null, new Matrix4f(), consumer, trail, new Vec3(0.0, 400.0, midZ), now, partial);
   }

   /** 0.21.3: 渲染一次，返回这一帧画出来的**站位弧长**（排序），用来验证「只增不减、位置永不改」。 */
   private static List<Double> stationArcs(
      TrailSettings settings, int ticks, double speed, double now, float partial
   ) throws Exception {
      TrailStore.clear();
      long key = 5551234L;

      for (int tick = 0; tick <= ticks; tick++) {
         TrailStore.push(null, key, new Vec3(0.0, 0.0, tick * speed), settings, tick, 1.0, 1.0, -1.0, -1, 0.0, -1.0, true, -1, 0.0F);
         TrailStore.tick(tick, null);
      }

      TrailStore.Trail trail = TrailStore.view().get(key);
      if (trail == null) {
         throw new IllegalStateException("no trail was created");
      }

      VERTS.clear();
      render(trail, now, partial, ticks * speed * 0.5);
      List<Double> arcs = new ArrayList<>();
      for (int index = 0; index < TrailRenderer.lastArcCount; index++) {
         arcs.add(TrailRenderer.lastArcs[index]);
      }

      Collections.sort(arcs);
      return arcs;
   }

   /** 排好序的两组中心里，a 有多少个能在 b 里找到相差不超过容差的那一颗。 */
   private static int matched(List<Double> a, List<Double> b, double tolerance) {
      int count = 0;
      int index = 0;
      for (double value : a) {
         while (index < b.size() && b.get(index) < value - tolerance) {
            index++;
         }

         if (index < b.size() && Math.abs(b.get(index) - value) <= tolerance) {
            count++;
            index++;
         }
      }

      return count;
   }

   private static void check(String name, double actual, double expected) {
      boolean ok = Math.abs(actual - expected) < 1.0E-6;
      System.out.println("  " + (ok ? "ok  " : "FAIL") + " " + name + "  expected=" + expected + " actual=" + actual);
      if (!ok) {
         FAILURES.add(name + ": expected " + expected + ", got " + actual);
      }
   }

   private static final class H implements InvocationHandler {
      @Override
      public Object invoke(Object proxy, Method method, Object[] args) {
         if (method.getName().equals("addVertex") && args != null && args.length == 4) {
            pendingX = (Float)args[1];
            pendingY = (Float)args[2];
            pendingZ = (Float)args[3];
         } else if (method.getName().equals("setColor") && args != null && args.length == 4) {
            VERTS.add(new double[]{pendingX, pendingY, pendingZ, (Integer)args[3]});
         }

         return proxy;
      }
   }
}
