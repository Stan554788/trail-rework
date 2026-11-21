package com.trailrework;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.trailrework.TrailStore.Trail;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

public final class RibbonFlashTest {
   private static final List<float[]> VERTS = new ArrayList<>();
   private static final double[] FRAMES = new double[]{0.15, 0.45, 0.75};

   public static void main(String[] var0) throws Exception {
      System.out.printf("%-46s %-22s %s%n", "scenario", "mid width min..max", "max jump / tick");
      report("R1 pushes every tick (baseline)", run(false, false));
      report("R1 pushes stop for 12 ticks at 60", run(true, false));
      report("R2 fade time flaps 30 <-> 200", run(false, true));
   }

   private static void report(String var0, double[][] var1) {
      double var2 = Double.MAX_VALUE;
      double var4 = -Double.MAX_VALUE;
      double var6 = 0.0;
      double var8 = -1.0;

      for (double[] var13 : var1) {
         if (!(var13[0] < 80.0)) {
            double var14 = var13[1];
            if (!(var14 <= 0.0)) {
               var2 = Math.min(var2, var14);
               var4 = Math.max(var4, var14);
               if (var8 >= 0.0) {
                  var6 = Math.max(var6, Math.abs(var14 - var8));
               }

               var8 = var14;
            }
         }
      }

      System.out.printf("%-46s %6.3f .. %6.3f        %6.3f%n", var0, var2, var4, var6);
   }

   private static double[][] run(boolean var0, boolean var1) throws Exception {
      TrailSettings var2 = TrailSettings.defaults("aero");
      var2.lifetimeTicks = 200.0;
      var2.fadeInTicks = 20.0;
      var2.neckTicks = 2.0;
      var2.widthStart = 0.08;
      var2.widthEnd = 0.62;
      var2.alphaMax = 120.0;
      var2.fadeExponent = 1.25;
      var2.maxSamples = 220;
      var2.renderDistance = 8192.0;
      var2.resampleStep = 0.6;
      var2.driftHorizontalMin = 0.0;
      var2.driftHorizontalMax = 0.0;
      var2.driftVerticalMin = 0.0;
      var2.driftVerticalMax = 0.0;
      TrailStore.clear();
      long var3 = 1073741845L;
      double var5 = 0.0;
      java.util.List<double[]> var7 = new ArrayList<>();

      for (int var8 = 0; var8 <= 140; var8++) {
         boolean var9 = var0 && var8 >= 60 && var8 < 72;
         if (!var9) {
            var5++;
            double var10 = var1 ? (var8 % 2 == 0 ? 30.0 : 200.0) : 30.0;
            TrailStore.push(null, var3, new Vec3(0.0, 0.0, var5), var2, var8, 1.0, 1.0, -1.0, -1, 0.0, var10, true, -1, 0.2F);
         }

         TrailStore.tick(var8, null);
         Trail var18 = (Trail)TrailStore.view().get(var3);
         if (var18 != null) {
            for (double var14 : FRAMES) {
               double var16 = var8 + var14;
               VERTS.clear();
               invokeRender(var18, var16, (float)var14);
               var7.add(new double[]{var16, widthNearHead(), 0.0});
            }
         }
      }

      return var7.toArray(new double[0][]);
   }

   private static double widthNearHead() {
      if (VERTS.size() < 4) {
         return -1.0;
      } else {
         double var0 = Double.MAX_VALUE;
         double var2 = -Double.MAX_VALUE;

         for (float[] var5 : VERTS) {
            var0 = Math.min(var0, (double)var5[2]);
            var2 = Math.max(var2, (double)var5[2]);
         }

         double var12 = var2 - 1.2;
         double var6 = 0.8;
         double var8 = 0.0;

         for (float[] var11 : VERTS) {
            if (Math.abs(var11[2] - var12) <= var6) {
               var8 = Math.max(var8, (double)Math.abs(var11[0]));
            }
         }

         return var8;
      }
   }

   private static void invokeRender(Trail var0, double var1, float var3) throws Exception {
      VertexConsumer var4 = (VertexConsumer)Proxy.newProxyInstance(
         RibbonFlashTest.class.getClassLoader(), new Class[]{VertexConsumer.class}, new RibbonFlashTest.Handler()
      );
      Method var5 = Class.forName("com.trailrework.TrailRenderer")
         .getDeclaredMethod("renderTrail", Matrix4f.class, VertexConsumer.class, Trail.class, Vec3.class, double.class, float.class);
      var5.setAccessible(true);
      var5.invoke(null, new Matrix4f(), var4, var0, new Vec3(0.0, 0.0, -60.0), var1, var3);
   }

   private static final class Handler implements InvocationHandler {
      @Override
      public Object invoke(Object var1, Method var2, Object[] var3) {
         if (var2.getName().equals("addVertex") && var3 != null && var3.length == 4) {
            RibbonFlashTest.VERTS.add(new float[]{(Float)var3[1], (Float)var3[2], (Float)var3[3]});
         }

         return var1;
      }
   }
}
