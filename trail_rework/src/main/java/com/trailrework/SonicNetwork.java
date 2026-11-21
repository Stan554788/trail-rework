package com.trailrework;

import java.util.Collection;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * 0.11.0：一个通道、一个包类型（见 {@link SonicPayload}），双端都注册。
 *
 * <p>服务端权威之后消息只有这几个动作，全部走这一条通道：
 * {@code hello / status / spawn / keep / dismiss / profiles / probe / pose}。
 * 版本号 {@code "1"}：以后改字段就把它 +1，服务端会拒绝旧客户端（比默默错位好）。
 */
final class SonicNetwork {
   private static final String VERSION = "1";

   private SonicNetwork() {
   }

   /** mod 总线：注册包（双端都要）。 */
   static void register(net.neoforged.bus.api.IEventBus modBus) {
      modBus.addListener(SonicNetwork::onRegisterPayloads);
   }

   private static void onRegisterPayloads(RegisterPayloadHandlersEvent event) {
      PayloadRegistrar registrar = event.registrar(VERSION);
      registrar.playBidirectional(SonicPayload.TYPE, SonicPayload.CODEC, SonicNetwork::handle);
   }

   private static void handle(SonicPayload payload, IPayloadContext context) {
      if (SonicPayload.PROFILES.equals(payload.action()) || SonicPayload.HELLO.equals(payload.action())) {
         // 客户端 → 服务端
         if (context.player() instanceof ServerPlayer player) {
            // 0.11.1：参数表的导入会改服务端的 Map，必须在主线程做（网络线程里改会和 tick 抢）
            context.enqueueWork(() -> SonicBoomServer.onClientPayload(player, payload));
         }

         return;
      }

      // 服务端 → 客户端
      boolean client = !(context.player() instanceof ServerPlayer);
      if (!client) {
         return;
      }

      // 0.11.1：客户端这几个处理函数会动 SonicCone 的 ArrayList（渲染线程正在遍历），
      // 所以统统丢回主线程 —— 0.11.0 是在 netty 线程里直接改的，运气不好就是一次 CME。
      context.enqueueWork(() -> dispatch(payload));
   }

   private static void dispatch(SonicPayload payload) {
      switch (payload.action().getPath()) {
         case "status" -> SonicBoom.setServerAuthoritative(payload.data().getBoolean("authoritative"));
         case "spawn" -> SonicBoom.onRemoteSpawn(payload.data());
         case "keep" -> SonicBoom.onRemoteKeep(payload.data());
         case "dismiss" -> SonicBoom.onRemoteDismiss(payload.data());
         case "probe" -> SonicBoom.onServerProbe(payload.data());
         case "pose" -> SonicBoom.onRemotePose(payload.data());
         case "profiles" -> SonicProfiles.importFromServer(payload.data());
         default -> {
         }
      }
   }

   // ------------------------------------------------------------------------------------------
   // 发送
   // ------------------------------------------------------------------------------------------

   /** 服务端 → 一个玩家。 */
   static void toClient(ServerPlayer player, SonicPayload payload) {
      if (player != null && player.connection != null) {
         player.connection.send(payload);
      }
   }

   /** 服务端 → 这个维度里的所有玩家（云只对本维度的客户端有意义）。 */
   static void toLevel(ServerLevel level, SonicPayload payload) {
      if (level == null) {
         return;
      }

      for (ServerPlayer player : level.players()) {
         player.connection.send(payload);
      }
   }

   /** 服务端 → 所有人（参数表这种全局数据）。 */
   static void toAll(MinecraftServer server, SonicPayload payload) {
      if (server == null) {
         return;
      }

      for (ServerPlayer player : server.getPlayerList().getPlayers()) {
         player.connection.send(payload);
      }
   }

   static void toAll(Collection<ServerPlayer> players, SonicPayload payload) {
      for (ServerPlayer player : players) {
         player.connection.send(payload);
      }
   }

   /** 客户端 → 服务端。 */
   static void toServer(SonicPayload payload) {
      PacketDistributor.sendToServer(payload);
   }

   /** 客户端 → 服务端（带一段 NBT）。 */
   static void toServer(net.minecraft.resources.ResourceLocation action, CompoundTag data) {
      PacketDistributor.sendToServer(new SonicPayload(action, data));
   }
}
