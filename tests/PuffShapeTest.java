package com.trailrework;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * 0.20.8: the blobs of a smoke plume must not all be the same hexagon.
 *
 * <p>0.20.7 and before drew every puff as the same regular six sector fan, so a dense plume read as a field of
 * identical hexagons. profiles.*.puff_shape (smoker 1.0) rotates the fan, squashes it on two billboard axes, moves
 * its inner ring ratio and pushes every vertex around in angle and radius, all seeded by the blob's own hash.
 *
 * <p>This test calls TrailRenderer.puffBlob directly, collects the vertices and compares the RADII of the fan
 * (a shape signature that does not depend on vertex order), because two things must be true at once:
 *   - with the shape off, every blob is still exactly the old fan (the missile and flare clouds did not change),
 *   - with the shape on, one blob is stable frame after frame (no flicker) while two blobs differ.
 */
public final class PuffShapeTest {
   private static final List<double[]> VERTS = new ArrayList<>();
   private static final List<String> FAILURES = new ArrayList<>();
   private static float pendingX;
   private static float pendingY;
   private static float pendingZ;

   public static void main(String[] args) throws Exception {
      Vec3 camera = new Vec3(0.0, 0.0, -10.0);
      double[] regular = radii(blob(camera, 1234L, 0.0));
      double[] regularOther = radii(blob(camera, 987654L, 0.0));
      double[] irregular = radii(blob(camera, 1234L, 1.0));
      double[] irregularAgain = radii(blob(camera, 1234L, 1.0));
      double[] irregularOther = radii(blob(camera, 987654L, 1.0));
      System.out.println("  fan vertices = " + regular.length + " (shape 0) / " + irregular.length + " (shape 1)");

      check("the shape adds no geometry", Math.abs((double)regular.length - (double)irregular.length), 0.0);
      // off = the old behaviour, for every seed
      check("without puff_shape every blob is the old fan", differing(regular, regularOther, 1.0E-6), 0.0);
      // a blob must not change between frames: the seed decides the shape, nothing else
      check("one blob keeps its shape frame after frame", differing(irregular, irregularAgain, 1.0E-6), 0.0);
      // ... but two blobs must not share it
      double differing = differing(irregular, irregularOther, 1.0E-3);
      System.out.println("  radii that differ between two blobs (shape 1) = " + differing + " / " + irregular.length);
      check("two blobs no longer share a shape", differing / (double)irregular.length >= 0.3 ? 1.0 : 0.0, 1.0);
      // and the outline itself must be uneven: a regular fan puts every rim vertex at exactly the same radius
      double regularSpread = rimSpread(regular);
      double irregularSpread = rimSpread(irregular);
      System.out.println("  rim radius spread (max - min) = " + regularSpread + " (shape 0) / " + irregularSpread + " (shape 1)");
      check("a regular fan has a uniform rim", regularSpread, 0.0);
      check("an irregular fan has an uneven rim", irregularSpread > 0.15 ? 1.0 : 0.0, 1.0);
      // half way must sit between the two, not jump
      double[] half = radii(blob(camera, 1234L, 0.5));
      double halfSpread = rimSpread(half);
      System.out.println("  rim radius spread at puff_shape 0.5 = " + halfSpread);
      check("puff_shape 0.5 is between regular and irregular", halfSpread > 0.05 && halfSpread < irregularSpread ? 1.0 : 0.0, 1.0);

      System.out.println();
      if (FAILURES.isEmpty()) {
         System.out.println("ALL PUFF SHAPE CHECKS PASSED");
      } else {
         System.out.println(FAILURES.size() + " PUFF SHAPE CHECK(S) FAILED");

         for (String failure : FAILURES) {
            System.out.println("  " + failure);
         }

         System.exit(1);
      }
   }

   /** Radii of the fan vertices, sorted and scaled so a full size 2 blob has a rim at 1.0. */
   private static double[] radii(List<double[]> vertices) {
      double[] radii = new double[vertices.size()];

      for (int index = 0; index < vertices.size(); index++) {
         double[] vertex = vertices.get(index);
         radii[index] = Math.sqrt(vertex[0] * vertex[0] + vertex[1] * vertex[1]) / 1.0;
      }

      Arrays.sort(radii);
      return radii;
   }

   /**
    * Spread of the RIM radii: the fan puts the centre at 0 and two rings outside it, and every rim vertex is drawn
    * exactly twice, so the twelve largest radii are the rim.
    */
   private static double rimSpread(double[] radii) {
      int rim = Math.min(12, radii.length);
      if (rim < 2) {
         return 0.0;
      }

      // radii is sorted ascending
      return radii[radii.length - 1] - radii[radii.length - rim];
   }

   private static double differing(double[] first, double[] second, double tolerance) {
      int count = Math.min(first.length, second.length);
      double differing = 0.0;

      for (int index = 0; index < count; index++) {
         if (Math.abs(first[index] - second[index]) > tolerance) {
            differing += 1.0;
         }
      }

      return differing;
   }

   private static List<double[]> blob(Vec3 camera, long seed, double shape) throws Exception {
      VERTS.clear();
      VertexConsumer consumer = (VertexConsumer)Proxy.newProxyInstance(
         PuffShapeTest.class.getClassLoader(), new Class[]{VertexConsumer.class}, new PuffShapeTest.Handler()
      );
      Method method = Class.forName("com.trailrework.TrailRenderer")
         .getDeclaredMethod(
            "puffBlob",
            Matrix4f.class,
            VertexConsumer.class,
            double.class,
            double.class,
            double.class,
            Vec3.class,
            double.class,
            int.class,
            int.class,
            long.class,
            double.class
         );
      method.setAccessible(true);
      // a size 2 blob at the origin, seen from 10 blocks down -Z: the fan lies in the XY plane
      method.invoke(null, new Matrix4f(), consumer, 0.0, 0.0, 0.0, camera, 2.0, 0xFFFFFF, 200, seed, shape);
      return new ArrayList<>(VERTS);
   }

   private static void check(String name, double actual, double expected) {
      boolean ok = Math.abs(actual - expected) < 1.0E-6;
      System.out.println("  " + (ok ? "ok  " : "FAIL") + " " + name + "  expected=" + expected + " actual=" + actual);
      if (!ok) {
         FAILURES.add(name + ": expected " + expected + ", got " + actual);
      }
   }

   private static final class Handler implements InvocationHandler {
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
