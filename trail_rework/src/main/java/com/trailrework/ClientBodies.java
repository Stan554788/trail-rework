package com.trailrework;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import net.neoforged.fml.loading.FMLEnvironment;

/**
 * 0.16.1：客户端才有的「这一帧的物理体」表（{@code SonicBoom.live()}）。
 *
 * <h2>为什么需要这一层</h2>
 * {@code SonicBoom} 是纯客户端类（它自己就 import 了 {@code net.minecraft.client.multiplayer.ClientLevel}）。
 * 专用服务器上只要有一条代码路径<b>执行</b>到它，FML 的 {@code RuntimeDistCleaner} 就会拦下类加载：
 *
 * <pre>
 * java.lang.RuntimeException: Attempted to load class net/minecraft/client/multiplayer/ClientLevel
 *     for invalid dist DEDICATED_SERVER
 *     at com.trailrework.SonicCluster.membersOf(SonicCluster.java:37)
 *     at com.trailrework.SonicBoomServer.profileFor(SonicBoomServer.java:399)
 *     at com.trailrework.SableBlueprintAdapter.entryFor(SableBlueprintAdapter.java:241)
 * </pre>
 *
 * 0.16.0 及更早就是这样：**服务端用蓝图工具保存选区时**，蓝图桥要按簇键查音爆参数，
 * 于是走到客户端的 live 表上炸掉。异常被 {@code SableBlueprintAdapter} 兜住，只留一条 WARN，
 * 但后果是「蓝图里一个音爆参数都写不进去」。
 *
 * <h2>这一层怎么避免</h2>
 * 公共代码（蓝图、服务端参数表、簇计算）一律经这里取物理体：
 * <ul>
 *   <li>服务端 {@link #CLIENT} 是 false，直接返回空表 / null；</li>
 *   <li>引用 {@code SonicBoom} 的那一行只在客户端分支里，而 JVM 的方法符号解析是
 *       <b>首次执行</b>时才做的 —— 服务端永远不会执行到，也就永远不会加载 {@code ClientLevel}；</li>
 *   <li>返回类型是擦除后的 {@code Collection} / {@code SableSubLevels.Body}（后者本身双端安全），
 *       所以连常量池里都不会出现客户端类。</li>
 * </ul>
 */
final class ClientBodies {
   /** 这次运行有没有客户端世界；专用服务器 = false。 */
   private static final boolean CLIENT = resolve();

   private ClientBodies() {
   }

   /**
    * 三档判定，任何一档出问题都不抛异常（无头测试的 JVM 里 {@code FMLEnvironment.dist} 是 null）。
    *
    * <ol>
    *   <li>FML 引导过了（游戏里）：直接用 {@code dist} —— 专用服务器就是 false；</li>
    *   <li>没有 FML 引导（无头测试、工具 JVM）：看 {@code net.minecraft.client.Minecraft} 在不在 ——
    *       在就是客户端构建，不在就是服务端；</li>
    *   <li>连客户端类都加载不了（真服务器）：false。</li>
    * </ol>
    */
   private static boolean resolve() {
      try {
         net.neoforged.api.distmarker.Dist dist = FMLEnvironment.dist;
         if (dist != null) {
            return dist.isClient();
         }
      } catch (Throwable ignored) {
         // FML 还没/没能初始化，往下走
      }

      try {
         Class.forName("net.minecraft.client.Minecraft");
         return true;
      } catch (Throwable blocked) {
         return false;
      }
   }

   /** 走不走客户端这条线（画音爆云、簇的界面显示、结构指纹都要它）。 */
   static boolean available() {
      return CLIENT;
   }

   /** 这一帧的物理体表；服务端恒空。 */
   static Collection<SableSubLevels.Body> all() {
      return CLIENT ? SonicBoom.live().values() : List.of();
   }

   /** 按 UUID 取一个体；服务端恒 null。 */
   static SableSubLevels.Body get(UUID id) {
      if (!CLIENT || id == null) {
         return null;
      }

      return SonicBoom.live().get(id);
   }
}
