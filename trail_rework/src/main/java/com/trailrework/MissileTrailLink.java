package com.trailrework;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

/**
 * 导弹尾迹唯一的一套连接方式：一级 ID（弹体）+ 二级 ID（段）。
 *
 * <p><b>长期约束（每次改这里都要遵守）：</b>
 * <ol>
 *   <li>尾迹只能有<b>一套</b>连接方式。改连接逻辑时必须先把上一套删干净，不许新旧并存或叠加。</li>
 *   <li>改导弹尾迹连接时<b>不许动气动尾迹</b>。气动尾迹走 {@code SonicAerodynamicTrailMixin ->
 *       TrailApi.pushInIdentity}，从不经过本类；{@link TrailStore} 只按 key 存采样，两条路径共用存储但各自
 *       只有一条带子，互不连接。</li>
 * </ol>
 *
 * <h2>一级 ID（弹体级）</h2>
 * 每打出一发导弹拿到一个独立的一级 ID，它<b>就是</b> {@link TrailStore} 的 key：一个一级 ID = 一条带子，
 * 永久。连接时不做任何距离 / 朝向 / 就近判断——同一个一级 ID 就接同一条带子，不同一级 ID 永远不接。
 * 一级 ID 只有三个来源：
 * <table border="1">
 *   <caption>一级 ID 空间</caption>
 *   <tr><th>来源</th><th>key</th><th>说明</th></tr>
 *   <tr><td>真实弹体实体</td><td>{@code 0x4000_0000 | entityId}</td>
 *       <td>和 {@link EntityTrailDriver} 用的是同一个 key，所以“实体驱动”和“火控虚拟排气”两条生产路径对同一发弹
 *           落在同一条带子上，不会画出两条</td></tr>
 *   <tr><td>火控虚拟弹</td><td>{@code 0x6000_0000 | proxyId}</td>
 *       <td>火控的 BVR 弹没有实体，只有 {@code VirtualRocketVisuals} 里一个 proxy；proxy 的实体 id 就是它的身份，
 *           由 {@code VirtualRocketVisualsMixin} 捕获（见 {@link #rememberVisual}）</td></tr>
 *   <tr><td>无身份的流</td><td>{@code 0x5000_0000 + n}</td>
 *       <td>既没有实体也没有火控虚拟尾迹的采样（例如弹体在客户端不可见时漏出来的尾部烟），由
 *           {@link EmitterTracker} 铸造一个 id。<b>它只负责“这团烟是哪一发的”，不负责“接哪条带子”</b>；
 *           接哪条带子永远只由 id 决定</td></tr>
 * </table>
 *
 * <h2>二级 ID（段级）</h2>
 * 弹体是“数字弹”：位置每 tick 刷新一次，所以尾迹是一段一段拉出来的虚线。同一条链里，每一 tick 的到达开一个
 * 新段（{@code segment + 1}），同一 tick 的多个采样属于同一段。规则：
 * <ul>
 *   <li>只允许相邻段连接：第 N 段的最后一个采样接第 N+1 段的第一个采样。因为采样只按段号递增地追加到同一条
 *       {@link TrailStore.Trail} 上，带子上的接缝天然只有 N-1 → N 这一种，不存在 1 → 3 的跨段连接。</li>
 *   <li>晚到的旧段采样（tick 小于当前段）被<b>丢弃</b>，而不是插进已闭合的段里——那会画出一个回头折角，
 *       也是“同一发弹自己织网”的来源。</li>
 * </ul>
 *
 * <p>被删掉、不许回来的旧连接方式（0.6.0）：{@code ParticleTrailFeed.selectChain} 的就近匹配（link_radius /
 * LINK_TIMEOUT_TICKS / continues 朝向判定）、{@code ownedChain}、{@code OWNER_KEYS} 映射、
 * {@code TrailStore.identityCovers} 的“附近有身份带子就不喂”判定。现在一个采样要么属于某个一级 ID，
 * 要么根本不接。
 */
public final class MissileTrailLink {
   /** 一级 ID：真实弹体实体。{@link EntityTrailDriver} 用同一个 key。 */
   static final long ENTITY_BASE = 0x4000_0000L;
   /** 一级 ID：火控虚拟弹（{@code VirtualRocketVisuals} 的 proxy 实体 id）。 */
   static final long VISUAL_BASE = 0x6000_0000L;
   /** 一级 ID：没有身份的流，由 {@link EmitterTracker} 从 {@code 0x5000_0000} 起铸造。 */
   static final long MINTED_BASE = 0x5000_0000L;
   /** 一级 ID：{@code debug_demo} 自检用的假弹，永远碰不到真正的导弹。 */
   static final long DEMO_BASE = 0x7000_0000L;
   /** 一级 ID 的低 28 位放实体 id；id 实际只会用到很小的正数（代理实体为负数，取低位仍然唯一）。 */
   private static final long ID_MASK = 0x0FFF_FFFFL;
   private static final long KIND_MASK = 0xF000_0000L;

   /** 一条链 = 一发导弹 = 一个一级 ID = 一个 {@link TrailStore} key。 */
   static final class Chain {
      private final long level1;
      private final long key;
      private final String profile;
      private final String origin;
      private Vec3 point;
      /** 当前段的 tick（段号由它推进）。 */
      private long tick;
      /** 二级 ID：段号，从 0 开始，每跨一个 tick 加一。 */
      private int segment;

      Chain(long level1, String profile, String origin, long tick) {
         this.level1 = level1;
         this.key = level1;
         this.profile = profile;
         this.origin = origin;
         this.tick = tick;
      }

      long level1() {
         return this.level1;
      }

      long key() {
         return this.key;
      }

      String profile() {
         return this.profile;
      }

      String origin() {
         return this.origin;
      }

      Vec3 point() {
         return this.point;
      }

      long tick() {
         return this.tick;
      }

      int segment() {
         return this.segment;
      }
   }

   /** 一个待连接的采样：它自带一级 ID，所以不存在“挑一条链”这一步。 */
   record Pending(long level1, Vec3 point, long tick, boolean virtual) {
   }

   /**
    * 火控虚拟排气刚报过的一发弹，用于压掉它自己那份尾迹粒子。
    *
    * <p>{@code level1} 一起记下来：判定“这颗粒子属于哪一发”时直接用标记的 id，而不是再猜一次。
    */
   record VirtualMark(Vec3 position, Vec3 velocity, long tick, long level1) {
   }

   private static final Map<Long, Chain> CHAINS = new LinkedHashMap<>();
   private static final Map<String, List<Pending>> PENDING = new LinkedHashMap<>();
   private static final List<VirtualMark> MARKS = new ArrayList<>();
   /** 标记超过这么多 tick 就与任何活着的弹无关了。 */
   private static final long MARK_TIMEOUT_TICKS = 20L;
   /** 一次 tick 最多收多少个采样（防止某个 mod 刷爆）。 */
   private static final int PENDING_CAP = 512;

   private static int statOutOfOrder;
   private static int statBlocked;
   private static int statDeduped;
   private static int statDropped;
   private static int statVisualCaptures;
   private static int statVisualStale;

   private MissileTrailLink() {
   }

   // ------------------------------------------------------------------ 一级 ID

   /** 一级 ID of a real projectile entity. The entity driver builds the same key. */
   public static long level1ForEntity(long entityId) {
      return ENTITY_BASE | (entityId & ID_MASK);
   }

   /** 一级 ID of a fire control virtual rocket, from its proxy entity id. */
   public static long level1ForVisual(long proxyEntityId) {
      return VISUAL_BASE | (proxyEntityId & ID_MASK);
   }

   /** {@code entity} / {@code visual} / {@code minted} / {@code demo}: which identity space this 一级 ID lives in. */
   static String kind(long level1) {
      long space = level1 & KIND_MASK;
      if (space == ENTITY_BASE) {
         return "entity";
      }

      if (space == VISUAL_BASE) {
         return "visual";
      }

      return space == DEMO_BASE ? "demo" : "minted";
   }

   /** True when this id came from a real identity (entity or fire control), not from the minting tracker. */
   static boolean identified(long level1) {
      long space = level1 & KIND_MASK;
      return space == ENTITY_BASE || space == VISUAL_BASE || space == DEMO_BASE;
   }

   /** {@code entity=1 visual=2 minted=0 demo=0} for {@code /trailrework status}. */
   static String counts() {
      int entity = 0;
      int visual = 0;
      int minted = 0;
      int demo = 0;
      for (Chain chain : CHAINS.values()) {
         String kind = kind(chain.level1);
         if ("entity".equals(kind)) {
            entity++;
         } else if ("visual".equals(kind)) {
            visual++;
         } else if ("demo".equals(kind)) {
            demo++;
         } else {
            minted++;
         }
      }

      return "entity=" + entity + " visual=" + visual + " minted=" + minted + " demo=" + demo;
   }

   // ------------------------------------------------------- 火控虚拟弹的身份捕获

   private static int pendingVisual;
   private static long pendingVisualTick;
   /** 单独一位：proxy 实体 id 可以是 0（火控的 nextId 从 0 往下减），不能拿 0 当“没捕获”。 */
   private static boolean pendingVisualSet;
   private static boolean loggedCapture;
   private static boolean warnedNoCapture;
   private static int statVirtualSamples;
   private static long lastReportTick;

   /**
    * Called by {@code VirtualRocketVisualsMixin} right before fire control pushes one missile's exhaust.
    *
    * <p>That call site has no id in its signature, but the proxy entity of the same visual is in scope one
    * instruction earlier, and that proxy <em>is</em> the missile's identity: one per rocket, never reused.
    */
   public static void rememberVisual(int proxyEntityId) {
      Minecraft minecraft = Minecraft.getInstance();
      ClientLevel level = minecraft == null ? null : minecraft.level;
      pendingVisual = proxyEntityId;
      pendingVisualTick = level == null ? 0L : level.getGameTime();
      pendingVisualSet = true;
      statVisualCaptures++;
      if (!loggedCapture) {
         loggedCapture = true;
         TrailRework.LOGGER.info(
            "[trail_rework] fire control round identity: proxy {} -> 0x{}", proxyEntityId, Long.toHexString(level1ForVisual(proxyEntityId))
         );
      }
   }

   /** Takes the captured proxy id as a 一级 ID, or {@code 0} when nothing was captured for this tick. */
   private static long takeVisualLevel1(long now) {
      if (!pendingVisualSet) {
         return 0L;
      }

      if (pendingVisualTick != now) {
         pendingVisualSet = false;
         statVisualStale++;
         return 0L;
      }

      int id = pendingVisual;
      pendingVisualSet = false;
      return level1ForVisual(id);
   }

   /**
    * 一级 ID of the fire control round captured this tick, or {@code 0}.
    *
    * <p>Separate from {@link #identifyVirtual} so it can be verified without a client level: the capture is
    * consume-once and tick stamped, and it is the only place where two rounds launched from the same pylon at
    * the same moment can still be told apart.
    */
   static long pendingVisualLevel1(long now) {
      return takeVisualLevel1(now);
   }

   // ------------------------------------------------------------ 生产侧（唯一入口）

   /**
    * Fire control's virtual exhaust: the authoritative sample of a round that has no entity.
    *
    * <p>Identity order is proxy id first: it is a true identity and cannot be stolen by a missile that happens
    * to fly next to this one. The entity lookup and the minting tracker are only fallbacks for the case where
    * the capture mixin did not run.
    */
   static long identifyVirtual(ClientLevel level, Vec3 position, Vec3 velocity) {
      long now = level.getGameTime();
      statVirtualSamples++;
      long visual = takeVisualLevel1(now);
      if (visual != 0L) {
         return visual;
      }

      // The capture is the only thing that makes two rounds of one salvo distinguishable, so a persistent
      // absence is worth one warning line in the log - it means the fire control mixin did not apply.
      if (!warnedNoCapture && statVirtualSamples > 200 && statVisualCaptures == 0) {
         warnedNoCapture = true;
         TrailRework.LOGGER.warn(
            "[trail_rework] {} fire control exhausts but no proxy identity captured - the virtual rocket mixin did not apply,"
               + " falling back to geometric identification",
            statVirtualSamples
         );
      }

      long entity = EmitterIndex.ownerKeyTight(position.x, position.y, position.z, velocity, 3.0);
      if (entity != 0L) {
         return entity;
      }

      return EmitterTracker.identify(position, velocity, now, bootstrapRadius());
   }

   /** One fire control exhaust sample. */
   static void sampleVirtual(ClientLevel level, String profile, Vec3 point, long level1) {
      if (point == null || level1 == 0L) {
         return;
      }

      sample(level, profile, level1, point, level.getGameTime(), true);
   }

   /**
    * One trail particle that could not be attributed to a visible projectile.
    *
    * <p>Its identity comes from the fire control mark that covers it (that mark knows which missile) or, when
    * there is none, from the minting tracker. It never picks a chain by distance.
    */
   static void sampleFromParticle(ClientLevel level, String profile, Vec3 point) {
      long now = level.getGameTime();
      long level1 = markLevel1At(point, now);
      if (level1 == 0L) {
         level1 = EmitterTracker.identify(point, null, now, bootstrapRadius());
      }

      sample(level, profile, level1, point, now, false);
   }

   /** The single place a sample enters. */
   static void sample(ClientLevel level, String profile, long level1, Vec3 point, long tick, boolean virtual) {
      TrailConfig.ParticleTrailSettings settings = TrailConfig.particleTrails();
      if (settings == null || !settings.enabled || level == null || profile == null || level1 == 0L) {
         return;
      }

      if (TrailConfig.profile(profile) == null) {
         return;
      }

      TrailConfig.VirtualTrailSettings virtualSettings = TrailConfig.virtualTrail();
      if (!virtual
         && virtualSettings != null
         && virtualSettings.blockParticles
         && (virtualSettings.profile == null || virtualSettings.profile.equals(profile))
         && covers(point, tick, virtualSettings.blockRadius, virtualSettings.blockTicks)) {
         // fire control draws this round's exhaust itself: the munition's own particle stays silent
         statBlocked++;
         return;
      }

      List<Pending> points = PENDING.computeIfAbsent(profile, ignored -> new ArrayList<>());
      if (points.size() < PENDING_CAP) {
         points.add(new Pending(level1, point, tick, virtual));
      }
   }

   /** Remembers one fire control exhaust sample together with the missile it belongs to. */
   static void markVirtual(Vec3 position, Vec3 velocity, long now, long level1) {
      if (position == null || level1 == 0L) {
         return;
      }

      MARKS.add(new VirtualMark(position, velocity, now, level1));
      while (MARKS.size() > 256) {
         MARKS.remove(0);
      }
   }

   // ------------------------------------------------------------------ 连接（唯一算法）

   /** One tick worth of samples: group by 一级 ID, order the segments, append. */
   static void tick() {
      flushPending();

      ClientLevel level = Minecraft.getInstance().level;
      long now = level == null ? 0L : level.getGameTime();
      if (!MARKS.isEmpty()) {
         MARKS.removeIf(mark -> now - mark.tick() > MARK_TIMEOUT_TICKS);
      }

      TrailConfig.OneRibbonSettings one = TrailConfig.oneRibbon();
      if (one != null && one.enabled) {
         TrailStore.hideDuplicateRibbons(one.headRadius, one.overlapRadius, one.minSamples, one.exemptProfiles);
      }

      // 每 5 秒、且只在有弹在飞时，往日志写一行身份统计：下一次排查读 latest.log 就够，不必要求玩家打命令
      if (!CHAINS.isEmpty() && now - lastReportTick > 100L) {
         lastReportTick = now;
         TrailRework.LOGGER.info(
            "[trail_rework] virtual rounds: chains={} {} captured={} stale={} splits={} segOutOfOrder={} exhausts={}",
            CHAINS.size(),
            counts(),
            statVisualCaptures,
            statVisualStale,
            EmitterTracker.splits(),
            statOutOfOrder,
            statVirtualSamples
         );
      }

      if (CHAINS.isEmpty()) {
         return;
      }

      Map<Long, TrailStore.Trail> live = TrailStore.view();
      Iterator<Map.Entry<Long, Chain>> iterator = CHAINS.entrySet().iterator();
      while (iterator.hasNext()) {
         if (!live.containsKey(iterator.next().getValue().key())) {
            iterator.remove();
         }
      }
   }

   private static void flushPending() {
      if (PENDING.isEmpty()) {
         return;
      }

      ClientLevel level = Minecraft.getInstance().level;
      if (level == null) {
         PENDING.clear();
         return;
      }

      double dedupeRadius = dedupeRadius();
      for (Map.Entry<String, List<Pending>> entry : PENDING.entrySet()) {
         String profile = entry.getKey();
         List<Pending> points = entry.getValue();
         if (points.isEmpty()) {
            continue;
         }

         // 一级 ID 分组：不同弹体的采样从这一刻起再也没有任何交集
         Map<Long, List<Pending>> byId = new LinkedHashMap<>();
         for (Pending pending : points) {
            byId.computeIfAbsent(pending.level1(), ignored -> new ArrayList<>()).add(pending);
         }

         for (Map.Entry<Long, List<Pending>> missile : byId.entrySet()) {
            Chain known = CHAINS.get(missile.getKey());
            List<Pending> ordered = orderSegments(missile.getValue(), known == null ? null : known.point());
            List<Pending> kept = dedupe(ordered, dedupeRadius);
            Vec3 previous = null;
            for (Pending pending : kept) {
               Vec3 point = pending.point();
               if (previous != null && previous.distanceToSqr(point) < 0.0025) {
                  // 同一段里两个完全重合的站：只留一个，否则带子会在原地折一下
                  continue;
               }

               connect(level, profile, missile.getKey(), point, pending.tick(), pending.virtual());
               previous = point;
            }
         }
      }

      PENDING.clear();
   }

   /**
    * 按段排序：先按 tick（段号递增），同一段内再从上一段的末尾出发做最近邻排序。
    *
    * <p>弹体是每 tick 刷新的数字弹，所以一次 flush 里可能同时有两段的采样（客户端 tick 边界落在两帧之间）。
    * 先分段、再段内排序，段与段之间就不会被排序插花——那是“同一发弹自己织出 Z 字”的另一种来源。
    *
    * <p>段内排序以前是“沿这一段自己张成的方向排”，方向由输入的第一个点决定，两段可能排出相反的方向，
    * 接缝处就会折一下。现在改成以上一段的末尾为起点做最近邻：这一段的第一个采样永远是离上一段最近的那个，
    * 带子只会接着往前走。
    *
    * @param previous 上一段最后一个采样（这条链还没有采样时为 null）
    */
   static List<Pending> orderSegments(List<Pending> points, Vec3 previous) {
      if (points.size() < 2) {
         return points;
      }

      List<Pending> sorted = new ArrayList<>(points);
      sorted.sort((left, right) -> Long.compare(left.tick(), right.tick()));
      List<Pending> result = new ArrayList<>(sorted.size());
      Vec3 reference = previous;
      int start = 0;
      while (start < sorted.size()) {
         int end = start + 1;
         long tick = sorted.get(start).tick();
         while (end < sorted.size() && sorted.get(end).tick() == tick) {
            end++;
         }

         List<Pending> segment = new ArrayList<>(sorted.subList(start, end));
         if (reference == null) {
            sortAlongPath(segment);
         } else {
            orderFromNearest(segment, reference);
         }

         result.addAll(segment);
         reference = segment.get(segment.size() - 1).point();
         start = end;
      }

      return result;
   }

   /** 从 {@code reference} 出发的最近邻排序：带子从上一段的末尾接着往前走，不会回头折一下。 */
   private static void orderFromNearest(List<Pending> points, Vec3 reference) {
      List<Pending> remaining = new ArrayList<>(points);
      points.clear();
      Vec3 at = reference;
      while (!remaining.isEmpty()) {
         int best = 0;
         double bestDistance = Double.MAX_VALUE;
         for (int index = 0; index < remaining.size(); index++) {
            double distance = at.distanceToSqr(remaining.get(index).point());
            if (distance < bestDistance) {
               bestDistance = distance;
               best = index;
            }
         }

         Pending next = remaining.remove(best);
         points.add(next);
         at = next.point();
      }
   }

   /** 段内排序：沿这一段自己张成的方向，避免鼻子先喷、尾巴后喷造成的回头折角。 */
   private static void sortAlongPath(List<Pending> points) {
      if (points.size() < 2) {
         return;
      }

      Vec3 first = points.get(0).point();
      Vec3 farthest = first;
      double spread = 0.0;
      for (Pending pending : points) {
         double distance = first.distanceToSqr(pending.point());
         if (distance > spread) {
            spread = distance;
            farthest = pending.point();
         }
      }

      Vec3 direction = farthest.subtract(first);
      if (direction.lengthSqr() > 1.0E-6) {
         Vec3 axis = direction.normalize();
         points.sort((left, right) -> Double.compare(left.point().subtract(first).dot(axis), right.point().subtract(first).dot(axis)));
      }
   }

   /**
    * 二级 ID 的推进规则（纯函数，方便无头验证）。
    *
    * @param segment     the chain's current 段号
    * @param currentTick the tick the chain's current 段 belongs to
    * @param sampleTick  the tick of the sample being connected
    * @return the sample's 段号, or {@code -1} when it belongs to an already closed 段 and must be dropped
    */
   static int nextSegment(int segment, long currentTick, long sampleTick) {
      if (sampleTick < currentTick) {
         // 旧段的采样：接上去就是跨段连接（第 3 段回头连第 1 段），只能丢
         return -1;
      }

      return sampleTick > currentTick ? segment + 1 : segment;
   }

   /**
    * The one link: a sample joins the chain of its 一级 ID, and only ever as the next 段.
    *
    * <p>No distance test, no heading test, no idle timeout, no "the nearest other chain looks closer" - none of
    * that can move a sample of one missile into another missile's ribbon.
    */
   private static void connect(ClientLevel level, String profile, long level1, Vec3 point, long tick, boolean virtual) {
      TrailConfig.ParticleTrailSettings settings = TrailConfig.particleTrails();
      TrailSettings trailSettings = TrailConfig.profile(profile);
      if (settings == null || trailSettings == null) {
         return;
      }

      Chain chain = CHAINS.get(level1);
      if (chain == null) {
         if (CHAINS.size() >= settings.maxTrails) {
            statDropped++;
            return;
         }

         chain = new Chain(level1, profile, originOf(virtual), tick);
         CHAINS.put(level1, chain);
      } else {
         int next = nextSegment(chain.segment, chain.tick, tick);
         if (next < 0) {
            statOutOfOrder++;
            return;
         }

         chain.segment = next;
      }

      chain.tick = tick;
      chain.point = point;
      TrailConfig.countFed();
      TrailStore.push(
         level,
         chain.key,
         point,
         trailSettings,
         tick,
         1.0,
         1.0,
         -1.0,
         -1,
         trailSettings.minSpeed,
         -1.0,
         identified(level1),
         -1,
         0.0F
      );
   }

   private static String originOf(boolean virtual) {
      return virtual ? "virt" : "part";
   }

   // ------------------------------------------------------------------ 防重复 / 抑制

   /**
    * 同一 tick 内，同一发弹的虚拟排气压掉它自己的尾迹粒子。
    *
    * <p>只比同一发起（一级 ID）的采样：0.6.0 之前这里不分弹体，A 弹的虚拟排气会把 6 格内 B 弹的粒子一起吞掉，
    * 那也是“两簇互串”的一种表现。
    */
   static List<Pending> dedupe(List<Pending> points, double radius) {
      if (radius <= 0.0 || points.size() < 2) {
         return points;
      }

      double limit = radius * radius;
      boolean[] drop = new boolean[points.size()];
      for (int index = 0; index < points.size(); index++) {
         Pending pending = points.get(index);
         if (pending.virtual()) {
            continue;
         }

         for (int other = 0; other < points.size(); other++) {
            Pending reference = points.get(other);
            if (!reference.virtual() || reference.tick() != pending.tick() || reference.level1() != pending.level1()) {
               continue;
            }

            if (reference.point().distanceToSqr(pending.point()) <= limit) {
               drop[index] = true;
               statDeduped++;
               break;
            }
         }
      }

      List<Pending> kept = new ArrayList<>(points.size());
      for (int index = 0; index < points.size(); index++) {
         if (!drop[index]) {
            kept.add(points.get(index));
         }
      }

      return kept;
   }

   /** True when a fire control mark of the last couple of ticks covers this spot. */
   static boolean covers(Vec3 point, long now, double radius, int windowTicks) {
      return markLevel1At(point, now, radius, windowTicks) != 0L;
   }

   /** 一级 ID of the missile whose exhaust corridor contains this spot, or {@code 0}. */
   static long markLevel1At(Vec3 point, long now) {
      TrailConfig.VirtualTrailSettings settings = TrailConfig.virtualTrail();
      double radius = settings == null ? 4.0 : settings.blockRadius;
      int window = settings == null ? 3 : settings.blockTicks;
      return markLevel1At(point, now, radius, window);
   }

   private static long markLevel1At(Vec3 point, long now, double radius, int windowTicks) {
      if (MARKS.isEmpty() || radius <= 0.0 || windowTicks < 0) {
         return 0L;
      }

      double limit = radius * radius;
      for (VirtualMark mark : MARKS) {
         if (now - mark.tick() > (long)windowTicks) {
            continue;
         }

         Vec3 at = mark.position();
         Vec3 velocity = mark.velocity();
         if (velocity != null && velocity.lengthSqr() > 1.0E-6) {
            Vec3 forward = velocity.normalize();
            double reach = Math.max(6.0, velocity.length() * 2.0);
            // how far behind the warhead the point sits, clamped to the tail corridor
            double along = Math.max(0.0, Math.min(reach, at.subtract(point).dot(forward)));
            at = at.subtract(forward.scale(along));
         }

         if (at.distanceToSqr(point) <= limit) {
            return mark.level1();
         }
      }

      return 0L;
   }

   private static double dedupeRadius() {
      TrailConfig.VirtualTrailSettings virtual = TrailConfig.virtualTrail();
      return virtual == null ? 0.0 : virtual.dedupeRadius;
   }

   private static double bootstrapRadius() {
      TrailConfig.ParticleTrailSettings settings = TrailConfig.particleTrails();
      return settings == null ? 24.0 : settings.linkRadius;
   }

   // ------------------------------------------------------------------ 诊断

   static int chains() {
      return CHAINS.size();
   }

   static int outOfOrder() {
      return statOutOfOrder;
   }

   static int blockedParticles() {
      return statBlocked;
   }

   static int dedupedSamples() {
      return statDeduped;
   }

   static int droppedSamples() {
      return statDropped;
   }

   /** How many fire control proxy identities were captured: {@code 0} means the mixin did not apply. */
   static int visualCaptures() {
      return statVisualCaptures;
   }

   /** How many fire control exhaust samples went through {@link #identifyVirtual}. */
   static int virtualSamples() {
      return statVirtualSamples;
   }

   /** Captures that were refused because the consumer ran in a different tick (should stay 0). */
   static int visualStale() {
      return statVisualStale;
   }

   static Chain chain(long key) {
      return CHAINS.get(key);
   }

   /** {@code l1=0x60000001 kind=visual seg=12 src=virt} for {@code /trailrework trails}. */
   static String describe(long key) {
      Chain chain = CHAINS.get(key);
      if (chain == null) {
         return "l1=? kind=? seg=?";
      }

      return "l1=0x"
         + Long.toHexString(chain.level1)
         + " kind="
         + kind(chain.level1)
         + " seg="
         + chain.segment
         + " src="
         + chain.origin;
   }

   static int marked() {
      return MARKS.size();
   }

   public static void clear() {
      CHAINS.clear();
      PENDING.clear();
      MARKS.clear();
      pendingVisual = 0;
      pendingVisualTick = 0L;
      pendingVisualSet = false;
      statOutOfOrder = 0;
      statBlocked = 0;
      statDeduped = 0;
      statDropped = 0;
      statVisualCaptures = 0;
      statVisualStale = 0;
      statVirtualSamples = 0;
      lastReportTick = 0L;
   }
}
