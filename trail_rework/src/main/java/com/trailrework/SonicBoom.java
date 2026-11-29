package com.trailrework;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * 音爆：把「飞控计算机勾了音爆」才有的那一圈云雾，改成所有物理体都自带。
 *
 * <p>判定和 Create: Flight Control 自己的 {@code SonicBoomPhysicsHandler} 完全一致，只是换了检测位置：
 * <ul>
 *   <li>**在客户端做**。那个 mod 在服务端做（{@code onPostPhysicsTick} + 自己发 {@code SonicBoomCloudPayload}），
 *       因为它要广播给附近的玩家；而 trail_rework 是纯客户端 mod，装在多人服务器上也要能看见，所以这里直接读
 *       客户端已有的物理体位姿自己算，**不需要服务端装任何东西**。</li>
 *   <li>速度用位姿差算：{@code logicalPose()} 是客户端每 tick 更新一次的插值位姿，取最近 ≤3 tick 的位移除以
 *       对应 tick 数再乘 20 就是 m/s。窗口取 3 是为了抹掉网络快照成批到达造成的抖动（逐 tick 差分会在 0 和
 *       双倍之间跳，那样「连续超过阈值」永远凑不齐）。</li>
 *   <li>触发是**边沿**：一次超音速只响一次，必须掉到 {@code 阈值 - 15} 以下才会重新上膛（和原版一致）。</li>
 *   <li>「父体抑制」照搬：附近那个更大的体也在超音速时，小的结构件不响，留给父体响。</li>
 * </ul>
 *
 * <p>视觉/音效不自己画，整包交给 {@link SonicBoomBridge}（即那个 mod 的 {@code addCloud}），样式、朝向、颜色、
 * 音轨全部和飞控计算机上看到的一模一样。
 */
final class SonicBoom {
   /** 连续多少个「服务端快照间隔」都在阈值以上才算真的破音速（一个是抖动/传送，两个才是速度）。 */
   private static final int TRIGGER_STREAK = 2;
   /** 多少 tick 没再出现过就忘掉这个体。 */
   private static final int FORGET_TICKS = 200;
   /** 掉到 {@code 阈值 - 这个值} 以下才重新上膛（原版的滞回带，公式在 {@link SonicRules}）。 */
   private static final double RELEASE_BAND = SonicRules.RELEASE_BAND;
   private static final Map<UUID, Track> TRACKS = new HashMap<>();
   private static final List<SableSubLevels.Body> BODIES = new java.util.ArrayList<>();
   /** 这一 tick 的物理体快照，给渲染端（音爆锥）按 UUID 找位姿用。 */
   private static final Map<UUID, SableSubLevels.Body> LIVE = new HashMap<>();
   /** 每个体上一次「响」的 tick：我们自己响的、飞控计算机响的，都记在这里，避免同一趟响两次。 */
   private static final Map<UUID, Long> LAST_BOOM = new HashMap<>();
   private static final double[] ANCHOR = new double[3];
   private static final double[] FORWARD = new double[3];
   /** 最新一条服务端快照的位置 / tick（{@link SableSubLevels#newestSnapshot} 的出口）。 */
   private static final double[] SNAPSHOT = new double[3];
   private static final int[] SNAPSHOT_TICK = new int[1];
   private static int budget;
   private static long budgetTick = Long.MIN_VALUE;
   private static int fired;
   private static int lastBodies;
   private static double lastSpeed = -1.0;
   private static boolean noticed;
   private static boolean announced;
   private static String diagnostic = "not sampled yet";
   /**
    * 0.11.0：服务端权威模式。收到服务端的 {@code status(authoritative=1)} 之后客户端不再自己判定音爆，
    * 只负责「采样位姿 + 画服务端下发的云」。服务端没装本 mod 时这个标记永远是 false，旧行为继续可用。
    */
   private static boolean authoritative;
   /**
    * 0.11.1：服务端每 20 tick 发一次的自检回执（{@code probe}）。
    *
    * <p>0.11.0 的教训：云不显示的时候，客户端日志只能说「我已经把判定权交给服务端了」，服务端那边
    * 到底看见了几个物理体、测到多少速度、发过几团云——一个字都没有。现在服务端定时把这几项数字塞进
    * {@code probe} 发回来，{@code /trailrework status} 直接显示，一眼就能分出是「服务端看不到物理体」
    * 还是「服务端看到了但没判定成超音速」。
    */
   private static boolean serverProbe;
   private static int serverBodies;
   private static int serverClouds;
   private static int serverBooms;
   private static double serverSpeed = -1.0;
   private static boolean serverSable;
   private static boolean serverEnabled;
   /** 服务端蓝图桥接的状态（0.12.0，"ok" / 失败原因）。 */
   private static String serverBlueprint = "unknown";
   private static int serverBlindProbes;
   private static boolean serverBlindWarned;

   /** 服务端说了算（{@link SonicNetwork} 收到 status 时调用）。 */
   static void setServerAuthoritative(boolean value) {
      if (authoritative != value) {
         authoritative = value;
         TrailRework.LOGGER.info("[trail_rework] sonic boom is now {} (server authoritative = {})", value ? "server driven" : "client driven", value);
      }
   }

   static boolean authoritative() {
      return authoritative;
   }

   /** 服务端下发：开一团云。 */
   static void onRemoteSpawn(net.minecraft.nbt.CompoundTag data) {
      UUID body = parse(data.getString("body"));
      if (body == null) {
         return;
      }

      double[] anchor = {data.getDouble("anchorX"), data.getDouble("anchorY"), data.getDouble("anchorZ")};
      double[] forward = {data.getDouble("forwardX"), data.getDouble("forwardY"), data.getDouble("forwardZ")};
      double radius = data.getDouble("radius");
      double length = data.getDouble("length");
      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      // 0.12.0：寿命夹进本地配置的 3~5 秒（老服务端下发 200~300 tick 也不会让云挂十几秒）
      int life = SonicRules.clampLife(data.getInt("life"), settings);
      // 0.13.0：形状种子也由服务端给（同一场空战里大家看到的形状一致）；老服务端没带就是 0 → 本地随机一个
      SonicCone.spawnRemote(
         body,
         anchor,
         forward,
         radius,
         length,
         life,
         data.contains("density") ? data.getDouble("density") : SonicProfiles.DENSITY_DEFAULT,
         data.contains("seed") ? data.getInt("seed") : 0
      );

      // 0.11.1：0.11.0 把判定搬去服务端之后，客户端不再走 fire()，于是**音爆的那一声也没了**。
      // 锥子可以服务端说了算，声音必须回到这里补（音效位置、音量、音高都是从这条 payload 的局部坐标换算的，
      // 和本地判定时同一套）。
      // 注意：无头测试也会直接调这个方法，Minecraft.getInstance() 在那里是 null，所以每一步都判空。
      Minecraft minecraft = Minecraft.getInstance();
      ClientLevel level = minecraft == null ? null : minecraft.level;
      SableSubLevels.Body live = LIVE.get(body);
      if (level != null && live != null && settings != null && settings.enabled && audible(live, settings)) {
         SonicBoomBridge.spawn(
            body,
            anchor[0],
            anchor[1],
            anchor[2],
            forward[0],
            forward[1],
            forward[2],
            (float)radius,
            (float)length,
            Math.max(8, settings.segments),
            life,
            (float)volumeFor(live.largest(), settings),
            0.94F + level.random.nextFloat() * 0.08F
         );
      }

      if (level != null) {
         noteBoom(body, level.getGameTime());
      }

      fired++;
      if (TrailConfig.debug()) {
         TrailRework.LOGGER.info(
            "[trail_rework] sonic cone from server body={} radius={}m length={}m life={}t",
            body,
            String.format("%.2f", radius),
            String.format("%.2f", length),
            life
         );
      }
   }

   /**
    * 服务端下发：续命（**0.12.0 起客户端故意忽略**）。
    *
    * <p>0.12.0 的语义是「跨音速那一下的云只活 3~5 秒，超音速也不延长」。如果服务器还停在 0.11.x，
    * 它会照旧在云快到期时发 {@code keep} —— 要是客户端还照着续命，玩家看到的就还是「一直挂着」，
    * 会以为这轮改动没生效。所以这个动作留着（协议不变），但客户端把它当空气。
    */
   static void onRemoteKeep(net.minecraft.nbt.CompoundTag data) {
      // 刻意留空：0.12.0 不续命。
   }

   /** 服务端下发：掉速驳回。 */
   static void onRemoteDismiss(net.minecraft.nbt.CompoundTag data) {
      UUID body = parse(data.getString("body"));
      if (body != null) {
         SonicCone.dismissRemote(body);
      }
   }

   /**
    * 服务端下发：这一团云的**世界**位姿（0.14.0，每 {@code pose_ticks} 一次）。
    *
    * <p>存在的原因：云是挂在 Sable 物理体上的，而别人的飞机在几百格外这个客户端根本拿不到物理体
    * （Sable 只同步附近的体）→ {@code bodies.get(uuid)} 是 null → 整团云被跳过，所以「看不到别人的音爆云」。
    * 现在没有体的时候用这条包里的世界锚点/朝向画，速度用来在两次包之间外推（340 m/s 两 tick 就 34 格）。
    */
   static void onRemotePose(net.minecraft.nbt.CompoundTag data) {
      if (data == null) {
         return;
      }

      UUID body = parse(data.getString("body"));
      if (body == null) {
         return;
      }

      double[] anchor = {data.getDouble("anchorX"), data.getDouble("anchorY"), data.getDouble("anchorZ")};
      double[] axis = {data.getDouble("forwardX"), data.getDouble("forwardY"), data.getDouble("forwardZ")};
      SonicCone.noteWorldPose(
         body,
         anchor,
         axis,
         data.contains("vx") ? data.getDouble("vx") : 0.0,
         data.contains("vy") ? data.getDouble("vy") : 0.0,
         data.contains("vz") ? data.getDouble("vz") : 0.0
      );
   }

   /**
    * 服务端每 20 tick 发一次的自检回执（0.11.1）。
    *
    * <p>只做记录，不参与判定；{@link #status()} 会把它印出来。{@code bodies == 0} 而客户端明明看得见
    * 物理体，就是「服务端看不到 Sable 物理体」——那台服务器的音爆云永远不会有，客户端必须自己顶上去
    * （见 {@link #tick()} 里的补云分支）。
    */
   static void onServerProbe(net.minecraft.nbt.CompoundTag data) {
      if (data == null) {
         return;
      }

      serverProbe = true;
      serverBodies = data.getInt("bodies");
      serverClouds = data.getInt("clouds");
      serverBooms = data.getInt("booms");
      serverSpeed = data.contains("speed") ? data.getDouble("speed") : -1.0;
      serverSable = data.getBoolean("sable");
      serverEnabled = data.getBoolean("enabled");
      serverBlueprint = data.contains("blueprint") ? data.getString("blueprint") : "unknown";
   }

   /** 服务端回执的一行摘要（{@code /trailrework status} 用）。 */
   static String serverStatus() {
      if (!serverProbe) {
         return "server=<silent, no probe>";
      }

      return "server=<bodies="
         + serverBodies
         + " booms="
         + serverBooms
         + " clouds="
         + serverClouds
         + " speed="
         + (serverSpeed < 0.0 ? "none" : String.format("%.0f", serverSpeed) + "m/s")
         + " sable="
         + (serverSable ? "ok" : "missing")
         + " "
         + (serverEnabled ? "on" : "off")
         + " bp="
         + serverBlueprint
         + ">";
   }

   private static UUID parse(String value) {
      try {
         return UUID.fromString(value);
      } catch (Throwable ignored) {
         return null;
      }
   }

   private SonicBoom() {
   }

   public static void onClientTick(ClientTickEvent.Post event) {
      // 调整器改的值只写内存，落盘在这里（有变更才写文件）
      SonicProfiles.flushIfDirty();
      // 0.11.0：参数有变动就同步给服务端（蓝图保存要用服务端那张表）
      if (SonicProfiles.consumeSyncDirty() && Minecraft.getInstance().getConnection() != null) {
         SonicNetwork.toServer(SonicPayload.PROFILES, SonicProfiles.exportToTag());
      }

      tick();
   }

   static void clear() {
      TRACKS.clear();
      BODIES.clear();
      LIVE.clear();
      LAST_BOOM.clear();
      SonicCone.clear();
      budget = 0;
      budgetTick = Long.MIN_VALUE;
      fired = 0;
      lastBodies = 0;
      lastSpeed = -1.0;
      announced = false;
      diagnostic = "not sampled yet";
      serverProbe = false;
      serverBodies = 0;
      serverClouds = 0;
      serverBooms = 0;
      serverSpeed = -1.0;
      serverSable = false;
      serverEnabled = false;
      serverBlueprint = "unknown";
      serverBlindProbes = 0;
      serverBlindWarned = false;
   }

   /** 这一 tick 的物理体（渲染音爆锥时按 UUID 查位姿）。 */
   static Map<UUID, SableSubLevels.Body> live() {
      return LIVE;
   }

   /** {@code /trailrework status} 用的一行摘要。 */
   static String status() {
      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      return "sonic boom="
         + (settings.enabled ? "on" : "off")
         + "  threshold="
         + String.format("%.0f", settings.speedThreshold)
         + "m/s"
         + "  avg="
         + settings.averageTicks
         + "t"
         + "  bodies="
         + lastBodies
         + "  booms="
         + fired
         + "  lastSpeed="
         + (lastSpeed < 0.0 ? "none" : String.format("%.0f", lastSpeed) + "m/s")
         + "  cones="
         + SonicCone.active()
         + "  sound="
         + (SonicBoomBridge.available() ? "create_flight_control" : "missing")
         + "  sable="
         + (SableSubLevels.present() ? "ok" : "missing")
         + "  mode="
         + (authoritative ? "server" : "client")
         + "  " + serverStatus()
         + "  " + diagnostic;
   }

   private static void tick() {
      Minecraft minecraft = Minecraft.getInstance();
      ClientLevel level = minecraft.level;
      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      if (level == null || minecraft.player == null) {
         clear();
         return;
      }

      if (!settings.enabled) {
         clear();
         diagnostic = "disabled in config";
         return;
      }

      long now = level.getGameTime();
      if (!SableSubLevels.snapshot(level, BODIES)) {
         TRACKS.clear();
         lastBodies = 0;
         diagnostic = "Sable not available";
         return;
      }

      lastBodies = BODIES.size();
      diagnostic = "sampling";
      SonicCone.tick();
      LIVE.clear();
      for (SableSubLevels.Body body : BODIES) {
         LIVE.put(body.id(), body);
      }

      if (BODIES.isEmpty()) {
         TRACKS.clear();
         return;
      }

      if (!announced) {
         announced = true;
         TrailRework.LOGGER.info(
            "[trail_rework] sonic boom ready: {} physics body(ies) visible via Sable, cloud {}",
            lastBodies,
            SonicBoomBridge.available() ? "create_flight_control" : "missing"
         );
      }

      if (budgetTick != now) {
         budgetTick = now;
         budget = Math.max(0, settings.maxPerTick);
      }

      Vec3 eye = minecraft.player.getEyePosition();
      double reach = Math.max(16.0, settings.maxDistance);
      double threshold = Math.max(1.0, settings.speedThreshold);
      int window = Math.max(2, settings.averageTicks);

      // 1) 每个体喂一条「服务端快照位置」，速度由 Track 在时间窗里平均出来
      for (SableSubLevels.Body body : BODIES) {
         Track track = TRACKS.computeIfAbsent(body.id(), ignored -> new Track());
         track.lastSeen = now;
         if (!SableSubLevels.newestSnapshot(body.subLevel(), SNAPSHOT, SNAPSHOT_TICK)) {
            continue;
         }

         boolean fresh = track.accept(SNAPSHOT_TICK[0], SNAPSHOT[0], SNAPSHOT[1], SNAPSHOT[2], window, threshold);
         if (fresh && !track.measured) {
            // 还在铺窗口（刚加载的体），没有速度可用
            continue;
         }

         if (track.measured && track.speed < threshold && release(track.speed, threshold)) {
            track.above = false;
         }

         // 0.9.0：云的寿命 10~15 秒随机，只要还在超音速就续命；掉到音速以下就驳回（按不规则区块散掉）
         // 0.11.1：
         //   续命 —— 两种云都做（服务端偶尔漏一个 keep 也不会闪）；
         //   驳回 —— 服务端权威时只驳回**本地**那团。服务端下发的云归服务端的 dismiss 管，客户端读的是
         //           快照位置、和服务端真实位姿差十几 m/s，抢着驳回会把还活着的云提前打散；
         //           但本地补出来的那团没人管，必须自己驳回，否则机头都停下了云还挂十几秒。
         if (track.measured) {
            if (track.speed >= threshold) {
               if (track.aboveSince < 0) {
                  track.aboveSince = now;
               }

               // 0.12.0：**不再续命**。音爆云只在跨越音速那一瞬间存在 3~5 秒，机体一直超音速也不会续。
            } else {
               track.aboveSince = -1L;
               if (release(track.speed, threshold) && (!authoritative || SonicCone.local(body.id()))) {
                  SonicCone.dismiss(body.id());
               }
            }
         }
      }

      TRACKS.entrySet().removeIf(entry -> now - entry.getValue().lastSeen > FORGET_TICKS);

      // 0.11.1：服务端权威 ≠ 客户端什么都不做。
      //
      // 0.11.0 在这里直接 return，把「自己判定」整段关掉。缺陷是：服务端只要有一个环节不成立
      // （专用服务器的 Sable 反射/容器差异、服务器没更新 mod、包丢了），云就**彻底**没有，
      // 而且玩家端一个字都看不到原因。现在改成「补云」：客户端照常测速，但只在自己已经超音速
      // fallback_ticks（默认 10 tick = 0.5 秒）之后、并且这个体头上仍然没有云时才补一团。
      // 服务端正常时它的 spawn 在一个 RTT 内就到（≈2~6 tick），这条路径永远轮不到。
      long fallback = Math.max(0, settings.fallbackTicks);

      // 2) 边沿触发：连续两个快照都在阈值以上才算真的破音速（一个是抖动/传送，两个才是速度）
      int booms = 0;
      for (SableSubLevels.Body body : BODIES) {
         Track track = TRACKS.get(body.id());
         if (track == null || !track.measured) {
            continue;
         }

         if (track.speed >= threshold) {
            lastSpeed = track.speed;
            if (track.above) {
               // 这次超音速已经响过了，等它掉下去重新上膛
               continue;
            }

            if (authoritative && (track.aboveSince < 0 || now - track.aboveSince < fallback)) {
               // 服务端还没把这一声发下来：再等等它
               continue;
            }

            if (track.streak < TRIGGER_STREAK) {
               // 只测到一个间隔：再等一个快照确认
               continue;
            }

            if (settings.suppressChildBodies && hasBiggerCompanion(body, track)) {
               // 挂在父体上的结构件：让父体去响
               continue;
            }

            if (now < track.cooldownUntil) {
               track.above = true;
               continue;
            }

            if (recentBoom(body.id(), now, settings.cooldownTicks)) {
               // 飞控计算机自己刚为这个体响过（走的是它自己的服务端判定），不重复
               track.above = true;
               continue;
            }

            if (SonicCone.aliveFor(body.id())) {
               // 这个体的云还活着（10~15 秒不短）：不叠第二圈上去，等它散掉再补。
               // 刻意不置 above —— 云一散，同一 tick 就能补上，不会留下「超音速却没有云」的空窗
               continue;
            }

            if (budget <= 0) {
               // 本 tick 的预算用完了：不置 above，下个 tick 再试（这一声不会丢）
               continue;
            }

            if (eye.distanceToSqr(body.cx(), body.cy(), body.cz()) > reach * reach) {
               // 太远：看不见也听不见
               track.above = true;
               continue;
            }

            if (fire(level, body, track, settings)) {
               noteBoom(body.id(), now);
               budget--;
               fired++;
               booms++;
            }

            track.above = true;
            track.cooldownUntil = now + Math.max(0, settings.cooldownTicks);
         } else if (release(track.speed, threshold)) {
            track.above = false;
         }
      }

      if (booms > 0 && TrailConfig.debug()) {
         TrailRework.LOGGER.info(
            "[trail_rework] sonic boom x{} (speed {}/s, {} body(ies) tracked)",
            booms,
            String.format("%.0f", lastSpeed),
            lastBodies
         );
      }

      // 0.11.1：服务端回执说它一个物理体都看不见，而客户端明明看得见 —— 一次性告诉玩家（不用去翻服务端日志），
      // 顺便说明现在靠客户端补云。这就是 0.11.0「云突然全没了」最可能的现场。
      if (serverProbe) {
         if (serverBodies <= 0 && lastBodies > 0) {
            serverBlindProbes++;
            if (serverBlindProbes >= 2 && !serverBlindWarned && minecraft.player != null) {
               serverBlindWarned = true;
               minecraft.player.displayClientMessage(
                  net.minecraft.network.chat.Component.literal(
                     "§e[trail_rework] 服务端看不到 Sable 物理体（bodies=0），音爆云改由客户端判定。"
                  ),
                  false
               );
            }
         } else {
            serverBlindProbes = 0;
         }
      }
   }

   /**
    * 这一声要不要真的请求音效（0.9.3）。
    *
    * <p>{@code sound_distance <= 0} 表示不限制；否则按玩家眼睛到物理体中心的距离判。
    * 视觉（音爆云本身）走的是 {@code max_distance}（默认 768），两者分开。
    */
   static boolean audible(SableSubLevels.Body body, TrailConfig.SonicBoomSettings settings) {
      double reach = settings == null ? 0.0 : settings.soundDistance;
      if (reach <= 0.0 || body == null) {
         return true;
      }

      Minecraft minecraft = Minecraft.getInstance();
      if (minecraft == null || minecraft.player == null) {
         return false;
      }

      Vec3 eyes = minecraft.player.getEyePosition();
      return eyes.distanceToSqr(body.cx(), body.cy(), body.cz()) <= reach * reach;
   }

   /** 掉到滞回带以下才认为「这一趟超音速结束了」（公式在 {@link SonicRules}，服务端用的是同一个）。 */
   static boolean release(double speed, double threshold) {
      return SonicRules.release(speed, threshold);
   }

   /** 锥口半径：最大边长 × 比例，夹在 [min, max]（0.19.0 起不再乘任何全局倍率，见 {@link SonicRules#radiusFor}）。 */
   static double radiusFor(double largest, TrailConfig.SonicBoomSettings settings) {
      return SonicRules.radiusFor(largest, settings);
   }

   static double lengthFor(double radius, TrailConfig.SonicBoomSettings settings) {
      return SonicRules.lengthFor(radius, settings);
   }

   static double volumeFor(double largest, TrailConfig.SonicBoomSettings settings) {
      return SonicRules.volumeFor(largest, settings);
   }

   /** 这个体的最大边长（调整器页面显示基准半径用）；找不到就按 20 格估。 */
   static double largestOf(UUID body) {
      SableSubLevels.Body live = body == null ? null : LIVE.get(body);
      return live == null ? 20.0 : live.largest();
   }

   private static double clamp(double value, double min, double max) {
      return SonicRules.clamp(value, min, max);
   }

   private static boolean fire(
      ClientLevel level, SableSubLevels.Body body, Track track, TrailConfig.SonicBoomSettings settings
   ) {
      double largest = body.largest();
      double radius = radiusFor(largest, settings);
      double length = lengthFor(radius, settings);
      double volume = volumeFor(largest, settings);
      float pitch = 0.94F + level.random.nextFloat() * 0.08F;

      double vx = track.vx;
      double vy = track.vy;
      double vz = track.vz;
      double speed = Math.sqrt(vx * vx + vy * vy + vz * vz);
      if (speed < 1.0E-6) {
         return false;
      }

      // 0.18.0：锚点和真实（服务端权威）那条路完全一致 —— 位姿位置（rotationPoint 的世界位置），
      // 不再是包围盒中心；否则「预览 / 兜底 / 服务端」三条路会在机身前后差几格。
      double cloudHeight = SonicProfiles.heightFor(body.id(), settings.heightOffset);
      if (!SableSubLevels.toLocal(body.pose(), body.x(), body.y() + cloudHeight, body.z(), ANCHOR)) {
         return false;
      }

      if (!SableSubLevels.directionToLocal(body.pose(), vx / speed, vy / speed, vz / speed, FORWARD)) {
         return false;
      }

      // 局部方向归一化（四元数旋转不该改长度，这里只是防御）
      double norm = Math.sqrt(FORWARD[0] * FORWARD[0] + FORWARD[1] * FORWARD[1] + FORWARD[2] * FORWARD[2]);
      if (norm < 1.0E-6) {
         FORWARD[0] = 0.0;
         FORWARD[1] = 0.0;
         FORWARD[2] = 1.0;
      } else {
         FORWARD[0] /= norm;
         FORWARD[1] /= norm;
         FORWARD[2] /= norm;
      }

      // 锥形由我们自己画（0.8.0）：锚点和朝向都存成体局部坐标，渲染时每帧用 renderPose 变换回世界。
      // 0.9.0：寿命不再是固定 4 秒，而是 10~15 秒随机（见 SonicCone.randomLife）
      int life = SonicCone.randomLife(settings);
      boolean spawned = SonicCone.spawn(body.id(), ANCHOR, FORWARD, radius, length, life);

      // 音效还是交给 create_flight_control（它自己那 3000+ 个云雾粒子已经被 SonicCloudParticleBlockMixin
      // 掐掉了，这里调它只为那一声音爆，含驾驶舱内那一版）。
      //
      // 0.9.3：视觉看到 768 格，音效只在 sound_distance（默认 256）以内请求 —— 700 格外那一声
      // 本来也听不见，还白让服务端发一次 payload。0 = 不限制。
      if (audible(body, settings)) {
      SonicBoomBridge.spawn(
         body.id(),
         ANCHOR[0],
         ANCHOR[1],
         ANCHOR[2],
         FORWARD[0],
         FORWARD[1],
         FORWARD[2],
         (float) radius,
         (float) length,
         Math.max(8, settings.segments),
         life,
         (float) volume,
         pitch
      );
      }

      if (spawned && !noticed) {
         noticed = true;
         TrailRework.LOGGER.info(
            "[trail_rework] sonic boom armed: every physics body now booms above {} m/s (this one {} blocks across -> cone radius {} m)",
            String.format("%.0f", settings.speedThreshold),
            String.format("%.1f", body.largest()),
            String.format("%.1f", radius)
         );
      }

      if (spawned && TrailConfig.debug()) {
         TrailRework.LOGGER.info(
            "[trail_rework] sonic cone body={} speed={}m/s mouthRadius={}m length={}m cones={}",
            body.id(),
            String.format("%.0f", track.speed),
            String.format("%.2f", SonicCone.mouthRadius(radius, settings)),
            String.format("%.2f", length),
            SonicCone.active()
         );
      }

      return spawned;
   }

   /**
    * 父体抑制（照搬原版规则，去掉质量条件）。
    *
    * <p>原版要求候选父体「质量 > 子的 1.35 倍 或 体积 > 子的 1.8 倍」；客户端拿不到质量，只留体积这一条。
    * 另外两条必须同时成立：盒间距不超过 {@code max(6, min(32, 子最大边长 * 1.25))}，且两者速度差很小
    * （≤20 m/s，或相对速度 ≤45%），也就是「确实一起在飞」。
    */
   static boolean hasBiggerCompanion(SableSubLevels.Body child, Track childTrack, List<SableSubLevels.Body> bodies, Map<UUID, Track> tracks) {
      double childVolume = child.volume();
      double maxSeparation = Math.max(6.0, Math.min(32.0, child.largest() * 1.25));

      for (SableSubLevels.Body parent : bodies) {
         if (parent.id().equals(child.id())) {
            continue;
         }

         if (!(parent.volume() > childVolume * 1.8)) {
            continue;
         }

         if (boxSeparation(child, parent) > maxSeparation) {
            continue;
         }

         Track parentTrack = tracks.get(parent.id());
         if (parentTrack == null) {
            continue;
         }

         double dvx = childTrack.vx - parentTrack.vx;
         double dvy = childTrack.vy - parentTrack.vy;
         double dvz = childTrack.vz - parentTrack.vz;
         double difference = Math.sqrt(dvx * dvx + dvy * dvy + dvz * dvz) * 20.0;
         double scale = Math.max(1.0, Math.max(childTrack.speed, parentTrack.speed));
         if (difference <= 20.0 || difference / scale <= 0.45) {
            return true;
         }
      }

      return false;
   }

   private static boolean hasBiggerCompanion(SableSubLevels.Body child, Track childTrack) {
      return hasBiggerCompanion(child, childTrack, BODIES, TRACKS);
   }

   /** 两个盒子表面之间的距离（重叠就是 0）。实现搬到了 {@link SonicCluster#separation}，双端共用一份。 */
   static double boxSeparation(SableSubLevels.Body first, SableSubLevels.Body second) {
      return SonicCluster.separation(first, second);
   }

   /**
    * {@code /trailrework sonic}：在离玩家最近的物理体上放一次音爆，用来空手验特效。
    *
    * @return 放出去了几个（0 = 附近没有物理体，或者特效端不在）
    */
   static int forceNearest() {
      Minecraft minecraft = Minecraft.getInstance();
      ClientLevel level = minecraft.level;
      if (level == null || minecraft.player == null) {
         return 0;
      }

      if (!SableSubLevels.snapshot(level, BODIES)) {
         return 0;
      }

      Vec3 eye = minecraft.player.getEyePosition();
      SableSubLevels.Body nearest = null;
      double best = Double.MAX_VALUE;
      for (SableSubLevels.Body body : BODIES) {
         double distance = eye.distanceToSqr(body.cx(), body.cy(), body.cz());
         if (distance < best) {
            best = distance;
            nearest = body;
         }
      }

      if (nearest == null) {
         return 0;
      }

      Track track = TRACKS.computeIfAbsent(nearest.id(), ignored -> new Track());
      track.lastSeen = level.getGameTime();
      if (!track.measured || track.speed < 1.0) {
         // 体是停着的（或者刚加载还没收到快照）：拿玩家视线当朝向，至少让锥尖指着看得见的方向
         Vec3 look = minecraft.player.getLookAngle();
         track.vx = look.x;
         track.vy = look.y;
         track.vz = look.z;
      }

      return fire(level, nearest, track, TrailConfig.sonicBoom()) ? 1 : 0;
   }

   /**
    * 一个物理体的速度 + 触发状态（包级可见，好让无头测试直接驱动它）。
    *
    * <p>速度是**时间窗平均**：把服务端快照的位置按 tick 存下来，用「窗口内最老的一条 → 最新一条」的位移
    * 除以两者的 tick 差。默认窗口 10 tick = 0.5 秒（`average_ticks`）。
    *
    * <p>为什么必须平均：服务端物理是一 tick 一跳的，单次采样里可能夹着传送修正、子步跳变、快照成批到达
    * 之类的尖峰；一次尖峰就够把瞬时速度顶到 1 马赫，于是 0.5 马赫的体也响。0.5 秒的位移平均把这种尖峰摊掉
    * 一个数量级以上（340 m/s 的体在 0.5 秒里走 170 格，一个 30 格的尖峰只占 0.18 马赫）。
    */
   static final class Track {
      private static final int CAPACITY = 48;
      private final long[] ticks = new long[CAPACITY];
      private final double[] xs = new double[CAPACITY];
      private final double[] ys = new double[CAPACITY];
      private final double[] zs = new double[CAPACITY];
      private int count;
      private int head;
      long lastSeen;
      long cooldownUntil;
      boolean above;
      /**
       * 这一次「超音速」是从哪一 tick 开始的（0.11.1，{@code -1} = 现在不在超音速）。
       *
       * <p>只给服务端权威模式下的补云用：服务端判定成功时它的 spawn 一个 RTT 就到，这里永远等不到
       * {@code fallback_ticks}；服务端没反应时，超音速满 0.5 秒客户端就自己补一团，云不会彻底消失。
       */
      long aboveSince = -1L;
      /** 连续多少个**新的**服务端快照的窗口平均速度都在阈值以上。 */
      int streak;
      /** 最新一条快照的 tick，用来忽略「同一份快照被重复读到」。 */
      int snapshotTick = Integer.MIN_VALUE;
      /** 窗口铺满了才有测量值（否则算不出平均速度）。 */
      boolean measured;
      double speed;
      double vx;
      double vy;
      double vz;

      /**
       * 喂一条服务端快照位置，并按窗口平均速度更新状态。
       *
       * @return true = 这是一次**新的**快照（tick 前进了）；false = 同一份快照
       */
      boolean accept(int tick, double x, double y, double z, int windowTicks, double thresholdMetersPerSecond) {
         if (tick == this.snapshotTick) {
            return false;
         }

         // 传送 / 物理修正：相邻两条快照之间的瞬时速度离谱就清空历史，重新铺窗口
         if (this.count > 0) {
            int last = this.head;
            long span = tick - this.ticks[last];
            if (span > 0) {
               double dx = x - this.xs[last];
               double dy = y - this.ys[last];
               double dz = z - this.zs[last];
               double segment = Math.sqrt(dx * dx + dy * dy + dz * dz) / (double)span * 20.0;
               if (segment > Math.max(1000.0, thresholdMetersPerSecond * 3.0)) {
                  this.count = 0;
                  this.aboveSince = -1L;
               }
            }
         }

         this.head = (this.head + 1) % CAPACITY;
         this.ticks[this.head] = tick;
         this.xs[this.head] = x;
         this.ys[this.head] = y;
         this.zs[this.head] = z;
         if (this.count < CAPACITY) {
            this.count++;
         }

         this.snapshotTick = tick;
         measure(Math.max(2, Math.min(CAPACITY - 1, windowTicks)));
         if (this.measured) {
            if (this.speed >= thresholdMetersPerSecond) {
               this.streak++;
            } else {
               this.streak = 0;
            }
         }

         return true;
      }

      /** 用「窗口内最老 → 最新」的位移算平均速度（格/tick → m/s）。窗口没铺满就当作还没测量。 */
      private void measure(int windowTicks) {
         int newest = this.head;
         int oldest = -1;
         for (int back = 1; back < this.count; back++) {
            int index = (this.head - back + CAPACITY) % CAPACITY;
            long span = this.ticks[newest] - this.ticks[index];
            if (span > windowTicks) {
               break;
            }

            oldest = index;
         }

         if (oldest < 0 || this.ticks[newest] - this.ticks[oldest] < windowTicks) {
            // 历史还不够长：宁可先不报速度，也不要用一两条快照去猜
            this.measured = false;
            this.speed = 0.0;
            this.vx = this.vy = this.vz = 0.0;
            return;
         }

         double span = (double)(this.ticks[newest] - this.ticks[oldest]);
         this.vx = (this.xs[newest] - this.xs[oldest]) / span;
         this.vy = (this.ys[newest] - this.ys[oldest]) / span;
         this.vz = (this.zs[newest] - this.zs[oldest]) / span;
         this.speed = Math.sqrt(this.vx * this.vx + this.vy * this.vy + this.vz * this.vz) * 20.0;
         this.measured = true;
      }
   }

   // -------------------------------------------------------------------------------------------
   // 「同一趟只响一次」的簿记
   // -------------------------------------------------------------------------------------------

   /** 这个体最近 {@code window} tick 内是不是已经响过了（我们自己响的，或飞控计算机响的）。 */
   static boolean recentBoom(UUID body, long now, int window) {
      Long last = LAST_BOOM.get(body);
      return last != null && now - last <= Math.max(1, window);
   }

   static void noteBoom(UUID body, long now) {
      LAST_BOOM.put(body, now);
   }

   /**
    * 飞控计算机自己判定了一次音爆（它的服务端 handler 发了 payload）。
    *
    * <p>这条路径的意义：装了飞控计算机、勾了音爆的体，判定权在它手里（服务端真实物理速度），
    * 我们只负责把那一圈锥画出来；而「同一趟不重复」由 {@link #LAST_BOOM} 保证——谁先响，另一边就不响。
    *
    * @return true = 这个体的锥被我们接下来画了（调用方可以认为已经处理）
    */
   static boolean onExternalBoom(
      UUID body, double anchorX, double anchorY, double anchorZ, double forwardX, double forwardY, double forwardZ, double radius, double length, int ignoredLifetimeTicks
   ) {
      Minecraft minecraft = Minecraft.getInstance();
      ClientLevel level = minecraft.level;
      if (level == null || body == null) {
         return false;
      }

      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      if (settings == null || !settings.enabled) {
         return false;
      }

      long now = level.getGameTime();
      if (recentBoom(body, now, settings.cooldownTicks)) {
         return false;
      }

      double norm = Math.sqrt(forwardX * forwardX + forwardY * forwardY + forwardZ * forwardZ);
      if (norm < 1.0E-6) {
         return false;
      }

      double[] anchor = {anchorX, anchorY, anchorZ};
      double[] forward = {forwardX / norm, forwardY / norm, forwardZ / norm};
      boolean spawned = SonicCone.spawn(body, anchor, forward, radius, length, SonicCone.randomLife(settings));
      noteBoom(body, now);
      if (spawned) {
         fired++;
         if (TrailConfig.debug()) {
            TrailRework.LOGGER.info(
               "[trail_rework] sonic cone from create_flight_control body={} radius={}m length={}m",
               body,
               String.format("%.2f", radius),
               String.format("%.2f", length)
            );
         }
      }

      return spawned;
   }
}
