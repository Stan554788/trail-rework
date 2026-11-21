package com.trailrework.mixin;

import com.trailrework.TrailConfig;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Adds a trail lifetime control to Create: Flight Control's aerodynamic trail creator GUI.
 *
 * <p>That mod's own "length" slider no longer drives anything (the ribbon now fades on time), so this
 * extra row carries the fade time instead and marks the length option as unavailable. The value is
 * stored client side, keyed by the emitter's block position, because the trail is a purely client
 * side visual - no packet or server change is involved.
 *
 * <p>Reflection is used instead of a mixin superclass so this class needs no compile time reference
 * to the target mod.
 */
@Pseudo
@Mixin(targets = "ace.flight.neoforge.client.sonic.AerodynamicTrailCreatorScreen", remap = false)
public abstract class AeroCreatorScreenMixin {
   @Inject(method = "init", at = @At("TAIL"))
   private void trailrework$addLifetimeRow(CallbackInfo ci) {
      Object screen = this;
      int left = trailrework$int(screen, "leftPos") + 16;
      int top = trailrework$int(screen, "topPos") + 128;

      Button minus = Button.builder(Component.literal("-"), button -> trailrework$cycle(-10))
         .bounds(left, top, 20, 18)
         .build();
      Button plus = Button.builder(Component.literal("+"), button -> trailrework$cycle(10))
         .bounds(left + 22, top, 20, 18)
         .build();
      Button value = Button.builder(trailrework$label(), button -> trailrework$cycle(10))
         .bounds(left + 46, top, 96, 18)
         .build();
      Button unavailable = Button.builder(Component.literal("长度: 不可用"), button -> { })
         .bounds(left + 148, top, 88, 18)
         .build();

      trailrework$add(screen, minus);
      trailrework$add(screen, plus);
      trailrework$add(screen, value);
      trailrework$add(screen, unavailable);
   }

   private Component trailrework$label() {
      double ticks = TrailConfig.aeroLifetimeAt(trailrework$blockKey(), 200);
      return Component.literal(String.format("留存: %.1fs", ticks / 20.0));
   }

   private void trailrework$cycle(int delta) {
      TrailConfig.cycleAeroLifetime(trailrework$blockKey(), delta, 200);
   }

   /** The GUI opens by right clicking the block, so the emitter being edited is the nearest one. */
   private long trailrework$blockKey() {
      Minecraft minecraft = Minecraft.getInstance();
      if (minecraft.player == null || minecraft.level == null) {
         return 0L;
      }

      BlockPos origin = minecraft.player.blockPosition();
      Level level = minecraft.level;
      BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

      for (int dx = -8; dx <= 8; dx++) {
         for (int dy = -8; dy <= 8; dy++) {
            for (int dz = -8; dz <= 8; dz++) {
               cursor.set(origin.getX() + dx, origin.getY() + dy, origin.getZ() + dz);
               BlockEntity entity = level.getBlockEntity(cursor);
               if (entity != null && entity.getClass().getName().equals("ace.flight.block.AerodynamicTrailCreatorBlockEntity")) {
                  return cursor.asLong();
               }
            }
         }
      }

      return origin.asLong();
   }

   private static int trailrework$int(Object target, String name) {
      try {
         for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
               Field field = type.getDeclaredField(name);
               field.setAccessible(true);
               return field.getInt(target);
            } catch (NoSuchFieldException ignored) {
            }
         }
      } catch (Throwable ignored) {
      }

      return 0;
   }

   private static void trailrework$add(Object screen, Object widget) {
      try {
         for (Class<?> type = screen.getClass(); type != null; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
               if (!method.getName().equals("addRenderableWidget") || method.getParameterCount() != 1) {
                  continue;
               }

               method.setAccessible(true);
               method.invoke(screen, widget);
               return;
            }
         }
      } catch (Throwable ignored) {
      }
   }
}
