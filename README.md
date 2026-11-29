# Trail Rework

> **NeoForge 1.21.1 附属模组**：把导弹 / 火箭 / 热诱弹 / 气动舵面 / 音爆的烟雾尾迹，从「一堆粒子」换成**柔化条带 + 体积锥**，
> 并且做到**零第三方 jar 修改**（只用 mixin 与事件）。双端（单人 / 局域网 / 专用服务器）都支持。

*English summary: a NeoForge 1.21.1 client+server add-on that replaces the particle based smoke trails of
missiles, rockets, flares, aerodynamic control surfaces and sonic booms with alpha-graded ribbons and a
volumetric cone. Mixin only — no third-party mod jar is modified or bundled. MIT licensed.*

当前版本 **0.21.12**（`dist/trail_rework-0.21.12.jar`）。0.17 ~ 0.21 的每一处改动都记在 [docs/README-trail-rework.md 的 §48–§75](docs/README-trail-rework.md)：气动尾迹「拉烟器」、尖端贴附与连续绘制、刚性圆锥、发生器透明度接管、小型团状烟、旧配置兼容等。

> ⚠️ **已知问题（未解决）**：导弹 / 热诱弹尾迹会出现一节一节的虚线、同型弹之间还会互相接线成网状；
> 联机时别人的音爆云不能稳定超视距看到，而且远近缩放不对（远了看还是一样大）。
> 两条的成因、现在的缓解手段、以及「真要修需要什么」都写在 [第 10 节](#10-已知问题未解决) —— 不是装错了，是还没修完。

---

## 1. 这个模组改变了什么

一句话：**把「一堆粒子」换成「按长度/距离/簇参数化的几何体」**，并把音爆云从「客户端自嗨」变成
「服务端判定 + 下发」。它不新增方块、不改实体、不改伤害，只接管**视觉效果**与其触发逻辑。

### 1.1 尾迹：粒子 → 条带（5 种 profile）

| profile | 谁在用（默认 `drivers`） | 原来的样子 | 现在 |
|---|---|---|---|
| `missile` | 57 个面包导弹 / 鱼雷 / 制导炸弹 / 无人机 / 破片 | 一串烟粒子，断断续续 | 面向摄像机的柔化条带，一发弹一条，跨 5000 格不断 |
| `rocket` | 26 个无控火箭 / 重力炸弹 / 迫击炮 | 同上 | 同上，但更短更宽（`width_start 0.55 → 4.2`） |
| `flare` | 1 个干扰弹实体 | 原版火焰 + 模组闪光粒子 | 归属稳定的条带 + 自绘橙色四芒星 |
| `taov_rocket` | TaoV 的火箭（`RocketTrailClientService`） | TaoV 自己的条带实现 | 同一条带系统接管（默认关，`enabled: false`） |
| `aero` | 飞控计算机的气动尾迹方块 | 飞控的粒子 | 同一条带系统，长度改时间制，颜色/粗细跟方块 GUI |

条带的三条核心规则（都在 `docs/` 里有推导）：

- **按长度渐变**：头部细、40 格内长到最粗最深（`ramp_length 40` / `ramp_exponent 2`，头部透明度比例
  `head_alpha_fraction`：气动 0.12、导弹内核 0.35），之后按长度淡出并**横向扩散**（`dissolve_spread`），
  不再是"整条一起变淡"；
- **超视距可见**：`render_distance` 导弹 16384 / 气动 8192 / TaoV 768，远距离还有 puff 放大（`puff_distance_scale`），
  所以 1~2 公里外仍是一条线而不是消失；
- **一条带子一发弹**：`one_ribbon` 把同一发弹的第二条排气隐藏（不删除），避免"两条尾迹叠成一条粗带"。

### 1.2 音爆云：第三方 3000+ 粒子 → 自绘体积锥（双端）

| 环节 | 原来是 | 现在是 |
|---|---|---|
| 触发 | 飞控计算机给"装了飞行计算机的结构"放粒子 | **所有 Sable 物理体**，超过 `speed_threshold`（默认 340 m/s = 马赫 1）即触发，连续两个快照确认、`cooldown_ticks 40` 防抖 |
| 判定位置 | 客户端 | **服务端**（真实位姿速度），广播给同维度所有人；客户端保留 `fallback_ticks`（0.5 秒）兜底 |
| 外观 | 飞控的粒子云 | 自绘 **22 层同心锥壳**（14 体积 + 8 羽化）、浅→深→浅的径向浓度、3D 值噪声流动（无同心环带）、锥口圆边淡出、按距离放大 |
| 寿命 | 由粒子自己决定 | **3~5 秒一次性**（60~100 tick），超音速**不续命**；掉到音速以下 0.5 秒散完 |
| 出现/消失 | 整团淡入淡出 | 每团一个形状种子（壳间距 / 图块 / 时间轴 ±15%）→ 每次都不一样；开局 0.6 秒 **6 块残缺锥块分 1/2/3 三波**从**锥尖向外沿**长出来，再合成整团 |
| 远端可见 | 挂在物理体上，看不到别人的 | 服务端下发 `pose`（世界锚点 / 朝向 / 速度），客户端外推，**没有物理体也能画** |
| 音效 | 粒子带的声音 | 仍然用飞控那一声（含驾驶舱版），只掐掉它的粒子 |

飞控原来那 3000+ 个云雾粒子被**拦截**（`SonicCloudParticleBlockMixin` + `SonicBoomCloudPayloadMixin`），
只保留它那一声爆音；`fallback_ticks` 保证服务端出问题时客户端自己也能补一团。

### 1.3 爆炸：各模组的粒子 → Create Big Cannons 的炮口烟云

- **12 个爆炸粒子 id + 2 条通配**（`mianbaos_modernwarfare:*explosion*` 等）被替换成 CBC 的
  `ShellExplosionCloudParticle` + 冲击波，按**真实爆炸半径**缩放（`blast_spread 2.0` / `min_visual_radius 18` / `max_radius 220`）；
- 远距离也能看见（`single_particle_blasts`：单粒子也算一次爆炸，靠"6 tick 内有无同流后续"区分航迹标记和爆炸）；
- `/trailrework blast <power>` 可以在面前放一个对比大小，不用真炸。

### 1.4 粒子清理：旧烟不再和条带叠在一起

| 键 | 默认 | 作用 |
|---|---|---|
| `suppression_radius` | 96 | 这个范围内、属于"有主条带"的粒子一律**只删不喂**（否则同一发弹会有两套尾迹） |
| `cleanup_radius` | 3.5 | 条带附近的旧烟粒子被清掉（消除"起点闪烁"） |
| `suppress_always` | true | 被接管的 profile 永远不再产生追随粒子 |
| `suppress_particles` / `source_patterns` | 9 个 id / 4 条通配 | 明确点名要静音的粒子（含颜色变体通配） |

### 1.5 它新增了什么

- **渲染层**：`SmokeRenderType`（`POSITION_TEX_COLOR` + QUADS + 自带贴图，不写深度）+ 自己的 core shader（`TrailShaders`）。
  0.16.0 起这条通道与火控 / 面包的导弹尾迹**逐项对齐**（`AFTER_LEVEL` + 压平 modelview + 跳过 Iris 阴影通道），
  这样 OptiFine/Iris 既不会把尾迹重定向到 `gbuffers_basic`，又能和其它特效走同一条合成路径；
- **网络**：一条通道一个包（`action` + NBT），动作 `hello / status / spawn / keep / dismiss / profiles / probe / pose`；
- **「音爆效果调整器」**：一个带 `custom_data{trail_rework_adjuster:1}` 的铁锭（进 `create_flight_control` 创造栏），
  右键物理体簇打开页面，按**簇**调大小 / 前移 / 锥度 / 浓度 / 顶点，带实时预览；
- **蓝图兼容**：上述参数随 **sable-photomancy** 蓝图保存/放置走（官方事件 API + 结构指纹兜底，UUID 变了也认得出同一机型）；
- **命令**：`/trailrework status | trails | debug | sonic | blast <power> | adjuster`；
- **无头测试**：`tests/` 18 个用例 + 219 条不变量（不需要启动游戏，`run-tests.ps1` 一条命令）。

### 1.7 0.15 / 0.16 的渲染通道改动（一句话版）

- 0.15.0 试过「整层尾迹交给一个 `PARTICLE_SHEET_TRANSLUCENT` 粒子去画」，光影包会接管它，但它的顶点是要 lightmap 的，
  和现在这条通道的顶点格式互斥 —— 现在它只是兜底（`render_via_particles`，默认关）；
- 0.16.0 起气动尾迹 / 热诱弹尾迹 / 音爆云全部搬进**火控 / 面包导弹尾迹那条通道**：`AFTER_LEVEL` 阶段、
  `POSITION_TEX_COLOR`、自己的 core shader、压平 modelview（`flatten_modelview`，可关）；
- 0.16.2 修掉一个专用服务器上的 dist 泄漏：保存蓝图时曾去读客户端的物理体表，触发
  `Attempted to load ClientLevel for invalid dist DEDICATED_SERVER`，导致蓝图里没有音爆参数（详见文档第 50 节）。

### 1.6 它**没有**改变什么

- **不修改、不打包任何第三方 jar**：全部通过 mixin（11 个，`@Pseudo` + `require = 0`）/ 事件 / 反射调用；
- **不新增方块或物品注册**（调整器只是一个带 NBT 的原版铁锭），不动实体、伤害、物理、合成表；
- **不强制依赖**：没装 Sable / 飞控 / sable-photomancy / CBC 时，对应那部分自动不生效，模组本体照常加载；
- **不改别人的 GUI 逻辑**：气动尾迹创建器的界面只**追加**控件（`AeroCreatorScreenMixin` 的 `init` TAIL），原有布局不动。

设计取舍、每一轮的改动原因与实测数字都写在 [`docs/README-trail-rework.md`](docs/README-trail-rework.md)（50 节的改动日志），
架构与「改之前必须看」的约束写在 [`docs/TRAIL_REWORK_HANDOFF.md`](docs/TRAIL_REWORK_HANDOFF.md)，
还没解决的问题写在 [第 10 节](#10-已知问题未解决)。

## 2. 环境要求

- Minecraft **1.21.1** + **NeoForge 21.1.228+**
- **JDK 21**（编译用；游戏用自带的 JRE 即可）
- 运行时可选依赖（没有也能跑，只是没有对应的物理体/特效）：
  - **Sable**（物理体是音爆云的载体）
  - **Create: Flight Control**（音效与气动尾迹的挂点）
  - **sable-photomancy**（蓝图里保存音爆参数）
  - Create Big Cannons（爆炸烟云的外观）

## 3. 安装

1. 下载 `dist/trail_rework-0.21.12.jar`（或自己构建，见下一节）；
2. 丢进 `mods/`；
3. **服务端也要装同一个 jar**（音爆云是服务端判定 + 下发，客户端单装只能看到自己的）。

## 4. 构建

```powershell
# -Libs 必填：Minecraft 启动器的 libraries 目录（PCL/HMCL/官方启动器都能找到）
powershell -NoProfile -ExecutionPolicy Bypass -File .\build-trail.ps1 `
  -Jdk  "$env:JAVA_HOME" `
  -Libs "C:\Users\<you>\AppData\Roaming\.minecraft\libraries" `
  -Version 0.21.12
# -> dist\trail_rework-0.21.12.jar
```

也可以先设环境变量 `MC_LIBS`，然后 `.\build-trail.ps1` 即可。脚本做三件事：`javac` 编译 42 个源文件 →
把 `.class` 和 `resources/` 打进 jar → 打印条目数与字节数。

## 5. 无头测试（不用开游戏）

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\run-tests.ps1 `
  -Libs "C:\Users\<you>\AppData\Roaming\.minecraft\libraries"
```

18 个用例（速度窗口 / 条带几何 / 长度渐变 / 单条带去重 / 音爆锥 / 世界位姿外推 …），
外加 219 条「不变量」数值区间检查；退出码 0 = 全绿。

## 6. 配置

`config/trail_rework.json`，**热加载**（保存即生效）。出厂值就是
[`dist/trail_rework.default.json`](dist/trail_rework.default.json)，里面每个 `sonic_boom.*` / `profiles.*` 都在
`_notes` 里有中文/英文注释。最常改的几个：

| 键 | 出厂 | 说明 |
|---|---|---|
| `sonic_boom.speed_threshold` | 340 | 多少 m/s 破音速（马赫 1） |
| `sonic_boom.lifetime_min_ticks` / `max` | 60 / 100 | 云活 3~5 秒（一次性，不续命） |
| `sonic_boom.dismiss_ticks` | 10 | 掉速后 0.5 秒散完 |
| `sonic_boom.volume_shells` / `feather_layers` | 14 / 8 | 体积饱满度与羽化层数（性能旋钮） |
| `sonic_boom.pose_ticks` | 2 | 服务端多久发一次云的世界位姿（远端可见性） |
| `sonic_boom.flicker_ticks` / `fragments` | 12 / 6 | 开局残块闪烁窗口与块数（0 = 关） |
| `profiles.missile.render_distance` | 16384 | 尾迹的可见距离 |

## 7. 游戏内命令

| 命令 | 作用 |
|---|---|
| `/trailrework status` | 一行摘要：客户端口径、服务端回执（`server=<bodies=… clouds=…>`）、锥体参数、`remote=` |
| `/trailrework trails` | 列出每条带的 `owner=` / 距离 / 剔除情况（`cam=` / `cull=` / `beyond256=`） |
| `/trailrework sonic` | 在最近的物理体上手动放一次音爆 |
| `/trailrework blast <power>` | 在面前生成一次替换后的爆炸，看大小 |
| `/trailrework adjuster` | 直接给自己一个「音爆效果调整器」（创造模式） |
| `/trailrework debug` | 开关逐秒计数器（匹配 / 推送 / 粒子 / 抑制），排查时用 |

## 8. 兼容性与已知限制

- **不修改、不打包任何第三方 jar**：全部通过 mixin / 事件 / 反射调用（`@Pseudo`、`require = 0`）；
- 与 OptiFine/Iris 共存：尾迹用自己的 core shader，避免被重定向到 `gbuffers_basic`；
- 已知限制：别人的飞机如果连物理体都没有同步过来，音爆云只能靠服务端下发的**世界位姿**画（0.14.0 起），
  因此形状/尺寸是服务端算的那一份，不会跟着客户端插值位姿走；
- 性能：音爆云是逐顶点几何（22 层 × 圈数 × 段数），`volume_shells` / `feather_layers` 是唯一的两个性能旋钮。
- **两条没修完的问题**（尾迹虚线/互串、联机音爆云的可见性与远近缩放）单独记在 [第 10 节](#10-已知问题未解决)。

## 9. 目录结构

```
trail_rework/src/main/java/com/trailrework/   38 个源文件（渲染 / 音爆 / 网络 / 蓝图 / mixin）
trail_rework/src/main/resources/              默认配置、mixin 配置、shader、mods.toml
tests/                                        19 个无头用例（不需要启动游戏）
build-trail.ps1                               javac + 手工打包
run-tests.ps1                                 编译并跑全部用例 + 不变量检查
dist/                                         已构建的 jar 与出厂配置
docs/                                         完整改动日志与交接文档
```

## 10. 已知问题（未解决）

这两条是**当前版本确实存在**的问题，不是配置写错、也不是没装对。写在这里是为了让使用者知道「不是你的问题」，
也让想帮忙的人知道从哪儿下手。报告时请附上 `/trailrework status` 与 `/trailrework trails` 的原始输出。

### 10.1 导弹 / 热诱弹的尾迹一节一节（虚线），同型弹之间还会互相接线成网状

**现象**

- 单发导弹：尾迹飞到中途断成一节一节，像虚线；转弯、加速、或者离得远时更明显。
- 多发同型弹（齐射、编队、几架飞机同时发射）：几条虚线彼此接线 —— A 的尾迹拐到 B 的航迹上、再拐回来，
  在两条真实航迹之间来回折返，看起来像在织网。单发时通常正常。

**为什么会这样**

尾迹的采样点**来自粒子**（面包的烟、TaoV 的排气、火控的虚拟尾迹），不是来自弹体本身。一个采样点要归到「哪一发」，
只有三种身份来源：

| 身份来源 | 一级 ID | 可靠性 |
|---|---|---|
| 真实弹体实体 | `0x4000_0000 \| entityId` | 最可靠（`EntityTrailDriver` 直接喂） |
| 火控虚拟弹 proxy | `0x6000_0000 \| proxyId` | 较可靠（BVR 弹没有实体，靠 `VirtualRocketVisualsMixin` 抓 proxy） |
| 没有任何身份的流 | `0x5000_0000 +` 现铸 | **几何猜的**：按上一拍位置 + 步长预测，横向误差 < 3 格（`EmitterTracker.LATERAL_TOLERANCE`）才算同一条流，沉默 40 tick（`TIMEOUT_TICKS`）作废 |

于是问题就出在第三种上：

- 预测偏了、或者这条流沉默超过超时 → 铸一个**新 id** → 同一发弹的尾迹变成**两条带子** → 视觉上就是**虚线的一节**；
- 两条同类弹的无主流靠得近 → 横向容差会**互相认领**对方的采样 → **互串 / 织网**；
- 热诱弹的情况稍微不同但一样糟：一次投放的几枚每 tick 各自只报一个点、彼此只隔一两格，没有 id 可用，
  只能按「本 tick 还没被别的干扰弹占用的、最近的一条链」分派（`ParticleTrailFeed.FLARE_LINK_RADIUS = 24`），
  投放密集时同样会互换。

**目前做到什么程度**

- `/trailrework trails` 每条带都会打出 `owner=`：`-` 表示**无主**（就是上表第三种），有主的是实体 / 火控身份。
  出问题时先看这个 —— 一堆 `owner=-` 就说明是身份没拿到，而不是连接逻辑坏了。
- `OwnerLinkTest` / `MissileLinkTest` 用无头测试锁住了「同号必连、异号必不连、跨段不许接」，
  但**测试覆盖不到「身份本身判错」**，所以实机仍会出现。
- 缓解（不是修好）：有主粒子一律只删不喂；无主流必须方向连续才并链；同号无论多远都接回原链（不新开带）。

**真要解决需要什么（还没做）**

1. 让采样**直接来自弹体 tick**：`EntityTrailDriver` 已经有这条路径，问题是"粒子里那部分"没有实体可挂；
2. 或者像音爆云那样**由服务端维护每发弹的身份 + 采样流**下发，客户端不再靠几何猜；
3. 热诱弹需要**上游模组给每条投放链一个 id**（目前一个都没有），否则永远只能靠"最近且未被占用"分派。

### 10.2 联机时别人的音爆云：不稳定，而且远近大小不对

**现象**

- 有时能看到、有时看不到：同一场里时有时无，转个视角或者拉开距离就没了；
- 看到的时候**不近大远小**：远处那团在屏幕上还是一样大，靠近了也没有明显变大（甚至觉得远处更大）。

**为什么会这样**

- **看不到**：别人的飞机在客户端往往**没有物理体**（Sable 只同步附近的体），而音爆云是挂在物理体上的。
  0.14.0 起改由服务端每 `sonic_boom.pose_ticks`（默认 2 = 10 Hz）下发「这团云的世界锚点 / 朝向 / 速度」，
  客户端按速度外推、上限 20 tick。这条链是**尽力而为**的：
  包丢了、服务端那团云被提前收掉、两端 jar 版本不一致（老服务端根本不发 `pose`）—— 客户端就只剩最后一次外推结果，
  20 tick 之后停在原地，再久就彻底没有。
- **大小不对**：一个 8 格宽的锥在 700 格外只有几个像素，所以 `sonic_boom.distance_scale` 会**按距离放大**
  （`1 + (d − distance_min) × distance_scale`，`distance_min = 96`，0.14.0 上限 `distance_scale_max = 6.0`）。
  这是**故意**破坏透视的补偿：96 格以内是真实尺寸，之外越远画得越大 —— 所以远处那团看着「还是很大」。
  它是取舍（可见 vs 真实），但确实和「近大远小」的直觉冲突，目前没有更好的解法。

**目前做到什么程度**

- `/trailrework status` 里 `cone …` 行的 **`remote=<n>`** 是客户端缓存的世界位姿条数：
  `0` = pose 包没到（服务端没发 / 版本不一致），非 0 而屏幕还是空 = 位姿或时序不对；
- `pose_ticks` 可以调到 `1`（每 tick 发，最顺，包量翻倍）；`distance_scale_max` / `distance_scale` 也可以关掉
  （设 `distance_scale = 0` 就是纯真实尺寸，代价是远处的云变成一个小点）。

**真要解决需要什么（还没做）**

1. **稳定**的位姿流：每 tick 发，或者客户端在收不到包时**冻结在最后位置**（而不是继续外推/消失），
   并且服务端在云被提前收掉时补一个 `dismiss`；
2. 距离放大改成「**屏幕尺寸下限**」（最少占 N 像素）而不是乘倍数 —— 这才是既能看见、又保留近大远小的做法；
3. 或者把远处的云降级成**屏幕空间 sprite**（远处小、近处大、有体积感），代价是几何细节全丢。

## 11. 许可证与第三方声明

本项目以 **MIT** 发布（见 [LICENSE](LICENSE)）。

它**不包含**任何第三方模组的代码或资源；尾迹与音爆云的外观是参照 Create: Flight Control、
TaoV Weapons、Create Big Cannons 等模组的**观感**重新实现的。这些模组的名称与商标归各自作者所有，
本项目与它们没有隶属关系。
