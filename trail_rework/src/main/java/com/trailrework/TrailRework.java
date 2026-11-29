package com.trailrework;

import com.mojang.logging.LogUtils;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

/**
 * Client-side rework of projectile / aerodynamic smoke trails.
 *
 * <p>Draws the same camera facing, alpha-graded double ribbon that TaoV Weapons uses for its
 * rockets, but driven by any entity id and fully configurable through
 * {@code config/trail_rework.json}.
 */
@Mod(TrailRework.MOD_ID)
public final class TrailRework {
   public static final String MOD_ID = "trail_rework";
   public static final Logger LOGGER = LogUtils.getLogger();

   public TrailRework(IEventBus modEventBus, ModContainer modContainer) {
      // ---- 双端共用的部分 ----------------------------------------------------------------
      TrailConfig.init();
      // 0.11.0：音爆云改成服务端算、发包含量给客户端画（见 SonicBoomServer / SonicNetwork）
      SonicNetwork.register(modEventBus);
      NeoForge.EVENT_BUS.addListener(SonicBoomServer::onServerTick);
      // 0.10.0：让簇参数随 sable-photomancy 的蓝图一起保存（API 不在就安静跳过；双端都能注册）
      SableBlueprintAdapter.init();

      if (FMLEnvironment.dist == Dist.CLIENT) {
         ClientOnly.init(modEventBus);
      }

      LOGGER.info("[trail_rework] initialised on {} (sonic boom is {})", FMLEnvironment.dist, "SERVER".equals(FMLEnvironment.dist.name()) ? "server driven" : "server driven when the server has this mod");
   }

   /** 只有客户端才碰的东西全部塞在这里：在服务端这个类根本不会被加载（Java 懒加载）。 */
   static final class ClientOnly {
      static void init(IEventBus modEventBus) {
         // 每个物理体簇自己的音爆云参数（config/trail_rework_sonic_profiles.json）
         SonicProfiles.init();
         // 尾迹自己的 core shader：不被光影包接管（理由见 TrailShaders 的类注释）
         modEventBus.addListener(TrailShaders::onRegisterShaders);
         TrailParticles.register(modEventBus);
         // 音爆效果调整器：塞进飞控学那个创造栏 + 右键开调节页 + 鼠标提示
         modEventBus.addListener(SonicAdjuster::onBuildCreativeTab);
         NeoForge.EVENT_BUS.addListener(SonicAdjuster::onMouseButton);
         NeoForge.EVENT_BUS.addListener(SonicAdjuster::onTooltip);
         NeoForge.EVENT_BUS.addListener(EntityTrailDriver::onClientTick);
         NeoForge.EVENT_BUS.addListener(SonicBoom::onClientTick);
         NeoForge.EVENT_BUS.addListener(TrailRenderer::onRenderLevelStage);
         NeoForge.EVENT_BUS.addListener(TrailRework::onLoggingOut);
         NeoForge.EVENT_BUS.addListener(TrailRework::onLoggingIn);
         TrailCommand.register();
         LOGGER.info("[trail_rework] client renderer initialised");
      }
   }

   /** 进服务器后握手：告诉服务端「我装了」，服务端回 status + 参数表。 */
   private static void onLoggingIn(net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingIn event) {
      SonicNetwork.toServer(SonicPayload.of(SonicPayload.HELLO));
      SonicNetwork.toServer(SonicPayload.PROFILES, SonicProfiles.exportToTag());
   }

   private static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
      // 退出世界前把调整器改过的参数落盘
      SonicProfiles.flushIfDirty();
      TrailStore.clear();
      MissileTrailLink.clear();
      ParticleTrailFeed.clear();
      CountermeasureFeed.clear();
      EmitterTracker.clear();
      ExplosionFx.clear();
      SonicBoom.clear();
      SonicCone.clearPreview();
   }
}
