package com.trailrework;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 0.11.0：音爆云/参数同步的**唯一**一包数据（{@code action} + NBT），双端各注册一次。
 *
 * <p>为什么用一个「动作 + NBT」的通用包而不是每种消息一个 record：这些消息都很小、字段随时会加，
 * 用一个 NBT 载荷可以只改 {@code SonicBoomServer} 里的读写，不用再动网络层的 codec。
 *
 * <p>动作表：
 * <ul>
 *   <li>{@code trail_rework:hello}（C→S）：我装了这个 mod，告诉我该不该由你算；</li>
 *   <li>{@code trail_rework:status}（S→C）：{@code authoritative=1} = 服务端权威，客户端停止自己触发；</li>
 *   <li>{@code trail_rework:spawn}（S→C）：在这个体上开一团云（体局部锚点/朝向 + 半径/锥长/寿命/浓度）；</li>
 *   <li>{@code trail_rework:keep}（S→C）：续命（超音速期间不让 10~15 秒的随机寿命到点）；</li>
 *   <li>{@code trail_rework:dismiss}（S→C）：掉到音速以下了，按不规则区块散掉；</li>
 *   <li>{@code trail_rework:profiles}（C→S / S→C）：整张「簇参数 + 结构指纹」表，服务端保存 / 客户端回灌；</li>
 *   <li>{@code trail_rework:probe}（S→C，0.11.1）：服务端自检回执 —— 它看到几个物理体、几团云、几声响、
 *       最后一次测到多少速度、Sable 在不在。云不显示时靠它一眼分出是哪一端的问题；</li>
 *   <li>{@code trail_rework:pose}（S→C，0.14.0）：这一团云的**世界**锚点 / 朝向 / 速度（每 {@code pose_ticks} 一次）。
 *       远端玩家的飞机物理体根本不会同步到这个客户端，云没法挂在体上 —— 靠这条包不用物理体也能把云画出来。</li>
 * </ul>
 */
record SonicPayload(ResourceLocation action, CompoundTag data) implements CustomPacketPayload {
   static final ResourceLocation HELLO = id("hello");
   static final ResourceLocation STATUS = id("status");
   static final ResourceLocation SPAWN = id("spawn");
   static final ResourceLocation KEEP = id("keep");
   static final ResourceLocation DISMISS = id("dismiss");
   static final ResourceLocation PROFILES = id("profiles");
   /** 0.11.1：服务端每 20 tick 的自检回执（bodies / clouds / booms / speed / sable …）。 */
   static final ResourceLocation PROBE = id("probe");
   /** 0.14.0：一团云的世界位姿（锚点 / 朝向 / 速度），让「看不到物理体」的客户端也能画出别人的云。 */
   static final ResourceLocation POSE = id("pose");

   static final CustomPacketPayload.Type<SonicPayload> TYPE = new CustomPacketPayload.Type<>(id("main"));
   static final StreamCodec<RegistryFriendlyByteBuf, SonicPayload> CODEC = StreamCodec.composite(
      ResourceLocation.STREAM_CODEC,
      SonicPayload::action,
      ByteBufCodecs.COMPOUND_TAG,
      SonicPayload::data,
      SonicPayload::new
   );

   static ResourceLocation id(String path) {
      return ResourceLocation.fromNamespaceAndPath("trail_rework", path);
   }

   static SonicPayload of(ResourceLocation action) {
      return new SonicPayload(action, new CompoundTag());
   }

   @Override
   public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
      return TYPE;
   }
}
