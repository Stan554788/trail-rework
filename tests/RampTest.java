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

public final class RampTest {
   private static final List<float[]> VERTS = new ArrayList<>();

   public static void main(String[] var0) throws Exception {
      TrailSettings var1 = TrailSettings.defaults("aero");
      var1.lifetimeTicks = 200.0;
      var1.fadeInTicks = 20.0;
      var1.neckTicks = 2.0;
      var1.widthStart = 0.08;
      var1.widthEnd = 0.62;
      var1.alphaMax = 120.0;
      var1.maxSamples = 220;
      var1.renderDistance = 8192.0;
      var1.driftHorizontalMin = 0.0;
      var1.driftHorizontalMax = 0.0;
      var1.driftVerticalMin = 0.0;
      var1.driftVerticalMax = 0.0;
      TrailStore.clear();
      long var2 = 1073741855L;
      double var4 = 0.0;
      StringBuilder var6 = new StringBuilder();
      double var7 = -1.0;
      double var9 = 0.0;

      for (int var11 = 0; var11 <= 60; var11++) {
         TrailStore.push(null, var2, new Vec3(0.0, 0.0, ++var4), var1, var11, 1.0, 1.0, -1.0, -1, 0.0, 30.0, true, -1, 0.2F);
         TrailStore.tick(var11, null);
         Trail var12 = (Trail)TrailStore.view().get(var2);
         if (var12 != null) {
            double var13 = var11 + 0.5;
            VERTS.clear();
            VertexConsumer var15 = (VertexConsumer)Proxy.newProxyInstance(RampTest.class.getClassLoader(), new Class[]{VertexConsumer.class}, new RampTest.H());
            Method var16 = Class.forName("com.trailrework.TrailRenderer")
               .getDeclaredMethod("renderTrail", Matrix4f.class, VertexConsumer.class, Trail.class, Vec3.class, double.class, float.class);
            var16.setAccessible(true);
            var16.invoke(null, new Matrix4f(), var15, var12, new Vec3(0.0, 0.0, -60.0), var13, 0.5F);
            double var17 = headWidth();
            if (var7 >= 0.0) {
               var9 = Math.max(var9, var7 - var17);
            }

            var7 = var17;
            if (var11 <= 26) {
               var6.append(String.format("%.3f ", var17));
            }
         }
      }

      System.out.println("head half width per tick (ease in): " + var6);
      System.out.println("largest single tick DIP after ramp = " + String.format("%.4f", var9));
   }

   private static double headWidth() {
      double var0 = -Double.MAX_VALUE;

      for (float[] var3 : VERTS) {
         var0 = Math.max(var0, (double)var3[2]);
      }

      double var6 = 0.0;

      for (float[] var5 : VERTS) {
         if (Math.abs(var5[2] - (var0 - 1.2)) <= 0.8) {
            var6 = Math.max(var6, (double)Math.abs(var5[0]));
         }
      }

      return var6;
   }

   private static final class H implements InvocationHandler {
      @Override
      public Object invoke(Object var1, Method var2, Object[] var3) {
         if (var2.getName().equals("addVertex") && var3 != null && var3.length == 4) {
            RampTest.VERTS.add(new float[]{(Float)var3[1], (Float)var3[2], (Float)var3[3]});
         }

         return var1;
      }
   }
}
