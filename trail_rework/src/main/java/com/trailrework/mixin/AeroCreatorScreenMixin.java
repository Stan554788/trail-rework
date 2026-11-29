package com.trailrework.mixin;

import com.trailrework.AeroSmoker;
import com.trailrework.TrailConfig;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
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
 * Adds two rows of controls to Create: Flight Control's aerodynamic trail creator GUI.
 *
 * <ul>
 *   <li><b>trail lifetime</b> (0.4.2): that mod's own "length" slider no longer drives anything (the ribbon
 *       now fades on time), so the fade time lives in this row instead. Stored client side, keyed by the
 *       emitter's block position.</li>
 *   <li><b>smoker</b> (0.20.2, "la yan qi"): a per generator switch that draws this emitter's trail as
 *       billowing smoke (lumpy ribbon, uneven puffs, spreading dissolve) instead of the smooth uniform cone.
 *       The key comes from {@link AeroSmoker}, which finds the emitter block entity itself, so the switch
 *       lands on the generator you are aiming at and follows it wherever the contraption flies.</li>
 * </ul>
 *
 * <p>Both values are purely client side (a trail is only ever drawn on the client), so no packet or server
 * change is involved. Reflection is used instead of a mixin superclass so this class needs no compile time
 * reference to the target mod.
 */
@Pseudo
@Mixin(targets = "ace.flight.neoforge.client.sonic.AerodynamicTrailCreatorScreen", remap = false)
public abstract class AeroCreatorScreenMixin {
   @Inject(method = "init", at = @At("TAIL"))
   private void trailrework$addAeroRows(CallbackInfo ci) {
      Object screen = this;
      int left = trailrework$int(screen, "leftPos");
      int top = trailrework$int(screen, "topPos");
      // 0.20.2：整行挪到 y+152 的空带里。原来那行在 y+128，正好压在飞控自己的「默认 / 模型」按钮
      // （y+133..151）上面，两个按钮被我们挡住了一半 —— 现在 152..170 是真正的空白，谁也不压。
      int row = top + 152;

      Button minus = Button.builder(Component.literal("-"), button -> trailrework$cycle(-10))
         .bounds(left + 16, row, 20, 18)
         .build();
      Button value = Button.builder(trailrework$label(), button -> trailrework$cycle(10))
         .bounds(left + 38, row, 80, 18)
         .tooltip(Tooltip.create(Component.literal("留在这个发生器里的时间（10 tick 一档）。飞控的『长度』滑条不再驱动尾迹，改由这里决定")))
         .build();
      Button plus = Button.builder(Component.literal("+"), button -> trailrework$cycle(10))
         .bounds(left + 120, row, 20, 18)
         .build();
      Button smoker = Button.builder(trailrework$smokerLabel(), button -> {
         AeroSmoker.toggleNearest(Minecraft.getInstance().player);
         button.setMessage(trailrework$smokerLabel());
      })
         .bounds(left + 146, row, 110, 18)
         .tooltip(Tooltip.create(Component.literal("拉烟器：把这一台发生器的尾迹换成拉烟 —— 尖头到后段变粗的形状不变，只是烟线凹凸不平、冒出大小不一的烟团，消散时扩散变淡。关掉就回到原来的平滑细烟。只影响你正对着的那一台")))
         .build();
      smoker.active = TrailConfig.aeroSmokerFeature();

      trailrework$add(screen, minus);
      trailrework$add(screen, value);
      trailrework$add(screen, plus);
      trailrework$add(screen, smoker);
   }

   private Component trailrework$smokerLabel() {
      return Component.literal("拉烟器: " + AeroSmoker.stateLabel(AeroSmoker.nearestKey(Minecraft.getInstance().player)));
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
