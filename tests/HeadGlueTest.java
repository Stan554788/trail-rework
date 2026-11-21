package com.trailrework;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.trailrework.TrailStore.Sample;
import com.trailrework.TrailStore.Trail;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

public final class HeadGlueTest {
   private static final List<float[]> VERTS = new ArrayList<>();

   public static void main(String[] var0) throws Exception {
      TrailSettings var1 = TrailSettings.defaults("missile");
      var1.fadeInTicks = 3.0;
      var1.neckTicks = 2.0;
      var1.widthStart = 0.6;
      var1.widthEnd = 4.5;
      Trail var2 = new Trail(var1);
      set(var2, "headLive", true);
      set(var2, "headPosition", new Vec3(0.0, 0.0, 0.0));
      set(var2, "headVelocity", new Vec3(0.0, 0.0, 3.0));
      set(var2, "headTick", 100L);
      set(var2, "birthTick", 40L);
      Sample var3 = new Sample(new Vec3(0.0, 0.0, 0.0), Vec3.ZERO, 100.0, false, 0.0);
      Sample[] var4 = new Sample[]{var3};
      Vec3[] var5 = new Vec3[]{new Vec3(0.0, 0.0, 0.0)};
      Vec3[] var6 = new Vec3[]{new Vec3(1.0, 0.0, 0.0)};
      double[] var7 = new double[]{0.0};
      double[] var8 = new double[]{1.0};
      double[] var9 = new double[]{1.0};
      VertexConsumer var10 = (VertexConsumer)Proxy.newProxyInstance(
         HeadGlueTest.class.getClassLoader(), new Class[]{VertexConsumer.class}, new HeadGlueTest.Handler()
      );
      Method var11 = Class.forName("com.trailrework.TrailRenderer")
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
      var11.setAccessible(true);
      var11.invoke(null, new Matrix4f(), var10, var2, new Vec3(0.0, 0.0, -30.0), 100.5, 0.5F, var4, var5, var6, var7, var8, var9, 1);
      float var12 = -1.0E9F;
      float var13 = 1.0E9F;
      float var14 = -1.0E9F;
      boolean var15 = false;

      for (float[] var17 : VERTS) {
         for (float var21 : var17) {
            if (Float.isNaN(var21) || Float.isInfinite(var21)) {
               var15 = true;
            }
         }

         var12 = Math.max(var12, var17[2]);
         var13 = Math.min(var13, var17[2]);
         var14 = Math.max(var14, var17[0]);
      }

      System.out.println("quad vertices=" + VERTS.size() + " nan=" + var15);
      System.out.println("tip z (expected 1.5) = " + var12 + "  base z = " + var13 + "  half width = " + var14);
   }

   private static void set(Object var0, String var1, Object var2) throws Exception {
      Field var3 = var0.getClass().getDeclaredField(var1);
      var3.setAccessible(true);
      var3.set(var0, var2);
   }

   private static final class Handler implements InvocationHandler {
      @Override
      public Object invoke(Object var1, Method var2, Object[] var3) {
         if (var2.getName().equals("addVertex") && var3 != null && var3.length == 4) {
            HeadGlueTest.VERTS.add(new float[]{(Float)var3[1], (Float)var3[2], (Float)var3[3]});
         }

         if (var2.getName().equals("addVertex") && var3 != null && var3.length == 3) {
            HeadGlueTest.VERTS.add(new float[]{(Float)var3[0], (Float)var3[1], (Float)var3[2]});
         }

         return var1;
      }
   }
}
