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

public final class RibbonCycleTest {
   private static final List<float[]> VERTS = new ArrayList<>();
   private static final List<Integer> ALPHAS = new ArrayList<>();

   public static void main(String[] var0) throws Exception {
      run("lifetime 200 (profile)", 200.0, -1.0, 1.5);
      run("lifetime 30  (block GUI -> 45 b trail)", 200.0, 30.0, 1.5);
      run("lifetime 20, slow 0.3 b/t", 200.0, 20.0, 0.3);
   }

   private static void run(String var0, double var1, double var3, double var5) throws Exception {
      TrailSettings var7 = TrailSettings.defaults("aero");
      var7.lifetimeTicks = var1;
      var7.fadeInTicks = 20.0;
      var7.neckTicks = 2.0;
      var7.widthStart = 0.08;
      var7.widthEnd = 0.62;
      var7.alphaMax = 120.0;
      var7.fadeExponent = 1.25;
      var7.maxSamples = 220;
      var7.renderDistance = 8192.0;
      var7.resampleStep = 0.6;
      var7.driftHorizontalMin = 0.0;
      var7.driftHorizontalMax = 0.0;
      var7.driftVerticalMin = 0.0;
      var7.driftVerticalMax = 0.0;
      TrailStore.clear();
      long var8 = 1073741835L;
      double var10 = 0.0;
      StringBuilder var12 = new StringBuilder();
      double var13 = 0.0;
      double var15 = -1.0;

      for (int var17 = 0; var17 <= 200; var17++) {
         var10 += var5;
         double var18 = 0.2;
         TrailStore.push(null, var8, new Vec3(0.0, 0.0, var10), var7, var17, 1.0, 1.0, -1.0, -1, 0.0, var3, true, -1, (float)var18);
         TrailStore.tick(var17, null);
         Trail var20 = (Trail)TrailStore.view().get(var8);
         if (var20 == null) {
            var12.append("[").append(var17).append(":removed]");
         } else {
            double var21 = var17 + 0.5;
            VERTS.clear();
            ALPHAS.clear();
            invokeRender(var20, var21, 0.5F);
            double var23 = widthAtMiddle();
            if (var15 >= 0.0) {
               var13 = Math.max(var13, Math.abs(var23 - var15));
            }

            var15 = var23;
            int var25 = 0;

            for (int var27 : ALPHAS) {
               var25 = Math.max(var25, var27);
            }

            if (var17 >= 40 && var17 <= 66) {
               var12.append(String.format("%d:w=%.3f/a=%d/n=%d/b=%d  ", var17, var23, var25, var20.samples().size(), var20.birthTick()));
            }
         }
      }

      System.out.println("=== " + var0 + "   max mid-width jump per tick = " + String.format("%.3f", var13));
      System.out.println(var12);
      System.out.println();
   }

   private static double widthAtMiddle() {
      if (VERTS.size() < 4) {
         return 0.0;
      } else {
         double var0 = Double.MAX_VALUE;
         double var2 = -Double.MAX_VALUE;

         for (float[] var5 : VERTS) {
            var0 = Math.min(var0, (double)var5[2]);
            var2 = Math.max(var2, (double)var5[2]);
         }

         double var12 = 0.5 * (var0 + var2);
         double var6 = Math.max(0.25, (var2 - var0) * 0.05);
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
         RibbonCycleTest.class.getClassLoader(), new Class[]{VertexConsumer.class}, new RibbonCycleTest.Handler()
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
            RibbonCycleTest.VERTS.add(new float[]{(Float)var3[1], (Float)var3[2], (Float)var3[3]});
         } else if (var2.getName().equals("setColor") && var3 != null && var3.length == 4) {
            RibbonCycleTest.ALPHAS.add((Integer)var3[3]);
         }

         return var1;
      }
   }
}
