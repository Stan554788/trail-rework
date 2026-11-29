package com.trailrework;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.trailrework.TrailStore.Sample;
import com.trailrework.TrailStore.Trail;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

public final class LengthGradientTest {
   private static final List<double[]> VERTS = new ArrayList<>();
   private static double pendingX;
   private static double pendingY;
   private static double pendingZ;

   public static void main(String[] var0) throws Exception {
      TrailSettings var1 = aeroSettings();
      System.out
         .println(
            "gradient="
               + var1.gradient
               + " ramp="
               + var1.rampLength
               + " width="
               + var1.widthStart
               + "->"
               + var1.widthEnd
               + " alphaMax="
               + var1.alphaMax
               + " headFrac="
               + var1.headAlphaFraction
               + " fadeIn="
               + var1.fadeInTicks
               + " neck="
               + var1.neckTicks
               + " life="
               + var1.lifetimeTicks
         );
      profile("1.5 b/t", var1, 1.5);
      profile("0.5 b/t", var1, 0.5);
      profile("3.0 b/t", var1, 3.0);
      timeInvariance("steady", var1, false, false);
      timeInvariance("push gap at tick 100..112", var1, true, false);
      timeInvariance("fade time flaps 30/200", var1, false, true);
      StringBuilder var2 = new StringBuilder();

      for (double var3 = 0.0; var3 <= 1.0001; var3 += 0.05) {
         var2.append(String.format("%.0f%%:%.2f/%.2fx  ", var3 * 100.0, var1.lifeFade(var3), var1.dissolveWiden(var3)));
      }

      System.out.println("=== dissolve (alpha x / width x) with life_fade_start=" + var1.lifeFadeStart + " spread=" + var1.dissolveSpread);
      System.out.println(var2);
      appearance("ramp_exponent 2.0 (new)", var1);
      TrailSettings var5 = aeroSettings();
      var5.rampExponent = 1.0;
      appearance("ramp_exponent 1.0 (old, for comparison)", var5);
      tailProfile(var1);
      taperProfile(var1);
      offsetCheck(var1, 4.0);
   }

   private static TrailSettings aeroSettings() throws IOException {
      String var0 = Files.readString(configPath(), StandardCharsets.UTF_8);
      TrailSettings var1 = TrailSettings.defaults("aero");
      var1.read(JsonParser.parseString(var0).getAsJsonObject().getAsJsonObject("profiles").getAsJsonObject("aero"));
      // this test measures the DISTANCE ramp geometry (taper / 40 block profile). 0.20.4 曾把出货配置换成按年龄
      // （ramp_ticks 8），这里显式钉回按距离；0.21.8 起出货配置本来也是按距离（ramp_ticks 0），AeroScopeTest 覆盖它。
      var1.rampTicks = 0.0;
      var1.driftHorizontalMin = 0.0;
      var1.driftHorizontalMax = 0.0;
      var1.driftVerticalMin = 0.0;
      var1.driftVerticalMax = 0.0;
      return var1;
   }

   private static Path configPath() {
      String var0 = System.getProperty("trailrework.config");
      java.util.List<Path> var1 = new ArrayList<>();
      if (var0 != null && !var0.isBlank()) {
         var1.add(Path.of(var0));
      }

      var1.add(Path.of("dist", "trail_rework.default.json"));
      var1.add(Path.of("trail_rework", "src", "main", "resources", "trail_rework.default.json"));

      for (Path var3 : var1) {
         if (Files.isRegularFile(var3)) {
            System.out.println("config = " + var3.toAbsolutePath());
            return var3;
         }
      }

      throw new IllegalStateException("cannot find trail_rework.default.json, tried " + var1);
   }

   private static void appearance(String var0, TrailSettings var1) throws Exception {
      var1.driftHorizontalMin = 0.0;
      var1.driftHorizontalMax = 0.0;
      var1.driftVerticalMin = 0.0;
      var1.driftVerticalMax = 0.0;
      TrailStore.clear();
      long var2 = 1073741868L;
      double var4 = 0.0;
      StringBuilder var6 = new StringBuilder();

      for (int var7 = 0; var7 <= 34; var7++) {
         TrailStore.push(null, var2, new Vec3(0.0, 0.0, ++var4), var1, var7, 1.0, 1.0, -1.0, -1, 0.0, -1.0, true, -1, 0.2F);
         TrailStore.tick(var7, null);
         Trail var8 = (Trail)TrailStore.view().get(var2);
         if (var8 != null) {
            double var9 = var7 + 0.5;
            VERTS.clear();
            render(var8, var9, 0.5F);
            double var11 = ((Sample)var8.samples().peekLast()).position().z;
            double var13 = 0.0;
            double var15 = 0.0;

            for (double[] var18 : VERTS) {
               var13 = Math.max(var13, Math.abs(var18[0]));
               var15 = Math.max(var15, var18[3]);
            }

            if (var7 <= 22) {
               var6.append(String.format("%d:%.3f/%.0f ", var7, var13, var15));
            }
         }
      }

      System.out.println("=== appearance at 1.5 b/t, " + var0 + "   (tick:maxHalfWidth/maxAlpha)");
      System.out.println(var6);
   }

   private static void tailProfile(TrailSettings var0) throws Exception {
      TrailStore.clear();
      long var1 = 1073741869L;
      double var3 = 0.0;
      short var5 = 260;

      for (int var6 = 0; var6 <= var5; var6++) {
         TrailStore.push(null, var1, new Vec3(0.0, 0.0, ++var3), var0, var6, 1.0, 1.0, -1.0, -1, 0.0, -1.0, true, -1, 0.2F);
         TrailStore.tick(var6, null);
      }

      Trail var27 = (Trail)TrailStore.view().get(var1);
      double var7 = ((Sample)var27.samples().peekLast()).position().z;
      VERTS.clear();
      render(var27, var5 + 0.5, 0.5F);
      StringBuilder var9 = new StringBuilder();
      double var10 = -1.0;
      double var12 = 0.0;

      for (int var14 = 15; var14 <= 20; var14++) {
         double var15 = var14 * 15.0;
         double var17 = var15 + 15.0;
         double var19 = 0.0;
         double var21 = 0.0;

         for (double[] var24 : VERTS) {
            double var25 = var7 - var24[2];
            if (var25 >= var15 && var25 < var17) {
               var19 = Math.max(var19, Math.abs(var24[0]));
               var21 = Math.max(var21, var24[3]);
            }
         }

         var9.append(String.format("%.0f-%.0fm:%.3f/%.0f  ", var15, var17, var19, var21));
         if (var10 > 0.0) {
            var12 = Math.max(var12, Math.abs(var19 - var10));
         }

         var10 = var19;
      }

      System.out.println("=== tail dissolve, distance behind emitter (half width / alpha), steady state at 1.5 b/t");
      System.out.println(var9 + "  (alpha must reach 0 while width grows)");
   }

   private static void taperProfile(TrailSettings var0) throws Exception {
      TrailStore.clear();
      long var1 = 1073741870L;
      double var3 = 0.0;

      for (int var5 = 0; var5 <= 260; var5++) {
         var3 += 0.25;
         TrailStore.push(null, var1, new Vec3(0.0, 0.0, var3), var0, var5, 1.0, 1.0, -1.0, -1, 0.0, -1.0, true, -1, 0.2F);
         TrailStore.tick(var5, null);
      }

      Trail var21 = (Trail)TrailStore.view().get(var1);
      double var6 = ((Sample)var21.samples().peekLast()).position().z;
      VERTS.clear();
      render(var21, 260.5, 0.5F);
      StringBuilder var8 = new StringBuilder();
      double var9 = -1.0;
      double var11 = 0.0;

      for (double var13 = 0.0; var13 <= 6.0; var13 += 0.25) {
         double var15 = 0.0;
         double var17 = 0.0;

         for (double[] var20 : VERTS) {
            if (Math.abs(var6 - var20[2] - var13) <= 0.13) {
               var15 = Math.max(var15, Math.abs(var20[0]));
               var17 = Math.max(var17, var20[3]);
            }
         }

         if (var9 >= 0.0) {
            var11 = Math.max(var11, Math.abs(var15 - var9));
         }

         var9 = var15;
         var8.append(String.format("%.2f:%.4f/%.0f ", var13, var15, var17));
      }

      System.out.println("=== pointed start (taper_length=" + var0.taperLength + "): behind:width/alpha");
      System.out.println(var8);
      System.out.println("   max step between adjacent 0.25 block samples = " + String.format("%.4f", var11));
   }

   private static void offsetCheck(TrailSettings var0, double var1) throws Exception {
      TrailStore.clear();
      long var3 = 1073741871L;
      double var5 = 0.0;
      double var7 = 0.0;
      double var9 = 0.0;
      Vec3 var11 = null;
      double var12 = -1.0;
      double var14 = 0.0;
      double var16 = 0.0;
      double var18 = 1.0E9;

      for (int var20 = 0; var20 <= 200; var20++) {
         var5 += Math.toRadians(8.0);
         var7 += Math.sin(var5) * 1.5;
         var9 += Math.cos(var5) * 1.5;
         Vec3 var21 = new Vec3(var7, 0.0, var9);
         if (var11 != null) {
            Vec3 var22 = var21.subtract(var11).normalize();
            Vec3 var23 = var21.subtract(var22.scale(var1));
            TrailStore.push(null, var3, var23, var0, var20, 1.0, 1.0, -1.0, -1, 0.0, -1.0, true, -1, 0.2F);
            TrailStore.tick(var20, null);
            Trail var24 = (Trail)TrailStore.view().get(var3);
            if (var24 != null) {
               Vec3 var25 = ((Sample)var24.samples().peekLast()).position();
               double var26 = var25.distanceTo(var21);
               var16 = Math.max(var16, var26);
               var18 = Math.min(var18, var26);
               double var28 = var25.subtract(var21).dot(var22);
               if (var12 > -1.0) {
                  var14 = Math.max(var14, Math.abs(var28 - var12));
               }

               var12 = var28;
            }
         }

         var11 = var21;
      }

      System.out
         .println(
            "=== "
               + var1
               + " block shift on an 8 deg/tick turn: distance head..emitter = "
               + String.format("%.3f .. %.3f", var18, var16)
               + "  (target "
               + var1
               + "), head step jitter = "
               + String.format("%.4f", var14)
         );
   }

   private static void profile(String var0, TrailSettings var1, double var2) throws Exception {
      TrailStore.clear();
      long var4 = 1073741865L;
      double var6 = 0.0;
      int var8 = (int)Math.max(220.0, 240.0 / Math.max(0.2, var2));

      for (int var9 = 0; var9 <= var8; var9++) {
         var6 += var2;
         TrailStore.push(null, var4, new Vec3(0.0, 0.0, var6), var1, var9, 1.0, 1.0, -1.0, -1, 0.0, -1.0, true, -1, 0.2F);
         TrailStore.tick(var9, null);
      }

      Trail var19 = (Trail)TrailStore.view().get(var4);
      double var10 = ((Sample)var19.samples().peekLast()).position().z;
      VERTS.clear();
      render(var19, var8 + 0.5, 0.5F);
      double[] var12 = new double[32];
      double[] var13 = new double[32];

      for (double[] var15 : VERTS) {
         double var16 = var10 - var15[2];
         if (var16 < 0.0) {
            var16 = 0.0;
         }

         int var18 = (int)(var16 / 2.0);
         if (var18 >= 0 && var18 < var12.length) {
            var12[var18] = Math.max(var12[var18], Math.abs(var15[0]));
            var13[var18] = Math.max(var13[var18], var15[3]);
         }
      }

      StringBuilder var20 = new StringBuilder();

      for (int var21 = 0; var21 < 24; var21++) {
         var20.append(String.format("%d:%.2f/%.0f  ", var21 * 2, var12[var21], var13[var21]));
      }

      System.out.println("=== " + var0 + " (head z=" + String.format("%.0f", var10) + ", samples=" + var19.samples().size() + ")");
      System.out.println(var20);
      double var22 = 0.0;

      for (int var17 = 1; var17 < 30; var17++) {
         var22 = Math.max(var22, Math.abs(var12[var17] - var12[var17 - 1]));
      }

      System.out
         .println(
            "   max width jump between 2 block bins = "
               + String.format("%.4f", var22)
               + "   width@38="
               + String.format("%.3f", var12[19])
               + "  width@40="
               + String.format("%.3f", var12[20])
               + "  width@44="
               + String.format("%.3f", var12[22])
               + "  width@60+="
               + String.format("%.3f", var12[30])
         );
   }

   private static void timeInvariance(String var0, TrailSettings var1, boolean var2, boolean var3) throws Exception {
      TrailStore.clear();
      long var4 = 1073741866L;
      double var6 = 0.0;
      double var8 = -1.0;
      double var10 = 0.0;

      for (int var12 = 0; var12 <= 300; var12++) {
         boolean var13 = var2 && var12 >= 100 && var12 < 112;
         if (!var13) {
            var6++;
            double var14 = var3 ? (var12 % 2 == 0 ? 30.0 : 200.0) : -1.0;
            TrailStore.push(null, var4, new Vec3(0.0, 0.0, var6), var1, var12, 1.0, 1.0, -1.0, -1, 0.0, var14, true, -1, 0.2F);
         }

         TrailStore.tick(var12, null);
         Trail var21 = (Trail)TrailStore.view().get(var4);
         if (var21 != null && var21.samples().size() >= 3) {
            double var15 = ((Sample)var21.samples().peekLast()).position().z;
            VERTS.clear();
            render(var21, var12 + 0.5, 0.5F);
            double var17 = 0.0;

            for (double[] var20 : VERTS) {
               if (Math.abs(var15 - var20[2] - 5.0) <= 0.75) {
                  var17 = Math.max(var17, Math.abs(var20[0]));
               }
            }

            if (var12 > 60 && var17 > 0.0) {
               if (var8 > 0.0) {
                  var10 = Math.max(var10, Math.abs(var17 - var8));
               }

               var8 = var17;
            }
         }
      }

      System.out
         .println(
            "=== "
               + var0
               + ": width 5 blocks behind the head changes at most "
               + String.format("%.5f", var10)
               + " per tick over 240 ticks (value = "
               + String.format("%.3f", var8)
               + ")"
         );
   }

   private static void render(Trail var0, double var1, float var3) throws Exception {
      VertexConsumer var4 = (VertexConsumer)Proxy.newProxyInstance(
         LengthGradientTest.class.getClassLoader(), new Class[]{VertexConsumer.class}, new LengthGradientTest.H()
      );
      Method var5 = Class.forName("com.trailrework.TrailRenderer")
         .getDeclaredMethod("renderTrail", Matrix4f.class, VertexConsumer.class, Trail.class, Vec3.class, double.class, float.class);
      var5.setAccessible(true);
      var5.invoke(null, new Matrix4f(), var4, var0, new Vec3(0.0, 0.0, -120.0), var1, var3);
   }

   private static final class H implements InvocationHandler {
      @Override
      public Object invoke(Object var1, Method var2, Object[] var3) {
         if (var2.getName().equals("addVertex") && var3 != null && var3.length == 4) {
            LengthGradientTest.pendingX = ((Float)var3[1]).floatValue();
            LengthGradientTest.pendingY = ((Float)var3[2]).floatValue();
            LengthGradientTest.pendingZ = ((Float)var3[3]).floatValue();
         } else if (var2.getName().equals("setColor") && var3 != null && var3.length == 4) {
            LengthGradientTest.VERTS
               .add(new double[]{LengthGradientTest.pendingX, LengthGradientTest.pendingY, LengthGradientTest.pendingZ, ((Integer)var3[3]).intValue()});
         }

         return var1;
      }
   }
}
