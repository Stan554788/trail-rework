package com.trailrework;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Per tick index of the projectiles that own a trail, i.e. the ones a driver rule matches.
 *
 * <p>This is what makes our trails behave like TaoV's: a trail belongs to one projectile id, never to
 * "whatever particle happened to be closest". A particle stream that belongs to a live projectile is
 * therefore only consumed, not fed into a second ribbon, and a salvo can never weave two ribbons together.
 */
public final class EmitterIndex {
   private record Entry(long id, String profile, Vec3 position, Vec3 velocity, double speed) {
   }

   private static final List<Entry> ENTRIES = new ArrayList<>();
   private static int statOwned;

   private EmitterIndex() {
   }

   static void rebuild(ClientLevel level, Iterable<? extends Entity> entities) {
      ENTRIES.clear();
      if (level == null) {
         return;
      }

      for (Entity entity : entities) {
         if (entity == null || entity.isRemoved()) {
            continue;
         }

         TrailConfig.DriverRule rule = TrailConfig.ruleFor(entity.getType());
         if (rule == null) {
            continue;
         }

         Vec3 velocity = entity.getDeltaMovement();
         double speed = velocity.length();
         if (!rule.wantsSample(entity.tickCount, speed)) {
            continue;
         }

         ENTRIES.add(new Entry(entity.getId(), rule.settings().name, entity.position(), velocity, speed));
         if (ENTRIES.size() >= 512) {
            break;
         }
      }
   }

   static void clear() {
      ENTRIES.clear();
   }

   /**
    * Profile of the projectile that owns this spot, or {@code null} when nothing is there.
    *
    * <p>The tolerance follows the projectile's own speed, because its trail samples are always emitted
    * behind the nose by up to one tick of travel.
    */
   static String ownerAt(double x, double y, double z) {
      Entry owner = nearest(x, y, z, null);
      return owner == null ? null : owner.profile();
   }

   /** Trail key of the projectile that owns this spot (shared with the entity driver), or 0. */
   static long ownerKeyAt(double x, double y, double z) {
      return ownerKeyAt(x, y, z, null);
   }

   /**
    * Trail key of the projectile that owns this spot, disambiguated by direction of travel.
    *
    * <p>A salvo flies in formation, so several projectiles can be inside each other's tolerance. Scoring
    * by proximity <em>and</em> by how well the sample's velocity matches the projectile's is what keeps
    * each sample on its own ribbon instead of letting two of them swap, which is what made a salvo's
    * trail jump back and forth.
    */
   static long ownerKeyAt(double x, double y, double z, Vec3 velocity) {
      Entry owner = nearest(x, y, z, velocity);
      return owner == null ? 0L : MissileTrailLink.level1ForEntity(owner.id());
   }

   /**
    * 涓€绾?ID of the projectile that is at this spot right now, or {@code 0}.
    *
    * <p>Stricter than {@link #ownerKeyAt}: a hard distance cap, so a sample can never inherit a
    * <em>neighbour's</em> identity. It is the fallback for samples that carry no identity of their own.
    */
   static long ownerKeyTight(double x, double y, double z, Vec3 velocity, double maxDistance) {
      if (maxDistance <= 0.0) {
         return 0L;
      }

      Entry best = null;
      double bestScore = -1.0;
      Vec3 direction = velocity != null && velocity.lengthSqr() > 1.0E-8 ? velocity.normalize() : null;
      for (Entry entry : ENTRIES) {
         double distance = Math.sqrt(entry.position().distanceToSqr(x, y, z));
         if (distance > maxDistance) {
            continue;
         }

         double align = 1.0;
         if (direction != null && entry.velocity().lengthSqr() > 1.0E-8) {
            align = Math.max(0.0, entry.velocity().normalize().dot(direction));
         }

         double score = align * (1.0 - distance / maxDistance + 1.0E-3);
         if (score > bestScore) {
            bestScore = score;
            best = entry;
         }
      }

      if (best == null) {
         return 0L;
      }

      statOwned++;
      return ownerKey(best.id());
   }

   /** {@code 0x4000_0000 | entityId} of the owning projectile, or {@code 0}. */
   static long ownerKey(long entityId) {
      return MissileTrailLink.level1ForEntity((int)entityId);
   }

   /**
    * Trail key of the projectile whose exhaust corridor contains this spot, or {@code 0}.
    *
    * <p>Plain distance is a poor test for a trail sample: it is emitted behind the nose by up to a tick of
    * travel, so at 4 blocks/tick a sample 8 blocks back is already outside the old radius while still
    * belonging to that projectile. This walks each projectile's own corridor instead - behind the nose,
    * within its reach, and laterally close - which also keeps two projectiles flying side by side apart,
    * because they are laterally far even when they are longitudinally level.
    */
   static long ownerKeyBehind(double x, double y, double z) {
      Entry best = null;
      double bestAlong = Double.MAX_VALUE;
      for (Entry entry : ENTRIES) {
         Vec3 velocity = entry.velocity();
         if (velocity.lengthSqr() < 1.0E-6) {
            continue;
         }

         Vec3 forward = velocity.normalize();
         Vec3 offset = new Vec3(x - entry.position().x, y - entry.position().y, z - entry.position().z);
         double along = -offset.dot(forward);
         double lateral = offset.add(forward.scale(along)).length();
         double reach = Math.max(6.0, entry.speed() * 3.0);
         if (along < -1.5 || along > reach) {
            continue;
         }

         if (lateral > Math.max(3.0, entry.speed() * 0.6 + 2.0)) {
            continue;
         }

         if (along < bestAlong) {
            bestAlong = along;
            best = entry;
         }
      }

      if (best == null) {
         return 0L;
      }

      statOwned++;
      return MissileTrailLink.level1ForEntity(best.id());
   }

   /**
    * 一颗烟到底属于谁：**尾流轴 + 侧向距离**，不是「离谁近」。
    *
    * <p>0.15.0 改法（互串根因）：旧版用 3D 距离打分，半径 {@code max(6, 速度*4)}。编队飞行的两发弹横向只隔
    * 两三格，而尾烟是在弹尾后方几格产生的，所以「A 弹尾巴上的烟」到 B 弹的 3D 距离常常比到 A 弹本体还近 ——
    * 于是这颗烟被判给 B，A 的带子少一段（虚线）、B 的带子多一段（织网）。横向距离能区分这种事：烟在谁的
    * 尾流轴上就属于谁，两个平行编队的轴线天然分开。
    *
    * <p>判定条件（三道，任何一道不过就不认领，交给粒子链那条路）：
    * <ul>
    *   <li>{@code along >= -1.5}：烟必须在弹体**后面**，前面的烟不可能是这发的尾迹；</li>
    *   <li>{@code along <= max(3, 速度*3)}：太远的烟不是这发的（超视距的尾迹另有 {@link #ownerKeyBehind}）；</li>
    *   <li>{@code lateral <= max(1.25, 速度*0.35 + 0.6)}：到轴线（沿速度方向的直线）的垂直距离。</li>
    * </ul>
    *
    * <p>候选之间先比侧向距离，再比「离喷口多远」（{@code |along - tail|}），所以轴线交叉时也只会挑一个，
    * 不会来回跳。
    */
   private static Entry nearest(double x, double y, double z, Vec3 velocity) {
      Entry best = null;
      double bestLateral = Double.MAX_VALUE;
      double bestTail = Double.MAX_VALUE;
      Vec3 direction = velocity != null && velocity.lengthSqr() > 1.0E-8 ? velocity.normalize() : null;
      for (Entry entry : ENTRIES) {
         Vec3 to = new Vec3(x - entry.position().x, y - entry.position().y, z - entry.position().z);
         Vec3 axis = entry.velocity().lengthSqr() > 1.0E-8 ? entry.velocity().normalize() : null;
         double along;
         double lateral;
         if (axis == null) {
            along = 0.0;
            lateral = to.length();
         } else {
            along = -to.dot(axis);
            lateral = to.add(axis.scale(along)).length();
         }

         // 烟在弹体后面，且不能远到像是另一发弹留下的
         if (along < -1.5 || along > Math.max(3.0, entry.speed() * 3.0)) {
            continue;
         }

         if (lateral > Math.max(1.25, entry.speed() * 0.35 + 0.6)) {
            continue;
         }

         // 朝向不一致的（对头飞、交叉飞）直接排除：两发对头时它们的尾流轴也是同一条线
         if (direction != null && axis != null && axis.dot(direction) < 0.25) {
            continue;
         }

         double tail = Math.abs(along - Math.max(1.5, Math.min(10.0, entry.speed() * 1.5)));
         if (lateral < bestLateral - 1.0E-6 || (Math.abs(lateral - bestLateral) <= 1.0E-6 && tail < bestTail)) {
            bestLateral = lateral;
            bestTail = tail;
            best = entry;
         }
      }

      if (best != null) {
         statOwned++;
      }

      return best;
   }

   static int size() {
      return ENTRIES.size();
   }

   static int statOwned() {
      return statOwned;
   }
}
