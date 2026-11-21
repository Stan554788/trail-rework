package com.trailrework;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import net.minecraft.world.phys.Vec3;

/**
 * 给“没有任何身份”的采样流铸造一级 ID。
 *
 * <p><b>它不是连接方式。</b>连接只发生在 {@link MissileTrailLink#connect}：采样带着一级 ID 进同一条链。
 * 本类只回答一个问题——这团烟是哪一发的——然后把 id 交出去；它从不挑选“哪条带子”，也从不把两条带子接起来。
 * 只有既没有实体、也没有火控虚拟排气可归属的采样才会走这里（例如弹体在客户端不可见时漏出来的尾部烟）。
 *
 * <p>判定仍然是几何的，但取得很紧：先按上一拍的位置加自己的步长预测，再把这个误差拆成沿航向与横向两部分——
 * 横向误差必须小于 {@link #LATERAL_TOLERANCE} 格（同一次齐射的两发弹就是靠这一条分开的），沿航向允许几拍的
 * 落差（客户端漏报、跳帧）。只有流的第一个采样没有步长可用，此时才退回到配置里的 {@code link_radius} 作为
 * 起手半径——这是唯一的宽判定，也只影响“本来就没有身份”的那一小撮烟。
 *
 * <p>id 铸造出来后永不复用：一条流沉默超过 {@link #TIMEOUT_TICKS} 就作废，再有烟就是一个新 id、一条新带子。
 */
public final class EmitterTracker {
   /** 铸造 id 的起点，和实体 id / 火控虚拟 id 的号段分开（0x4000_/0x6000_）。 */
   private static final long ID_BASE = 0x5000_0000L;
   /** 一条流沉默这么久就算消失，它的 id 不再被认领。 */
   private static final long TIMEOUT_TICKS = 40L;
   /** 横向容差（格）：一次齐射的两发弹横向就分开几格，同一条流不会。 */
   private static final double LATERAL_TOLERANCE = 3.0;
   /** 新 id 被铸造时，若这个距离内还有别的流，就算一次“可能被拆散”的计数（诊断用）。 */
   private static final double SPLIT_NEARBY = 32.0;

   /**
    * 一条被铸造出来的流。
    *
    * @param step 上一拍观察到的位移（每 tick），用来预测下一拍该出现在哪里
    */
   private record Entry(long id, Vec3 position, Vec3 step, long tick) {
   }

   private static final List<Entry> ENTRIES = new ArrayList<>();
   private static long nextId = ID_BASE;
   private static int created;
   private static int statSplits;

   private EmitterTracker() {
   }

   /** Number of streams currently tracked (for {@code /trailrework status}). */
   static int size() {
      return ENTRIES.size();
   }

   /** How many ids have been minted so far. */
   static int created() {
      return created;
   }

   /**
    * Identity of the stream this sample belongs to.
    *
    * @param velocity the sample's own motion, or null when the producer does not know it (a bare particle)
    * @param bootstrapRadius radius used for a stream's first step, where no motion is known yet
    * @return a stable id, never {@code 0}
    */
   static long identify(Vec3 position, Vec3 velocity, long now, double bootstrapRadius) {
      if (position == null) {
         return 0L;
      }

      prune(now);

      Vec3 speed = velocity == null ? Vec3.ZERO : velocity;
      Entry best = null;
      double bestDistance = Double.MAX_VALUE;
      for (Entry entry : ENTRIES) {
         if (now - entry.tick() > TIMEOUT_TICKS) {
            continue;
         }

         long dt = Math.max(1L, now - entry.tick());
         Vec3 step = entry.step();
         // one tick of prediction. A digital missile integrates its own velocity, so the trapezoid
         // (previous + current velocity)/2 is the right model: a homing round that pulls 20 deg per tick
         // lands within a fraction of a block of it, while predicting with the *previous* velocity only
         // put the prediction several blocks to the side and split the id every tick - the "the first few
         // segments connect, the rest come out dashes" symptom.
         Vec3 predicted = entry.position().add(prediction(step, speed, (double)dt));
         Vec3 delta = position.subtract(predicted);

         Vec3 heading = heading(speed, step);
         if (heading == null) {
            // no motion known on either side (the first sample of a stream): the only rule left is the
            // configured bootstrap radius, and this is the only wide test in the whole feed
            if (delta.length() > bootstrapRadius) {
               continue;
            }
         } else {
            double along = delta.dot(heading);
            double lateral = delta.subtract(heading.scale(along)).length();
            double rate = speed.lengthSqr() > 1.0E-6 ? speed.length() : step.length();
            double reach = Math.max(4.0, rate * ((double)dt + 1.0) + 2.0);
            double bend = speed.subtract(step).length();
            // A round that pulls hard changes its velocity by several blocks per tick, and the trapezoid
            // prediction leaves exactly half of that change as a sideways residual. So the lateral gate has
            // to grow with the *change* of velocity, never with the speed itself: a straight flying salvo
            // (bend ~ 0) keeps the tight 3 block gate that keeps two rounds of it apart.
            double lateralLimit = Math.max(LATERAL_TOLERANCE, bend * 0.7);
            if (lateral > lateralLimit || Math.abs(along) > reach) {
               continue;
            }

            if (speed.lengthSqr() > 1.0E-6 && step.lengthSqr() > 1.0E-6 && step.normalize().dot(heading) < 0.35) {
               // opposite headings: a different stream, not a continuation
               continue;
            }
         }

         double distance = delta.length();
         if (distance >= bestDistance) {
            continue;
         }

         bestDistance = distance;
         best = entry;
      }

      if (best != null) {
         Entry updated = advance(best, position, speed, now);
         replace(best, updated);
         return best.id();
      }

      if (nearby(position)) {
         // a brand new id next to a live stream: this is what "two clusters woven together" and "the
         // trail turns into dashes" look like from the inside, so it is counted for /trailrework status
         statSplits++;
      }

      long id = nextId++;
      created++;
      ENTRIES.add(new Entry(id, position, speed, now));
      return id;
   }

   private static boolean nearby(Vec3 position) {
      for (Entry entry : ENTRIES) {
         if (entry.position().distanceToSqr(position) <= SPLIT_NEARBY * SPLIT_NEARBY) {
            return true;
         }
      }

      return false;
   }

   /** How many ids were minted next to a live stream (0 in an ideal world). */
   static int splits() {
      return statSplits;
   }

   /** Direction of travel: the sample's own motion when known, otherwise the stream's last observed step. */
   private static Vec3 heading(Vec3 velocity, Vec3 step) {
      if (velocity.lengthSqr() > 1.0E-8) {
         return velocity.normalize();
      }

      return step.lengthSqr() > 1.0E-6 ? step.normalize() : null;
   }

   /**
    * One tick of prediction.
    *
    * <p>When both the stream's last step and the sample's own velocity are known, the trapezoid
    * {@code (step + velocity) / 2} is used. For a missile that is constantly changing heading that is the
    * exact model of its own integration step, so a hard turn can no longer make the new sample look like a
    * different stream; with only the previous step the prediction sat up to several blocks to the side of a
    * turning round, which is what split its id (and produced one short ribbon per tick).
    */
   private static Vec3 prediction(Vec3 step, Vec3 velocity, double ticks) {
      if (velocity.lengthSqr() > 1.0E-8) {
         return step.add(velocity).scale(0.5 * ticks);
      }

      return step.scale(ticks);
   }

   /**
    * New state for a matched stream.
    *
    * <p>The step is only re-learned when the tick actually advanced: two puffs of the same tick are one station,
    * and letting them define a "motion" would poison the prediction for the rest of the flight.
    */
   private static Entry advance(Entry entry, Vec3 position, Vec3 velocity, long now) {
      Vec3 step = entry.step();
      if (now > entry.tick()) {
         double ticks = (double)(now - entry.tick());
         Vec3 observed = position.subtract(entry.position()).scale(1.0 / ticks);
         step = velocity.lengthSqr() > 1.0E-8 ? velocity : observed;
      }

      return new Entry(entry.id(), position, step, now);
   }

   private static void replace(Entry old, Entry updated) {
      for (int index = 0; index < ENTRIES.size(); index++) {
         if (ENTRIES.get(index) == old) {
            ENTRIES.set(index, updated);
            return;
         }
      }

      ENTRIES.add(updated);
   }

   private static void prune(long now) {
      if (ENTRIES.isEmpty()) {
         return;
      }

      Iterator<Entry> iterator = ENTRIES.iterator();
      while (iterator.hasNext()) {
         if (now - iterator.next().tick() > TIMEOUT_TICKS) {
            iterator.remove();
         }
      }
   }

   public static void clear() {
      ENTRIES.clear();
      nextId = ID_BASE;
      created = 0;
      statSplits = 0;
   }
}
