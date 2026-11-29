package com.trailrework;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * 干扰弹（flare）尾迹的<b>唯一</b>生产入口，也是干扰弹身份的唯一持有者。
 *
 * <p><b>这一路只管热诱弹</b>：导弹尾迹（{@link MissileTrailLink}）、气动尾迹（{@code TrailApi.pushInIdentity}）、
 * 音爆云都不经过本类，本类改坏了也只影响热诱弹。
 *
 * <h2>0.16.2 及更早：热诱弹之间会互串 / 走回头路</h2>
 *
 * <p>火控的虚拟热诱弹只把坐标报过来（{@code VirtualRocketParticles.countermeasure(level, position, camera)}，
 * 签名里没有任何 id），0.16.2 只能按「本 tick 还没被占用的最近链」分派（{@code ParticleTrailFeed.flareChain}，
 * 半径 24 格、10 tick 超时）。一次投放的几颗干扰弹彼此只隔一两格、速度也几乎一样，于是：
 * <ul>
 *   <li>这一 tick 把 A 的样本给了 B 的链，下一 tick 又换回来 —— 同一条带子在两个弹体之间来回跳，
 *       看上去就是<b>回退 / 折返</b>（互串）；</li>
 *   <li>投放散开或收拢时，若样本找不到“空闲链”就另起一条 —— 几条并成一条（并轨）。</li>
 * </ul>
 * 距离判据在「几颗几乎重合的弹体」面前没有信息量，怎么调半径都不对。
 *
 * <h2>0.17.x：身份在生成点拿，一颗干扰弹一条带子</h2>
 *
 * <p>照火控作者替换导弹尾迹时的做法（{@code @Local(argsOnly = true) Entity missile} + 按实体存尾迹），
 * 在<b>生成点</b>拿实体：{@code MissileLongRangeEffects.renderCountermeasureTrail(Entity)} 的头上那颗 proxy
 * 实体就是这颗干扰弹，id 由 {@code mixin/CountermeasureIdentityMixin} 交给 {@link #remember}。
 * 一级 ID 是 {@code 0x8000_0000 | flareId}（{@link #flareKey}），于是：
 * <ul>
 *   <li>一颗干扰弹 = 一个 key = 一条 {@link TrailStore} 带子，<b>结构上</b>不可能接到另一颗干扰弹的带子上；</li>
 *   <li>没有身份（mixin 没注上 / 火控换了版本）时每颗粒子独立成一条短寿命带子（{@link ParticleTrailFeed}），
 *       宁可多条短线，也不要并轨 —— <b>绝不</b>再按几何猜。</li>
 * </ul>
 */
public final class CountermeasureFeed {
   /** 干扰弹的一级 ID 号段（和导弹用的 0x4000/0x6000/0x5000/0x7000 都不重叠）。 */
   static final long FLARE_BASE = 0x8000_0000L;
   /** 低 28 位放实体 id（火控的 proxy 是负数，取低位仍然唯一）。 */
   private static final long ID_MASK = 0x0FFF_FFFFL;
   private static final long SPACE_MASK = 0xF000_0000L;
   private static final String FLARE_PROFILE = "flare";
   /** 这一圈里有真的干扰弹实体时不再补第二条带子：实体驱动已经在画它。 */
   private static final double ENTITY_RADIUS = 8.0;
   /** 捕获的位置和随后上报的位置差多少格还算同一颗弹（火控取的是世界位置，可能带物理体变换）。 */
   private static final double MATCH_RADIUS = 2.0;
   /** 同一次投放最多同时挂多少颗。 */
   private static final int MARK_CAP = 64;
   /** 捕获只对本 tick 有效，隔一 tick 就与任何发射都无关了。 */
   private static final long MARK_TICKS = 1L;

   /** 一次干扰弹身份捕获：火控准备画某颗热诱弹时，把它的 proxy 实体和位置交过来。 */
   record Mark(int entityId, Vec3 position, long tick) {
   }

   private static final List<Mark> MARKS = new ArrayList<>();
   private static int statCaptures;
   private static int statIdentified;
   private static int statFallback;
   private static int statEntity;
   private static boolean loggedCapture;

   private CountermeasureFeed() {
   }

   /** 干扰弹的一级 ID（= {@link TrailStore} 的 key）：{@code 0x8000_0000 | flareId}。 */
   static long flareKey(long entityId) {
      return FLARE_BASE | (entityId & ID_MASK);
   }

   /** {@code flare} / {@code other}：这个 key 是不是干扰弹号段（诊断 + 测试用）。 */
   static String kind(long key) {
      return (key & SPACE_MASK) == FLARE_BASE ? "flare" : "other";
   }

   /**
    * Called by {@code CountermeasureIdentityMixin} right before fire control draws one countermeasure trail.
    *
    * <p>那颗 proxy 实体就是这颗干扰弹的身份（一颗一个，从不复用）：火控作者替换导弹尾迹时用的也是这个办法，
    * 只是对象从弹体换成了干扰弹。
    */
   public static void remember(int entityId, Vec3 position, long now) {
      if (position == null) {
         return;
      }

      prune(now);

      // 同一颗弹同一个 tick 只记一次：这个方法对真实的干扰弹实体每帧都会被调一次（渲染线程），
      // 一帧不是一次新的投放。
      for (Mark mark : MARKS) {
         if (mark.entityId() == entityId && mark.tick() == now) {
            return;
         }
      }

      MARKS.add(new Mark(entityId, position, now));
      while (MARKS.size() > MARK_CAP) {
         MARKS.remove(0);
      }

      statCaptures++;
      if (!loggedCapture) {
         loggedCapture = true;
         TrailRework.LOGGER.info(
            "[trail_rework] countermeasure identity: flare {} -> 0x{}", entityId, Long.toHexString(flareKey(entityId))
         );
      }
   }

   /**
    * 一级 ID of the flare that is emitting at this reported position, or {@code 0}.
    *
    * <p>只在<b>本 tick 的捕获</b>里按位置取最近的一个，取到就销掉：一颗干扰弹一次捕获一次上报，
    * 所以同一次投放里靠得很近的几颗也能各拿各的 id，不会互相顶替。没有捕获就返回 0，调用方退化成
    * 「每颗粒子独立成条」，<b>绝不</b>再按几何去猜。
    */
   static long take(Vec3 position, long now) {
      if (MARKS.isEmpty() || position == null) {
         return 0L;
      }

      int best = -1;
      double bestDistance = MATCH_RADIUS * MATCH_RADIUS;
      for (int index = 0; index < MARKS.size(); index++) {
         Mark mark = MARKS.get(index);
         if (mark.tick() != now) {
            continue;
         }

         double distance = mark.position().distanceToSqr(position);
         if (distance <= bestDistance) {
            bestDistance = distance;
            best = index;
         }
      }

      if (best < 0) {
         return 0L;
      }

      return flareKey(MARKS.remove(best).entityId());
   }

   private static void prune(long now) {
      MARKS.removeIf(mark -> now - mark.tick() > MARK_TICKS);
   }

   /**
    * One countermeasure emission reported by fire control (usually one per flare per tick).
    *
    * @param position the flare's world position, exactly as the mod's own trail code received it
    */
   public static void sample(ClientLevel level, Vec3 position) {
      if (level == null || position == null) {
         return;
      }

      // 1) identity first - never a guess
      long owner = take(position, level.getGameTime());
      if (owner != 0L) {
         statIdentified++;
         ParticleTrailFeed.noteFlare(position);
         TrailApi.pushInIdentity(level, owner, FLARE_PROFILE, position, 1.0, 1.0, -1.0, -1, 0.0, -1.0);
         return;
      }

      // 2) a real flare entity of the same type already draws its own ribbon (entity driver): no second one
      if (nearRealCountermeasure(level, position, ENTITY_RADIUS)) {
         statEntity++;
         return;
      }

      // 3) no identity at all: one short ribbon per sample, never a shared track
      statFallback++;
      ParticleTrailFeed.feedFlare(level, FLARE_PROFILE, position.x, position.y, position.z);
   }

   private static boolean nearRealCountermeasure(ClientLevel level, Vec3 position, double radius) {
      double limit = radius * radius;
      for (Entity entity : level.entitiesForRendering()) {
         if (entity == null) {
            continue;
         }

         ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
         if (key == null || !key.getPath().contains("countermeasure")) {
            continue;
         }

         if (entity.position().distanceToSqr(position) <= limit) {
            return true;
         }
      }

      return false;
   }

   /** {@code /trailrework status}: how each flare sample was attributed this session. */
   static String status() {
      return "identity="
         + statIdentified
         + " fallback="
         + statFallback
         + " entity="
         + statEntity
         + " captured="
         + statCaptures;
   }

   /** Flare samples that got their own captured identity (should equal {@code captured} minus the unused ones). */
   static int identified() {
      return statIdentified;
   }

   /** Flare identity captures that arrived: {@code 0} means the countermeasure mixin did not apply. */
   static int captures() {
      return statCaptures;
   }

   public static void clear() {
      MARKS.clear();
      statCaptures = 0;
      statIdentified = 0;
      statFallback = 0;
      statEntity = 0;
      loggedCapture = false;
   }
}
