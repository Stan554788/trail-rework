package com.trailrework;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;

/**
 * 0.10.0：让音爆云参数**随 sable-photomancy 的蓝图保存**。
 *
 * <p>sable-photomancy（{@code dev.rew1nd.sableschematicapi}）对外开放了一套蓝图事件：
 * {@code SableBlueprintEvent} + {@code SableBlueprintEventRegistry.register(...)}。
 * 每个事件拿到的是「**自己那一小块** NBT」（由 {@code id()} 命名空间隔开，跟着蓝图文件一起存），
 * 于是保存时把参数写进去、放置时再读出来按 {@code sourceUuid → 新 UUID} 的映射接回
 * {@link SonicProfiles} 就行。
 *
 * <p>为什么整段都是反射 + 动态代理：
 * <ul>
 *   <li>这个 mod 是**纯客户端**的，编译期拿不到 sable-photomancy（它也未必装）；</li>
 *   <li>{@code SableBlueprintEvent} 是一堆 default 方法的接口，用 {@link Proxy} 实现最省事，
 *       类不在就直接什么都不做（{@link #present()} 为 false）；</li>
 *   <li>任何一环改名/签名变化都只是「蓝图不再带参数」，不会崩游戏。</li>
 * </ul>
 *
 * <p><b>已知边界</b>：蓝图事件是在**执行保存/放置的那一侧**触发的（保存会话拿的是 {@code ServerLevel}）。
 * 所以这条通路在单人 / 局域网主机 / 服务端也装了本 mod 时生效；在「客户端装、服务器没装」的远程服务器上
 * 不会触发 —— 那种情况靠 {@link SonicCluster#designKey 结构指纹}兜底（同一台客户端上，蓝图放出来
 * 形状一样就自动接回参数）。
 */
final class SableBlueprintAdapter {
   /** 我们在蓝图 NBT 里的命名空间。 */
   private static final String NAMESPACE = "trail_rework";
   private static final String PATH = "sonic";
   private static final String[] EVENT_CLASS = {"dev.rew1nd.sableschematicapi.api.blueprint.SableBlueprintEvent"};
   private static final String REGISTRY_CLASS = "dev.rew1nd.sableschematicapi.api.blueprint.SableBlueprintEventRegistry";

   private static boolean resolved;
   private static boolean present;
   private static String failure = "not resolved";

   private SableBlueprintAdapter() {
   }

   /** 注册蓝图事件（幂等；拿不到那套 API 就安静地跳过）。 */
   static void init() {
      resolve();
      if (!present) {
         return;
      }

      try {
         Class<?> event = Class.forName(EVENT_CLASS[0]);
         Object listener = Proxy.newProxyInstance(event.getClassLoader(), new Class<?>[] {event}, new Handler());
         Class<?> registry = Class.forName(REGISTRY_CLASS);
         registry.getMethod("register", event).invoke(null, listener);
         failure = "ok";
         TrailRework.LOGGER.info("[trail_rework] sonic profile <-> sable blueprint bridge registered ({})", PATH);
      } catch (Throwable error) {
         present = false;
         failure = describe(error);
         TrailRework.LOGGER.warn("[trail_rework] sable blueprint bridge unavailable ({})", failure);
      }
   }

   static boolean present() {
      resolve();
      return present;
   }

   static String status() {
      resolve();
      return present ? "ok" : failure;
   }

   private static void resolve() {
      if (resolved) {
         return;
      }

      resolved = true;
      try {
         Class.forName(EVENT_CLASS[0]);
         Class.forName(REGISTRY_CLASS);
         present = true;
         failure = "ok";
      } catch (Throwable error) {
         present = false;
         failure = "sable-photomancy not installed";
      }
   }

   private static String describe(Throwable error) {
      Throwable cause = error.getCause() == null ? error : error.getCause();
      return cause.getClass().getSimpleName() + ": " + cause.getMessage();
   }

   // ------------------------------------------------------------------------------------------
   // 事件回调
   // ------------------------------------------------------------------------------------------

   /** 保存：把每个源 UUID 现在的参数写进蓝图（{@code tag} 就是我们在蓝图里的那块 NBT）。 */
   private static void onSave(Object session, CompoundTag tag) {
      try {
         ListTag list = new ListTag();
         // 0.12.0：整次保存只取一次物理体快照。服务端那张表是按「簇键」存的，要先把 UUID 换成簇键，
         // 而簇是几何关系 —— 不取快照就只能按单个体 UUID 查，永远是 null（这就是之前「存不进去」的根因）。
         List<SableSubLevels.Body> snapshot = snapshotOf(session);
         Set<UUID> seen = new LinkedHashSet<>();
         int missing = 0;
         for (Object frame : frames(session)) {
            UUID source = (UUID)call(frame, "sourceUuid");
            if (source == null || !seen.add(source)) {
               continue;
            }

            CompoundTag entry = entryFor(session, source, snapshot);
            if (entry == null) {
               missing++;
               continue;
            }

            list.add(entry);
         }

         if (list.isEmpty()) {
            tag.remove("profiles");
         } else {
            tag.put("profiles", list);
         }

         if (!seen.isEmpty()) {
            TrailRework.LOGGER.info(
               "[trail_rework] blueprint saved: {} of {} body(ies) carry a sonic profile, {} without one",
               list.size(),
               seen.size(),
               missing
            );
         }
      } catch (Throwable error) {
         TrailRework.LOGGER.warn("[trail_rework] failed to write sonic profiles into the blueprint", error);
      }
   }

   /** 放置：把蓝图里的参数按 {@code sourceUuid → 新 UUID} 接回去。 */
   private static void onPlace(Object session, CompoundTag tag) {
      try {
         if (!tag.contains("profiles")) {
            return;
         }

         ListTag list = tag.getList("profiles", CompoundTag.TAG_COMPOUND);
         Map<UUID, CompoundTag> placed = new LinkedHashMap<>();
         for (int index = 0; index < list.size(); index++) {
            CompoundTag entry = list.getCompound(index);
            if (!entry.contains("uuid")) {
               continue;
            }

            UUID source = parse(entry.getString("uuid"));
            if (source == null) {
               continue;
            }

            Object mapped = call(session, "mapSubLevel", new Class<?>[] {UUID.class}, new Object[] {source});
            placed.put(mapped instanceof UUID uuid ? uuid : source, entry.copy());
         }

         if (placed.isEmpty()) {
            return;
         }

         // 0.12.0：除了「每个体自己一个键」，还要写**落地后这一簇的簇键**（所有落地 UUID 里最小的那个）——
         // 客户端/服务端查参数用的都是簇键（SonicCluster.key），只写单体 UUID 永远命不中多体簇。
         UUID cluster = placed.keySet().stream().min(Comparator.comparing(UUID::toString)).orElse(null);
         if (isServer(session)) {
            placed.forEach(SonicBoomServer::notePlaced);
            if (cluster != null) {
               SonicBoomServer.notePlaced(cluster, placed.values().iterator().next());
            }

            net.minecraft.server.MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
            SonicBoomServer.broadcastTable(server);
         } else {
            placed.forEach((uuid, profile) -> applyLocally(uuid, profile));
            if (cluster != null) {
               applyLocally(cluster, placed.values().iterator().next());
            }

            SonicProfiles.flush();
         }

         TrailRework.LOGGER.info(
            "[trail_rework] blueprint placed: restored sonic profile on {} body(ies) (cluster {})", placed.size(), cluster
         );
      } catch (Throwable error) {
         TrailRework.LOGGER.warn("[trail_rework] failed to restore sonic profiles from the blueprint", error);
      }
   }

   /** 客户端侧的回灌（单机 / 局域网主机保存放置时走这条路）。 */
   private static void applyLocally(UUID body, CompoundTag profile) {
      if (body == null || profile == null) {
         return;
      }

      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      double globalHeight = settings == null ? 0.0 : settings.heightOffset;
      SonicProfiles.put(
         body.toString(),
         null,
         profile.getDouble("size"),
         profile.getDouble("forward"),
         // 0.18.0：老蓝图没有 height 这一项，回落到全局高度（= 0），不会把云抬飞
         profile.contains("height") ? profile.getDouble("height") : globalHeight,
         profile.getDouble("taper"),
         SonicProfiles.apexIndex(profile.getString("apex")),
         profile.getDouble("density")
      );
   }

   /** 这次保存涉及的物理体（服务端才有意义；客户端没有世界就不取，返回空表）。 */
   private static List<SableSubLevels.Body> snapshotOf(Object session) {
      List<SableSubLevels.Body> snapshot = new java.util.ArrayList<>();
      Object level = call(session, "level");
      if (level instanceof net.minecraft.world.level.Level world) {
         SableSubLevels.snapshot(world, snapshot);
      }

      return snapshot;
   }

   /** 这个体现在生效的参数（服务端 = 客户端推上来的那张表；客户端 = 自己的文件）。 */
   private static CompoundTag entryFor(Object session, UUID source, List<SableSubLevels.Body> snapshot) {
      if (isServer(session)) {
         CompoundTag profile = snapshot.isEmpty()
            ? SonicBoomServer.profileFor(source)
            : SonicBoomServer.profileForBody(source, snapshot);
         if (profile == null) {
            return null;
         }

         CompoundTag entry = profile.copy();
         entry.putString("uuid", source.toString());
         return entry;
      }

      SonicProfiles.Profile profile = SonicProfiles.effectiveFor(source);
      if (profile == null) {
         return null;
      }

      CompoundTag entry = new CompoundTag();
      entry.putString("uuid", source.toString());
      entry.putDouble("size", profile.size);
      entry.putDouble("forward", profile.forward);
      entry.putDouble("height", profile.height);
      entry.putDouble("taper", profile.taper);
      entry.putString("apex", SonicProfiles.APEX_KEYS[SonicProfiles.clampApex(profile.apex)]);
      entry.putDouble("density", profile.density);
      return entry;
   }

   /** 这次事件跑在服务端吗（会话里有 {@code level()} 且是 {@code ServerLevel}）。 */
   private static boolean isServer(Object session) {
      try {
         Object level = call(session, "level");
         return level instanceof net.minecraft.server.level.ServerLevel;
      } catch (Throwable ignored) {
         return false;
      }
   }

   /** 读一条记录（缺字段就用出厂值）。 */
   private static CompoundTag read(CompoundTag tag) {
      return tag.copy();
   }

   // ------------------------------------------------------------------------------------------
   // 反射小工具
   // ------------------------------------------------------------------------------------------

   @SuppressWarnings("unchecked")
   private static List<Object> frames(Object session) {
      Object value = call(session, "frames");
      return value instanceof List<?> list ? (List<Object>)list : List.of();
   }

   private static Object call(Object target, String name) {
      return call(target, name, new Class<?>[0], new Object[0]);
   }

   private static Object call(Object target, String name, Class<?>[] types, Object[] args) {
      if (target == null) {
         return null;
      }

      try {
         Method method = target.getClass().getMethod(name, types);
         return method.invoke(target, args);
      } catch (Throwable ignored) {
         return null;
      }
   }

   private static UUID parse(String value) {
      try {
         return UUID.fromString(value);
      } catch (Throwable ignored) {
         return null;
      }
   }

   /** {@code Proxy} 的处理器：按方法名分派；{@code id()} 返回我们在蓝图里的命名空间。 */
   private static final class Handler implements InvocationHandler {
      private final Map<String, ResourceLocation> ids = new LinkedHashMap<>();

      @Override
      public Object invoke(Object proxy, Method method, Object[] args) {
         String name = method.getName();
         if ("id".equals(name)) {
            return this.ids.computeIfAbsent(PATH, ignored -> ResourceLocation.fromNamespaceAndPath(NAMESPACE, PATH));
         }

         switch (name) {
            case "onSaveBeforeBlocks", "onSaveAfterEntities" -> {
               return null;
            }
            case "onSaveAfterBlocks" -> {
               if (args != null && args.length >= 2 && args[1] instanceof CompoundTag tag) {
                  onSave(args[0], tag);
               }

               return null;
            }
            case "onPlaceBeforeBlocks", "onPlaceAfterBlockEntities" -> {
               return null;
            }
            case "onPlaceAfterBlocks" -> {
               if (args != null && args.length >= 2 && args[1] instanceof CompoundTag tag) {
                  onPlace(args[0], tag);
               }

               return null;
            }
            case "toString" -> {
               return "trail_rework:sonic blueprint event";
            }
            case "hashCode" -> {
               return System.identityHashCode(proxy);
            }
            case "equals" -> {
               return proxy == (args == null || args.length == 0 ? null : args[0]);
            }
            default -> {
               return null;
            }
         }
      }
   }
}
