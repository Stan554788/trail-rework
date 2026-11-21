package com.trailrework;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.trailrework.TrailStore.Sample;
import com.trailrework.TrailStore.Trail;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

public final class AeroTipTest {
   private static final List<float[]> VERTS = new ArrayList<>();

   public static void main(String[] var0) throws Exception {
      run("A steady 3.0 b/t", 3.0, 0.0, -1.0, 0.0);
      run("B accel 1.5->4.0 b/t", 1.5, 0.03125, -1.0, 0.0);
      run("C decel 4.0->1.5 b/t", 4.0, -0.03125, -1.0, 0.0);
      run("D steady 3.0 b/t + 0.25b sample noise", 3.0, 0.0, -1.0, 0.25);
      run("E steady 3.0 b/t, emitter stops at 150", 3.0, 0.0, 150.0, 0.0);
      run("F slow 0.6 b/t", 0.6, 0.0, -1.0, 0.15);
   }

   private static double position(double var0, double var2, double var4, double var6, double var8) {
      double var10 = Math.min(var8, var6 < 0.0 ? Double.MAX_VALUE : var6);
      double var12 = Math.max(0.0, var10 - var0);
      return var2 * var12 + 0.5 * var4 * var12 * var12;
   }

   private static void run(String var0, double var1, double var3, double var5, double var7) throws Exception {
      TrailSettings var9 = TrailSettings.defaults("aero");
      var9.fadeInTicks = 0.0;
      var9.neckTicks = 2.0;
      var9.widthStart = 0.08;
      var9.widthEnd = 0.62;
      var9.alphaMax = 120.0;
      var9.renderDistance = 8192.0;
      TrailStore.clear();
      long var10 = 1073741831L;
      Random var12 = new Random(1234L);
      double var13 = 100.0;
      double var15 = 0.0;
      double var17 = 0.0;
      double var19 = 0.0;
      double var21 = 0.0;
      double var23 = 0.0;
      double var25 = 0.0;
      boolean var27 = false;
      boolean var28 = false;
      long var29 = Long.MIN_VALUE;
      double var31 = 0.0;
      double var33 = 0.3;
      double var35 = 100.0;

      while (var35 <= 200.0) {
         var33 = 0.22 + var12.nextDouble() * 0.55;
         long var37 = (long)Math.floor(var35);
         double var39 = var35 - var37;
         double var41 = position(var13, var1, var3, var5, var35);
         boolean var43 = var5 >= 0.0 && var37 >= (long)var5;
         if (var43 && var37 != var29) {
            TrailApi.markStopped(var10);
         }

         if (!var43 && var37 != var29) {
            double var44 = position(var13, var1, var3, var5, var35);
            if (var7 > 0.0) {
               var44 += (var12.nextDouble() * 2.0 - 1.0) * var7;
            }

            TrailStore.push(null, var10, new Vec3(0.0, 0.0, var44), var9, var37, 1.0, 1.0, -1.0, -1, 0.0, -1.0, true, -1, (float)var39);
            var29 = var37;
            var31 = var44;
         }

         Trail var64 = (Trail)TrailStore.view().get(var10);
         if (var64 != null && !var64.samples().isEmpty()) {
            Sample var45 = (Sample)var64.samples().peekLast();
            Sample[] var46 = new Sample[]{var45};
            Vec3[] var47 = new Vec3[]{var45.renderPosition(var35)};
            Vec3[] var48 = new Vec3[]{new Vec3(1.0, 0.0, 0.0)};
            double[] var49 = new double[]{0.0};
            double[] var50 = new double[]{1.0};
            double[] var51 = new double[]{1.0};
            VERTS.clear();
            invokeHead(var64, var35, (float)var39, var46, var47, var48, var49, var50, var51, 1);
            boolean var52 = !VERTS.isEmpty();
            double var53 = var52 ? maxZ() : var47[0].z;
            double var55 = var53 - var41;
            var15 = Math.max(var15, var55);
            if (var52 && var27) {
               var19 = Math.max(var19, Math.abs(var55 - var23));
            }

            if (var52) {
               var23 = var55;
               var27 = true;
            }

            double var57 = Math.abs(var1 + var3 * Math.max(0.0, Math.min(var35, var5 < 0.0 ? 1.0E9 : var5) - var13));
            double var59 = var31 + (var35 - var37) * var57;
            double var61 = var59 - var41;
            var17 = Math.max(var17, var61);
            if (var28) {
               var21 = Math.max(var21, Math.abs(var61 - var25));
            }

            var25 = var61;
            var28 = true;
         }

         var35 += var33;
      }

      System.out.printf("%-38s ahead: old=%6.2f b -> new=%6.2f b   |  tip jitter: old=%5.2f -> new=%5.2f%n", var0, var17, var15, var21, var19);
   }

   private static double maxZ() {
      double var0 = Double.NEGATIVE_INFINITY;

      for (float[] var3 : VERTS) {
         var0 = Math.max(var0, (double)var3[2]);
      }

      return var0;
   }

   private static void invokeHead(
      Trail var0, double var1, float var3, Sample[] var4, Vec3[] var5, Vec3[] var6, double[] var7, double[] var8, double[] var9, int var10
   ) throws Exception {
      VertexConsumer var11 = (VertexConsumer)Proxy.newProxyInstance(
         AeroTipTest.class.getClassLoader(), new Class[]{VertexConsumer.class}, new AeroTipTest.Handler()
      );
      Method var12 = Class.forName("com.trailrework.TrailRenderer")
         .getDeclaredMethod(
            "renderHead",
            Matrix4f.class,
            VertexConsumer.class,
            Trail.class,
            Vec3.class,
            double.class,
            float.class,
            Sample[].class,
            Vec3[].class,
            Vec3[].class,
            double[].class,
            double[].class,
            double[].class,
            int.class
         );
      var12.setAccessible(true);
      var12.invoke(null, new Matrix4f(), var11, var0, new Vec3(0.0, 0.0, -400.0), var1, var3, var4, var5, var6, var7, var8, var9, var10);
   }

   private static final class Handler implements InvocationHandler {
      @Override
      public Object invoke(Object var1, Method var2, Object[] var3) {
         if (var2.getName().equals("addVertex") && var3 != null && var3.length == 4) {
            AeroTipTest.VERTS.add(new float[]{(Float)var3[1], (Float)var3[2], (Float)var3[3]});
         }

         return var1;
      }
   }
}
