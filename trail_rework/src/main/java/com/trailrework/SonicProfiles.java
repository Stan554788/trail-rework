package com.trailrework;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.neoforged.fml.loading.FMLPaths;

/**
 * 0.8.4：**每个物理体簇自己的音爆云参数**（大小 + 前移 + 锥度 + 浓度 + 预览朝向）。
 *
 * <p>全局配置 {@code config/trail_rework.json → sonic_boom} 里那几个值是所有物理体的出厂设置；
 * 这个文件存的是「用调整器改过的那几个簇」。
 *
 * <p><b>0.19.0：音爆云的形状只由这里（也就是只由调整器）决定。</b>全局配置里那两个「调整器出现之前」
 * 的补丁键已经删除：{@code size_multiplier}（0.8.2 的「整体缩到 0.75 倍」）和 {@code forward_offset}
 * （0.8.2 的「前移 4 格」）。删掉之后出厂就是原版那条公式 —— 半径 {@code clamp(最大边长 × 0.26, 2.5, 14)}、
 * 没有全局倍率、没有全局前移 —— 于是「调整器里 1.00 / 0.0」正好等于初版音爆云的样子。
 * <ul>
 *   <li>{@code size}：在 {@code radius_scale / min_radius / max_radius} 算出来的
 *       半径上再乘一次（1.0 = 原版大小，2.0 = 一倍大）；</li>
 *   <li>{@code forward}：沿锥尖方向前移多少格（出厂 {@link #FORWARD_DEFAULT} = 0.0，正数向前）；</li>
 *   <li>{@code height}（0.18.0）：**音爆云高度**，世界 Y 偏移（格，正数向上）。只在选锚点那一步加，
 *       锥体几何与物理体位姿都不动；</li>
 *   <li>{@code taper}：**锥度** 0..1。0 = 锥长归零、锥面塌成一张垂直于朝向的圆面；1 = 细长到像一根针；
 *       0.5 = 全局 {@code length_scale}（默认外形的那个锥）。实际锥长 = 半径 × length_scale × 32 × taper⁵；</li>
 *   <li>{@code density}（0.10.0）：**浓度倍率**，乘在全局 {@code alpha} 上（1.0 = 不动）；</li>
 *   <li>{@code apex}：预览锥尖朝向（east/south/west/north），**只影响预览**，真实音爆永远朝速度方向。</li>
 * </ul>
 *
 * <p>键是**簇里任一个物理体的 UUID**。簇的形状（谁和谁焊在一起）会随拆装变化，所以查表时不是精确匹配
 * 一个键，而是按「簇成员的 UUID 逐个试」（{@link #resolveKey}）：只要簇里还有当初编辑过的那个体，
 * 设置就跟着一起走；整个簇散了才回落到全局值。
 *
 * <p><b>0.10.0：结构指纹（第二把钥匙）</b>。sable-photomancy 把物理体存成蓝图、再放出来时 UUID 全是新的，
 * 按 UUID 记的参数就丢了。所以同一套参数**同时**按 {@link SonicCluster#designKey 结构指纹}记一份：
 * 指纹只由「几个体 + 相对位置 + 各自尺寸」算出来，蓝图/复制粘贴/拆了重拼之后完全一样。
 * 查表顺序：先 UUID，再指纹（{@link #byDesign}）。{@code sonic_boom.design_profiles = false} 可以关掉第二级。
 *
 * <p>文件在 {@code config/trail_rework_sonic_profiles.json}，纯客户端，不联网、不同步。
 */
final class SonicProfiles {
   static final String FILE_NAME = "trail_rework_sonic_profiles.json";
   /** 调整器滑块的取值范围（UI 约束，不是物理限制）。 */
   static final double SIZE_MIN = 0.25;
   static final double SIZE_MAX = 4.0;
   static final double FORWARD_MIN = -32.0;
   static final double FORWARD_MAX = 32.0;
   /**
    * 出厂前移：**0.0 格**（云就在位姿位置那一个点上，不前不后）。
    *
    * <p>0.8.2 在全局配置里加过 {@code forward_offset = 4.0}（「往前移 4 格」），0.12.0 把它归零、
    * 0.19.0 把键一起删了。原因：它是调整器出现**之前**的临时补丁，和调整器里的前移滑块是「二选一」
    * 的关系（簇里没记录时用全局值），于是「滑块 0」到底是不是原位永远说不清。现在前移只由调整器给，
    * 没调过的簇一律 0，预览 / 客户端兜底 / 服务端三条路读的是同一个 {@link #forwardFor(UUID)}。
    */
   static final double FORWARD_DEFAULT = 0.0;
   /**
    * 0.18.0：音爆云**高度**（世界 Y 偏移，格，正数向上）。
    *
    * <p>和 {@code forward} 一样是「锚点补偿」：前移沿锥尖方向推，高度沿世界 Y 抬。加在**选锚点**的那一步
    * （服务端 fire / 客户端 fire / 调整器预览），所以锥体几何、物理体位姿一个字节都不用动。
    */
   static final double HEIGHT_MIN = -32.0;
   static final double HEIGHT_MAX = 32.0;
   static final double HEIGHT_STEP = 0.5;
   /** 锥度：0 = 圆面（没有锥长），1 = 针（极细长），0.5 = 全局默认外形。步长 0.05。 */
   static final double TAPER_MIN = 0.0;
   static final double TAPER_MAX = 1.0;
   static final double TAPER_STEP = 0.05;
   static final double TAPER_DEFAULT = 0.5;
   /**
    * 锥度 → 锥长倍率：{@code 32 × taper⁵}。
    *
    * <p>乘在「半径 × length_scale」上，所以 0.5 正好是 1.0（= 出厂外形），0 是 0（圆面），
    * 1 是 32 倍（针）。五次方让中间那段（0.35~0.65）好调，两头能真的走到极端。
    */
   static final double TAPER_GAIN = 32.0;
   /**
    * 预览锥尖朝向：东 / 西 / 南 / 北（Minecraft 的 +X / −X / +Z / −Z）。
    *
    * <p>数组顺序就是按钮的循环顺序（0.8.6 起）：**东 → 西 → 南 → 北 → 东 …**，左右键都能循环，
    * 下标一律走 {@link #cycleApex} 取模，不会再在「北」上卡住。
    */
   static final String[] APEX_KEYS = {"east", "west", "south", "north"};
   static final String[] APEX_NAMES = {"东", "西", "南", "北"};
   static final double[][] APEX_VECTORS = {{1.0, 0.0, 0.0}, {-1.0, 0.0, 0.0}, {0.0, 0.0, 1.0}, {0.0, 0.0, -1.0}};
   static final int APEX_DEFAULT = 0;
   /** 浓度倍率（0.10.0）：乘在全局 {@code alpha} 上。0.25 = 四分之一浓，2.0 = 出厂值（0.18.0 起翻倍），6.0 = 六倍浓。 */
   static final double DENSITY_MIN = 0.25;
   static final double DENSITY_MAX = 6.0;
   static final double DENSITY_STEP = 0.05;
   /**
    * 出厂浓度倍率：<b>0.18.0 起是 2.0</b>（0.10.0 起是 1.0）。
    *
    * <p>用户要求「音爆云默认浓度提高到原来的 2 倍」：全局 {@code sonic_boom.alpha}（236）不变，默认倍率翻倍，
    * 于是没有任何簇参数的机体也直接吃到 2 倍浓度；滑条上限同步从 3.0 提到 6.0，保持「出厂值的 3 倍」余量。
    */
   static final double DENSITY_DEFAULT = 2.0;
   /**
    * 0.10.0…0.17.x 的出厂浓度（1.0）。
    *
    * <p>0.18.0 把出厂值翻倍之后，旧存档里「当年就是出厂值」的那些 {@code density: 1.0} 必须跟着抬到 2.0，
    * 否则玩家调过的簇会一直停在旧浓度、看起来像「翻倍没生效」。判据是**文件版本**：{@code version < 6}
    * 的存档里，恰好等于 1.0 的浓度按「没改过」处理；写成别的值（例如 1.5、2.5）说明是故意调的，原样保留。
    * 新的写盘版本是 6，所以这条迁移只会跑一次。
    */
   static final double LEGACY_DENSITY_DEFAULT = 1.0;
   /** 当前存档版本（0.18.0：加了 height + 浓度迁移）。 */
   static final int FILE_VERSION = 6;

   /** 按 UUID（簇里最小的那个）记的表。 */
   private static final Map<String, Profile> PROFILES = new LinkedHashMap<>();
   /** 结构指纹 → 同一套参数（蓝图 / 复制粘贴 / 同型机体共享；见 {@link SonicCluster#designKey}）。 */
   private static final Map<String, Profile> BY_DESIGN = new LinkedHashMap<>();
   private static Path path;
   private static boolean loaded;
   private static boolean dirty;
   /** 0.11.0：有变更要同步给服务端（蓝图保存用的是服务端那张表）。 */
   private static boolean syncDirty;
   private static long lastWrite;

   private SonicProfiles() {
   }

   /** 一个簇的音爆云参数。 */
   static final class Profile {
      double size = 1.0;
      /** 前移格数（出厂 {@link #FORWARD_DEFAULT} = 0.0，云就在位姿位置上）。 */
      double forward;
      /** 0.18.0：高度（世界 Y 偏移，格）；新建时取全局 {@code height_offset}。 */
      double height;
      /** 锥度 0..1（0 = 圆面，1 = 针，0.5 = 出厂外形）。 */
      double taper = TAPER_DEFAULT;
      /** 预览锥尖朝向（{@link #APEX_KEYS} 的下标）。只影响预览，真实音爆永远朝速度方向。 */
      int apex = APEX_DEFAULT;
      /** 浓度倍率（乘在全局 alpha 上，{@link #DENSITY_DEFAULT} = 出厂）。 */
      double density = DENSITY_DEFAULT;

      Profile(double forward, double height) {
         this.forward = forward;
         this.height = height;
      }

      Profile copy() {
         Profile copy = new Profile(this.forward, this.height);
         copy.size = this.size;
         copy.taper = this.taper;
         copy.apex = this.apex;
         copy.density = this.density;
         return copy;
      }

      boolean isDefault(double globalHeight) {
         return Math.abs(this.size - 1.0) < 1.0E-6
            && Math.abs(this.forward - FORWARD_DEFAULT) < 1.0E-6
            && Math.abs(this.height - globalHeight) < 1.0E-6
            && Math.abs(this.taper - TAPER_DEFAULT) < 1.0E-6
            && this.apex == APEX_DEFAULT
            && Math.abs(this.density - DENSITY_DEFAULT) < 1.0E-6;
      }

      String describe() {
         return String.format(
            Locale.ROOT,
            "x%.2f / %+.1fm / %+.1fh / taper %.2f / density x%.2f / %s",
            this.size,
            this.forward,
            this.height,
            this.taper,
            this.density,
            apexName(this.apex)
         );
      }
   }

   /** 锥度 → 锥长倍率（32 × t⁵，见 {@link #TAPER_GAIN}）。 */
   static double shapeFromTaper(double taper) {
      double t = taper < TAPER_MIN ? TAPER_MIN : Math.min(taper, TAPER_MAX);
      return TAPER_GAIN * t * t * t * t * t;
   }

   /** 锥长倍率 → 锥度（反函数，读旧文件/显示用）。 */
   static double taperFromShape(double shape) {
      double ratio = shape <= 0.0 ? 0.0 : Math.min(shape / TAPER_GAIN, 1.0);
      return Math.pow(ratio, 0.2);
   }

   static String apexName(int apex) {
      return APEX_NAMES[clampApex(apex)];
   }

   static int clampApex(int apex) {
      return apex < 0 ? 0 : Math.min(apex, APEX_NAMES.length - 1);
   }

   /**
    * 循环到另一个朝向（0.8.6 修的问题一）。
    *
    * <p>老代码用 {@link #clampApex} 做步进，3 + 1 被夹回 3 —— 到了「北」就再也回不到「东」。
    * 这里改用 {@link Math#floorMod}：{@code +1} = 东→西→南→北→东…，{@code -1} = 反向，任何越界都绕回去。
    */
   static int cycleApex(int current, int step) {
      int size = APEX_NAMES.length;
      return Math.floorMod(clampApex(current) + step, size);
   }

   // ------------------------------------------------------------------------------------------
   // 生命周期
   // ------------------------------------------------------------------------------------------

   static void init() {
      if (loaded) {
         return;
      }

      try {
         initAt(FMLPaths.CONFIGDIR.get().resolve(FILE_NAME));
      } catch (Throwable error) {
         loaded = true;
         TrailRework.LOGGER.warn("[trail_rework] sonic profile store unavailable, per-cluster values disabled", error);
      }
   }

   /** 测试/预热用：直接指定落盘位置并读一次。 */
   static void initAt(Path target) {
      path = target;
      PROFILES.clear();
      BY_DESIGN.clear();
      dirty = false;
      loaded = true;
      load();
   }

   static void clear() {
      PROFILES.clear();
      BY_DESIGN.clear();
      dirty = false;
   }

   static int count() {
      return PROFILES.size();
   }

   /** 按结构指纹存的条数（0.10.0）。 */
   static int designCount() {
      return BY_DESIGN.size();
   }

   // ------------------------------------------------------------------------------------------
   // 查表
   // ------------------------------------------------------------------------------------------

   /** 簇成员的 UUID 里第一个有记录的键；没有就 null。 */
   static String resolveKey(List<UUID> members) {
      if (members == null) {
         return null;
      }

      for (UUID member : members) {
         if (member == null) {
            continue;
         }

         String key = member.toString();
         if (PROFILES.containsKey(key)) {
            return key;
         }
      }

      return null;
   }

   /** 编辑这个簇时该写到哪个键：已有记录就沿用（免得一个人两套设置），没有就用簇里最小的 UUID。 */
   static String keyFor(List<UUID> members, UUID fallback) {
      String existing = resolveKey(members);
      if (existing != null) {
         return existing;
      }

      if (members != null) {
         for (UUID member : members) {
            if (member != null) {
               return member.toString();
            }
         }
      }

      return fallback == null ? null : fallback.toString();
   }

   static Profile get(String key) {
      return key == null ? null : PROFILES.get(key);
   }

   /** 簇的有效参数；null = 用全局配置。 */
   static Profile effective(List<UUID> members) {
      return get(resolveKey(members));
   }

   /**
    * 某个物理体所在簇的有效参数；null = 用全局配置。
    *
    * <p>0.10.0 起两级查找：先按 UUID 找（同一个簇、原样还在），找不到再按**结构指纹**找
    * （蓝图放出来 / 复制粘贴 / 拆了重拼 → UUID 变了但形状没变）。
    */
   static Profile effectiveFor(UUID body) {
      if (body == null) {
         return null;
      }

      List<UUID> members = SonicCluster.membersOf(body);
      Profile profile = effective(members);
      if (profile != null) {
         return profile;
      }

      return byDesign(members);
   }

   /** 按这一簇的结构指纹查参数（没有记录 / 关掉了指纹就 null）。 */
   static Profile byDesign(List<UUID> members) {
      if (!designEnabled()) {
         return null;
      }

      String design = SonicCluster.designKey(members, ClientBodies.all());
      if (design == null || "none".equals(design)) {
         return null;
      }

      return BY_DESIGN.get(design);
   }

   /** 结构指纹查找的开关（{@code sonic_boom.design_profiles}）。 */
   static boolean designEnabled() {
      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      return settings == null || settings.designProfiles;
   }

   /** 音爆锥半径要再乘的倍率（没有记录就是 1.0）。 */
   static double sizeFor(UUID body) {
      Profile profile = effectiveFor(body);
      return profile == null ? 1.0 : clamp(profile.size, SIZE_MIN, SIZE_MAX);
   }

   /** 音爆锥前移格数（没有记录就是出厂 {@link #FORWARD_DEFAULT} = 0.0，全局配置里已经没有这个值了）。 */
   static double forwardFor(UUID body) {
      Profile profile = effectiveFor(body);
      return profile == null ? FORWARD_DEFAULT : clamp(profile.forward, FORWARD_MIN, FORWARD_MAX);
   }

   /** 0.18.0：音爆云高度（世界 Y 偏移，格；没有记录就用调用方给的全值）。 */
   static double heightFor(UUID body, double fallback) {
      Profile profile = effectiveFor(body);
      return profile == null ? fallback : clamp(profile.height, HEIGHT_MIN, HEIGHT_MAX);
   }

   /** 锥度 0..1（没有记录就是出厂 0.5）。 */
   static double taperFor(UUID body) {
      Profile profile = effectiveFor(body);
      return profile == null ? TAPER_DEFAULT : clamp(profile.taper, TAPER_MIN, TAPER_MAX);
   }

   /** 锥长要再乘的倍率（没有记录就是 1.0 = 用全局 {@code length_scale}）。 */
   static double shapeFor(UUID body) {
      return shapeFromTaper(taperFor(body));
   }

   /** 浓度倍率（没有记录就是 1.0 = 全局 alpha）。 */
   static double densityFor(UUID body) {
      Profile profile = effectiveFor(body);
      return profile == null ? DENSITY_DEFAULT : clamp(profile.density, DENSITY_MIN, DENSITY_MAX);
   }

   /** 这个簇上次选的预览朝向（0=东 1=南 2=西 3=北）。 */
   static int apexFor(UUID body) {
      Profile profile = effectiveFor(body);
      return profile == null ? APEX_DEFAULT : clampApex(profile.apex);
   }

   // ------------------------------------------------------------------------------------------
   // 写入
   // ------------------------------------------------------------------------------------------

   /** 只按 UUID 记（不带结构指纹）。 */
   static boolean put(String key, double size, double forward, double height, double taper, int apex, double density) {
      return put(key, null, size, forward, height, taper, apex, density);
   }

   /**
    * 记一套参数；和出厂值完全一样就删掉这条（回落到全局配置）。
    *
    * <p>同时写两张表：{@code key}（簇里最小的 UUID）和 {@code design}（结构指纹，0.10.0）。
    * 后者让同一份蓝图/同型机体在 UUID 变化之后还能接上参数。
    *
    * @param design 结构指纹，{@code null} / {@code "none"} = 不记指纹
    * @return 记完之后这条是否还独立存在
    */
   static boolean put(String key, String design, double size, double forward, double height, double taper, int apex, double density) {
      if (key == null) {
         return false;
      }

      Profile profile = build(size, forward, height, taper, apex, density);
      boolean defaults = profile.isDefault(globalHeight());
      if (defaults) {
         PROFILES.remove(key);
      } else {
         PROFILES.put(key, profile);
      }

      if (isDesign(design)) {
         if (defaults) {
            BY_DESIGN.remove(design);
         } else {
            BY_DESIGN.put(design, profile.copy());
         }
      }

      dirty = true;
      syncDirty = true;
      return PROFILES.containsKey(key);
   }

   /** 直接按结构指纹写一条（蓝图放出来时用，可能还没有 UUID 可写）。 */
   static void putDesign(String design, double size, double forward, double height, double taper, int apex, double density) {
      if (!isDesign(design)) {
         return;
      }

      Profile profile = build(size, forward, height, taper, apex, density);
      if (profile.isDefault(globalHeight())) {
         BY_DESIGN.remove(design);
      } else {
         BY_DESIGN.put(design, profile);
      }

      dirty = true;
      syncDirty = true;
   }

   /** 结构指纹是不是一个真指纹（不是 null / 空 / "none"）。 */
   static boolean isDesign(String design) {
      return design != null && !design.isEmpty() && !"none".equals(design);
   }

   /** 把一堆回调参数夹到合法范围，做成一个 Profile。 */
   private static Profile build(double size, double forward, double height, double taper, int apex, double density) {
      Profile profile = new Profile(
         clamp(forward, FORWARD_MIN, FORWARD_MAX), clamp(height, HEIGHT_MIN, HEIGHT_MAX)
      );
      profile.size = clamp(size, SIZE_MIN, SIZE_MAX);
      profile.taper = clamp(taper, TAPER_MIN, TAPER_MAX);
      profile.apex = clampApex(apex);
      profile.density = clamp(density, DENSITY_MIN, DENSITY_MAX);
      return profile;
   }

   static void remove(String key) {
      if (key != null && PROFILES.remove(key) != null) {
         dirty = true;
      }
   }

   /** 出厂高度（世界 Y 偏移），0 = 就用位姿位置本身。 */
   private static double globalHeight() {
      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      return settings == null ? 0.0 : settings.heightOffset;
   }

   /** 每 tick 调一次：有改动就落盘，但最多 1 秒写一次（拖滑块时不用每帧写文件）。 */
   static void flushIfDirty() {
      if (dirty && System.currentTimeMillis() - lastWrite >= 1000L) {
         flush();
      }
   }

   /** 立刻落盘（关页面 / 退出世界时用）。 */
   static void flush() {
      if (!dirty) {
         return;
      }

      if (!loaded) {
         init();
      }

      save();
   }

   /** {@code /trailrework status} 用的一行摘要。 */
   static String status() {
      if (PROFILES.isEmpty() && BY_DESIGN.isEmpty()) {
         return "sonic profiles=0  (all clusters use the global size / forward / height / taper / density)";
      }

      StringBuilder builder = new StringBuilder("sonic profiles=")
         .append(PROFILES.size())
         .append(" designs=")
         .append(BY_DESIGN.size())
         .append("  ");
      int shown = 0;
      for (Map.Entry<String, Profile> entry : PROFILES.entrySet()) {
         if (shown > 0) {
            builder.append("  ");
         }

         builder.append(shortId(entry.getKey())).append('=').append(entry.getValue().describe());
         if (++shown >= 4) {
            builder.append("  ...");
            break;
         }
      }

      return builder.toString();
   }

   static String shortId(String key) {
      if (key == null) {
         return "none";
      }

      return key.length() <= 8 ? key : key.substring(0, 8);
   }

   /** "east" → 0 … "north" → 3；不认识的一律回落默认。 */
   static int apexIndex(String key) {
      if (key != null) {
         for (int index = 0; index < APEX_KEYS.length; index++) {
            if (APEX_KEYS[index].equalsIgnoreCase(key)) {
               return index;
            }
         }
      }

      return APEX_DEFAULT;
   }

   // ------------------------------------------------------------------------------------------
   // 落盘
   // ------------------------------------------------------------------------------------------

   private static void load() {
      if (path == null || !Files.exists(path)) {
         return;
      }

      try {
         String text = Files.readString(path, StandardCharsets.UTF_8);
         JsonElement root = JsonParser.parseString(text);
         if (root == null || !root.isJsonObject()) {
            return;
         }

         double globalHeight = globalHeight();
         // 0.18.0：旧存档（version < 6）里恰好等于 1.0 的浓度是「旧出厂值」，跟着新出厂值一起翻倍；
         // 其余值（1.5 / 2.5 / …）是玩家故意调的，原样保留。
         boolean legacyDensity = true;
         JsonElement version = root.getAsJsonObject().get("version");
         if (version != null && version.isJsonPrimitive() && version.getAsInt() >= FILE_VERSION) {
            legacyDensity = false;
         }

         JsonElement profiles = root.getAsJsonObject().get("profiles");
         if (profiles != null && profiles.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : profiles.getAsJsonObject().entrySet()) {
               if (entry.getValue() == null || !entry.getValue().isJsonObject()) {
                  continue;
               }

               PROFILES.put(
                  entry.getKey(), readProfile(entry.getValue().getAsJsonObject(), globalHeight, legacyDensity)
               );
            }
         }

         // 0.10.0：结构指纹表（蓝图放出来 / 复制粘贴之后按形状接回参数）
         JsonElement designs = root.getAsJsonObject().get("designs");
         if (designs != null && designs.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : designs.getAsJsonObject().entrySet()) {
               if (entry.getValue() == null || !entry.getValue().isJsonObject()) {
                  continue;
               }

               BY_DESIGN.put(
                  entry.getKey(), readProfile(entry.getValue().getAsJsonObject(), globalHeight, legacyDensity)
               );
            }
         }

         TrailRework.LOGGER.info(
            "[trail_rework] loaded {} per-cluster + {} design sonic profile(s) from {}",
            PROFILES.size(),
            BY_DESIGN.size(),
            path.getFileName()
         );
      } catch (Throwable error) {
         TrailRework.LOGGER.warn("[trail_rework] failed to read {}", path, error);
      }
   }

   /** 一条记录的读法（profiles / designs 共用）。 */
   private static Profile readProfile(JsonObject json, double globalHeight, boolean legacyDensity) {
      // 0.19.0：没有 forward 这一项 = 出厂 0.0（全局 forward_offset 已经删掉了）
      double forward = json.has("forward") ? json.get("forward").getAsDouble() : FORWARD_DEFAULT;
      double height = json.has("height") ? json.get("height").getAsDouble() : globalHeight;
      Profile profile = new Profile(
         clamp(forward, FORWARD_MIN, FORWARD_MAX), clamp(height, HEIGHT_MIN, HEIGHT_MAX)
      );
      profile.size = clamp(json.has("size") ? json.get("size").getAsDouble() : 1.0, SIZE_MIN, SIZE_MAX);
      if (json.has("taper")) {
         profile.taper = clamp(json.get("taper").getAsDouble(), TAPER_MIN, TAPER_MAX);
      } else if (json.has("shape")) {
         // 0.8.5 测试中间版写过 "shape"（锥长倍率），读进来换算成锥度
         profile.taper = clamp(taperFromShape(json.get("shape").getAsDouble()), TAPER_MIN, TAPER_MAX);
      }

      profile.apex = json.has("apex") ? apexIndex(json.get("apex").getAsString()) : APEX_DEFAULT;
      double density = json.has("density") ? json.get("density").getAsDouble() : DENSITY_DEFAULT;
      if (legacyDensity && Math.abs(density - LEGACY_DENSITY_DEFAULT) < 1.0E-6) {
         // 旧存档里「还是出厂值」的浓度跟着新出厂值翻倍（见 LEGACY_DENSITY_DEFAULT）
         density = DENSITY_DEFAULT;
      }

      profile.density = clamp(density, DENSITY_MIN, DENSITY_MAX);
      return profile;
   }

   private static void save() {
      if (path == null) {
         dirty = false;
         return;
      }

      StringBuilder builder = new StringBuilder();
      builder.append("{\n");
      builder.append("  \"version\": ").append(FILE_VERSION).append(",\n");
      builder.append(
         "  \"_comment\": \"per-cluster sonic boom cloud: size = multiplier on the config radius, forward = blocks along the cone axis, height = blocks along world +Y (0.18.0), taper = 0..1 (0 = flat disc, 1 = needle, 0.5 = the default cone), apex = preview direction only (east/south/west/north), density = multiplier on the config alpha (0.18.0 default 2.0). designs = the same records keyed by a geometry fingerprint, so sable blueprints and copy-paste keep their look\",\n"
      );
      builder.append("  \"profiles\": {");
      boolean first = true;
      for (Map.Entry<String, Profile> entry : PROFILES.entrySet()) {
         builder.append(first ? "\n" : ",\n");
         first = false;
         builder.append("    \"").append(escape(entry.getKey())).append("\": ").append(profileJson(entry.getValue()));
      }

      if (!first) {
         builder.append('\n').append("  ");
      }

      builder.append("},\n");
      builder.append("  \"designs\": {");
      boolean firstDesign = true;
      for (Map.Entry<String, Profile> entry : BY_DESIGN.entrySet()) {
         builder.append(firstDesign ? "\n" : ",\n");
         firstDesign = false;
         builder.append("    \"").append(escape(entry.getKey())).append("\": ").append(profileJson(entry.getValue()));
      }

      if (!firstDesign) {
         builder.append('\n').append("  ");
      }

      builder.append("}\n}\n");

      try {
         Files.createDirectories(path.getParent());
         Files.writeString(path, builder.toString(), StandardCharsets.UTF_8);
         dirty = false;
         lastWrite = System.currentTimeMillis();
      } catch (Throwable error) {
         TrailRework.LOGGER.warn("[trail_rework] failed to write {}", path, error);
         dirty = false;
      }
   }

   /** 一条记录写成一行 JSON（profiles / designs 共用）。 */
   private static String profileJson(Profile profile) {
      return "{ \"size\": "
         + fixed(profile.size)
         + ", \"forward\": "
         + fixed(profile.forward)
         + ", \"height\": "
         + fixed(profile.height)
         + ", \"taper\": "
         + fixed(profile.taper)
         + ", \"apex\": \""
         + APEX_KEYS[clampApex(profile.apex)]
         + "\", \"density\": "
         + fixed(profile.density)
         + " }";
   }

   /** 结构指纹里只有数字和 , . / | #，理论上不用转义；写正规一点免得以后加字符出事。 */
   private static String escape(String key) {
      return key.replace("\\", "\\\\").replace("\"", "\\\"");
   }

   private static String fixed(double value) {
      return String.format(Locale.ROOT, "%.3f", value);
   }

   // ------------------------------------------------------------------------------------------
   // 0.11.0：与服务端互转
   // ------------------------------------------------------------------------------------------

   /** 服务端要的那张表（{@code profiles} + {@code designs}，字段名和磁盘 JSON 一致）。 */
   static CompoundTag exportToTag() {
      CompoundTag profiles = new CompoundTag();
      PROFILES.forEach((key, value) -> profiles.put(key, profileToTag(value)));
      CompoundTag designs = new CompoundTag();
      BY_DESIGN.forEach((key, value) -> designs.put(key, profileToTag(value)));
      CompoundTag data = new CompoundTag();
      data.put("profiles", profiles);
      data.put("designs", designs);
      return data;
   }

   /** 服务端把表推回来（蓝图放出来之后别的客户端也要有同一套参数）。 */
   static void importFromServer(CompoundTag data) {
      if (data == null) {
         return;
      }

      // 0.11.1：**空表不覆盖本地**。
      // 0.11.0 有一个会吃掉参数的时序：客户端上线先发 hello，服务端回的是一张（新开服 / 刚重启时）空表，
      // 这条空表把客户端刚读出来的簇参数 + 结构指纹全清掉；紧接着 syncDirty 又把这空的推回服务端，
      // 玩家调了半天的参数就这么没了。现在服务端有内容才回灌。
      boolean hasProfiles = data.contains("profiles") && !data.getCompound("profiles").getAllKeys().isEmpty();
      boolean hasDesigns = data.contains("designs") && !data.getCompound("designs").getAllKeys().isEmpty();
      if (!hasProfiles && !hasDesigns) {
         return;
      }

      PROFILES.clear();
      BY_DESIGN.clear();
      double globalHeight = globalHeight();
      if (data.contains("profiles")) {
         CompoundTag profiles = data.getCompound("profiles");
         for (String key : profiles.getAllKeys()) {
            PROFILES.put(key, profileFromTag(profiles.getCompound(key), globalHeight));
         }
      }

      if (data.contains("designs")) {
         CompoundTag designs = data.getCompound("designs");
         for (String key : designs.getAllKeys()) {
            BY_DESIGN.put(key, profileFromTag(designs.getCompound(key), globalHeight));
         }
      }

      dirty = true;
      syncDirty = false;
   }

   /** 有改动要推给服务端吗（读一次就清掉）。 */
   static boolean consumeSyncDirty() {
      if (!syncDirty) {
         return false;
      }

      syncDirty = false;
      return true;
   }

   static void markSyncDirty() {
      syncDirty = true;
   }

   private static CompoundTag profileToTag(Profile profile) {
      CompoundTag tag = new CompoundTag();
      tag.putDouble("size", profile.size);
      tag.putDouble("forward", profile.forward);
      tag.putDouble("height", profile.height);
      tag.putDouble("taper", profile.taper);
      tag.putString("apex", APEX_KEYS[clampApex(profile.apex)]);
      tag.putDouble("density", profile.density);
      return tag;
   }

   private static Profile profileFromTag(CompoundTag tag, double globalHeight) {
      Profile profile = new Profile(
         // 0.19.0：老服务端发来的 NBT 里没有 forward = 出厂 0.0（全局 forward_offset 已删除）
         clamp(readDouble(tag, "forward", FORWARD_DEFAULT), FORWARD_MIN, FORWARD_MAX),
         clamp(readDouble(tag, "height", globalHeight), HEIGHT_MIN, HEIGHT_MAX)
      );
      profile.size = clamp(readDouble(tag, "size", 1.0), SIZE_MIN, SIZE_MAX);
      profile.taper = clamp(readDouble(tag, "taper", TAPER_DEFAULT), TAPER_MIN, TAPER_MAX);
      profile.apex = tag.contains("apex") ? apexIndex(tag.getString("apex")) : APEX_DEFAULT;
      profile.density = clamp(readDouble(tag, "density", DENSITY_DEFAULT), DENSITY_MIN, DENSITY_MAX);
      return profile;
   }

   private static double readDouble(CompoundTag tag, String key, double fallback) {
      return tag != null && tag.contains(key) ? tag.getDouble(key) : fallback;
   }
   static double clamp(double value, double min, double max) {
      return value < min ? min : Math.min(value, max);
   }
}
