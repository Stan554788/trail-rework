package com.trailrework;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.common.NeoForge;

/** {@code /trailrework status} - prints what the mod is actually doing right now. */
public final class TrailCommand {
   private TrailCommand() {
   }

   public static void register() {
      NeoForge.EVENT_BUS.addListener(TrailCommand::onRegister);
   }

   private static void onRegister(RegisterClientCommandsEvent event) {
      CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
      dispatcher.register(
         Commands.literal("trailrework")
            .then(Commands.literal("status").executes(context -> {
               report(context.getSource());
               return 1;
            }))
            .then(Commands.literal("trails").executes(context -> {
               CommandSourceStack source = context.getSource();
               net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
               net.minecraft.world.phys.Vec3 eye = minecraft.player == null ? null : minecraft.player.getEyePosition();
               int shown = 0;
               int beyond256 = 0;
               int beyond768 = 0;
               int culled = 0;
               double farthest = 0.0;
               for (java.util.Map.Entry<Long, TrailStore.Trail> entry : TrailStore.view().entrySet()) {
                  TrailStore.Trail trail = entry.getValue();
                  int breaks = 0;
                  TrailStore.Sample previous = null;
                  double span = 0.0;
                  for (TrailStore.Sample sample : trail.samples()) {
                     if (sample.breakBefore()) {
                        breaks++;
                     }

                     if (previous != null) {
                        span += previous.position().distanceTo(sample.position());
                     }

                     previous = sample;
                  }

                  // 0.12.0：超视距排查用 —— 尾迹**头部**离摄像机多远，以及它会不会被 render_distance 剔掉。
                  // 「远处看不见」时先看这两项：cam 很大但 culled=0 说明几何真的画了，问题在别处（雾/遮挡/尺寸）。
                  double cam = -1.0;
                  if (eye != null && previous != null) {
                     cam = eye.distanceTo(previous.position());
                     farthest = Math.max(farthest, cam);
                     if (cam > 256.0) {
                        beyond256++;
                     }

                     if (cam > 768.0) {
                        beyond768++;
                     }

                     if (cam > trail.settings().renderDistance) {
                        culled++;
                     }
                  }

                  say(
                     source,
                     "trail "
                        + Long.toHexString(entry.getKey())
                        + " "
                        + trail.settings().name
                        + " "
                        + MissileTrailLink.describe(entry.getKey())
                        + " samples="
                        + trail.samples().size()
                        + " breaks="
                        + breaks
                        + " span="
                        + String.format("%.0f", span)
                        + "m cam="
                        + (cam < 0.0 ? "?" : String.format("%.0f", cam) + "m")
                        + " cull="
                        + String.format("%.0f", trail.settings().renderDistance)
                        + (cam > trail.settings().renderDistance ? " CULLED" : "")
                        + " head="
                        + (trail.headLive() ? "live" : "stopped")
                        + (trail.shadowed() ? " HIDDEN" : "")
                  );
                  if (++shown >= 14) {
                     break;
                  }
               }

               say(
                  source,
                  "trails listed="
                     + shown
                     + " total="
                     + TrailStore.view().size()
                     + " beyond256="
                     + beyond256
                     + " beyond768="
                     + beyond768
                     + " culled="
                     + culled
                     + " farthest="
                     + String.format("%.0f", farthest)
                     + "m"
               );
               return 1;
            }))
            .then(Commands.literal("debug").executes(context -> {
               boolean next = !TrailConfig.debug();
               TrailConfig.setDebugLive(next);
               context.getSource().sendSystemMessage(Component.literal("[trail_rework] debug " + (next ? "ON" : "OFF")));
               return 1;
            }))
            .then(
               Commands.literal("blast")
                  .executes(context -> blast(context.getSource(), 12.0))
                  .then(
                     Commands.argument("power", DoubleArgumentType.doubleArg(1.0, 300.0))
                        .executes(context -> blast(context.getSource(), DoubleArgumentType.getDouble(context, "power")))
                  )
            )
            .then(Commands.literal("sonic").executes(context -> sonic(context.getSource())))
            .then(Commands.literal("adjuster").executes(context -> adjuster(context.getSource())))
            .then(
               Commands.literal("smoker")
                  .executes(context -> smoker(context.getSource(), false))
                  .then(Commands.literal("toggle").executes(context -> smoker(context.getSource(), true)))
            )
      );
   }

   /**
    * 在离玩家最近的物理体上手动放一次音爆。
    *
    * <p>不用真的飞到 340 m/s 才能验特效：这一步走的是和自动触发完全相同的 {@link SonicBoom#forceNearest()}，
    * 所以看到的就是物理体破音速时会看到的那一圈云雾。
    */
   private static int sonic(CommandSourceStack source) {
      if (!SonicBoomBridge.available()) {
         say(source, "sonic boom: create_flight_control is not installed, nothing to draw");
         return 0;
      }

      if (SonicBoom.forceNearest() == 0) {
         say(source, "sonic boom: no Sable physics body near you (stand next to a contraption and retry)");
         return 0;
      }

      say(source, "sonic boom: fired on the nearest physics body  " + SonicBoom.status());
      return 1;
   }

   /**
    * 给自己一个「音爆效果调整器」。
    *
    * <p>它其实是<b>原版铁锭 + {@code custom_data} 记号</b>（理由见 {@link SonicAdjuster} 的类注释：
    * 纯客户端 mod 不能注册真物品，否则在没装这个 mod 的服务器上会掉线）。创造模式直接塞进当前快捷栏格，
    * 生存就把 {@code /give} 打出来（服务器认识原版铁锭和 custom_data，所以这条命令在纯净服也能用）。
    */
   private static int adjuster(CommandSourceStack source) {
      if (SonicAdjuster.give(Minecraft.getInstance())) {
         say(source, "音爆效果调整器已放进当前快捷栏格：右键一个物理体簇就能开调节页");
         return 1;
      }

      say(source, "需要创造模式才能直接塞物品；生存/管理员请执行： " + SonicAdjuster.giveCommand());
      return 0;
   }

   /**
    * 0.20.2 {@code /trailrework smoker [toggle]}：拉烟器的状态 / 切换。
    *
    * <p>选的是「你正对着的那台发生器」，和 GUI 里那个按钮用同一套判定（{@link AeroSmoker}），所以两条路
    * 一定能落到同一台发生器上。这里只报数，不改 config 文件。
    */
   private static int smoker(CommandSourceStack source, boolean toggle) {
      Minecraft minecraft = Minecraft.getInstance();
      long key = AeroSmoker.nearestKey(minecraft.player);
      if (toggle) {
         key = AeroSmoker.toggleNearest(minecraft.player);
         if (key == 0L) {
            say(source, "smoker: no aerodynamic trail creator in reach (stand next to one and look at it)");
            return 0;
         }
      }

      TrailSettings profile = TrailConfig.aeroSmokerProfile();
      say(
         source,
         "smoker feature=" + (TrailConfig.aeroSmokerFeature() ? "on" : "off")
            + "  profile=" + (profile == null ? "-" : profile.name)
            + "  emitters_on=" + TrailConfig.aeroSmokerCount()
      );
      if (key == 0L) {
         say(source, "smoker nearest emitter: none (aim at a trail creator block of a physics body)");
      } else {
         say(
            source,
            "smoker nearest emitter=" + Long.toHexString(key) + "  state=" + (TrailConfig.aeroSmoker(key) ? "on" : "off")
         );
      }

      if (profile != null) {
         say(
            source,
            "smoker look  wobble="
               + String.format("%.2f", profile.ribbonWobble)
               + "  puffs="
               + String.format("%.1f", profile.puffDensity)
               + "  dissolve_spread="
               + String.format("%.1f", profile.dissolveSpread)
               + "  puff_grow="
               + String.format("%.1f", profile.puffDissolveGrowth)
         );
      }

      return 1;
   }

   /** Spawns the replacement explosion straight ahead so its size can be judged by eye. */
   private static int blast(CommandSourceStack source, double power) {      Minecraft minecraft = Minecraft.getInstance();
      if (minecraft.player == null) {
         return 0;
      }

      Vec3 eye = minecraft.player.getEyePosition();
      Vec3 at = eye.add(minecraft.player.getLookAngle().scale(Math.max(10.0, power * 1.4)));
      TrailConfig.onVanillaExplosion((float)power, at.x, at.y, at.z);
      say(
         source,
         "blast power=" + String.format("%.1f", power) + "  radius=" + String.format("%.1f", TrailConfig.lastBlastRadius()) + "m"
      );
      return 1;
   }

   private static void report(CommandSourceStack source) {
      ClientLevel level = Minecraft.getInstance().level;
      Vec3 origin = level != null && Minecraft.getInstance().player != null ? Minecraft.getInstance().player.position() : null;
      TrailStore.Statistics stats = TrailStore.statistics(origin);

      // 0.20.6: print the running jar version, so "did the new build actually load?" is one command away
      String version = "?";
      try {
         version = net.neoforged.fml.ModList.get().getModContainerById("trail_rework")
            .map(container -> container.getModInfo().getVersion().toString())
            .orElse("?");
      } catch (Throwable ignored) {
      }

      say(source, "trail_rework " + version + "   profiles=" + TrailConfig.profiles().size() + "  rules=" + TrailConfig.ruleCount() + "  boundTypes=" + TrailConfig.boundTypeCount());
      say(
         source,
         "takeover  taov=" + TrailConfig.taov().enabled + "  aero=" + TrailConfig.aero().enabled + "  explosion=" + TrailConfig.explosion().enabled
      );
      say(
         source,
         "smoker  " + (TrailConfig.aeroSmokerFeature() ? TrailConfig.aeroSmokerProfile().name : "off")
            + "  emitters_on="
            + TrailConfig.aeroSmokerCount()
            + "   (/trailrework smoker toggle aims at the generator you look at)"
      );
      say(
         source,
         "aero speed  last="
            + (TrailConfig.aeroSpeed() < 0.0 ? "none" : String.format("%.1f m/s", TrailConfig.aeroSpeed()))
            + "  smoothing="
            + String.format("%.2f", TrailConfig.aero().speedSmoothing)
            + "  hysteresis="
            + String.format("%.2f", TrailConfig.aero().speedHysteresis)
            + "  release="
            + TrailConfig.aero().speedReleaseTicks
            + "t  tipSmoothing="
            + String.format("%.2f", TrailConfig.tipSmoothing())
      );
      say(
         source,
         "trails="
            + stats.trails()
            + "  samples="
            + stats.samples()
            + "  glued="
            + TrailStore.gluedTrails()
            + " (tip from renderPose(partial) every frame; 0 = the fallback runs)"
            + "  lag="
            + TrailStore.laggedTrails()
            + " (history one tick behind the tip; should match glued while a generator smokes)"
            + "  alpha="
            + (TrailStore.gluedAlphaScale() < 0.0 ? "none" : String.format("%.2f", TrailStore.gluedAlphaScale()))
            + " (block GUI alpha / 255; the slider must move this)"
            + "  nearestTrail="
            + (stats.nearest() < 0.0 ? "none" : String.format("%.1f", stats.nearest()) + "m")
      );
      say(
         source,
         "missile link  chains="
            + MissileTrailLink.chains()
            + "  "
            + MissileTrailLink.counts()
            + "  l1Captured="
            + MissileTrailLink.visualCaptures()
            + "/"
            + MissileTrailLink.virtualSamples()
            + (MissileTrailLink.visualStale() == 0 ? "" : " (stale=" + MissileTrailLink.visualStale() + ")")
            + "  idSplits="
            + EmitterTracker.splits()
            + "  segOutOfOrder="
            + MissileTrailLink.outOfOrder()
            + "  marked="
            + MissileTrailLink.marked()
      );
      say(
         source,
         "one feed  deduped="
            + MissileTrailLink.dedupedSamples()
            + "  virtBlocked="
            + MissileTrailLink.blockedParticles()
            + (TrailConfig.virtualTrail().blockParticles ? "" : " (off)")
            + "  dropped="
            + MissileTrailLink.droppedSamples()
            + "  flare="
            + CountermeasureFeed.status()
            + "  flareShort="
            + ParticleTrailFeed.fallbackRibbons()
            + (ParticleTrailFeed.rejected() == 0 ? "" : "  flareRejected=" + ParticleTrailFeed.rejected())
            + "  oneRibbonHidden="
            + TrailStore.shadowedTrails()
            + "  (dedupe_radius="
            + String.format("%.1f", TrailConfig.virtualTrail().dedupeRadius)
            + "m, block="
            + String.format("%.1f", TrailConfig.virtualTrail().blockRadius)
            + "m/"
            + TrailConfig.virtualTrail().blockTicks
            + "t)"
      );
      say(source, "smoke type: " + SmokeRenderType.status());
      say(
         source,
         "channel: stage=after_level modelview="
            + (TrailConfig.flattenModelView() ? "flattened" : "kept")
            + " vertex=position_tex_color particle_fallback="
            + TrailConfig.renderViaParticles()
      );
      say(source, SonicBoom.status());
      say(source, SonicCone.describe());
      say(source, SonicProfiles.status());
      say(source, SonicAdjuster.status());
      say(
         source,
         "particles seen="
            + TrailConfig.statSeen()
            + " suppressed="
            + TrailConfig.statSuppressed()
            + " explosions="
            + TrailConfig.statExplosions()
      );
      say(
         source,
         "blasts="
            + TrailConfig.statBlasts()
            + "  lastPower="
            + (TrailConfig.lastBlastPower() < 0.0 ? "none" : String.format("%.1f", TrailConfig.lastBlastPower()))
            + "  cloudRadius="
            + (TrailConfig.lastBlastRadius() < 0.0 ? "none" : String.format("%.1f", TrailConfig.lastBlastRadius()) + "m")
            + String.join(" ", ExplosionFx.describe())
      );
      say(
         source,
         "emitters matched=" + TrailConfig.statMatched() + " pushed=" + TrailConfig.statPushed() + "  debug=" + TrailConfig.debug()
      );
      if (stats.trails() == 0) {
         say(source, "hint: no live trail - fire a missile, or set \"debug\": true in config/trail_rework.json");
      }
   }

   private static void say(CommandSourceStack source, String text) {
      source.sendSystemMessage(Component.literal("[trail_rework] " + text));
   }
}
