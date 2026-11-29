package com.trailrework;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * 0.11.0：音爆云的**服务端权威**实现（纯客户端 → 双端的核心那一半）。
 *
 * <p>为什么搬服务端：客户端只看得到「自己附近的、被同步过来的」物理体，所以别人在 700 格外超音速飞行
 * 时客户端根本没有那团云的触发条件；而且调整器的参数、蓝图的保存都是服务端的事。搬到服务端之后：
 * <ul>
 *   <li><b>判定</b>：服务端拿 {@code SubLevelContainer.getContainer(level).getAllSubLevels()} 的真实位姿，
 *       差分出真实速度（不是插值/外推过的快照），所以「破音速」只在真正发生的那一 tick 发生一次；</li>
 *   <li><b>生命周期</b>：云的寿命、超音速续命、掉速驳回都在这里算，然后发 {@code spawn / keep / dismiss}
 *       给这个维度里的所有玩家 —— 谁在附近谁就画，谁离得远也照样收得到（和尾迹一样远）；</li>
 *   <li><b>参数</b>：调整器（客户端）把「簇参数 + 结构指纹」整张表推到服务端（{@link SonicPayload#PROFILES}），
 *       服务端保存/放置蓝图时用的就是这张表（{@link SableBlueprintAdapter}）。</li>
 * </ul>
 *
 * <p>客户端仍然保留自己的触发逻辑，但一旦收到 {@code status(authoritative=1)} 就停用（{@link SonicBoom}）——
 * 这样「服务端没装本 mod」的服务器上，旧行为继续可用，不会因为升级 mod 就完全没云。
 */
final class SonicBoomServer {
   /** 每个体的测速窗口（体 UUID → 轨迹）。 */
   private static final Map<UUID, Track> TRACKS = new HashMap<>();
   /** 活着的云（体 UUID → 记录）。一个体同时最多一团。 */
   private static final Map<UUID, Cloud> CLOUDS = new LinkedHashMap<>();
   /** 客户端推上来的参数表：簇键（最小成员 UUID）→ 参数。 */
   private static final Map<String, CompoundTag> PROFILES = new LinkedHashMap<>();
   /** 结构指纹 → 参数（蓝图放出来时按形状写回）。 */
   private static final Map<String, CompoundTag> DESIGNS = new LinkedHashMap<>();
   private static int fired;
   private static int lastBodies;
   private static double lastSpeed = -1.0;
   private static long tick;
   private static int probeCounter;
   private static boolean armed;
   /** 0.13.0：给每团云抽一个形状种子（随 spawn 发下去，所有客户端用同一个）。 */
   private static final java.util.Random SHAPE_RANDOM = new java.util.Random();

   private SonicBoomServer() {
   }

   // ------------------------------------------------------------------------------------------
   // 服务端 tick
   // ------------------------------------------------------------------------------------------

   static void onServerTick(ServerTickEvent.Post event) {
      MinecraftServer server = event.getServer();
      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      if (server == null || settings == null || !settings.enabled) {
         TRACKS.clear();
         CLOUDS.clear();
         return;
      }

      tick++;
      int budget = Math.max(0, settings.maxPerTick);
      int bodies = 0;
      int firedNow = 0;

      for (ServerLevel level : server.getAllLevels()) {
         Sample sample = tick(level, settings, budget - firedNow);
         bodies += sample.bodies;
         firedNow += sample.fired;
      }

      lastBodies = bodies;

      // 0.11.1：第一次有玩家在线时留一行「服务端这边到底能不能干这活」——
      // 0.11.0 在专用服务器上一点日志都没有，云没了完全没法查。
      if (!armed && server.getPlayerList().getPlayerCount() > 0) {
         armed = true;
         TrailRework.LOGGER.info(
            "[trail_rework] server sonic boom armed: sable={} bodies={} threshold={}m/s avg={}t enabled={}",
            SableSubLevels.present() ? "ok" : "missing",
            bodies,
            String.format(Locale.ROOT, "%.0f", settings.speedThreshold),
            settings.averageTicks,
            settings.enabled
         );
         // 0.12.0：蓝图桥接也在这一行里报一次，省得「存不进蓝图」的时候还要猜它注册没注册
         TrailRework.LOGGER.info("[trail_rework] server blueprint bridge: {}", SableBlueprintAdapter.status());
      }

      // 0.11.1：每 20 tick 给所有客户端发一次自检回执（很小的一个 NBT），
      // 客户端 /trailrework status 直接显示，云不显示时一眼分出是哪一端的问题。
      if (++probeCounter >= 20) {
         probeCounter = 0;
         broadcastProbe(server, settings);
      }

      TRACKS.entrySet().removeIf(entry -> tick - entry.getValue().lastSeen > 200L);
   }

   /** 一个维度这一 tick 的统计（0.11.1：以前把「放了几次」当「有几个体」累加，日志里的 bodies 是错的）。 */
   private record Sample(int bodies, int fired) {
   }

   private static Sample tick(Level level, TrailConfig.SonicBoomSettings settings, int budget) {
      List<SableSubLevels.Body> snapshot = new ArrayList<>();
      if (!SableSubLevels.snapshot(level, snapshot)) {
         return new Sample(0, 0);
      }

      if (snapshot.isEmpty()) {
         return new Sample(0, 0);
      }

      double threshold = Math.max(1.0, settings.speedThreshold);
      int window = Math.max(2, settings.averageTicks);
      int firedHere = 0;

      for (SableSubLevels.Body body : snapshot) {
         Track track = TRACKS.computeIfAbsent(body.id(), ignored -> new Track());
         track.lastSeen = tick;
         track.pose(body.pose());
         // 0.11.1：速度改用**位姿位置**（pose.position）差分，不再用 boundingBox 的中心。
         //
         // 为什么：logicalPose().position() 在双端都必然是「世界坐标、每 tick 都动」，而 boundingBox()
         // 在不同 Sable 版本/环境下可能是体局部的盒子（专用服务器上就没跟更新过），那样中心不动 →
         // 测出 0 m/s → 超过阈值永远不成立 → 服务端一辈子不发 spawn，客户端又被告知「以服务端为准」，
         // 于是云彻底消失。位姿位置没有这个歧义。
         track.accept(tick, body.x(), body.y(), body.z(), window);
         if (!track.measured) {
            continue;
         }

         Cloud cloud = CLOUDS.get(body.id());
         if (track.speed >= threshold) {
            lastSpeed = track.speed;
            if (cloud != null) {
               // 0.12.0：**不再续命**（不再发 keep）。云就是 3~5 秒，超音速也不会延长；
               // 它到期后由下面那段清理逻辑收掉，同一趟超音速不会再补一团（track.above 还立着）。
            } else if (!track.above && tick >= track.cooldownUntil && budget - firedHere > 0) {
               if (!settings.suppressChildBodies || !hasBiggerCompanion(body, snapshot)) {
                  if (fire((ServerLevel)level, body, track, snapshot, settings)) {
                     track.above = true;
                     track.cooldownUntil = tick + Math.max(0, settings.cooldownTicks);
                     firedHere++;
                     fired++;
                  }
               } else {
                  track.above = true;
               }
            }

            track.above = true;
         } else if (SonicRules.release(track.speed, threshold)) {
            track.above = false;
            if (cloud != null) {
               CLOUDS.remove(body.id());
               SonicNetwork.toLevel((ServerLevel)level, new SonicPayload(SonicPayload.DISMISS, bodyTag(body.id())));
            }
         }
      }

      // 体不见了 / 寿命到点：一并收掉；还活着的每 pose_ticks 发一次世界位姿（0.14.0）
      Iterator<Map.Entry<UUID, Cloud>> iterator = CLOUDS.entrySet().iterator();
      while (iterator.hasNext()) {
         Map.Entry<UUID, Cloud> entry = iterator.next();
         Cloud cloud = entry.getValue();
         if (!cloud.level.equals(level)) {
            continue;
         }

         SableSubLevels.Body alive = null;
         for (SableSubLevels.Body candidate : snapshot) {
            if (candidate.id().equals(entry.getKey())) {
               alive = candidate;
               break;
            }
         }

         if (alive == null || cloud.age() > cloud.life) {
            if (alive == null) {
               SonicNetwork.toLevel((ServerLevel)level, new SonicPayload(SonicPayload.DISMISS, bodyTag(entry.getKey())));
            }

            iterator.remove();
            continue;
         }

         // 0.14.0：远端客户端可能根本拿不到这个物理体（Sable 只同步附近的体），云就没法挂在体上。
         // 所以服务端把「世界锚点 + 世界朝向 + 速度」按 pose_ticks（默认 2 = 10 Hz）发下去。
         int poseTicks = Math.max(1, settings.poseTicks);
         if (tick - cloud.poseAt >= poseTicks) {
            cloud.poseAt = tick;
            sendPose((ServerLevel)level, alive, cloud);
         }
      }

      return new Sample(snapshot.size(), firedHere);
   }

   /**
    * 把一团云的**世界**位姿发下去（0.14.0）：锚点（体局部 → 世界）、朝向、以及这一 tick 的速度。
    *
    * <p>速度是给客户端在两次包之间外推用的：340 m/s 的飞机两个 tick 就飞 34 格，不外推的话云会一跳一跳。
    */
   private static void sendPose(ServerLevel level, SableSubLevels.Body body, Cloud cloud) {
      double[] world = new double[3];
      if (!SableSubLevels.toWorld(body.pose(), cloud.localAnchor[0], cloud.localAnchor[1], cloud.localAnchor[2], world)) {
         return;
      }

      double[] direction = new double[3];
      if (!SableSubLevels.directionToWorld(
         body.pose(), cloud.localForward[0], cloud.localForward[1], cloud.localForward[2], direction
      )) {
         return;
      }

      Track track = TRACKS.get(body.id());
      CompoundTag data = new CompoundTag();
      data.putString("body", body.id().toString());
      put3(data, "anchor", world);
      put3(data, "forward", direction);
      data.putDouble("vx", track == null ? 0.0 : track.vx);
      data.putDouble("vy", track == null ? 0.0 : track.vy);
      data.putDouble("vz", track == null ? 0.0 : track.vz);
      SonicNetwork.toLevel(level, new SonicPayload(SonicPayload.POSE, data));
   }

   private static boolean fire(
      ServerLevel level,
      SableSubLevels.Body body,
      Track track,
      List<SableSubLevels.Body> snapshot,
      TrailConfig.SonicBoomSettings settings
   ) {
      double[] worldForward = track.forward();
      if (worldForward == null) {
         return false;
      }

      // 参数：先按簇键查，再按结构指纹查（都是客户端推上来的那张表）
      List<UUID> members = SonicCluster.members(body.id(), snapshot, SonicCluster.linkDistance());
      CompoundTag profile = profileFor(members);
      double size = clamp(readDouble(profile, "size", 1.0), SonicProfiles.SIZE_MIN, SonicProfiles.SIZE_MAX);
      double taper = clamp(readDouble(profile, "taper", SonicProfiles.TAPER_DEFAULT), SonicProfiles.TAPER_MIN, SonicProfiles.TAPER_MAX);
      double density = clamp(readDouble(profile, "density", SonicProfiles.DENSITY_DEFAULT), SonicProfiles.DENSITY_MIN, SonicProfiles.DENSITY_MAX);
      // 0.19.0：全局 forward_offset 已删除 → 没有簇参数就是出厂 0.0（和客户端 SonicCone.spawn 同一个常量）
      double offset = clamp(
         readDouble(profile, "forward", SonicProfiles.FORWARD_DEFAULT), SonicProfiles.FORWARD_MIN, SonicProfiles.FORWARD_MAX
      );
      // 0.18.0：音爆云高度（世界 Y 偏移，格）—— 和客户端 SonicBoom.fire / 调整器预览用的是同一个规则
      double height = clamp(
         readDouble(profile, "height", settings.heightOffset), SonicProfiles.HEIGHT_MIN, SonicProfiles.HEIGHT_MAX
      );

      double[] local = new double[3];
      // 0.11.1：锚点用**位姿位置**换算，不用 boundingBox 中心。
      // 位姿位置对应的体局部坐标恰好就是 rotationPoint（`world = orientation * (local - rotationPoint) + position`
      // 里 local = rotationPoint 的那一点），也就是物理体的自身原点 —— 一定在体内，而且不依赖包围盒是
      // 世界空间还是体局部空间（0.11.0 用包围盒中心，服务端如果拿到的是局部盒，锚点会飞到一个完全无关的地方）。
      if (!SableSubLevels.toLocal(track.pose(), body.x(), body.y() + height, body.z(), local)) {
         return false;
      }

      double[] forward = new double[3];
      if (!SableSubLevels.directionToLocal(track.pose(), worldForward[0], worldForward[1], worldForward[2], forward)) {
         return false;
      }

      normalize(forward);

      double radius = SonicRules.radiusFor(body.largest(), settings) * size;
      double length = SonicRules.lengthFor(radius, settings) * SonicProfiles.shapeFromTaper(taper);
      if (radius < 1.0E-3 || length < 1.0E-3) {
         return false;
      }

      // 前移在体局部坐标里加（和客户端的 SonicCone.spawn 一致）
      local[0] += forward[0] * offset;
      local[1] += forward[1] * offset;
      local[2] += forward[2] * offset;
      int life = SonicRules.randomLife(settings);
      // 0.13.0：形状种子 —— 传种子而不是各个客户端自己抽，是为了让同一场空战里每个人看到的云长得一样。
      int shape = SHAPE_RANDOM.nextInt();
      if (shape == 0) {
         shape = 0x0BADF00D;
      }

      CompoundTag data = new CompoundTag();
      data.putString("body", body.id().toString());
      put3(data, "anchor", local);
      put3(data, "forward", forward);
      data.putDouble("radius", radius);
      data.putDouble("length", length);
      data.putInt("life", life);
      data.putDouble("density", density);
      data.putInt("seed", shape);
      SonicNetwork.toLevel(level, new SonicPayload(SonicPayload.SPAWN, data));

      CLOUDS.put(body.id(), new Cloud(level, tick, life, local, forward));
      // 第一声响一定留一行 INFO（不看 debug 开关）：这是「服务端到底判没判定出来」最直接的证据。
      if (fired == 1 || TrailConfig.debug()) {
         TrailRework.LOGGER.info(
            "[trail_rework] server sonic boom body={} speed={}m/s radius={}m life={}t",
            body.id(),
            String.format(Locale.ROOT, "%.0f", track.speed),
            String.format(Locale.ROOT, "%.2f", radius),
            life
         );
      }

      return true;
   }

   /** 结构件抑制：附近有更大的体也在动，就让那个体去响（服务端版本，不用客户端的 LIVE 表）。 */
   private static boolean hasBiggerCompanion(SableSubLevels.Body body, List<SableSubLevels.Body> snapshot) {
      double volume = body.volume();
      for (SableSubLevels.Body other : snapshot) {
         if (other == body || other.id().equals(body.id())) {
            continue;
         }

         if (other.volume() < volume * 1.8) {
            continue;
         }

         // 0.11.1：同样改位姿位置。用包围盒中心的话，专用服务器上如果拿到的是体局部盒，
         // 所有体的中心会挤在原点附近 → 每一架飞机都被「附近的某个更大结构」抑制掉 → 一声都不响。
         double dx = other.x() - body.x();
         double dy = other.y() - body.y();
         double dz = other.z() - body.z();
         if (dx * dx + dy * dy + dz * dz < 256.0) {
            return true;
         }
      }

      return false;
   }

   // ------------------------------------------------------------------------------------------
   // 参数表（客户端推上来 / 发光给所有客户端）
   // ------------------------------------------------------------------------------------------

   static void onClientPayload(ServerPlayer player, SonicPayload payload) {
      if (SonicPayload.HELLO.equals(payload.action())) {
         CompoundTag status = new CompoundTag();
         status.putBoolean("authoritative", true);
         SonicNetwork.toClient(player, new SonicPayload(SonicPayload.STATUS, status));
         // 先把服务端已有的表推给这个客户端（蓝图放出来时别的客户端要能看到同一套参数）
         SonicNetwork.toClient(player, new SonicPayload(SonicPayload.PROFILES, exportTable()));
         return;
      }

      if (SonicPayload.PROFILES.equals(payload.action())) {
         importTable(payload.data());
      }
   }

   /** 客户端推上来的整张表。 */
   static void importTable(CompoundTag data) {
      PROFILES.clear();
      DESIGNS.clear();
      if (data.contains("profiles")) {
         CompoundTag profiles = data.getCompound("profiles");
         for (String key : profiles.getAllKeys()) {
            PROFILES.put(key, profiles.getCompound(key));
         }
      }

      if (data.contains("designs")) {
         CompoundTag designs = data.getCompound("designs");
         for (String key : designs.getAllKeys()) {
            DESIGNS.put(key, designs.getCompound(key));
         }
      }
   }

   /** 服务端现在的整张表（发给客户端 / 蓝图用）。 */
   static CompoundTag exportTable() {
      CompoundTag data = new CompoundTag();
      CompoundTag profiles = new CompoundTag();
      PROFILES.forEach((key, value) -> profiles.put(key, value.copy()));
      CompoundTag designs = new CompoundTag();
      DESIGNS.forEach((key, value) -> designs.put(key, value.copy()));
      data.put("profiles", profiles);
      data.put("designs", designs);
      return data;
   }

   /** 某一簇生效的参数（先簇键、再结构指纹）；null = 用全局值。 */
   static CompoundTag profileFor(UUID body) {
      if (body == null) {
         return null;
      }

      return profileFor(SonicCluster.membersOf(body));
   }

   /**
    * 0.12.0：用**调用方给的物理体快照**求这个体的参数。
    *
    * <p>为什么需要：蓝图保存时手里只有一串源 UUID（{@code SubLevelSaveFrame.sourceUuid}），而服务端那张表
    * 是按**簇键**（簇里最小的 UUID）存的 —— 直接按单体 UUID 查永远是 null，于是蓝图里一个参数都写不进去。
    * 这里先用快照算出这个体所在的簇，再按簇键（以及结构指纹）查。
    */
   static CompoundTag profileForBody(UUID body, List<SableSubLevels.Body> snapshot) {
      if (body == null) {
         return null;
      }

      CompoundTag direct = PROFILES.get(body.toString());
      if (direct != null) {
         return direct;
      }

      if (snapshot == null || snapshot.isEmpty()) {
         return profileFor(body);
      }

      return profileFor(SonicCluster.members(body, snapshot, SonicCluster.linkDistance()));
   }

   static CompoundTag profileFor(List<UUID> members) {
      String key = SonicCluster.key(members);
      if (key != null && PROFILES.containsKey(key)) {
         return PROFILES.get(key);
      }

      String design = SonicCluster.designKey(members, sableBodies(members));
      if (SonicProfiles.isDesign(design) && DESIGNS.containsKey(design)) {
         return DESIGNS.get(design);
      }

      return null;
   }

   /** 蓝图放出来：给新体记一条，并把整张表广播出去（客户端据此更新自己的文件/界面）。 */
   static void notePlaced(UUID placed, CompoundTag profile) {
      if (placed == null || profile == null) {
         return;
      }

      PROFILES.put(placed.toString(), profile.copy());
   }

   static void broadcastTable(MinecraftServer server) {
      SonicNetwork.toAll(server, new SonicPayload(SonicPayload.PROFILES, exportTable()));
   }

   /**
    * 0.11.1：每 20 tick 发一次的自检回执。
    *
    * <p>它回答的就是 0.11.0 里完全看不到的那个问题：**服务端这一端到底有没有在工作**。
    * {@code bodies} 是这一 tick 从 Sable 读到的物理体个数（0 = 服务端根本看不到物理体，
    * 那它就永远判不出音爆，客户端应该顶上）；{@code lastSpeed} 是最近一次测到的最高速度；
    * {@code clouds}/{@code booms} 是它自己的云和累计响过几次。
    */
   static void broadcastProbe(MinecraftServer server, TrailConfig.SonicBoomSettings settings) {
      if (server == null || server.getPlayerList().getPlayerCount() <= 0) {
         return;
      }

      CompoundTag data = new CompoundTag();
      data.putLong("t", tick);
      data.putInt("bodies", lastBodies);
      data.putInt("clouds", CLOUDS.size());
      data.putInt("booms", fired);
      data.putDouble("speed", lastSpeed);
      data.putBoolean("sable", SableSubLevels.present());
      data.putBoolean("enabled", settings != null && settings.enabled);
      // 0.12.0：蓝图桥接在服务端到底注册上没有（「存不进蓝图」时第一个要看的就是它）
      data.putString("blueprint", SableBlueprintAdapter.status());
      SonicNetwork.toAll(server, new SonicPayload(SonicPayload.PROBE, data));
   }

   /** 诊断用：{@code /trailrework status} 在服务端没法跑（客户端命令），但日志里会打这一行。 */
   static String describe() {
      return describe(TrailConfig.sonicBoom());
   }

   static String describe(TrailConfig.SonicBoomSettings settings) {
      return "server sonic: bodies="
         + lastBodies
         + " clouds="
         + CLOUDS.size()
         + " booms="
         + fired
         + " lastSpeed="
         + (lastSpeed < 0.0 ? "none" : String.format(Locale.ROOT, "%.0f", lastSpeed) + "m/s")
         + " sable="
         + (SableSubLevels.present() ? "ok" : "missing")
         + " enabled="
         + (settings != null && settings.enabled)
         + " profiles="
         + PROFILES.size()
         + " designs="
         + DESIGNS.size();
   }

   // ------------------------------------------------------------------------------------------
   // 小工具
   // ------------------------------------------------------------------------------------------

   private static List<SableSubLevels.Body> sableBodies(List<UUID> members) {
      if (members == null || members.isEmpty()) {
         return List.of();
      }

      List<SableSubLevels.Body> out = new ArrayList<>();
      MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
      if (server == null) {
         return out;
      }

      for (ServerLevel level : server.getAllLevels()) {
         SableSubLevels.snapshot(level, out);
         if (!out.isEmpty()) {
            break;
         }
      }

      return out;
   }

   private static CompoundTag bodyTag(UUID body) {
      CompoundTag tag = new CompoundTag();
      tag.putString("body", body.toString());
      return tag;
   }

   private static CompoundTag keepTag(UUID body, int life) {
      CompoundTag tag = bodyTag(body);
      tag.putInt("life", life);
      return tag;
   }

   private static void put3(CompoundTag tag, String key, double[] value) {
      tag.putDouble(key + "X", value[0]);
      tag.putDouble(key + "Y", value[1]);
      tag.putDouble(key + "Z", value[2]);
   }

   static double readDouble(CompoundTag tag, String key, double fallback) {
      return tag != null && tag.contains(key) ? tag.getDouble(key) : fallback;
   }

   private static void normalize(double[] vector) {
      double length = Math.sqrt(vector[0] * vector[0] + vector[1] * vector[1] + vector[2] * vector[2]);
      if (length < 1.0E-6) {
         vector[0] = 1.0;
         vector[1] = 0.0;
         vector[2] = 0.0;
         return;
      }

      vector[0] /= length;
      vector[1] /= length;
      vector[2] /= length;
   }

   private static double clamp(double value, double min, double max) {
      return value < min ? min : Math.min(value, max);
   }

   /** 一个体的测速状态。 */
   private static final class Track {
      private final double[] xs = new double[64];
      private final double[] ys = new double[64];
      private final double[] zs = new double[64];
      private final long[] ticks = new long[64];
      private int count;
      private double speed;
      private boolean measured;
      private boolean above;
      private long cooldownUntil;
      private long lastSeen;
      private Object pose;
      private double dx;
      private double dy;
      private double dz;
      /** 0.14.0：窗口内的平均速度（格 / tick），随 pose 包发给客户端做外推。 */
      private double vx;
      private double vy;
      private double vz;

      void accept(long now, double x, double y, double z, int window) {
         if (this.count > 0 && now == this.ticks[this.count - 1]) {
            return;
         }

         if (this.count == 64) {
            System.arraycopy(this.xs, 1, this.xs, 0, 63);
            System.arraycopy(this.ys, 1, this.ys, 0, 63);
            System.arraycopy(this.zs, 1, this.zs, 0, 63);
            System.arraycopy(this.ticks, 1, this.ticks, 0, 63);
            this.count = 63;
         }

         this.xs[this.count] = x;
         this.ys[this.count] = y;
         this.zs[this.count] = z;
         this.ticks[this.count] = now;
         this.count++;

         int first = this.count - 1;
         while (first > 0 && now - this.ticks[first - 1] <= window) {
            first--;
         }

         long span = now - this.ticks[first];
         if (span <= 0) {
            return;
         }

         double ddx = x - this.xs[first];
         double ddy = y - this.ys[first];
         double ddz = z - this.zs[first];
         double distance = Math.sqrt(ddx * ddx + ddy * ddy + ddz * ddz);
         this.speed = distance / (double)span * 20.0;
         this.dx = ddx;
         this.dy = ddy;
         this.dz = ddz;
         // 0.14.0：格/tick 的速度（外推用），和 speed（m/s）是同一个东西的两个单位
         this.vx = ddx / (double)span;
         this.vy = ddy / (double)span;
         this.vz = ddz / (double)span;
         this.measured = true;
      }

      double[] forward() {
         double length = Math.sqrt(this.dx * this.dx + this.dy * this.dy + this.dz * this.dz);
         if (length < 1.0E-6) {
            return null;
         }

         return new double[] {this.dx / length, this.dy / length, this.dz / length};
      }

      Object pose() {
         return this.pose;
      }

      void pose(Object value) {
         this.pose = value;
      }
   }

   /** 一团活着的云（服务端只需要寿命和所属维度；寿命会被续命改，所以不是 record）。 */
   private static final class Cloud {
      final Level level;
      final long bornTick;
      int life;
      /** 0.14.0：体局部锚点 / 朝向 —— 每 {@code pose_ticks} 用它换算出世界位姿发给客户端。 */
      final double[] localAnchor;
      final double[] localForward;
      /** 上一次发 pose 的 tick。 */
      long poseAt;

      Cloud(Level level, long bornTick, int life, double[] localAnchor, double[] localForward) {
         this.level = level;
         this.bornTick = bornTick;
         this.life = life;
         this.localAnchor = localAnchor;
         this.localForward = localForward;
         this.poseAt = Long.MIN_VALUE / 2;
      }

      int age() {
         return this.bornTick < 0 ? 0 : (int)(tick - this.bornTick);
      }
   }
}
