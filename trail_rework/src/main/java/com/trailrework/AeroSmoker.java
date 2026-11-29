package com.trailrework;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

/**
 * 0.20.2「拉烟器」：把 GUI 里那个开关绑到**真正的那台**气动尾迹发生器上。
 *
 * <p>为什么要这么绕：飞控把这个方块的菜单开在客户端时，菜单里<b>没有</b>方块坐标（
 * {@code AerodynamicTrailCreatorMenu} 的网络构造器把 blockEntity 传成 {@code null}），
 * 而物理体上的方块又不在主世界的 {@code ClientLevel} 里，所以「按玩家附近的方块坐标猜」这条路
 * 对它根本不成立（留存时间那个功能就是这么时灵时不灵的）。
 *
 * <p>但客户端其实拿得到方块实体本体：飞控自己的 {@code sampleCreators} 就是遍历
 * {@code ClientSubLevel.getPlot().getLoadedChunks()} 里的 {@code LevelChunk.getBlockEntities()} 拿到它们的。
 * 这里走同一条路：把每台发生器按它所在物理体的位姿换算到世界坐标，选离玩家眼睛最近、且落在视线 60 度内的那台，
 * 然后用 {@link TrailConfig#aeroKey} 算出它的尾迹 key —— 和采样侧（{@code AerodynamicTrailFxMixin}）
 * 算出来的 key 是同一个值，所以开关一定能落到那台发生器上，且子物理体飞到哪都跟着它。
 *
 * <p>全是反射：Sable 是运行时才在的第三方 mod，编译期不依赖它的任何类型（同 {@link SableSubLevels}）。
 */
public final class AeroSmoker {
   /** 飞控的气动尾迹发生器方块实体。 */
   private static final String CREATOR = "ace.flight.block.AerodynamicTrailCreatorBlockEntity";
   /** 只认这么远以内的发生器（方块离你最多几格，留足余量）。 */
   private static final double REACH = 16.0;
   /** 视线夹角余弦的接受门限：0.5 = 60 度。 */
   private static final double AIM_COS = 0.5;
   private static boolean resolved;
   private static boolean present;
   private static Method getPlot;
   private static Method getLoadedChunks;
   private static Method getChunk;

   private AeroSmoker() {
   }

   /** 一台看得见的发生器：尾迹 key + 世界坐标。 */
   private record Pick(long key, double x, double y, double z) {
   }

   /**
    * 玩家视线 / 身边那台发生器的尾迹 key，找不到返回 0。
    *
    * <p>优先取「落在视线 60 度内最近的那台」——你就是看着它右键开的 GUI；视线里没有才退化成「最近的」。
    */
   public static long nearestKey(Player player) {
      if (player == null) {
         return 0L;
      }

      List<Pick> found = scan();
      if (found.isEmpty()) {
         return 0L;
      }

      Vec3 eye = player.getEyePosition();
      Vec3 look = player.getLookAngle();
      Pick aimed = null;
      Pick nearest = null;
      double aimedDistance = Double.MAX_VALUE;
      double nearestDistance = Double.MAX_VALUE;
      for (Pick pick : found) {
         double dx = pick.x() - eye.x;
         double dy = pick.y() - eye.y;
         double dz = pick.z() - eye.z;
         double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
         if (distance > REACH) {
            continue;
         }

         if (distance < nearestDistance) {
            nearestDistance = distance;
            nearest = pick;
         }

         double aim = (dx * look.x + dy * look.y + dz * look.z) / Math.max(1.0E-4, distance);
         if (aim >= AIM_COS && distance < aimedDistance) {
            aimedDistance = distance;
            aimed = pick;
         }
      }

      Pick best = aimed != null ? aimed : nearest;
      return best == null ? 0L : best.key();
   }

   /** 切换玩家瞄准的那台发生器的拉烟开关；返回它的 key（0 = 附近没有发生器）。 */
   public static long toggleNearest(Player player) {
      long key = nearestKey(player);
      if (key != 0L) {
         TrailConfig.toggleAeroSmoker(key);
      }

      return key;
   }

   /** GUI / 命令里显示的三个字：开、关、找不到。 */
   public static String stateLabel(long key) {
      if (!TrailConfig.aeroSmokerFeature()) {
         return "停用";
      }

      if (key == 0L) {
         return "?";
      }

      return TrailConfig.aeroSmoker(key) ? "开" : "关";
   }

   /** 扫一遍这台客户端已知的所有物理体，收集其中的气动尾迹发生器。 */
   private static List<Pick> scan() {
      List<Pick> out = new ArrayList<>();
      net.minecraft.client.multiplayer.ClientLevel level = Minecraft.getInstance().level;
      if (level == null || !resolve()) {
         return out;
      }

      List<SableSubLevels.Body> bodies = new ArrayList<>();
      if (!SableSubLevels.snapshot(level, bodies)) {
         return out;
      }

      double[] world = new double[3];
      for (SableSubLevels.Body body : bodies) {
         for (BlockEntity entity : blockEntities(body.subLevel())) {
            if (entity == null || !CREATOR.equals(entity.getClass().getName())) {
               continue;
            }

            BlockPos pos = entity.getBlockPos();
            if (!SableSubLevels.toWorld(body.pose(), pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, world)) {
               continue;
            }

            out.add(new Pick(TrailConfig.aeroKey(body.id(), pos), world[0], world[1], world[2]));
         }
      }

      return out;
   }

   /** 一个物理体某一个 plot 里已经加载的方块实体（飞控自己也是这么捞的）。 */
   private static List<BlockEntity> blockEntities(Object subLevel) {
      List<BlockEntity> out = new ArrayList<>();
      if (subLevel == null) {
         return out;
      }

      try {
         Object plot = getPlot.invoke(subLevel);
         if (plot == null) {
            return out;
         }

         Collection<?> chunks = (Collection<?>)getLoadedChunks.invoke(plot);
         if (chunks == null) {
            return out;
         }

         for (Object holder : chunks) {
            if (holder == null) {
               continue;
            }

            Object chunk = getChunk.invoke(holder);
            if (!(chunk instanceof LevelChunk levelChunk)) {
               continue;
            }

            Map<BlockPos, BlockEntity> entities = levelChunk.getBlockEntities();
            if (entities != null) {
               out.addAll(entities.values());
            }
         }
      } catch (Throwable ignored) {
         // Sable 又换 API 了：就不找了，GUI 上显示「?」，其余功能不受影响
      }

      return out;
   }

   private static boolean resolve() {
      if (resolved) {
         return present;
      }

      resolved = true;
      try {
         Class<?> holder = Class.forName("dev.ryanhcode.sable.sublevel.plot.PlotChunkHolder");
         getChunk = holder.getMethod("getChunk");
         Class<?> plot = Class.forName("dev.ryanhcode.sable.sublevel.plot.ClientLevelPlot");
         getLoadedChunks = plot.getMethod("getLoadedChunks");
         Class<?> subLevel = Class.forName("dev.ryanhcode.sable.sublevel.ClientSubLevel");
         getPlot = subLevel.getMethod("getPlot");
         present = true;
      } catch (Throwable error) {
         present = false;
         // 只报一次：Sable 换 API 了，GUI 上那个按钮会显示「?」而不是静默失灵
         TrailRework.LOGGER.warn(
            "[trail_rework] smoker cannot read the sub level plots, the GUI switch will show '?': {}", error.toString()
         );
      }

      return present;
   }
}
