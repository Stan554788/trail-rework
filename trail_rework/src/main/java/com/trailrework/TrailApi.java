package com.trailrework;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

/** Public entry point for trail producers that are not plain entities. */
public final class TrailApi {
   private TrailApi() {
   }

   public static void push(long key, String profile, Vec3 position, double widthScale, double alphaScale) {
      ClientLevel level = Minecraft.getInstance().level;
      if (level != null) {
         pushIn(level, key, profile, position, widthScale, alphaScale, -1.0, -1, -1.0, -1.0);
      }
   }

   /**
    * A sample of a particle fed chain: it draws a ribbon but it does not claim the particles around it.
    */
   public static void pushIn(
      ClientLevel level,
      long key,
      String profile,
      Vec3 position,
      double widthScale,
      double alphaScale,
      double maxLength,
      int solidColor,
      double minSpeed,
      double lifetimeOverride
   ) {
      push(level, key, profile, position, widthScale, alphaScale, maxLength, solidColor, minSpeed, lifetimeOverride, false, -1, 0.0F);
   }

   /**
    * A sample that belongs to one projectile / emitter.
    *
    * <p>The key is the emitter's identity, so a ribbon built from this projectile's own particles can never
    * run next to it as a second trail: both producers push under the same key, which is one ribbon.
    */
   public static void pushInIdentity(
      ClientLevel level,
      long key,
      String profile,
      Vec3 position,
      double widthScale,
      double alphaScale,
      double maxLength,
      int solidColor,
      double minSpeed,
      double lifetimeOverride
   ) {
      push(level, key, profile, position, widthScale, alphaScale, maxLength, solidColor, minSpeed, lifetimeOverride, true, -1, 0.0F);
   }

   /** Identity sample that also knows its entity, so the rendered tip can follow it exactly. */
   public static void pushInIdentity(
      ClientLevel level,
      long key,
      String profile,
      Vec3 position,
      double widthScale,
      double alphaScale,
      double maxLength,
      int solidColor,
      double minSpeed,
      double lifetimeOverride,
      int entityId
   ) {
      push(level, key, profile, position, widthScale, alphaScale, maxLength, solidColor, minSpeed, lifetimeOverride, true, entityId, 0.0F);
   }

   /**
    * Identity sample of an emitter that is not an entity (trail creator block).
    *
    * @param phase partial tick of the frame the position was captured at, so the tip can be placed on the
    *              same timeline as the position instead of one tick in front of it
    */
   public static void pushInIdentity(
      ClientLevel level,
      long key,
      String profile,
      Vec3 position,
      double widthScale,
      double alphaScale,
      double maxLength,
      int solidColor,
      double minSpeed,
      double lifetimeOverride,
      float phase
   ) {
      push(level, key, profile, position, widthScale, alphaScale, maxLength, solidColor, minSpeed, lifetimeOverride, true, -1, phase);
   }

   private static void push(
      ClientLevel level,
      long key,
      String profile,
      Vec3 position,
      double widthScale,
      double alphaScale,
      double maxLength,
      int solidColor,
      double minSpeed,
      double lifetimeOverride,
      boolean identity,
      int entityId,
      float phase
   ) {
      if (level == null || position == null) {
         return;
      }

      TrailSettings settings = TrailConfig.profile(profile);
      if (settings == null) {
         return;
      }

      TrailStore.push(
         level,
         key,
         position,
         settings,
         level.getGameTime(),
         clamp(widthScale),
         clamp(alphaScale),
         maxLength,
         solidColor,
         minSpeed >= 0.0 ? minSpeed : settings.minSpeed,
         lifetimeOverride,
         identity,
         entityId,
         phase
      );
   }

   public static void detach(long key) {
      TrailStore.Trail trail = TrailStore.view().get(key);
      if (trail != null) {
         trail.detach();
      }
   }

   /**
    * Tells the store that this emitter stopped emitting (speed gate closed, block turned off, ...).
    *
    * <p>The tip then retracts to the last sample over a couple of ticks instead of continuing to reach
    * forward, which is what makes stopping the trail invisible instead of a pop.
    */
   public static void markStopped(long key) {
      TrailStore.markStopped(key);
   }

   private static double clamp(double value) {
      return Math.max(0.0, Math.min(64.0, value));
   }
}
