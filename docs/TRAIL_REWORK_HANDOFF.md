 trail_rework 交接说明（验收版）

本文是**交付说明**：包在哪、怎么装、怎么跑、哪些已经验收、哪些还坏着、接手时不能碰什么。
架构、数据流、每个配置项的含义在 `TRAIL_REWORK_ARCHITECTURE.md`；每一轮 bug 的成因与修法在
`docs/README-trail-rework.md`。

> ## 长期约束（0.6.0 起，每次修改连接逻辑都必须遵守）
>
> 1. **尾迹只能有一套连接方式。** 每次改连接逻辑，必须先把上一套删干净——不许新旧并存，也不许叠加成两层。
>    改完要能 `grep` 到旧函数只剩注释里的历史说明。
> 2. **改导弹尾迹的连接时不许动气动尾迹。** 两者共用的代码（`TrailStore`、`TrailRenderer`、`SmokeRenderType`）
>    只许“各走各的”或“只改导弹侧”，不许让导弹的改动影响气动尾迹的效果。
> 3. **连接只按身份。** 一个采样要么带着一级 ID 接进那条链，要么不接；**没有“就近找一条链”这种做法**。
>    一级 ID = store 的 key = 一条带子，永久。
> 4. **深度契约（0.6.5 起）：尾迹永远“测深度、不写深度”。** 烟层 `LEQUAL_DEPTH_TEST + COLOR_WRITE`，
>    闪光层 `NO_DEPTH_TEST + COLOR_WRITE`。写深度 → 四边形互相遮挡（硬边）+ 光影包拿尾迹深度和水面/云合成（反色）；
>    不测深度 → 尾迹穿过地形和 Sable 物理体。改深度相关的东西必须先重跑
>    `docs/README-trail-rework.md` §26.5 的两步验收。写掩码必须写进 `CompositeState`，
>    不能靠 `RenderSystem.depthMask()` 的调用顺序（会被渲染层的 `setupRender()` 覆盖）。
> 5. **音爆链路（0.7.0 起）：全部反射、全部客户端。** Sable 的物理体与 Create: Flight Control 的云雾都不在
>    编译期 classpath 上，只能通过 `SableSubLevels`（读物理体 + 局部坐标数学）与 `SonicBoomBridge`
>    （递 payload 给对方，0.8.0 起只用来放音效）这两个桥访问。不许把对方的 jar 塞进 `build-trail.ps1` 的
>    classpath，也不许把判定挪到服务端——本 mod 是 `dist = CLIENT`，多人服务器上不装它也必须能看见。
>    对方升级后先跑 `tools/check-sonic-contract.ps1`（12 条签名逐条打印，断了会指明是哪一条）。
> 6. **音爆的画面是我们自己的（0.8.0 起）：`SonicCone` 画锥，原版粒子一律阻断。**
>    锥用尾迹那套 `SmokeRenderType.smoke()`（测深度、不写深度，遵守第 4 条），几何在 `SonicCone.draw()`
>    一个方法里。原版粒子由 `mixin/SonicCloudParticleBlockMixin` 掐在 `spawnNativeCloudParticles` 的 HEAD
>    （不要改成掐 `addCloud`：那样连音效一起没了）。阻断只在 `sonic_boom.enabled = true` 时生效。
>    锥的锚点/朝向必须存**体局部坐标**、渲染时用 `renderPose(partialTick)`——用每 tick 的 `logicalPose()`
>    会让锥比机体慢 17 格（340 m/s）。
> 7. **音爆判定只能用「服务端快照 + 时间窗平均」（0.8.1 起）。**
>    位置来源必须是 `ClientSubLevel.getInterpolator().buffer` 里的快照（`SonicBoom.Track` 负责窗口平均，
>    默认 10 tick = 0.5 秒），**绝对不许**再拿 `logicalPose()` / 任何插值位姿做差分：它含
>    `1.0 + fraction` 的外推，一次外推就让 0.5 马赫测出 340 m/s（0.8.0 的乱响就是这么来的）。
>    单段位移 > `max(1000 m/s, 3×阈值)` 要当作传送/修正清空窗口；窗口没铺满不下结论。
>    装了飞控计算机的体，判定权归它（`SonicBoomCloudPayloadMixin` 认领 payload），我们只画锥。
>
> 现状（0.6.0）：唯一实现在 `MissileTrailLink`（一级 ID 见 `level1ForEntity` / `level1ForVisual` /
> `level1ForCountermeasure` / `EmitterTracker.identify`；二级 ID 见 `nextSegment`，判定只有 `connect()` 一处）。
> **0.17.0 起干扰弹也有身份**：一级 ID 是 `0x8000_0000 | proxyId`，在火控的生成点
> （`MissileLongRangeEffects.renderCountermeasureTrail(Entity)`，由 `mixin/CountermeasureIdentityMixin` 注入）抓到，
> 消费在 `MissileTrailLink.takeCountermeasureLevel1`，生产入口是 `CountermeasureFeed`。
> `ParticleTrailFeed` 只剩「**没有身份**时一颗样本一条 20 tick 短带子」这条兜底 + 「附近有干扰弹」位置环，
> 它已经**不再**做任何「最近链」分派（0.16.2 的 `flareChain` / `FLARE_LINK_RADIUS` 全删了）。
> 详细说明见 `docs/README-trail-rework.md` 第二十一节；深度见第二十六节；音爆见第二十七～二十九节；
> 干扰弹身份见第五十一节。
> **0.18.0 音爆调整器**：每簇参数多一个 `height`（**世界 Y** 偏移，−32…+32），和 `forward` 一样只加在
> **选锚点**那一步（`SonicBoomServer.fire` / `SonicBoom.fire` / `SonicCone.preview`），锥体几何与位姿不动；
> 出厂浓度 `DENSITY_DEFAULT` 1.0 → 2.0（滑条上限 3.0 → 6.0，旧存档里还是 1.0 的自动迁移）；
> **预览与客户端兜底的锚点从包围盒中心改成位姿位置**（`SableSubLevels.poseOrigin`），和服务端一致 ——
> 这就是「预览比实际靠前约 5 格」的根因；界面整体 0.5 倍贴屏幕右侧（`SonicAdjustScreen.UI_SCALE`）。细节见第五十三节。

---

## 1. 交付物与打包说明

### 1.1 压缩包

| 项 | 值 |
|---|---|
| 文件 | `trail_rework-handoff-0.2.2.zip`（名字带版本号；同一版本只补文档时原地更新，jar 不变） |
| 版本 | 0.2.2 **文档更新版**：jar 与首版逐字节相同（`729052de…1d722b`，90787 字节），只把「导弹尾迹断线已解决」补进文档，源码/配置未动 |
| 大小 | 约 0.33 MB（63 个文件，解压后约 1.2 MB） |
| 顶层目录 | `trail_rework_handoff/`（解压后是**一个**文件夹，不会散落） |
| 校验 | 包内 `SHA256SUMS.txt`（62 行，逐文件 sha256） |

解压后校验完整性：

```powershell
cd trail_rework_handoff
Get-Content SHA256SUMS.txt | ForEach-Object {
    $h, $rel = $_ -split '  ', 2
    $p = $rel -replace '/', '\'
    if (-not (Test-Path $p)) { "MISSING $rel" }
    elseif ((Get-FileHash $p -Algorithm SHA256).Hash.ToLower() -ne $h) { "BAD $rel" }
}
# 没有任何输出 = 全部文件完好
```

### 1.2 目录结构

```text
trail_rework_handoff/
├─ README.md                      总索引 + 30 秒上手
├─ TRAIL_REWORK_HANDOFF.md        ← 本文：验收结论 / 遗留问题 / 环境与运行
├─ TRAIL_REWORK_ARCHITECTURE.md   架构、数据流、配置项含义、已验证数值、已知坑、待办
├─ SHA256SUMS.txt                 62 个文件的校验和
├─ build-trail.ps1                编译 + 打包（参数：-Jdk -Libs -Version）
├─ backup-version.ps1             **改动前先跑**：按版本号给当前版本打快照到 dist\versions\
├─ restore-version.ps1            回滚：把某个历史快照恢复成当前工作副本
├─ run-tests.ps1                  9 个无头回归测试的驱动器（参数：-Jdk -Libs -Jar -Config）
├─ gen-default-config.ps1         由 trail_table.md 重新生成默认配置
├─ gen-all-sources.ps1            把 18 个 java 重新拼成 docs/trail_rework_all_sources.md
├─ launch-test.ps1                可选：不经过启动器直接起实例（支持 -DryRun）
├─ trail_table.md                 101 个弹种的 id→分类→粒子 对照表（分类的唯一真源）
├─ trail_rework/                  模组源码
│  └─ src/main/
│     ├─ java/com/trailrework/    18 个 .java（11 个逻辑类 + 7 个 mixin）
│     └─ resources/               neoforge.mods.toml / trail_rework.mixins.json /
│                                 trail_rework.default.json / pack.mcmeta
├─ dist/
│  ├─ trail_rework-0.2.2.jar      编好的成品（38 个条目，90787 字节）
│  └─ trail_rework.default.json   默认配置（与 resources 里那份逐字节相同）
├─ tests/                         9 个无头测试源码 + README
├─ docs/
│  ├─ README-trail-rework.md      详细变更记录（逆向结论 + 每一轮修法）
│  └─ trail_rework_all_sources.md 18 个 java 的单文件拼接（便于整体搜索）
└─ references/                    被逆向的第三方源码（13 个类，仅供阅读，勿再分发）
   ├─ README.md                   来源 jar / 版本 / 该看哪一段
   ├─ taov_weapons-0.1.1/         火箭尾迹原始实现（7 个类）
   ├─ create_flight_control/      气动尾迹采样 + ClientTrail（3 个类）
   ├─ createbigcannons/           爆炸烟云粒子（3 个类）
   └─ mianbao/                    火箭爆炸的 power 硬编码（1 个类）
```

> 包内**不含自身 zip**，也不含 `dist\versions\` 快照目录：这两样在打包方的外层工作区 `dist\` 下
> （`trail_rework-handoff-0.2.2.zip`、`versions\{0.2.0,0.2.1,0.2.2}\`，索引 `versions\INDEX.md`）。
> 接手方自己跑完 `build-trail.ps1` + `backup-version.ps1` 之后，新快照会生成在你自己的 `dist\versions\` 里。

### 1.3 版本与备份（约定）

**每次动代码之前先打快照，不要在同一个版本号上重推。**

```powershell
# 1) 改之前：给当前版本留档（版本号取自 neoforge.mods.toml）
powershell -NoProfile -ExecutionPolicy Bypass -File .\backup-version.ps1 -Note "这版做了什么"

# 2) 改完：先把版本号 +1（改 neoforge.mods.toml 和 build-trail.ps1 的 -Version 默认值）
powershell -NoProfile -ExecutionPolicy Bypass -File .\build-trail.ps1

# 3) 回滚：把某个历史版本恢复成工作副本（不会删快照）
powershell -NoProfile -ExecutionPolicy Bypass -File .\restore-version.ps1 -Version 0.2.0
```

- 快照目录：`dist\versions\<版本号>\`，里面有 `trail_rework-<版本>.jar`、`src\`（完整源码）、
  `trail_rework.default.json`、`docs\`、同版本的交接包 zip、`VERSION.txt`（版本/时间/jar 大小/sha256/备注）。
- `backup-version.ps1` **拒绝**用同一版本号覆盖一份不同的 jar —— 就是要逼着升版本号，避免「同一个包推两次」。
- 交接包也带版本号（`trail_rework-handoff-<版本>.zip`），所以历史包永远在，不会互相覆盖。
- 0.2.1 只有 jar 快照（当时没有先备份源码），记在 `dist\versions\0.2.1\VERSION.txt`，并标注为已废弃。

### 1.4 排除项（有意没打进包的东西）

| 排除 | 原因 |
|---|---|
| 原工作区里 `taov/`、`_src_*/`、`tmp_*/` 等反编译/试验目录 | 是逆向现场，只有 `references/` 里挑出的 13 个关键类与项目相关；其余是中间过程 |
| `build/`（`trail_classes/`、`handoff-tests/`、`launch/` 日志） | 编译中间产物和本机日志，`build-trail.ps1` / `run-tests.ps1` 会重新生成 |
| 工作区里的截图、崩溃日志、其它模组 jar 备份、无关脚本（`game-probe.ps1` 等） | 与尾迹项目无关的调试残留 |
| `config/trail_rework.json`（游戏里那份） | 运行时会生成；内容等于 `dist/trail_rework.default.json`，避免两份配置互相漂移 |
| `config/trail_rework_aero.json` | 方块 GUI 学到的 lifetime 覆盖表，运行时生成，删掉即回默认 |
| 完整的反编译源码树 | 只保留 13 个真正读过的类；合规上也更干净（这些代码版权属原作者） |
| 原模组的 jar 本体 | 硬约束：**不修改、不再分发**任何第三方 jar（`references/` 只是源码文本） |

> 如果接手方合规要求更严，可直接删除整个 `references/`，构建与运行完全不依赖它。

---

## 2. 环境与运行方式

### 2.1 技术栈与版本

| 项 | 版本 |
|---|---|
| 游戏 | Minecraft **1.21.1**（客户端） |
| 模组加载器 | **NeoForge**，实测 21.1.234；`neoforge.mods.toml` 声明 `[21.1.228,)` |
| Java | **JDK 21**（实测 21.0.3，只用 `javac` / `java`） |
| Mixin | 0.15.2（NeoForge 内置），`compatibilityLevel: JAVA_21`，**无 refmap** |
| 映射 | Mojang official（`remap = false`） |
| 构建方式 | 纯 PowerShell + javac，**不需要 Gradle、不需要联网** |

### 2.2 依赖

**硬依赖**：只有 NeoForge + MC 本体。

**软依赖**（被接管的对象，缺了不崩、只是没有对应效果）：

| 模组 | 实测版本 | 负责哪部分 |
|---|---|---|
| TaoV Weapons | `taov_weapons-0.1.1.jar`（配 `taov_core` / `taov_arcade`） | 火箭尾迹原生实现（profile `taov_rocket`） |
| 面包的现代战争 | `mianbaos_modernwarfare-2.6.9.jar`（配 `butter-0.1.6-ngadfix.jar`） | 导弹/火箭/破片尾迹 + 爆炸 |
| Create Big Cannons | `createbigcannons-5.11.7+mc.1.21.1.jar` | 爆炸烟云粒子的提供方（不装则爆炸不重绘） |
| create_flight_control | `...-neoforge-0.8.3-mouse-fine-aim.jar` | 气动尾迹（profile `aero`） |
| 可选 | `cbcmodernwarfare`、`Create-Big-Cannon-Autogun-Revolution` | 只影响弹种数量，不影响本模组 |

软依赖靠 `@Pseudo @Mixin(targets = "全限定类名")` 实现：目标类不存在时 mixin 跳过。

### 2.3 编译打包

```powershell
cd trail_rework_handoff
powershell -NoProfile -ExecutionPolicy Bypass -File .\build-trail.ps1 `
    -Jdk  "D:\java21\jdk-21.0.3" `
    -Libs "F:\航空学\.minecraft\libraries"
# -> dist\trail_rework-0.2.2.jar   （18 个源文件 -> 38 个条目）
```

`-Libs` 指向启动器的 `libraries`（脚本递归收集全部 `.jar`，自动排除 `natives-windows` / `sources` / `javadoc`）。
`-Jdk` / `-Libs` 不传时会依次尝试 `%JAVA_HOME%`、`D:\java21\jdk-21.0.3`、`F:\航空学\.minecraft\libraries`。

### 2.4 无头回归测试

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\run-tests.ps1 `
    -Jdk "D:\java21\jdk-21.0.3" -Libs "F:\航空学\.minecraft\libraries"
# 期望：9 个测试全 ok，末行「全部测试通过。」，退出码 0（含 OwnerLinkTest 17 条、BlastScopeTest 10 条断言）
```

不开游戏，几秒跑完，验的是几何/渐变/消融/尖端不超前/宽度不闪这些不变量（第 3 节给了期望数值）。

### 2.5 装进游戏

```powershell
Copy-Item .\dist\trail_rework-0.2.2.jar      "…\.minecraft\versions\<实例>\mods\"  -Force
Copy-Item .\dist\trail_rework.default.json   "…\.minecraft\versions\<实例>\config\trail_rework.json" -Force
```

首次启动不复制也行：模组会用 jar 内默认配置生成 `config/trail_rework.json`。
改配置存盘后 **1 秒内热加载**，不用重启。

### 2.6 打开 / 运行 / 复现

1. **打开工程**：任意 IDE 把 `trail_rework_handoff/` 当根目录打开；没有 Gradle 工程文件，
   `trail_rework/src/main/java` 就是源码根，直接看文件即可。编译只走 `build-trail.ps1`。
2. **运行游戏**：用你自己的启动器（PCL / Prism / HMCL）起 1.21.1 + NeoForge，把 2.2 里的模组和
   `dist/trail_rework-0.2.2.jar` 放进 `mods/`。
   想不开启动器直接起实例，用 `launch-test.ps1`（路径参数按自己环境改；
   `-DryRun` 只打印命令行不启动）。
3. **确认加载**：日志搜 `[trail_rework] client initialised`；游戏内 `/trailrework status`
   应显示 `profiles=5 rules=3 boundTypes>0`。
4. **复现遗留问题**：见第 4 节，每条都写了具体步骤和观察什么。

---

## 3. 已完成并验收的效果

以下 10 项均已实现并验收；「验收方式」一列是当时判定通过的依据，接手后可原样复跑。
（#10 是实机验收结论，其余各项为无头测试 + 实机观察。）

| # | 效果 | 验收方式 | 实测数值 |
|---|---|---|---|
| 1 | **尖端不再突进到发生器前方**（尖端速度平滑 + 速度识别滤波） | `AeroTipTest` 6 种场景：稳速 / 加速 / 减速 / 采样噪声 / 发生器停机 / 低速 | 超前 `2.19 b → 0.00 b`，抖动 `1.39 → 0.05`；加速/减速场景 `0.00 / 0.01 b` |
| 2 | **单段尾迹与整条尾迹的粗细/浓度循环闪回已消除** | `RampTest` / `RibbonFlashTest` / `RibbonCycleTest`：推送断流 12 tick、lifetime 在 30↔200 之间抖动、换 lifetime 20/30/200 | 渐显后单 tick 回落 `0.0000`；中段宽度单 tick 最大跳变 `0.018`；三档 lifetime 下 `0.008 / 0.023 / 0.039` |
| 3 | **渐变由「按时间」改为「按长度」**：产生处最细最浅，40 格处最粗最深，之后按设定时间消散 | `LengthGradientTest` 的 0.5 / 1.5 / 3.0 b/t 三档剖面 | 宽度 `0.08 → 0.62` 在 40 格内走完（`ramp_exponent 2.0`），之后恒定；alpha `14 → 120` |
| 4 | **消散改为「变淡 + 扩散」平滑消除** | 同上，看尾部 `距产生处 → 半宽/alpha` 剖面 | `225-240m:1.178/95` → `255-270m:1.568/46` → `285-300m:1.736/6` → `300-315m:1.736/0`（越远越宽、alpha 归零） |
| 5 | **产生时先出细烟、后段变粗变浓，丝滑进入 40 格渐变** | `LengthGradientTest.appearance()`：逐 tick 看头部半宽/alpha | tick1 `0.068/14` → tick5 `0.099/16` → tick10 `0.156/23` → tick22 `0.448/80`，无跳变 |
| 6 | **产生位置后移 4 格，起始端尖状** | `LengthGradientTest.offsetCheck / taperProfile` | 8°/tick 转弯时 `distance head..emitter = 4.000 .. 4.000`，步进抖动 `0.0000`；起始端 `0.00:0.0000 → 1.00:0.0402 → 2.00:0.0813` 后并回渐变 |
| 7 | **每发弹体的尾迹独立编号，不同号不允许相连**（并排齐射不再织网） | `OwnerLinkTest` 17 条断言（无头）+ 游戏内两发并排 | 异号点即使离得更近也不会被吞（`#3` 的点仍回到 `#3` 的链）；无主点不能并进有主链；无主点必须沿链方向前进；`/trailrework trails` 打出 `owner=<id>` |
| 8 | **同号的尾迹无论多远都相连**（同一发弹永远只有一条带，不因断流被拆成两段） | `OwnerLinkTest`：5000 格外 / 1000 tick 后 / 两者叠加 | 同号一律 `1`（连回原链）；异号在 5000 格外仍是 `0`（不相连）；只有无主链保留 10 tick 超时 |
| 9 | **超视距（>64 格）也能看到导弹爆炸** | `BlastScopeTest` 10 条断言 + 游戏内 500 格外打一发 | 面包的爆炸粒子是"每发弹 1 个、`force=true`、发给所有玩家"，单个也判为爆炸（`single_particle_blasts`）；航迹标记靠"6 tick 内有无同流后续"区分，静默后补画 |
| 10 | **导弹尾迹「断线」已消除**（同号采样点永不因距离/超时断开；0.2.1 的轨迹预测门整段回退） | **游戏内实机验收（0.2.2，用户确认）** + `OwnerLinkTest`「5000 格外 / 1000 tick 后仍相连」 | 单发导弹整段连续，无断口、无闪回；`/trailrework trails` 里 `breaks=` 不随航程增长 |

补充已验收的稳定性项（不在上表但同样回归过）：

- **断线判据**：一条带只允许在「无主链 10 tick 超时」或「换号」时断开。单发导弹上 `breaks=` 应恒为 `0`；
  出现非 0 就说明断线回来了（先查 `/trailrework trails` 的 `owner` 与 `breaks`，再查第 4 节 ①）。
- 头部后 **5 格处**的宽度在 240 tick 内最大变化 `0.00000`（含 12 tick 断流、lifetime 抖动两种场景）——这是「不闪回」的硬指标。
- 头部四边形几何：8 顶点、无 NaN、尖端 z `1.47`（期望 1.5 附近）。
- 整条尾迹不再产生任何追随粒子（`suppress_always = true`），旧粒子在 `cleanup_radius 3.5` 内被清掉。
- **0.20.5 烟团必须铺满尾迹**：采样每 tick 一次，`puff_density` 是「每采样点几组」，所以原来的烟团是
  「一节一节」的（5 格/tick 时空洞 2 格、12 格/tick 时 6 格），而且每组同时出生、同时消失 → 像幻灯片。
  现在：①每一组沿「它闭合的那一段」铺开（位置/年龄/渐变/宽度/浓度按 along 插值）；②新键
  `profiles.*.puff_step`（格/组，0 = 关）让组数跟着**段长**走（上限 8 组，拉烟器 2.0 格）；
  ③新键 `puff_fade_ticks`（默认 0，拉烟器 6）让每个团子淡入淡出、并从 60% 大小涨出来；
  ④`puffBlob` 与烟团的相机侧向量改成零分配（原来每个团子 new 三十多个 Vec3）。
  回归用例 `SmokeSmoothnessTest`：最长空洞 5 格/tick = 0、12 格/tick = 1（旧实现 2 / 6）。
- **0.20.6 烟团更小更密 + 「服务端只报位置」**：`aerodynamic.smoker` 的尺寸 0.7/3.8 → **0.45/1.5**、
  `puff_size_growth` 0.9 → 0.5、`puff_size_jitter` 0.6 → 0.35、`puff_clump` 0.55 → 0.35、
  `puff_spread` 1.0 → 0.6、`puff_step` 2.0 → **1.3**（5 格/tick 由 3 组变 4 组），`profiles.flare` 不动。
  **架构不变量（新用例 `ClientRenderOnlyTest`，第 21 个）**：尾迹与烟团全部在客户端 —— `EntityTrailDriver`
  客户端采样、`TrailStore` 客户端内存、`TrailRenderer` 每帧在 `RenderLevelStageEvent` 里现算；渲染路径
  （`TrailRenderer`/`TrailStore`/`AeroSmoker`/`TrailParticles`/`TrailShaders`/`TrailCommand`）的常量池里不许出现
  任何服务端/网络标记，服务端必须加载的类（`TrailSettings`/`Sonic*`/`Sable*`）不许出现 `net/minecraft/client`
  或 `TrailRenderer`。所以**换不换服务端 jar 对烟的外观与更新频率零影响**；服务端唯一和「在哪」有关的是
  音爆云的 spawn/pose/dismiss（位置 + 形状种子）。`/trailrework status` 第一行打印正在跑的版本（客户端命令）。
- **0.20.7 烟团密度 ×5 + 活尖端逐帧铺烟**：`puff_step` 1.3 → **0.26**（每 1/4 格一个团子，5 格/tick 一段从 4 个变
  **19** 个，`puffCount` 的单段上限 8 → 48，只防瞬移爆顶点），80 格烟带 61 → **308** 个团子；尺寸 / 形状 /
  `profiles.flare` 一个字节没动。**卡顿根因**：烟团只沿真实采样点铺，最新采样每 tick 才来一个，所以最后一段
  （最多一整 tick 行程）里没有烟、每 tick 一次性补一整排 → 20 Hz 台阶；时间淡入又让可见起点再退后 6 tick。
  **改法**：`computeLive()`（从 `renderHead` 抽出）算出当前帧的尖端（实体 `Mth.lerp(partial,…)`，方块
  `headReachVelocity × frac × tip_reach_scale`），数组多留一格当第 count+1 个采样，`renderPuffs` 每帧把
  「最新采样 → 活尖端」这一段铺满；新键 `profiles.*.puff_fade_blocks`（默认 0 = 旧行为）把**出生**淡入改成按
  「离活尖端的格数」（拉烟器 **2.0 格**），**死亡**淡出仍按 `puff_fade_ticks`（6 tick）。两参数
  `puffFade(age, life)` 保留并转发，所以没设这个键的 profile（导弹 / 火箭 / 热诱弹）逐位不变。
  回归：`SmokeSmoothnessTest` 空洞 5 / 12 格/tick 都是 **0**，烟带最远顶点 z=**304.43**（最新采样 300）。
- **0.20.8 团子改成随机不规则形状**：`puffBlob` 原来对每个团子画同一把 6 扇区扇子（内圈固定 0.58R、每顶点
  角度固定），密起来就是一片一模一样的正六边形。新键 `profiles.*.puff_shape`（0..1，默认 **0**，拉烟器 **1.0**）
  给每个团子 6 个自由度，全部由该团子自己的 `puffSeed` 决定：旋转 0..360°、横向/纵向压扁 0.88..1.22、
  内圈比例 0.48..0.68、每个顶点角度 ±21°、每个顶点半径 0.70..1.30。角度和半径是**顶点序号**的函数，
  相邻扇区共用同一个顶点值 → 轮廓永远闭合；alpha 仍是「中心 → 内圈 0.82 → 外圈 0」的软边，所以不规则的是形状、
  边缘依旧虚化；顶点数不变（48），不增加几何。`puff_shape = 0` 时全部塌回常量、与 0.20.7 逐位相同
  （热诱弹 / 导弹不受影响）。回归用例 `PuffShapeTest`（第 22 个，反射调 `puffBlob`、比排序后的半径签名）：
  shape 0 两个种子同形、shape 1 同种子同形（**不逐帧闪**）、shape 1 两个种子 36/48 个半径不同、
  外圈极差 0.574（shape 0 为 1.3e-8）、shape 0.5 = 0.298 居中。
- **0.20.9 尖端速度平滑（不再一秒一闪）**：气动发生器每客户端 tick 采样一次，位置来自 `body.logicalPose()`
  （更新节奏不跟渲染帧同步），原来的尖端是「最新采样 + 平滑速度 × frac」，所以采样/位姿一跳尖端就整体平移一次。
  现在画出来的尖端是它的**临界阻尼跟随器 + 速度前馈**（`TrailStore.smoothTip(target, feedVelocity, tau, nanos)`，
  ω = 2/τ，帧内子步进 ω·h ≤ 0.2、最多 8 步）：匀速运动零滞后（前馈 = `headReachVelocity` × 20），
  目标跳变约一个 `tip_smooth_ticks`（新根键，默认 **1.5 tick = 75 ms**，0 = 旧行为）内收敛且不过冲，
  尖端也永不落到最新采样后面（夹到采样点前方 0.05 格）。回归：10 格跳变第一帧只走 6.84、第二帧 8.65、
  30 帧后 10.0；`tau = 0` 时严格等于原始目标。
- **0.21.0 远处少画一点 + 拉烟器产生处后移 1 格**：①按距离的几何 LOD —— 新键 `profiles.*.puff_lod_start`
  （默认 192 格，0 = 关）：`lod = 1 + (d − 起) / 起` 封顶 6，团子间距 ×lod、尺寸 ×`1 + (lod−1)×0.35`
  （覆盖度不变），条带 `resample_step` 也 ×lod；192 格内 lod 严格 1，近场逐字节不变。②淡透段剔除：条带每段
  两端 alpha 都 ≤ 4 就整段不提交（团子早就有这个门），长烟带 1000 格 181.6k → 68.2k 顶点（−62%）。
  ③`aerodynamic.smoker.trail_offset_extra`（默认 0，拉烟器 1.0）加在 `trail_offset` 4 之上 → 拉烟从后 5 格起。
  旧不变量「5 格处宽度单 tick 变化」0.0005 → 0.012（尖端跟随器带进 ≤0.008，仍远小于当年 0.018 的闪烁）。
- **0.21.3 团子按绝对弧长布点（tick 级闪动的真根因）+ 密度 2/5、尺寸 ×2**：0.21.2 只修了「尖端那个点」，
  闪的是尖头**后面那一带烟团**：0.20.5 起团子按「采样段」铺（`round(段长/puff_step)` 颗，`along=(k+0.5)/n`，
  种子是段采样），于是 ①新采样一到整组重铺 ②活尖端那段每帧变长、每 0.65 格就重铺一次 ③活尖端的种子还含尖端
  世界坐标 → 每帧换一整套形状/大小。17 格/tick 时这一带正好在眼睛盯着的地方。现在站位 `k` 的弧长 =
  `(k+0.5)×puff_step`（从带子起点算，世界点由整条折线插值），种子只跟站位号有关：**云是静止的，烟从它中间长过去**。
  距离 LOD 改成「隔一颗画一颗」，留下的站位一动不动。回归：17 格/tick 下 `stations 1576/1585/1594`，
  **同一 tick 两帧、跨一个 tick 边界，已在的站位 0 颗移动或消失**。拉烟器同时改两个数：`puff_step 0.26→0.65`
  （密度正好 2/5）、`puff_size_max 1.5→3.0`（上限 ×2）；**0.21.4 按反馈把 `puff_size_min` 留在 0.45**（下限不放大，
  所以是大小团子混在一起）；`puff_density` 不动
  （没有 `puff_step` 的旧路径才用它）。`/trailrework status` 的 `trails=` 行新增 `glued=N`（贴附路径真的在跑才 ≥1）。
  详见 `docs/README-trail-rework.md` §68。
- **0.21.5 尺寸带宽跟着粗度打开（出生只有小团子）**：0.21.4 的 0.45~3.0 是「每颗出生时随机抽一次」，于是还在变粗
  的那一小段里也可能直接蹦出 3.0 的大团。新键 `profiles.*.puff_size_band`：**0**（出厂 / 热诱弹 / 导弹）= 出生就
  全带宽（老行为逐字节不变），**1**（拉烟器）= 出生只有 `puff_size_min`，可用带宽随 `parameter`（ramp_ticks 8 /
  ramp_length 40 那条现成的粗度曲线）线性打开，粗度满了才允许抽到 `puff_size_max`。实现是一行
  `puffSizeBandFactor(progress) = 1 - band + band × progress`（可单测）。`puff_size_growth` 保留，所以尾巴最大仍是
  3.0 × 1.5 = 4.5。详见 `docs/README-trail-rework.md` §69。
- **0.21.12 旧配置缺 `aerodynamic.smoker` → 界面「停用」（已修）**：配置文件只在不存在时生成一次，而 smoker 块是
  0.20.2 才加的；旧文件里没有它 → `configured=false` → `buildSmokerProfile()` 直接返回 → `aeroSmokerFeature()`
  false → 界面显示「停用」（那是「功能不存在」，和按台开关的「关」不是一回事）。现在 `TrailConfig.smokerBlock()`
  在用户配置缺这个对象时读 jar 里 `/trail_rework.default.json` 的 `aerodynamic.smoker`（缓存；日志只打一次，
  并提示这份文件比 mod 旧），功能可用且数值就是出货默认值；用户自己写 `enabled:false` 仍然尊重。
  注意旧文件里**其它**缺的键仍会退化成代码默认值（例如 `reference_alpha` 退回 118 → 滑条又不灵），要完全对齐就
  删掉 `config\trail_rework.json` 让它重新生成。`AeroScopeTest` 加 4 条断言。详见 `docs/README-trail-rework.md` §75。
- **0.21.11 尖端加深 + 小型团状烟 + 单调渐变**：长度渐变的 alpha 是 `alpha_max × (hAF + (1−hAF) × shape)`，
  `head_alpha_fraction`（尖端还剩多少 alpha，防止尖端完全透明）原来只有 0.12 → 尖端 alpha = 14/255，再乘
  `puff_alpha 0.75` 和团子抖动只剩个位数，几乎看不见。现在气动 **0.45**、拉烟器 **0.58**：尖端 54 / 70，
  10 格 76/86，20 格 92/100，≥40 格 120，0..60 格逐格单调。拉烟器新增 `puff_small_chance 0.7` / `puff_small_size 0.5`
  （每个站位 70% 概率多冒一颗小球；只在 `stride == 1`（`puff_lod_start` 192 格以内）加，近场站位 ≤ 296 → 最多
  ~207 颗 ≈ 1 万顶点，远场不加），`puff_fade_blocks` 2.0 → **1.2**（出生淡入别把尖端抹掉）。其它 profile 逐字节不变。
  详见 `docs/README-trail-rework.md` §74。
- **0.21.10 拉烟器尾迹前移 1 格（偏移允许为负）**：0.21.8 把后退量清零后，拉烟器的烟正好从发生器的点起（方块面还内缩
  0.46875 格，再叠上团子出生那 2 格淡入），看着像从方块后面冒。现在偏移支持负数 = 沿航向往前：`TrailConfig` 的
  `trail_offset` / `trail_offset_extra` 钳位改成 ±32 / ±16，`Trail.attachHead` 的 `max(0, offset)` 改成 ±32，
  mixin 与 `gluedHead` 的判断从 `offset > 0` 改成 `offset != 0`（负值同样要把握把航向转进体坐标系），
  式子 `tip = 发生器点 − 世界方向 × offset` 不变、尖端仍逐帧贴住。配置：`aerodynamic.trail_offset = 0`（普通气动），
  `aerodynamic.smoker.trail_offset_extra = **-1.0**`（拉烟器前 1 格）。`EmitterGlueTest` 加 3 条断言。
  详见 `docs/README-trail-rework.md` §73。
- **0.21.9 发生器 GUI 的 alpha 滑条 1:1 接管烟浓度**：方块存 0..255，界面按 0..100% 显示（反编译
  `AerodynamicTrailCreatorScreen`：`new NumericRow(106, alpha, %, 100/255, Setting.OPACITY, …)`，
  `Setting.OPACITY(5,0,255)`，默认 118 = 界面 46%）。我们的映射 `alphaScale = min(1, alpha / reference_alpha)`
  参考值是 118，于是 46% 以上全被钳在 1.0×（滑条那半段是死的），而 30% 已经给出 0.64× —— 这就是「拉滑条没反应」。
  改成 `reference_alpha = 255`（纯配置）：滑条 0..100% → 0..1.0× 严格线性单调；`TrailSettings.alpha()` 本来就是
  `alphaMax × shape × scale`，所以 30% = `profiles.aero.alpha_max 120` 的三成 = 36。拉烟器仍在 alpha 上再乘
  `ribbon_alpha 0.5` / `puff_alpha 0.75`（profile 设计值，不受滑条影响）。`/trailrework status` 的 `trails=` 行末尾
  多了 `alpha=0.30`：拖滑条必须跟着动。`AeroScopeTest` 加 5 条断言。详见 `docs/README-trail-rework.md` §72。
- **0.21.8 圆锥刚性 + 去掉向后偏移**：`profiles.aero.ramp_ticks` 8 → **0**。按年龄（出生 8 tick 长到满宽）时
  圆锥的轴向长度 = 8 tick × 速度（5 格/tick 是 40 格，17 格/tick 是 136 格），一减速、一停烟，同样几格处的采样早就
  过龄 → 直接满宽，圆锥从底部塌到尖处变成后端圆柱（就是"锥度变低、高线越来越短"），而停烟后位置不动、年龄一直涨，
  所以停烟时最保不住形状。改成按距离之后：0~40 格内锥形固定（20 格处半宽 0.390，40 格到满宽 0.62），与速度、时间、
  停不停都无关；停烟时 `behind` 全部冻结 → 先保持形状，`life_fade_start`（拉烟器 0.3）之后才由 `dissolve_spread`
  扩散消散。`puff_size_band` / `puff_size_growth` / `puff_spread_growth` 共用同一个 `parameter`，烟团那层一起变刚性。
  圆锥长度只有一个旋钮：`profiles.aero.ramp_length`（现在 40 格）。② `aerodynamic.trail_offset` 4 → **0**、
  `aerodynamic.smoker.trail_offset_extra` 1 → **0**（纯配置：`trailOffset = 0` 时 mixin 走 `attached = true` 分支）。
  `AeroScopeTest` 加 6 条断言。详见 `docs/README-trail-rework.md` §71。
- **0.21.6 历史晚一 tick 入队（飞控的另一半）**：飞控那条尾迹是两半配成一对的 —— `Trail.sample` append 的是
  **上一 tick** 的发射点（`this.active.append(this.previous, ...)`），`renderPose(pt)` 再把 `lastPose → logicalPose`
  插值出来当尖端。0.21.2 只抄了第二半，却把这一 tick 的点当场入历史 → 历史新端永远在尖端**前面**（最多一整 tick
  位移，340 m/s = 17 格），`renderHead` 那一段其实是**倒着画**的：段长 = 一整 tick 位移（飞得快就长、飞得慢就短），
  跨 tick 时 17 → 0 再被下一 tick 补回 → 看着就是「一段一段拼」并且「有时落在前、有时落在后」。现在用
  `TrailStore.SampleLag` 把每次采样压后一 tick 入历史（`TrailApi.pushAttached` 传 `lag = true`，其它 profile
  逐字节不变），`markStopped` / `detach` 会把押着的那一个点补上，超过 2 tick 的陈旧点直接丢。同时修了两处配套问题：
  ①`renderHead` 原来两头都传尖端的宽度因子，气动 `taper_length = 2` 时两头都是 0 → 这一段**退化、看不见**，
  带子前端只停在上一个采样上、跨 tick 一跳 17 格；现在拉烟/气动从「最新采样的宽度因子」渐变到尖端的点。
  ②所有「离发生器多少格」的渐变零点改用尖端弧长 `Live.arc`（原来用最新采样弧长，每 tick 往回跳一整格位移）。
  新用例 `HeadLagTest`（第 24 个，6 条断言）。`/trailrework status` 多一个 `lag=`（应等于 `glued=`）。
  详见 `docs/README-trail-rework.md` §70。
- **0.21.2 尖端长在发生器上（照飞控原版的做法）**：发生器每 tick 才采样一次，原来尖端是「最新采样 + 平滑速度 ×
  frac」外推出来的 —— 机体加速/转向时误差不为零，下一个采样一到又归零重算，所以高速（17 格/tick）下尖端每 tick
  被弹一次。Create: Flight Control 自己的做法是每 tick 只存点、**每帧**用 `body.renderPose(partialTick)
  .transformPosition(localEmitter)` 现算尖端（反编译 `AerodynamicTrailMesh.build` 开头三行，外面套 `extension < 64`
  的闸门）。现在照抄：`TrailApi.pushAttached` 把「物理体 + 体局部发射点 + 体局部航向 + 后退距离」存进带子，
  `TrailRenderer.gluedHead` 每帧现算尖端，0.20.9 那个弹簧在这条路径上取 tau = 0（位姿本来就连续，弹簧只会加滞后）。
  4~5 格的后退量也改成在**体坐标系**里加，机体转向时始终在正后方（原来在世界坐标里减，转向时会绕着发生器画圈）。
  退路（体没了 / 位姿取不到 / 速度门关了 / 偏移超 64 格）退回原外推路径，行为与 0.20.9 一致。
  新用例 `EmitterGlueTest`（第 23 个，12 条断言；用只实现 `renderPose(float)` / `transformPosition(Vector3dc, Vector3d)`
  的桩体跑**同一条生产路径**）。详见 `docs/README-trail-rework.md` §67。
- **0.20.4 气动两条尾迹的手感**：扩散 3 倍 → **1.5 倍**（`dissolve_spread` / `puff_dissolve_growth` 0.5，
  普通模式 1.8 → 0.5）；母线由凹（`ramp_exponent 2.0`）改**外凸 0.8**（半程半宽 0.390，直线插值 0.35）；
  扩散改成按时间 —— 新键 `ramp_ticks 8`（8 tick 在 5 格/tick 时正好是旧的 40 格）+ `renderPuffs` 里
  烟团消散的 `lifeFraction` 从「渐变参数」改成「年龄/寿命」（原来那样对 length 渐变就等于「离尖头多远」，
  所以烟团在前 40 格就涨满了）；拉烟器主烟线用新键 `ribbon_alpha 0.5` 画淡一半（烟团不受影响）。
- **0.20.2 / 0.20.3 气动「拉烟器」**：气动尾迹发生器 GUI 里多一行开关（`拉烟器: 开/关`，按发生器记 key），
  打开后这条尾迹变成拉烟。**烟本身（烟团 + 消散）逐键等于 `profiles.flare`**（密度 3/采样、绝对尺寸 0.7–3.8 格、
  散布 1.0 + 1.5 growth、jitter 0.6 / clump 0.55、3 倍扩散消散、冷灰变色），无头断言 `smoker copies every smoke key
  of the flare` = 13/13；**形状仍由 `profiles.aero` 决定**（尖头 `taper(0)=0`、40 格长度渐变、宽度 0.08→0.62、
  `fade_in` 浓度曲线、寿命 / 颜色 / 亮度全部继承），包络不变量 `smoker keeps the cone envelope (tip -> thick tail)` 绿。
- **0.13.0**：音爆云「每次形状不同」与开局 0.4 秒「残块闪烁」都进了自动不变量 ——
  「64 个种子 64 串壳半径」（种子确实起作用）、「换种子后径向台阶仍是 0.0293」（没把分层带回来）、
  「合体窗口结束时整团云 = 1 / 残块 = 0」（没有黑场、没有跳变）、「闪烁相邻 tick 变化率 0.5476」（真的在闪）。

---

## 4. 遗留问题

> **状态更新（0.14.0 之后）**：用户实机反馈 **① 仍在发生**（虚线状分段 + 同型弹之间互串织网），
> 所以 ① 重新列为**待修**；② 的「两条尾迹」仍未根治；另外新增 ④（联机音爆云可见性 / 远近缩放）。
> 本节以下的历史结论保留下来是为了说明根因与判定口径。

> **状态更新（本包文档更新）**：**导弹尾迹「断线」已实机确认解决**（见第 3 节 #10，机理记在 ① 的
> 「已改」第 2 条与 `TRAIL_REWORK_ARCHITECTURE.md` 4.6）。下面 ①②③ 里与断线相关的内容保留下来是
> 为了说明**根因与判定口径**，不是待修项；仍开着的是 ②（两条尾迹）与 ③（气动：起点闪烁 / 光影观感 /
> GUI 布局），以及 ① 的并排实机复核。

### ① 同种弹体（导弹、热诱弹）相近位置发射时，尾迹互串、走 Z 字「织网」 —— 代码已按弹体编号隔离；同源的「断线」已实机验收，并排复核待做

- **现象**：两发同类弹几乎同时同地发射后，两条尾迹在两条真实路径之间来回折返，像织网；单发时正常。
- **根因**：粒子链原来**按 profile 全局**做「最近链」归并（`link_radius = 24`，链接半径还会随链自身步长
  放大，10 tick 无更新才超时）。两发同类弹同时在飞时，一个断点被吸到「另一条」链上就会立刻折返。
- **已改**（`ParticleTrailFeed` / `EmitterIndex` / `TrailConfig`）：
  1. 每条链带**尾迹号** `owner = 0x4000_0000 | entityId`；`selectChain()` 要求 `chain.owner == 点号`，
     **异号永不相连**。
  2. 一个号最多一条链，且**同号无论多远、隔多久都相连**：带号的点跳过全部距离/超时判定，断点一律接回
     原链（`TrailStore` 在超过 `MAX_CONNECTED_DISTANCE` 时自己画断点），不再新开第二条带。
  3. 归属更强的判定：除了原有的邻近半径 `max(6, speed*4)`，新增**排气走廊**判定
     `EmitterIndex.ownerKeyBehind()`（弹体后方 `speed*3`、横向 `max(3, speed*0.6+2)`）；并排两发横向
     离得远，不会互相串。有主的粒子一律**只删不喂**。
  4. 号解析不出来的点（对方 mod 的粒子早于实体 / 脱离实体 / 弹体已移除）只能并无主链，且必须
     **沿该链自己的走向往前**（`continues()`，点积 ≥ 0.5），横向/向后一律拒绝。
  5. `/trailrework trails` 现在会打出链的号：`trail 3000…b1 missile chain owner=12 samples=…`。
     号为 `-` 表示这条链是无主的（说明上游粒子归属失败）。
- **验证**：`OwnerLinkTest` 17 条断言全 ok（含 5000 格外同号仍相连、异号仍不相连）。
  **0.2.2 实机**已确认「单发导弹不再断线」（第 3 节 #10）；**并排打两发同型弹的实机复核还没做** ——
  要看 `/trailrework trails` 是两条互不相干的 `owner=<id>` 链、没有 Z 字折返。
- **如果仍有残留**：`/trailrework debug` 打开后看日志里 `particles passing through`，如果那些尾迹粒子的
  id 不在 `particle_trails.sources` / `source_patterns` 里，说明它们根本没被接管（表现为链的 `owner=-`）。
- **0.17.0 补充（只对热诱弹）**：上面这套「几何走廊 + 尾迹号」对**干扰弹**已经不适用了 —— 干扰弹的虚拟尾迹
  以前根本没有实体身份，只能按几何猜发射器，于是会接到旁边导弹的弹道上。现在改成在火控生成点直接抓 proxy
  实体 id（`0x8000_0000` 号段），**没有身份就不再猜**（改成一颗样本一条短带子）。见
  `docs/README-trail-rework.md` 第五十一节。

### ② 发射单发导弹出现两条尾迹：一条连续 ~100 格，一条断续且等于导弹路径

- **现象**：一发导弹飞出去，除了那条连续的（约 100 格）软条带，还叠着一条**断续**的、正好落在
  导弹真实航迹上的尾迹。
- **复现**：单发导弹（面包的中距弹即可），平飞段观察；`/trailrework trails` 会同时列出两条。
- **诊断**：`/trailrework trails` 的输出里，`id` 那条是实体身份尾迹（连续），`chain` 那条是粒子链
  （断续）；`breaks=` 数值大的就是断续那条，`span=` 与导弹航程一致。
- **已改（降低概率，未根治）**：
  - 有主的粒子现在**一律只删不喂**（`TrailConfig.interceptParticle` 用邻近半径 + 排气走廊双重判定）——
    一发有实体身份的弹，它的尾迹粒子不会再另外长出第二条带。
  - 无主点必须方向连续才能并链（`continues()`），所以「断续」也不再表现为一条跟着导弹走的虚线。
  - 链与身份带同一个号，`/trailrework trails` 一眼能分清谁是谁。
- **剩下的可能（两选一，先用命令确认）**：
  1. `id` + `chain` 各一条 → 有一批尾迹粒子没被归属上（`chain owner=-`）。查那批粒子的 id 是否在
     `particle_trails.sources` / `source_patterns` 里，以及 `EmitterIndex` 的走廊是否太窄。
  2. **两条都是 `id`、entityId 不同** → 面包给一发导弹挂了第二个跟随实体（视觉/子实体），它自己也被
     规则匹配了就各画一条，其中一条因为实体时有时无而断续。这种情况需要「同路径重复实体去重」：
     同 profile、两个身份带的头部在 ~2 格内且速度几乎一致时，只保留先出现的那个（并在旧实体消失后
     让另一个接管）。这条**还没做**，是 ② 目前最可能的残留原因。
- **与①的关系**：①是同一条链被两条路径共用，②是同一条路径被两条带画 —— 归属（号）修好之后，
  ①能收敛，②如果还剩下，就按上面第 2 条处理。
- **0.2.2 说明**：断线修好之后再复现。如果那条「断续」带随断线一起消失了，说明它本来就是断线的表象；
  如果还剩一条**完整、连续**的重复带，那就是上面的第 2 种（两个 entityId），按「同路径重复实体去重」做。

### ③ 气动尾迹：发生器产生处烟雾闪烁；光影环境下视觉效果不佳；发生器 UI 布局混乱

- **现象**：
  - 发生器吐尾迹的**起点位置**会闪（烟团一亮一灭）。
  - 开光影（Iris/Oculus + 任意光影包）后气动尾迹观感差：偏亮/发光、与场景融合差。
  - 气动尾迹发生器的 GUI 里加进去的按钮**位置重叠/错位**。
- **复现**：放置气动尾迹发生器（create_flight_control 的 Aerodynamic Trail Creator）并让它工作，
  贴近观察起点；再开一个光影包对比；最后打开方块 GUI 看按钮布局。
- **当前可疑点**：
  - 闪烁：起点附近同时有「被接管前残留的旧烟粒子」和「条带头部」两套东西，
    旧粒子在 `suppression_radius 96` / `cleanup_radius 3.5` 的规则下时清时不清；
    条带头部本身 alpha 很低（`head_alpha_fraction 0.12`、`taper_length 2.0`），两者叠加就是闪烁感。
  - 光影：条带用 `RenderType.debugQuads()`（无贴图、顶点色、不参与常规半透明排序），
    光影包对这类自定义 `RenderType` 通常不做正确的前向/延迟处理。
  - UI：`AeroCreatorScreenMixin` 在 `init` 的 TAIL 里追加控件，位置是写死的偏移，没有跟随原屏幕布局。
- **建议方向**：闪烁 → 确认起点附近旧粒子的抑制是否漏项（用 `/trailrework debug` 看每 tick 匹配/推送）；
  光影 → 换成带贴图的自定义 `RenderType`（或 `entityTranslucent`）以进入光影的常规管线；
  UI → 用 `AbstractWidget#setPosition` 相对原控件定位，而不是硬编码坐标。
- **0.20.2 已修「UI 布局」这一半**：我们加的那行控件原来落在 `topPos + 128`，而飞控自己的
  「默认 / 模型」按钮在 `topPos + 133..151` —— 两行**重叠**，把它的按钮挡掉一半还抢点击。
  面板是 284×299（`AerodynamicTrailCreatorScreen` 构造器里 `imageWidth/imageHeight`），色板从 `topPos+171`
  开始，所以 `152..170` 是真正的空带：现在「−/留存/+/拉烟器」整行就放在 `topPos + 152`，谁也压不到谁。
  以后**再往这个 GUI 加东西，只能往这条空带里塞，或者把已有控件往左挪**（别再用 128 那行了）。
  闪烁 / 光影两条仍未动（见本文件第 3 节的①与 §49 的通道说明）。

### ④ 【0.14.0 之后实机反馈，仍未解决】联机时别人的音爆云：可见性不稳定 + 远近缩放不对

- **现象**（用户实机报告，2026-11）：
  1. 服务器里**看不到或时有时无**别人飞机的音爆云（自己的正常）；
  2. 看到的时候**不近大远小**：远处那团在屏幕上仍然很大，靠近也没有明显变大。
- **根因**：
  - 看不到：云挂在 Sable 物理体上，而客户端只拿得到**附近**的体。0.14.0 起服务端每 `pose_ticks`（默认 2）下发
    「世界锚点 + 朝向 + 速度」（`SonicPayload.POSE` → `SonicCone.noteWorldPose` → `worldAnchor()` 外推，上限 20 tick）。
    这条链是**尽力而为**：包丢、服务端那团云被提前收掉（`Cloud.age() > life` / 体从快照消失）、两端版本不一致，
    客户端就只剩最后一次外推结果 → 停在原地 → 再久就没有。
  - 大小：`distance_scale`（`1 + (d − distance_min) × distance_scale`，`distance_min 96`，`distance_scale_max 6.0`）
    是**故意**按距离放大的补偿（8 格的锥在 700 格外只有几个像素），所以远处看着和近处一样大 —— 这是取舍，不是笔误。
- **已做的缓解**：`pose` 包 + 速度外推（帧内带 partialTick）；`render()` 不再因为「没有物理体」整段跳过；
  `/trailrework status` 的 `cone …` 行打 `remote=<n>`（0 = pose 没到）。
- **未做（真要修的方向）**：
  1. 每 tick 位姿流；收不到包时**冻结**在最后位置而不是继续外推/消失；服务端提前收云时补一个 `dismiss`；
  2. 距离放大改成「**屏幕尺寸下限**（最少占 N 像素）」而不是乘倍数 —— 既能看见，又保住近大远小；
  3. 或者远处降级成屏幕空间 sprite（代价：没有体积感）。
- **诊断口径**：`/trailrework status` 的 `remote=` 与 `server=<bodies=… clouds=…>` 一起看 —— `remote=0` 是包没到，
  非 0 而屏幕空是位姿/时序问题。
---

## 5. 交接注意事项（改之前务必看）

1. **渐变的输入必须是「只跟这一个采样点自己有关、且永不回退」的量。**
   老实现按 `now - birthTick` 算渐变，任何一次推送断流、lifetime 抖动、GUI 取值抖动都会让同一段条带在
   「细↔粗」之间来回，这就是第 3 节的①号闪回，所以后来改成 `gradient_mode = "length"` +
   `cumulativeDistance`（距产生处的长度）。
   **0.20.4 的例外（已验收）**：新键 `profiles.*.ramp_ticks` 用**采样自己的年龄**（`ages[index]`，
   来自每个采样点冻结的 `createdAt`）当渐变输入。它安全的原因要守住：
   `u = age / ramp_ticks` 里**不能出现** `birthTick` / `lifetimeTicks` / `trail.grow()` / 任何整条带共享、
   会在运行中变化的时钟 —— 那样才会重新标定整条、回到闪回。`ramp_ticks` 只用采样自己的时间戳，
   所以一个采样点长成什么样只取决于它自己多大，永远不回退。改这一段时盯 `AeroScopeTest` 的
   「锥形包络不变（尖头 -> 后粗）」和 `LengthGradientTest` 的「5 格处宽度单 tick 变化」两条不变量。
2. **40 格、后移 4 格沿用现有单位**：全程是「格」（1 block = 1 世界单位 = 1 米），
   `ramp_length = 40`、`aerodynamic.trail_offset = 4.0` 都是格。不要混入 tick 或像素；
   测试输出里的 `m` 也是格。新增参数请沿用同一套换算，并在 `TrailSettings` 里集中。
3. **动手前先确认「这条尾迹是谁画的」**：现在是 5 条输入通道（实体驱动 / 粒子拦截 / TaoV 原生 /
   气动方块 / 链式粒子），同一个弹体可能同时命中多条。
   排查 ①② 前先 `/trailrework trails` 看 `id` 还是 `chain`、`breaks` 多少 —— 确认形态与实例归属，
   再改代码；否则很容易「修好一条、多出另一条」。这两条很可能同源（实例共享 / 重复生成）。
4. **同号 = 同一条尾迹，永不断开**：带号的采样点不做任何距离/超时判定（这是需求，不是疏漏）。
   要「远处重新起一条」就得换号；改回按距离断开会让同一发弹被拆成多条带。
   **注意**：0.2.1 试过在连接时再加一道「速度+方向」的预测门（见 `TRAIL_REWORK_ARCHITECTURE.md` 4.6），
   实测造成严重断线和长度渐变闪回，已整体回退 —— 不要把「按预测位置丢弃采样点」再加回来。
5. **超视距爆炸依赖 `explosion.single_particle_blasts`**：它把「单个带 `power_hints` 的爆炸粒子」
   当成爆炸、并用 6 tick 静默判定区分航迹标记。若看到航迹上冒烟云，把它设为 `false`（爆炸会退回
   只在 64 格内可见）；若远处的爆炸仍看不到，先确认 `/trailrework status` 里 `remote=` 有没有增长
   （`remote` = 因单粒子判定画出来的远距离爆炸数）。
6. **音爆效果调整器是「原版铁锭 + `custom_data`」，不要改成注册真物品。**
   这个 mod 是纯客户端的，玩家在**没装这个 mod 的服务器**上玩。往客户端物品注册表里加一个新 id，
   从创造栏拖出来或任何一次物品栏同步都会让服务端遇到「未知注册 id」——物品消失是轻的，掉线是重的。
   调整器 = `minecraft:iron_ingot[custom_data={trail_rework_adjuster:1}]`：服务端当普通铁锭存着，
   客户端靠 `custom_data` 认它（改名/附魔都去不掉记号）。创造栏那一格是 `BuildCreativeModeTabContentsEvent`
   在客户端界面里塞的，纯本地行为。要换图标/名字只改 `SonicAdjuster.create()`。
   同理：**别给这个模组加任何需要服务端认识的内容**（物品、方块、配方、数据包），除非同时明确服务器也装。
7. **音爆云是「一层一层锥壳 + 逐顶点噪声」，不要退回整圈同一个 alpha。**
   0.8.7/0.8.8 的流动是 `sin(2π(waves·t - speed·time))`，因为它只依赖 t，而**一整圈取同一个 t**，
   所以每圈的 alpha 是常数 —— 等值线就是同心正圆，看上去在一片一片往外扩（0.8.9 明确禁掉这种形态）。
   现在的做法：`SonicCone.draw()` 逐顶点算 alpha（`cloudNoise` → `noiseGain`），同一圈 24 个点各不相同，
   且每层壳的 `r_frac` 不同 → 层间相关系数只有 0.011，壳与壳的边界互相穿插。
   **任何新的「流动」都必须满足三条**：①不是 t 的单一函数；②同圈不同值；③层间不同图案。
   `flow_waves` 已废弃（保留旧配置不报错，但不再读取）。
8. **音爆云的出现/消失是「静止噪声 + 移动阈值」扫出来的，不要改回整段淡入淡出。**
   0.9.0 删掉了 `lifeFade`：整段线性淡出是所有顶点乘同一个系数，看起来是「整体变透明」，
   而需求是「一块一块不规则地长出来 / 散掉」。现在的链路是
   `coverage()`（成型度 0→1→0）→ `reveal(mask, level, band)`（每顶点可见性）→ `maskNoise()`（空间图案）。
   三条必须保持：①`maskNoise` **不能带时间**（带时间的话 2 秒的成长会被流动冲成「一道波扫过锥面」）；
   ②出现和消失用不同的 salt（消失不能是出现的倒放）；③`level = 0` 必须一个顶点都看不见、
   `level = 1` 必须全都看得见（阈值映射的两端要留出 `band` 的余量，见 `SonicCone.reveal`）。
   另外两条是 0.9.1 补的边界：驳回时**记下当时的成型度**（`Cone.dismissLevel`），散场从它往下走，
   不能假设「驳回时是整团」（否则长到一半就掉速的云会先跳满再散）；
   「还没长满就被驳回」要继续用 salt 0（`dissolveFromFull()` 判断），换图案会在那一帧闪一下。
   寿命是 10~15 秒随机（`lifetime_min/max_ticks`）+ 超音速时 `keepAlive` 续命；掉到滞回带以下由
   `SonicBoom` 调 `dismiss` 立刻开始散；同一个体的云还活着时不再叠第二圈（`aliveFor` 拦在 `fire` 前）。
9. **音爆云的「硬边」不是深度问题，别再往深度上找。**
   它和气动尾迹**共用同一个批次、同一个 `RenderType`**（`TrailRenderer` 里先画尾迹、再 `SonicCone.render`，
   同一个 `consumer`；`SmokeRenderType` = `TRANSLUCENT` + `NO_CULL` + `LEQUAL_DEPTH_TEST` + 只写颜色），
   所以它本来就不写深度、被地形/实体/Sable 体挡住的行为和尾迹完全一致。**把深度关掉会变成穿地形**，不要做。
   硬边的成因是 alpha 过渡的两处台阶：①锥口圆边（`density_mouth = 0.30` 的浓度被几何切断）→ `rim_fade`；
   ②侧向轮廓（羽化层数 / 宽度不够）→ `feather_layers` + `feather_spread`。判据看
   `cumulativeOpacity()`：从 q=0 扫到 1.45，最大单步落差现在是 0.155，0.9.1 时是 0.396。
10. **音爆参数「随蓝图走」有两条腿，别只修一条。**
   sable-photomancy 存/放蓝图时物理体 UUID 全是新的，所以：
   ①`SableBlueprintAdapter` 用官方事件 API（`SableBlueprintEvent` + `SableBlueprintEventRegistry`，
   反射 + 动态代理）把参数写进蓝图 NBT（命名空间 `trail_rework:sonic`），放置时用 `session.mapSubLevel`
   换算新 UUID 再写回 `SonicProfiles`。这条腿只在**执行保存/放置的那一侧**跑（会话里是 `ServerLevel`），
   单人 / 局域网主机 / 服务端装了本 mod 时才生效。
   ②`SonicCluster.designKey()` 结构指纹（体数 + 质心相对位置 + 包围盒尺寸，圆整 0.1、绕 Y 四向取最小）
   作为纯客户端兜底：UUID 变了但形状没变就命中。改这一块时注意：指纹里**不能**出现 UUID / 位置 / 朝向
   以外的易变量，否则蓝图放出来就不认了；旋转归一化在 `SonicCluster.designKey` 的 switch 里，
   加镜像支持要同时改 sx/sz 的符号。
   两条腿的开关分别是「装没装那个 API」和 `sonic_boom.design_profiles`。
11. **0.11.0 起这个 mod 是双端的，别再把「只有客户端」当成前提。**
   `@Mod(TrailRework.MOD_ID)` 不带 `dist`，构造器里只做双端共用的事（`TrailConfig` / `SonicNetwork` /
   `SonicBoomServer` 的 tick 监听 / `SableBlueprintAdapter`）；凡是碰 `Minecraft`、`GuiGraphics`、
   `RenderType`、`ShaderInstance` 的东西**必须**留在 `TrailRework.ClientOnly` 里，靠
   `FMLEnvironment.dist == Dist.CLIENT` 进来 —— 专用服务端不能加载那个类（Java 懒加载，别在服务端路径上引用）。
   十个 mixin 全在 `trail_rework.mixins.json` 的 `"client"` 数组里。
   音爆云现在是**服务端权威**：`SonicBoomServer` 用真实 `logicalPose` 测速并触发，发 `spawn/keep/dismiss`
   给同维度所有玩家；客户端收到 `status(authoritative=1)` 后关掉自己的判定（只留位姿采样给渲染用）。
   加新的同步消息就加到 `SonicPayload` 的 action 表里，别新开通道（`SonicNetwork.VERSION` 要 +1）。
   **0.14.0：远端没有物理体时，云靠 pose 包的世界位姿画。** Sable 只同步附近的物理体，所以别人的飞机在几百格外 odies.get(uuid) 是 null —— 这也是 ender() 里那条 odies.isEmpty() 早退必须删掉的原因。服务端每 pose_ticks（默认 2、10 Hz）发 nchor / forward / vx,vy,vz（速度是**格/tick**，来自 Track 的时间窗平均），客户端 SonicCone.noteWorldPose 缓存 + worldAnchor() 按速度外推（上限 pose_ticks × 10，帧内还加 partialTick）。改这里时盯三条不变量：「位姿包被缓存」「两 tick 后外推 34 格」「云散完后位姿缓存清空」；现场排查先看 /trailrework status 里 cone … 行的 emote=（0 = pose 包没到，非 0 而屏幕空 = 位姿不对）。
   **0.11.1 的教训：服务端权威只能「加一层」，不能「换掉一层」。** 客户端收到 `status(authoritative=1)`
   之后仍然照常测速，只是要等 `sonic_boom.fallback_ticks`（默认 10 tick = 0.5 秒）并且这个体头上还没有云时
   才自己补一团（`SonicBoom.tick` 里 `authoritative && now - track.aboveSince < fallback` 那一段）。
   永远不要再写成「服务端说了算 → 客户端整段 return」：服务端任何一个环节不成立，玩家看到的就是「云没了」，
   而且一句日志都没有。判定用的公式一律放 `SonicRules`（纯 Java，双端共用），服务端不准引用 `SonicBoom` /
   `SonicCone` 这种带 `Minecraft` / `RenderType` 的类。服务端测速/抑制一律用**位姿位置**
   （`body.x()/y()/z()` = `logicalPose().position()`），不要用 `boundingBox()` 的中心。
   **0.12.0 起音爆云是「一次性」的**：寿命 3~5 秒（`lifetime_min_ticks/max_ticks = 60/100`），超音速**不续命**
   （`keepAlive` 与 `keep` 分支已删）；自然到寿散 `shrink_ticks`（20 tick），掉速驳回散 `dismiss_ticks`（10 tick = 0.5 秒）。
   同一趟超音速只看到一次云、掉速再破音速才会第二次 —— 这是需求，不是 bug。
   锥体外观：14 层体积壳 + `jitterShell` 半径抖动 + 8 层羽化（0.35 / 2.0）；「还分不分层」看自动不变量
   「径向累计不透明度单步」（现在 0.0293，超过 0.04 就是又变洋葱了）。`forward_offset` 出厂 0（固定 4 格前移已删）。
   蓝图：服务端表按**簇键**存，保存回调只有源 UUID → 必须走 `SonicBoomServer.profileForBody(uuid, snapshot)`；
   放置时要写「每个落地 UUID + 落地后簇键」两份。`/trailrework status` 的 `bp=` 是这条链的开关。
   **0.13.0 起每团云还带一个形状种子**（`Cone.seed`），它决定三件事：`jitterShell` 的抖动相位、`maskNoise` 的整张图案、
   以及 `timelineScale` 的长出/散场/驳回 ±15%。服务端在 `spawn` 里多带一个 `seed` 字段（同一场空战里所有人看到的一致），
   客户端没收到（老服务端 / 本地判定 / 兜底补云）就本地抽一个。**种子 0 = 出厂固定形状**：预览锥、
   老测试、以及 `shape_variety = 0` 全走这条 —— 「seed 0 逐位等于 0.12.0」这条性质不要动，否则一堆不变量和预览都会跳。
   开局「残块闪烁」是一个独立渲染阶段（`flicker_ticks` = 8 = 0.4 秒，必须远小于 `grow_ticks`）：
   `SonicCone.fragment(...)` 是**纯函数**（同一 (index, seed, progress, tick) 永远同一结果），给出每块残块的
   方位弧 / 轴向区间 / 掩码级别 / 散布 / 亮度；渲染用 `Piece` 描述「画锥的哪一段」，整团云和残块共用 `paint(...)` ——
   所以残块是整团锥的真实子集，合成时不会跳形。`blink` 的随机源必须是 **tick 索引**（20 Hz），
   改成逐帧随机在 240 fps 下就只剩一片灰。盯两条不变量：「64 个种子 64 串壳半径」和
   「合体窗口结束时整团云 = 1 且残块 = 0」（后者破了就是黑场或跳变）。
    **0.13.1 起残块按波次出场**（1 块 / 2 块 / 3 块）：waveCount / waveOf / waveStart / waveCenter 四个纯函数决定「第几波、什么时候、哪一边」，waveStart 的最后一波固定在第 44%（licker_ticks = 12 时是 5.3 tick），ssemblyLevel 的起点因此从 45% 推到 66% —— 三波走完才开始合成。改这一段时盯三条不变量：「30% 时 3 块」「50% 时 6 块」「合体 66% 前看不见整团」；把窗口调回 8 tick 会让三波只剩 90 ms 间隔，眼睛又会读成一整下。
    **0.13.2：残块必须「锚在锥尖、沿轴向外长」，不要再用横向位移。** ragment.ringLo ≈ 0（只有 0…6% 的错开）、ingHi 随这一块自己的 local 从约 20% 锥长伸到 55%~100%；licker_spread 出厂 0（0.55 会读成「从外沿往里收」，那是被否掉的观感）。整团云的淡入用 Piece.tipFirst + SonicCone.tipBias(...) 也做成锥尖优先，偏置乘了 (1 - level) 所以整团完成后严格归零 —— 改这里时盯三条不变量：「残块都锚在锥尖（≤6%）」「残块轴向结束时 0.6854」「tip bias 完成后 0」。
12. 其它工程约定：
   - **不要改任何第三方 jar**（原始 `taov_weapons-0.1.1.jar` 的 SHA256 必须保持
     `4751DAD27ACCB30C0A41E0B77EDA93906B9E27F77A8A072DFF18DC36EE2D8EC6`）。
   - 三个 `.ps1` 必须存成 **UTF-8 带 BOM**，否则 `powershell.exe -File` 会把中文读成乱码。
   - `docs/trail_rework_all_sources.md` 是生成物，改完源码要重新拼。
   - 改 `trail_table.md` 后要跑 `gen-default-config.ps1` 再 `build-trail.ps1`（默认配置是打进 jar 的）。
   - **气动发生器的身份只能用 `TrailConfig.aeroKey(uuid, blockPos)`（0.20.2）**：飞控把这个方块的菜单开到
     客户端时**没有带方块坐标**（`AerodynamicTrailCreatorMenu` 的网络构造器直接传 `blockEntity = null`，
     客户端只有 10 个 int 的 `ContainerData`），而物理体上的方块也不在主世界 `ClientLevel` 里。
     要拿真正的方块实体只有一条路：`ClientSubLevel.getPlot().getLoadedChunks()` →
     `LevelChunk.getBlockEntities()`（飞控自己的 `sampleCreators` 就是这么捞的；`AeroSmoker` 照抄这条，
     反射调用，Sable 仍是软依赖）。key 必须用 `TrailConfig.aeroKey()` 算，和 `AerodynamicTrailFxMixin`
     采样侧**逐位相同**（无头用例 `smoker key matches the takeover formula` 钉着）。
     「留存时间」那行至今还是按玩家附近的方块坐标猜的（`AeroCreatorScreenMixin` 里的 `blockKey`），
     飞机飞走后就不生效 —— 要修就照 `AeroSmoker` 的做法换成 key。

---

## 6. 验收清单（接手方自检）

- [ ] 压缩包能解压，顶层只有一个 `trail_rework_handoff/` 目录
- [ ] `SHA256SUMS.txt` 逐文件校验无 `MISSING` / `BAD`
- [ ] `build-trail.ps1` 在只给 `-Jdk` / `-Libs` 的情况下跑通，产出 `dist/trail_rework-0.2.2.jar`（38 条目，90787 字节）
- [ ] `run-tests.ps1` 9 个测试全 `ok`，末行「全部测试通过。」，退出码 0（含 `OwnerLinkTest` 17 条、`BlastScopeTest` 10 条断言）
- [ ] 装进游戏后日志有 `[trail_rework] client initialised`，`/trailrework status` 显示 `profiles=5 rules=3 boundTypes>0`
- [ ] 打一发导弹看到一条干净弧线（第 3 节 #1/#6 的效果）
- [ ] 单发导弹全程飞完（含一次断流/短暂脱离视野）：整条带连续、没有断口，`/trailrework trails` 的 `breaks=` 保持 0（第 3 节 #10）
- [ ] 并排打两发同型弹：`/trailrework trails` 里两条链互不相干、没有 Z 字折返（第 3 节 #7）
- [ ] 500 格外打一发（或让导弹在远处命中）：能看到爆炸烟云；`/trailrework status` 的 `remote=` 增长（第 3 节 #9）
- [ ] `/trailrework trails` 的 `chain` 行能看到 `owner=<id>`（`-` 表示无主，见第 4 节 ① 的排查）
- [ ] 能按第 4 节的步骤复现 / 确认 ②③ 的现状
- [ ] 创造栏「飞控学」那一栏里有「音爆效果调整器」（铁锭图标）；右键物理体簇能打开页面，勾上预览能看到锥
- [ ] 调完大小/前移后飞一次超音速：锥按新参数出现；`/trailrework status` 有 `sonic profiles=` 与 `adjuster=` 两行
- [ ] 调整器的「锥尖朝向」按钮连点五次：东→西→南→北→东 绕回来，右键反向也绕（0.8.6 修的循环 bug）
- [ ] 音爆锥：锥尖最浓、锥口/圆面边缘最淡并有柔和晕边；`feather_layers = 1` 时回到老的单层硬边观感
- [ ] 音爆锥会「流」：锥尖的浓淡团块持续往底面方向走（`flow_enabled / flow_speed` = 2.5 锥长/秒 / `flow_noise_scale` / `flow_amount` / `flow_wobble`），**看不出任何一圈一圈同心的环带**
- [ ] 音爆锥内部是**实心雾**、不是空壳：穿过锥心看进去明显比贴锥面看更浓（`volume_shells = 6`），`/trailrework status` 的 `flow=` 行带 `vol=6x0.50 noise=2.6 wob=0.10`
- [ ] 把 `volume_shells` 改成 1 再跑一次：锥退回 0.8.8 的空壳观感（内外一样浓），说明体积填充确实只由这一个键控制
- [ ] 破音速的一瞬间**不会整团云凭空出现**：2 秒内一块一块不规则地长满（`grow_ticks = 40`），
      出生那一 tick 什么都看不到（`/trailrework status` 的 `cov=0.00`）
- [ ] 云会挂 **10~15 秒**（不是 0.8.x 的 4 秒），`/trailrework status` 的 `life=200..300t` 与 `cov=` 能看到它在长/在保持/在散
- [ ] 云还在的时候把速度压到音速以下：云在 **3 秒内一块一块不规则地散完**（不是整团变透明，也不是整体淡出）
- [ ] 同一次超音速里只有**一圈**云：不会因为 10~15 秒的寿命而叠出两圈（`cones=` 始终 ≤ 1 每体）
- [ ] 流动的深浅变化很克制（`flow_amount = 0.12`）：能看出雾在动，但不会一块亮一块暗地跳
- [ ] 音爆云**超视距可见**：在 400~700 格外破音速，能看到一团（明显比真实尺寸大，`distance_scale` 放大）；`/trailrework status` 里 `maxDistance` 那一套不再卡 256 格
- [ ] 调整器页面上多了一栏「浓度 ×1.00」：拖到 ×0.25 明显变淡、拖到 ×3.00 明显变浓，预览立刻跟着变
- [ ] 「浓度」调完关页面再右键同一簇：数值还在（落盘到 `config/trail_rework_sonic_profiles.json` 的 `profiles`）
- [ ] 把它存成 sable 蓝图再放出来：新放出来的机体**仍然是调好的那套音爆参数**（`designs` 那段命中）；
- [ ] `/trailrework status` 里有 `mode=server` 和 `server=<bodies=… booms=… clouds=… sable=…>`：`probe` 回执每 20 tick 到一次（0.11.1）
- [ ] 服务端那台也换 0.11.1 后：`server=` 的 `bodies` 大于 0、超音速时 `booms` 会涨；客户端 `mode=` 外面还能看到 `fallback_ticks` 兜底（把服务端 mod 临时去掉，云最多晚 0.5 秒，不会消失）
      日志里如果出现 `blueprint placed: restored sonic profile on N body(ies)`，说明官方事件那条腿也通了
