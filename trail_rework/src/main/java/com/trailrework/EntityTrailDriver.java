package com.trailrework;

import java.util.HashSet;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent.Post;

/** Samples every configured entity once per client tick. */
public final class EntityTrailDriver {
   private static final Set<Long> SEEN = new HashSet<>();
   private static int debugCooldown;

   private EntityTrailDriver() {
   }

   public static void onClientTick(Post event) {
      TrailConfig.tickWatch();
      TrailConfig.ensureRulesResolved();
      ExplosionFx.tick();

      Minecraft minecraft = Minecraft.getInstance();
      ClientLevel level = minecraft.level;
      if (level == null) {
         TrailStore.clear();
         return;
      }

      TrailStore.ensureLevel(level);
      long now = level.getGameTime();

      if (TrailConfig.debugDemo()) {
         demoTick(level, minecraft, now);
      }

      // identity index first: a projectile that owns a trail must not also be fed by its particles
      EmitterIndex.rebuild(level, level.entitiesForRendering());

      if (TrailConfig.hasAnyRule()) {
         SEEN.clear();
         for (Entity entity : level.entitiesForRendering()) {
            TrailConfig.DriverRule rule = TrailConfig.ruleFor(entity.getType());
            if (rule == null || !entity.isAlive()) {
               continue;
            }

            TrailConfig.countMatched();
            Vec3 velocity = entity.getDeltaMovement();
            double speed = velocity.length();
            if (!rule.wantsSample(entity.tickCount, speed)) {
               continue;
            }

            Vec3 position = entity.position();
            double offset = rule.nozzleOffset();
            if (offset > 0.0 && speed > 1.0E-4) {
               position = position.subtract(velocity.scale(offset / speed));
            }


            if (TrailStore.pushIdentity(level, entityKey(entity), position, rule, now, entity.getId())) {
               TrailConfig.countPushed();
            }
            SEEN.add(entityKey(entity));
         }

         TrailStore.tick(now, SEEN);
      TrailStore.rebuildGrid(TrailConfig.cleanupProfiles());
      } else {
         TrailStore.tick(now, null);
      }

      // 导弹尾迹的唯一连接（一级 ID + 二级 ID）；干扰弹的粒子链是另一条，只处理 flare
      MissileTrailLink.tick();
      ParticleTrailFeed.tick();


      // 0.15.0：这一 tick 的尾迹由一个粒子在粒子通道里画（光影包才认得）
      TrailRenderer.pumpBatchParticle();

      if (--debugCooldown <= 0) {
         debugCooldown = 20;
         TrailConfig.debugTick();
      }
   }

   static long entityKey(Entity entity) {
      return MissileTrailLink.level1ForEntity(entity.getId());
   }

   /**
    * Self test: walks a single synthetic sample in a helix in front of the camera, so the ribbon
    * renderer can be verified without spawning any projectile.
    */
   private static void demoTick(ClientLevel level, Minecraft minecraft, long now) {
      if (minecraft.player == null) {
         return;
      }

      Vec3 eye = minecraft.player.getEyePosition();
      Vec3 look = minecraft.player.getLookAngle();
      Vec3 side = look.cross(new Vec3(0.0, 1.0, 0.0));
      if (side.lengthSqr() < 1.0E-6) {
         side = new Vec3(1.0, 0.0, 0.0);
      }

      side = side.normalize();
      double angle = (double)now * 0.12;
      Vec3 point = eye.add(look.scale(8.0))
         .add(side.scale(Math.cos(angle) * 4.0))
         .add(0.0, Math.sin(angle) * 3.0, 0.0);
      // every 3 seconds also fire the explosion replacement so it can be judged by eye
      if (now % 60 == 0) {
         Vec3 burst = eye.add(look.scale(24.0)).add(0.0, 1.0, 0.0);
         TrailConfig.onVanillaExplosion(8.0F, burst.x, burst.y, burst.z);
      }

      // go through the exact production path: exhaust sample -> the chain of its 一级 ID
      MissileTrailLink.sampleVirtual(level, "missile", point, MissileTrailLink.DEMO_BASE);

      // a second, shorter helix on the flare profile so the orange star can be verified too
      double flareAngle = angle * 0.6 + 1.4;
      Vec3 flare = eye.add(look.scale(6.0))
         .add(side.scale(Math.cos(flareAngle) * 2.0 + 3.0))
         .add(0.0, Math.sin(flareAngle) * 1.5 + 1.0, 0.0);
      ParticleTrailFeed.feedFlare(level, "flare", flare.x, flare.y, flare.z);
   }
}
