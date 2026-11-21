package com.trailrework;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;

/**
 * 0.6.0 的唯一一套导弹尾迹连接方式：一级 ID（弹体）+ 二级 ID（段）。
 *
 * <p>这里验证的是这套规则的“判定核心”，也就是 {@link MissileTrailLink} 里不带客户端世界的部分：
 * <ul>
 *   <li><b>一级 ID</b>：一发弹一个 id，id 分足三段号段（实体 / 火控虚拟 / 铸造），任何两个不同一级 ID 都
 *       落在不同 key 上——连接只按 key 找链，所以不同弹体的尾迹在结构上就不可能互连。</li>
 *   <li><b>二级 ID</b>：只允许相邻段连接（N 接 N+1），已闭合的旧段晚到采样必须丢弃，不许回头补一段。</li>
 *   <li>同一 tick 内的采样先分段、再段内排序，段与段之间不会被排序插花。</li>
 *   <li>同 tick 的去重只在<b>同一发弹</b>内部生效，邻弹的粒子不会被吞掉。</li>
 * </ul>
 */
public final class MissileLinkTest {
   private static final List<String> FAILURES = new ArrayList<>();

   public static void main(String[] args) {
      MissileTrailLink.clear();
      level1Spaces();
      segmentAdjacency();
      segmentOrderIsPerTick();
      dedupeIsPerMissile();
      salvoAtOneSpot();

      System.out.println();
      if (FAILURES.isEmpty()) {
         System.out.println("ALL MISSILE LINK CHECKS PASSED");
         return;
      }

      System.out.println(FAILURES.size() + " MISSILE LINK CHECK(S) FAILED");
      for (String failure : FAILURES) {
         System.out.println("  " + failure);
      }

      System.exit(1);
   }

   /** 一级 ID：一发弹一个，号段分开，和实体驱动用的 key 完全一致。 */
   private static void level1Spaces() {
      long entity7 = MissileTrailLink.level1ForEntity(7L);
      long entity8 = MissileTrailLink.level1ForEntity(8L);
      long visual1 = MissileTrailLink.level1ForVisual(-1L);
      long visual2 = MissileTrailLink.level1ForVisual(-2L);
      System.out.println(
         "  ids: entity7=0x"
            + Long.toHexString(entity7)
            + " entity8=0x"
            + Long.toHexString(entity8)
            + " visual(-1)=0x"
            + Long.toHexString(visual1)
            + " visual(-2)=0x"
            + Long.toHexString(visual2)
      );

      // 实体 key 必须还是 EntityTrailDriver 一直用的那个 0x4000_0000|id，否则实体驱动和火控虚拟排气
      // 会为同一发弹画出两条带子
      check("entity key is unchanged", entity7 == 0x4000_0007L ? 1.0 : 0.0, 1.0);
      check("two entities are two keys", distinct(entity7, entity8), 1.0);
      check("two virtual rounds are two keys", distinct(visual1, visual2), 1.0);
      check("entity and virtual never collide", distinct(entity7, visual1), 1.0);
      check("kind(entity)", "entity".equals(MissileTrailLink.kind(entity7)) ? 1.0 : 0.0, 1.0);
      check("kind(visual)", "visual".equals(MissileTrailLink.kind(visual1)) ? 1.0 : 0.0, 1.0);
      check("identified(entity)", MissileTrailLink.identified(entity7) ? 1.0 : 0.0, 1.0);
      check("identified(visual)", MissileTrailLink.identified(visual1) ? 1.0 : 0.0, 1.0);
      check("minted is not identified", MissileTrailLink.identified(MissileTrailLink.MINTED_BASE + 3L) ? 0.0 : 1.0, 1.0);
   }

   /** 二级 ID：同 tick 同段，下一个 tick 进下一段，旧段晚到的采样被拒绝。 */
   private static void segmentAdjacency() {
      check("same tick stays in the segment", (double)MissileTrailLink.nextSegment(0, 100L, 100L), 0.0);
      check("next tick opens segment N+1", (double)MissileTrailLink.nextSegment(0, 100L, 101L), 1.0);
      check("and the one after that", (double)MissileTrailLink.nextSegment(7, 100L, 101L), 8.0);
      check("a gap still opens only the next segment", (double)MissileTrailLink.nextSegment(7, 100L, 104L), 8.0);
      check("a late sample of a closed segment is rejected", (double)MissileTrailLink.nextSegment(7, 104L, 103L), -1.0);
      check("... even one tick late", (double)MissileTrailLink.nextSegment(7, 104L, 103L), -1.0);
      check("... and far late", (double)MissileTrailLink.nextSegment(9, 104L, 100L), -1.0);
   }

   /** 一次 flush 里混着两段的采样时，必须先按段排，再段内排，不能让排序把段插花。 */
   private static void segmentOrderIsPerTick() {
      long id = MissileTrailLink.level1ForVisual(-9L);
      List<MissileTrailLink.Pending> mixed = new ArrayList<>();
      // 第 2 段（tick 101）：鼻子先喷，尾巴后喷 -> 输入顺序是反的
      mixed.add(new MissileTrailLink.Pending(id, new Vec3(0.0, 0.0, 14.0), 101L, true));
      mixed.add(new MissileTrailLink.Pending(id, new Vec3(0.0, 0.0, 10.0), 101L, true));
      // 第 1 段（tick 100），同样反序
      mixed.add(new MissileTrailLink.Pending(id, new Vec3(0.0, 0.0, 4.0), 100L, true));
      mixed.add(new MissileTrailLink.Pending(id, new Vec3(0.0, 0.0, 0.0), 100L, true));

      // 上一段（第 0 段）结束在原点附近
      List<MissileTrailLink.Pending> ordered = MissileTrailLink.orderSegments(mixed, new Vec3(0.0, 0.0, -1.0));
      StringBuilder path = new StringBuilder();
      for (MissileTrailLink.Pending pending : ordered) {
         path.append(String.format("%.0f@%d ", pending.point().z, pending.tick()));
      }

      System.out.println("  ordered: " + path.toString().trim());
      check("segment 1 comes first", ordered.get(0).tick(), 100.0);
      check("segment 1 starts nearest the previous segment", ordered.get(0).point().z, 0.0);
      check("segment 1 ends at its front", ordered.get(1).point().z, 4.0);
      check("segment 2 follows segment 1", ordered.get(2).tick(), 101.0);
      check("segment 2 starts nearest segment 1", ordered.get(2).point().z, 10.0);
      check("segment 2 ends at its front", ordered.get(3).point().z, 14.0);
   }

   /** 同 tick 去重只在同一发弹内部生效：邻弹的粒子不许被吞掉。 */
   private static void dedupeIsPerMissile() {
      long a = MissileTrailLink.level1ForVisual(-1L);
      long b = MissileTrailLink.level1ForVisual(-2L);

      List<MissileTrailLink.Pending> same = List.of(
         new MissileTrailLink.Pending(a, new Vec3(0.0, 0.0, 0.0), 100L, true),
         new MissileTrailLink.Pending(a, new Vec3(0.5, 0.0, 0.2), 100L, false)
      );
      check("one missile, one station per tick", (double)MissileTrailLink.dedupe(same, 6.0).size(), 1.0);

      List<MissileTrailLink.Pending> neighbours = List.of(
         new MissileTrailLink.Pending(a, new Vec3(0.0, 0.0, 0.0), 100L, true),
         new MissileTrailLink.Pending(b, new Vec3(0.5, 0.0, 0.2), 100L, false)
      );
      check("a neighbour's particle survives", (double)MissileTrailLink.dedupe(neighbours, 6.0).size(), 2.0);

      List<MissileTrailLink.Pending> nextTick = List.of(
         new MissileTrailLink.Pending(a, new Vec3(0.0, 0.0, 0.0), 100L, true),
         new MissileTrailLink.Pending(a, new Vec3(0.0, 0.0, 3.0), 101L, false)
      );
      check("the next tick is always a new station", (double)MissileTrailLink.dedupe(nextTick, 6.0).size(), 2.0);
   }

   /**
    * 验收：相近位置发射的多枚弹。
    *
    * <p>火控虚拟弹的身份来自 proxy 实体——同一发弹在整个飞行过程中一直是它，齐射里每一发都不相同，
    * 所以“同点同速同时发射”也分得开。铸造（{@link EmitterTracker}）做不到这一点，这正是必须用真身份的原因。
    */
   private static void salvoAtOneSpot() {
      MissileTrailLink.clear();
      EmitterTracker.clear();

      long first = MissileTrailLink.level1ForVisual(-1L);
      long second = MissileTrailLink.level1ForVisual(-2L);
      long third = MissileTrailLink.level1ForVisual(-3L);
      check("a three round salvo gets three ids", distinct(first, second) * distinct(second, third) * distinct(first, third), 1.0);

      // 同一 tick 内三发弹各报一次：每个 proxy 都被单独消费，互不覆盖
      Vec3 spot = new Vec3(100.0, 64.0, 100.0);
      Vec3 heading = new Vec3(0.0, 0.0, 8.0);
      long[] captured = new long[3];
      for (int index = 0; index < 3; index++) {
         MissileTrailLink.rememberVisual(-1 - index);
         captured[index] = MissileTrailLink.pendingVisualLevel1(0L);
      }

      System.out.println(
         "  captured: 0x"
            + Long.toHexString(captured[0])
            + " 0x"
            + Long.toHexString(captured[1])
            + " 0x"
            + Long.toHexString(captured[2])
      );
      check("every round keeps its own captured id", distinct(captured[0], captured[1]), 1.0);
      check("... and the third one too", distinct(captured[1], captured[2]), 1.0);
      check("captured id is the visual space", MissileTrailLink.kind(captured[0]).equals("visual") ? 1.0 : 0.0, 1.0);

      // 捕获是“一次性”的：同一次捕获不会被两发弹共用
      MissileTrailLink.rememberVisual(-4);
      long once = MissileTrailLink.pendingVisualLevel1(0L);
      long again = MissileTrailLink.pendingVisualLevel1(0L);
      check("a capture is consumed once", distinct(once, again), 1.0);

      // 过期的捕获不许被下一发弹拿走
      MissileTrailLink.rememberVisual(-5);
      long stale = MissileTrailLink.pendingVisualLevel1(7L);
      check("a stale capture is refused", (double)stale, 0.0);

      // 记录一下铸造的极限：两发弹在同一位置、同一速度被“识别”时，铸造只能给出一个 id
      long mintedA = EmitterTracker.identify(spot, heading, 500L, 24.0);
      long mintedB = EmitterTracker.identify(spot, heading, 500L, 24.0);
      System.out.println("  minted at one spot: 0x" + Long.toHexString(mintedA) + " / 0x" + Long.toHexString(mintedB));
      check("minting cannot split a same-point salvo (why a real id is required)", distinct(mintedA, mintedB), 0.0);
   }

   private static double distinct(long left, long right) {
      return left == right ? 0.0 : 1.0;
   }

   private static void check(String what, double actual, double expected) {
      boolean ok = Math.abs(actual - expected) < 1.0E-6;
      System.out.println("  " + (ok ? "ok  " : "FAIL") + " " + what + "  expected=" + expected + " actual=" + actual);
      if (!ok) {
         FAILURES.add(what + ": expected " + expected + ", got " + actual);
      }
   }
}
