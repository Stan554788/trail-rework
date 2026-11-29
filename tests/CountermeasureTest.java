package com.trailrework;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.world.phys.Vec3;

/**
 * 干扰弹（flare）尾迹的身份 —— 只测热诱弹这一路，不碰导弹。
 *
 * <p>0.16.2 及更早，火控的虚拟热诱弹只把坐标报过来，于是连接只能按「本 tick 还没被占用的最近链」猜
 * （{@code ParticleTrailFeed.flareChain}，半径 24 格、10 tick 超时）。一次投放的几颗干扰弹彼此只隔一两格，
 * 最近匹配没有信息量：这一 tick A 的样本被算到 B 的带子上、下一 tick 又换回来，同一条带子就在两颗弹之间
 * 来回折返（互串 / 回头路）；投放散开又会各自另起一条（并轨）。
 *
 * <p>现在身份在生成点拿：{@code CountermeasureIdentityMixin} 在
 * {@code MissileLongRangeEffects.renderCountermeasureTrail(Entity)} 的头上把 proxy 实体 id 和位置交给
 * {@link CountermeasureFeed#remember}，紧接着 {@link CountermeasureFeed#take} 按「本 tick + 最近位置」取回。
 * 这里验证的就是这套判定的核心，不需要客户端世界：
 * <ul>
 *   <li>干扰弹有自己的一级 ID 号段（{@code 0x8000_0000}），和导弹用的号段都不撞；</li>
 *   <li>一次捕获只被消费一次、只在本 tick 有效，所以同一次投放的几颗各拿各的 id（不会来回折返）；</li>
 *   <li>没有捕获就返回 0 —— 调用方退化成「每颗粒子独立成条」，绝不按几何认领。</li>
 * </ul>
 */
public final class CountermeasureTest {
   private static final List<String> FAILURES = new ArrayList<>();

   public static void main(String[] args) {
      CountermeasureFeed.clear();

      identitySpace();
      captureIsConsumedOnce();
      captureIsTickScoped();
      nearestFlareWins();
      samePointBurstStaysApart();
      missileKeysAreNotFlareKeys();
      noCaptureMeansNoIdentity();
      flareDissolve();
      flareProfile();

      System.out.println();
      if (FAILURES.isEmpty()) {
         System.out.println("ALL COUNTERMEASURE CHECKS PASSED");
         return;
      }

      System.out.println(FAILURES.size() + " COUNTERMEASURE CHECK(S) FAILED");
      for (String failure : FAILURES) {
         System.out.println("  " + failure);
      }

      System.exit(1);
   }

   /** 一级 ID：干扰弹一段号段，和谁都撞不上。 */
   private static void identitySpace() {
      long flare = CountermeasureFeed.flareKey(-1000001L);
      long other = CountermeasureFeed.flareKey(-1000002L);
      System.out.println(
         "  ids: flare(-1000001)=0x" + Long.toHexString(flare) + " flare(-1000002)=0x" + Long.toHexString(other)
      );

      check("a flare has its own identity space", "flare".equals(CountermeasureFeed.kind(flare)) ? 1.0 : 0.0, 1.0);
      check("two flares are two keys", distinct(flare, other), 1.0);
   }

   /** 一次捕获一次上报：同一颗干扰弹的第二个样本必须自己走兜底，不许再抢别人的 id。 */
   private static void captureIsConsumedOnce() {
      CountermeasureFeed.clear();
      Vec3 at = new Vec3(100.0, 64.0, 100.0);
      long expected = CountermeasureFeed.flareKey(-1000001L);
      CountermeasureFeed.remember(-1000001, at, 200L);

      long first = CountermeasureFeed.take(at, 200L);
      long second = CountermeasureFeed.take(at, 200L);
      System.out.println("  captured 0x" + Long.toHexString(first) + " then 0x" + Long.toHexString(second));
      check("a captured flare keeps its own id", (double)first, (double)expected);
      check("a capture is consumed once", (double)second, 0.0);
   }

   /** 捕获只属于它自己那个 tick：上一 tick 的捕获不许被下一颗干扰弹拿走。 */
   private static void captureIsTickScoped() {
      CountermeasureFeed.clear();
      Vec3 at = new Vec3(0.0, 64.0, 0.0);
      long expected = CountermeasureFeed.flareKey(-1000003L);
      CountermeasureFeed.remember(-1000003, at, 200L);

      check("a capture from another tick is refused", (double)CountermeasureFeed.take(at, 201L), 0.0);
      check("... and it is still there for its own tick", (double)CountermeasureFeed.take(at, 200L), (double)expected);
   }

   /**
    * 一次投放：三颗干扰弹各自只隔一格多，捕获和上报按「抓一颗、报一颗」交错发生。
    *
    * <p>取最近的那一个捕获，所以靠得多近都不会互相顶替 —— 这正是 0.16.2 里「带子来回折返」的来源。
    */
   private static void nearestFlareWins() {
      CountermeasureFeed.clear();
      Vec3 a = new Vec3(0.5, 64.0, 0.0);
      Vec3 b = new Vec3(1.4, 64.0, 0.8);
      Vec3 c = new Vec3(-0.6, 64.5, 1.1);
      CountermeasureFeed.remember(-1000010, a, 300L);
      CountermeasureFeed.remember(-1000011, b, 300L);
      CountermeasureFeed.remember(-1000012, c, 300L);

      long gotB = CountermeasureFeed.take(b, 300L);
      long gotC = CountermeasureFeed.take(c, 300L);
      long gotA = CountermeasureFeed.take(a, 300L);
      System.out.println(
         "  burst of three: b=0x" + Long.toHexString(gotB) + " c=0x" + Long.toHexString(gotC) + " a=0x" + Long.toHexString(gotA)
      );

      check("the middle flare gets its own id", (double)gotB, (double)CountermeasureFeed.flareKey(-1000011L));
      check("the far flare gets its own id", (double)gotC, (double)CountermeasureFeed.flareKey(-1000012L));
      check("the third flare gets its own id", (double)gotA, (double)CountermeasureFeed.flareKey(-1000010L));
      check("three flares, three keys", distinct(gotA, gotB) * distinct(gotB, gotC) * distinct(gotA, gotC), 1.0);
   }

   /** 同一点放出的几颗（最坏情况）：仍然一颗一个 id，不会并成一条。 */
   private static void samePointBurstStaysApart() {
      CountermeasureFeed.clear();
      Vec3 same = new Vec3(10.0, 64.0, 10.0);
      CountermeasureFeed.remember(-1000030, same, 600L);
      CountermeasureFeed.remember(-1000031, same, 600L);

      long one = CountermeasureFeed.take(same, 600L);
      long two = CountermeasureFeed.take(same, 600L);
      long three = CountermeasureFeed.take(same, 600L);
      System.out.println("  same point burst: 0x" + Long.toHexString(one) + " 0x" + Long.toHexString(two) + " 0x" + Long.toHexString(three));

      check("a same point burst still gets two ids", distinct(one, two), 1.0);
      check("and no third id", (double)three, 0.0);
      check(
         "both are flare ids",
         "flare".equals(CountermeasureFeed.kind(one)) && "flare".equals(CountermeasureFeed.kind(two)) ? 1.0 : 0.0,
         1.0
      );
   }

   /** 号段隔离：干扰弹的 key 绝不会等于导弹（实体 / 火控虚拟弹）的 key。 */
   private static void missileKeysAreNotFlareKeys() {
      long flare = CountermeasureFeed.flareKey(7L);
      long entity = MissileTrailLink.level1ForEntity(7L);
      long visual = MissileTrailLink.level1ForVisual(7L);
      check("a flare key is not a projectile key", distinct(flare, entity), 1.0);
      check("a flare key is not a fire control round key", distinct(flare, visual), 1.0);
      check("the projectile key space is untouched", (double)(MissileTrailLink.level1ForEntity(7L) == 0x4000_0007L ? 1 : 0), 1.0);
   }

   /** 没捕获 = 没身份：调用方只能走「每颗粒子独立成条」，绝不按几何认领。 */
   private static void noCaptureMeansNoIdentity() {
      CountermeasureFeed.clear();
      check("no capture, no identity", (double)CountermeasureFeed.take(new Vec3(1.0, 2.0, 3.0), 500L), 0.0);
      check("nothing was captured", (double)CountermeasureFeed.captures(), 0.0);
   }

   private static double distinct(long left, long right) {
      return left == right ? 0.0 : 1.0;
   }

   /**
    * 0.20.0：热诱弹的「扩散消散」与「烟团大小波动」—— 只动 flare 这一个 profile。
    *
    * <p>规则：{@code dissolve_spread} / {@code puff_dissolve_growth} 都是「最多到自己 3 倍」（2.0 就是 3 倍），
    * 起点由 {@code life_fade_start} 决定；两者在 0 时必须严格是 1.0，别的 profile 一个字节都不会变。
    */
   private static void flareDissolve() {
      TrailSettings flare = TrailSettings.defaults("flare");
      JsonObject json = JsonParser.parseString(
         "{\"dissolve_spread\":2.0,\"puff_dissolve_growth\":2.0,\"life_fade_start\":0.30,"
            + "\"dissolve_color_rgb\":[176,182,194],\"dissolve_mix\":0.5,"
            + "\"puff_size_jitter\":0.6,\"puff_clump\":0.55}"
      ).getAsJsonObject();
      flare.read(json);

      check("flare ribbon spreads to 3x", flare.dissolveWiden(1.0), 3.0);
      check("flare puffs spread to 3x", flare.puffDissolveWiden(1.0), 3.0);
      check("no spread right at the flare", flare.dissolveWiden(0.0), 1.0);
      check("no puff growth right at the flare", flare.puffDissolveWiden(0.0), 1.0);
      check("spreading waits for life_fade_start", flare.dissolveWiden(0.29), 1.0);
      double halfway = flare.dissolveWiden(0.65);
      check("halfway spread is between 1x and 3x", halfway > 1.0 && halfway < 3.0 ? 1.0 : 0.0, 1.0);
      check("spread never passes 3x", flare.dissolveWiden(2.0) <= 3.0 + 1.0E-9 ? 1.0 : 0.0, 1.0);

      // 颜色：刚出来时必须还是 profile 颜色；消散到尾巴必须已经偏向 dissolve_color
      check("a fresh sample keeps the profile colour", (double)(flare.dissolveTint(0xFFFFFF, 0.0) & 0xFFFFFF), (double)0xFFFFFF);
      int tail = flare.dissolveTint(0xFFFFFF, 1.0) & 0xFFFFFF;
      int tailRed = (tail >> 16) & 0xFF;
      check("the dissolving tail drifts in colour", tailRed < 255 && tailRed > 176 ? 1.0 : 0.0, 1.0);

      // 默认设置（没有这两个键）必须完全不动：这就是「不碰别的 profile」的保证
      TrailSettings untouched = TrailSettings.defaults("missile");
      untouched.read(JsonParser.parseString("{}").getAsJsonObject());
      check("a profile without the keys keeps its width", untouched.dissolveWiden(1.0), 1.0);
      check("a profile without the keys keeps puff size", untouched.puffDissolveWiden(1.0), 1.0);
      check("a profile without the keys keeps its colour", (double)(untouched.dissolveTint(0x123456, 1.0) & 0xFFFFFF), (double)0x123456);
      check("puff size jitter parses", flare.puffSizeJitter, 0.6);
      check("puff clump parses", flare.puffClump, 0.55);

      // 0.20.1：亮度（只给气动尾迹用）—— 1.0 必须精确等于「不改」，0.62 必须把白压到 158 左右
      TrailSettings dark = TrailSettings.defaults("aero");
      dark.read(JsonParser.parseString("{\"brightness\":0.62}").getAsJsonObject());
      check("brightness parses", dark.brightness, 0.62);
      check("a dimmed white is grey", (double)((dark.dim(0xFFFFFF) >> 16) & 0xFF), 158.0);
      check("dimming keeps the hue ratio", (double)((dark.dim(0xFF8040) >> 16) & 0xFF), 158.0);
      check("dimming touches every channel", (double)((dark.dim(0xFF8040) >> 8) & 0xFF), 79.0);
      check("dimming clamps to black at the bottom", (double)(dark.dim(0x000000) & 0xFFFFFF), 0.0);
      check("the default profile keeps its colour exactly", (double)(flare.dim(0x123456) & 0xFFFFFF), (double)0x123456);
      check("brightness is clamped to a sane range", TrailSettings.defaults("aero").brightness, 1.0);
   }

   /** 随包默认配置里的 flare 块必须带着这几个键，而且不能顺手改到别的 profile。 */
   private static void flareProfile() {
      try (InputStream stream = TrailConfig.class.getResourceAsStream("/trail_rework.default.json")) {
         if (stream == null) {
            System.out.println("FAILED: /trail_rework.default.json is not in the jar");
            System.exit(1);
         }

         JsonObject root = JsonParser.parseString(new String(stream.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
         JsonObject flare = root.getAsJsonObject("profiles").getAsJsonObject("flare");
         check("flare spreads to 3x (config)", flare.get("dissolve_spread").getAsDouble(), 2.0);
         check("flare puffs spread to 3x (config)", flare.get("puff_dissolve_growth").getAsDouble(), 2.0);
         check("flare spread starts early (config)", flare.get("life_fade_start").getAsDouble(), 0.30);
         check("flare puff size jitter (config)", flare.get("puff_size_jitter").getAsDouble(), 0.6);
         check("flare puff clump (config)", flare.get("puff_clump").getAsDouble(), 0.55);
         check("flare puff size range (config)", flare.get("puff_size_max").getAsDouble() - flare.get("puff_size_min").getAsDouble(), 3.1);
         check("flare dissolve tint (config)", flare.get("dissolve_mix").getAsDouble(), 0.5);
         check("flare puffs open with age (config)", flare.get("puff_size_growth").getAsDouble(), 0.9);

         JsonObject missile = root.getAsJsonObject("profiles").getAsJsonObject("missile");
         check("the missile profile has no dissolve spread", missile.has("dissolve_spread") ? 0.0 : 1.0, 1.0);
         JsonObject aero = root.getAsJsonObject("profiles").getAsJsonObject("aero");
         check("the aero profile keeps its own dissolve spread (0.20.4: 1.5x)", aero.get("dissolve_spread").getAsDouble(), 0.5);
         // 0.20.1: the aero ribbon is dimmed because its colour comes from the block (white)
         check("the aero profile is dimmed (config)", aero.get("brightness").getAsDouble(), 0.62);
         check("the missile profile is not dimmed (config)", missile.has("brightness") ? 0.0 : 1.0, 1.0);
         JsonObject rocket = root.getAsJsonObject("profiles").getAsJsonObject("rocket");
         check("the rocket profile has no puff dissolve", rocket.has("puff_dissolve_growth") ? 0.0 : 1.0, 1.0);
      } catch (Exception error) {
         System.out.println("FAILED: " + error);
         System.exit(1);
      }
   }

   private static void check(String what, double actual, double expected) {
      boolean ok = Math.abs(actual - expected) < 1.0E-6;
      System.out.println("  " + (ok ? "ok  " : "FAIL") + " " + what + "  expected=" + expected + " actual=" + actual);
      if (!ok) {
         FAILURES.add(what + ": expected " + expected + ", got " + actual);
      }
   }
}
