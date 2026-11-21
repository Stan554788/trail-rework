package com.trailrework;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.UUID;

/**
 * 音爆的桥：把 payload 递给 Create: Flight Control（声音），以及把它自己判定的音爆接过来（锥形）。
 *
 * <p>包的可见性：{@link #observePayload} 要给 {@code com.trailrework.mixin.SonicBoomCloudPayloadMixin}
 * 调用，所以类是 public 的；其余方法仍是包内可见。
 *
 * <p>0.8.0 起视觉不再走这里：音爆锥由 {@link SonicCone} 用尾迹自己的渲染层画，对方那 3000+ 个云雾粒子被
 * {@code mixin/SonicCloudParticleBlockMixin} 在入口掐掉了。之所以还调它的 {@code addCloud}，是因为音效
 * （含「玩家站在这条船上、第一人称」时换的那一版驾驶舱音轨）就在那个方法里，而且它的音量/音高算法、
 * 音源位置换算都已经写好了，借过来比我们自己拼一遍更稳。
 *
 * <p>「搬运」的具体含义：那个 mod 的链路是
 * <ul>
 *   <li>{@code ace.flight.network.SonicBoomCloudPayload} —— 一条 13 个字段的记录：物理体 UUID、局部锚点、
 *       局部前向、锥口半径、锥长、分段数、存活 tick、音量、音高；</li>
 *   <li>{@code ace.flight.neoforge.client.sonic.SonicBoomClientEffects.addCloud(payload)} —— 收到它之后
 *       撒粒子（现在被掐掉）并 {@code playBoomSound}。</li>
 * </ul>
 *
 * <p>那两个类型在它的 jar 里，而 trail_rework 的编译期 classpath 上没有第三方 mod，所以这里用反射：
 * 抓到「记录的构造器 + addCloud + 记录的 10 个访问器」这些句柄。它没装（或者以后改了签名）就整体静默关掉，
 * 只记一条日志 —— 音效没有，锥子照画。
 */
public final class SonicBoomBridge {
   private static boolean resolved;
   private static boolean available;
   private static boolean logged;
   private static Constructor<?> payloadConstructor;
   private static Method addCloud;
   private static Method payloadBody;
   private static Method payloadAnchorX;
   private static Method payloadAnchorY;
   private static Method payloadAnchorZ;
   private static Method payloadForwardX;
   private static Method payloadForwardY;
   private static Method payloadForwardZ;
   private static Method payloadRadius;
   private static Method payloadLength;
   private static Method payloadLifetime;
   private static boolean readLogged;

   private SonicBoomBridge() {
   }

   /** 特效端在不在（音爆能不能真的画出来）。 */
   static boolean available() {
      return resolve();
   }

   /**
    * 飞控计算机自己判定的一次音爆（{@code SonicBoomCloudPayload} 客户端解包时被混入抓到）。
    *
    * <p>读的是那条记录的 10 个字段：体 UUID、局部锚点、局部前向、锥口半径、锥长、寿命。
    * 读出来直接交给 {@link SonicBoom#onExternalBoom} —— 它负责「同一趟不重复」和把锥画出来。
    *
    * @return true = 这次音爆由我们接手画了锥
    */
   public static boolean observePayload(Object payload) {
      if (payload == null) {
         return false;
      }

      try {
         if (payloadBody == null) {
            Class<?> type = payload.getClass();
            payloadBody = type.getMethod("subLevelId");
            payloadAnchorX = type.getMethod("anchorX");
            payloadAnchorY = type.getMethod("anchorY");
            payloadAnchorZ = type.getMethod("anchorZ");
            payloadForwardX = type.getMethod("forwardX");
            payloadForwardY = type.getMethod("forwardY");
            payloadForwardZ = type.getMethod("forwardZ");
            payloadRadius = type.getMethod("radius");
            payloadLength = type.getMethod("length");
            payloadLifetime = type.getMethod("lifetimeTicks");
         }

         UUID body = (UUID)payloadBody.invoke(payload);
         double anchorX = (Double)payloadAnchorX.invoke(payload);
         double anchorY = (Double)payloadAnchorY.invoke(payload);
         double anchorZ = (Double)payloadAnchorZ.invoke(payload);
         double forwardX = (Double)payloadForwardX.invoke(payload);
         double forwardY = (Double)payloadForwardY.invoke(payload);
         double forwardZ = (Double)payloadForwardZ.invoke(payload);
         double radius = (Float)payloadRadius.invoke(payload);
         double length = (Float)payloadLength.invoke(payload);
         int lifetime = (Integer)payloadLifetime.invoke(payload);
         return SonicBoom.onExternalBoom(body, anchorX, anchorY, anchorZ, forwardX, forwardY, forwardZ, radius, length, lifetime);
      } catch (Throwable error) {
         if (!readLogged) {
            readLogged = true;
            TrailRework.LOGGER.warn("[trail_rework] reading a create_flight_control sonic boom payload failed", error);
         }

         return false;
      }
   }

   /**
    * 让那个 mod 放一次音爆的声音（它的粒子已被 mixin 掐掉）。
    *
    * @param id      物理体 UUID（客户端渲染时用它找位姿，云雾会跟着这个体走）
    * @param ax      锚点，**体局部坐标**
    * @param fx      前向，**体局部坐标**的单位向量（锥尖朝它）
    * @param radius  锥口半径（格）
    * @param length  锥长（格）
    * @param segments 锥面分段数
    * @param lifetimeTicks 云雾存活时间
    * @param volume  音效基础音量
    * @param pitch   音效音高
    */
   static boolean spawn(
      UUID id,
      double ax,
      double ay,
      double az,
      double fx,
      double fy,
      double fz,
      float radius,
      float length,
      int segments,
      int lifetimeTicks,
      float volume,
      float pitch
   ) {
      if (!resolve()) {
         return false;
      }

      try {
         Object payload = payloadConstructor.newInstance(
            id, ax, ay, az, fx, fy, fz, radius, length, segments, lifetimeTicks, volume, pitch
         );
         addCloud.invoke(null, payload);
         return true;
      } catch (Throwable error) {
         if (!logged) {
            logged = true;
            TrailRework.LOGGER.warn("[trail_rework] create_flight_control sonic boom call failed, keep going without it", error);
         }

         return false;
      }
   }

   private static boolean resolve() {
      if (resolved) {
         return available;
      }

      resolved = true;
      try {
         Class<?> payload = Class.forName("ace.flight.network.SonicBoomCloudPayload");
         Class<?> effects = Class.forName("ace.flight.neoforge.client.sonic.SonicBoomClientEffects");
         payloadConstructor = payload.getConstructor(
            UUID.class,
            double.class,
            double.class,
            double.class,
            double.class,
            double.class,
            double.class,
            float.class,
            float.class,
            int.class,
            int.class,
            float.class,
            float.class
         );
         addCloud = effects.getMethod("addCloud", payload);
         available = true;
         TrailRework.LOGGER.info(
            "[trail_rework] sonic boom borrows create_flight_control's cloud: {}.addCloud({}) -> ready",
            effects.getSimpleName(),
            payload.getSimpleName()
         );
      } catch (Throwable error) {
         TrailRework.LOGGER.info(
            "[trail_rework] sonic boom needs Create: Flight Control's cloud effect, which is not available here ({})", error.toString()
         );
      }

      return available;
   }
}
