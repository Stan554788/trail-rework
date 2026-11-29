# Trail Rework — 尾迹重做（附属模组）

把 **TaoV Weapons 火箭弹那套"面向摄像机的柔化条带尾迹"** 抽出来，做成一个**不修改任何原模组 jar** 的客户端附属模组，
并把面包的现代战争（含 `butter` 内置的 `mianbao-performance`）的导弹/火箭/热诱弹尾迹、`create_flight_control` 的
气动尾迹、以及这些弹种的爆炸，全部换成这套渲染。

- 模组文件：`dist/trail_rework-0.2.2.jar` → 装到 `mods/`
- 配置：`config/trail_rework.json`（**热加载**，保存即生效）
- 游戏内自检：`/trailrework status`、`/trailrework trails`、`/trailrework blast <power>`、`/trailrework debug`

## 一、TaoV 原生是怎么做的（这次逐行读完了）

| 元素 | 实现 | 关键点 |
|---|---|---|
| 火箭尾迹 | `RocketTrailClientService.begin/append(projectileId, nozzle)`：**每 tick 一个采样点，按弹体 id 归属** | 无贴图、无粒子；二次贝塞尔式的顶点 alpha 梯度伪造体积 |
| 采样缝合 | `Trail.append` 里 `keepHeadAttached(position)`：新点**永远替换队尾点**（喷口位置），不再新增 | 头部不会落后一 tick 堆积 |
| 排气火焰 | `RocketExhaustRenderer`：`RenderType.lightning()` 顶点色光柱 | 火箭=收窄四棱柱双层焰；陶式=4 片旋转十字 |
| 火箭额外粒子 | `rocketSpec()` 用 `withFlightParticles(空)` → **火箭完全没有额外尾迹粒子**（导弹才有喷口排气） | 这就是"一条干净连续弧线"的根本原因 |
| 爆炸 | 不是 TaoV 做的 | `kind: cbc_shell` → CBC `ShellExplosion`：**一个** `ShellExplosionCloudParticleData(blockSize)` + 冲击波 |

CBC 那"很多朵不同大小的爆炸云"是怎么来的：`ShellExplosionCloudParticle` 在 5 tick 内用
`ShellExplosionSmokeParticleData(160..240, scale = blockSize*2)` 撒 **20 个** 不同大小、不同速度的烟团，
偏移 `±blockSize*0.35`，另外再撒 12~18 条拖尾子粒子。所以"很多朵云"是**一个高 power 云粒子 + 一堆不同大小的烟团**，
不是"很多个云粒子"。

## 二、本模组做了什么

**接管方式（全部 mixin / 事件，零 jar 修改）**

| 目标 | 手段 |
|---|---|
| TaoV 火箭尾迹 | `@Pseudo @Mixin` 拦 `RocketTrailClientService.begin/append/detach` → 改由本模组绘制，**同样按弹体 id 归属** |
| 面包导弹尾迹 | 尾迹粒子统一在 `LevelRenderer.addParticle`（8 参 + 9 参两个重载）拦下 → 转成条带采样点 |
| 粒子 id 漏网 | `particle_trails.source_patterns` 用通配符覆盖所有颜色变体（`newtrailsmokered` 等 17 个 id 以前全漏） |
| 弹体归属 | `EmitterIndex`（每 tick 建索引）+ `TrailStore.identityCovers()`：**弹体已有一条带时，它的粒子只删除、绝不再喂第二条带** |
| 爆炸 | 12 个爆炸粒子 id + `*explosion*` 通配 → 反射生成 CBC 火炮爆炸烟云 |
| 热诱弹 | 实体 id 归属；`countermeasure_trail*` 只删除不喂链；橙黄四芒星由本模组画 |
| 气动尾迹 | `@Pseudo @Mixin` 拦 `SonicBoomClientEffects.sampleAerodynamicTrail`，保留最小速度/色号/粗细，长度改时间制 |

## 三、条带渲染的关键实现

1. **逐采样点共享朝向**：每个采样点用自己的平滑切线算一次 `side`，相邻两片复用 → 不会扭折
2. **等距重采样**：每段再细分成长度一致（`resample_step`，默认 0.6 格）的子片 → 消除"毛毛虫"一节一节
3. **副条带恒定 alpha**：原按段随机 alpha 是条带感的主要来源
4. **头部粘死在产生器上**：条带最后一段不是画到"最后一个采样点"，而是画到**产生器这一帧的真实位置**
   - 有实体：直接用实体的插值位置 `lerp(partialTick, xOld, x)` —— 和实体渲染器完全同一个坐标
   - 无实体（气动尾迹方块）：用**相位校正后**的喷口速度外推（见 3.1）
   - 产生器停下来（速度门限掉下去 / 方块停用）时头部在 2 tick 内平滑收回，不"闪一下又回来"、也不"卡在前方"
   - 位移量再乘 `tip_reach_scale = 0.98`：**永远只差一点点、永远在产生器后方或身上，不会越过**
5. **整体渐显**（仅 `gradient_mode: "time"` 的 profile 使用）：`fade_in_ticks` 作用于**整条带**，
   细→粗、浅→深；`neck_ticks` 让最靠喷口的一小段收窄。气动尾迹已改为**按长度渐变**，这两项对它是 0（见 3.3）
6. **无贴图**：`RenderType.debugQuads()` + 顶点色，零粒子实体、零贴图采样；`render_distance` 默认 16384（超视距可见）

### 3.1 气动尾迹"尖端突进到产生器前方"的根因与修法

`SonicBoomClientEffects.sampleAerodynamicTrail(key, worldEmitter, …)` 里的 `worldEmitter` 是
`subLevel.renderPose(partialTick)`，但调用点被 `gameTime == lastTrailCreatorScanTick` 限流为**每 tick 一次**——
所以每个采样点都带一个**可变相位** `p ∈ [0,1)`（取决于"哪一帧"先看到新 tick）。

旧实现只按整数 tick 记账，渲染时又把 `now - tick = partialTick` 当作"距采样的时间"，于是尖端被画在
`采样点 + v·partialTick`，比真实产生器**超前 `p·v`**（20 fps 时 `p` 可到 0.9，≈ 3 格）；下一个采样点到达时
又"啪"地收回来 —— 这就是反复出现的"突进到前方 + 闪烁"。

修法（三条，核心是"时间轴要一致"）：

| 处理 | 实现 |
|---|---|
| 采样时间带相位 | `TrailStore.push(..., float phase)` 记录 `headTick + headPhase`；渲染端 `lateness = now - (tick + phase)`，采样的那一帧恰好 `lateness = 0` → 尖端精确落在产生器上 |
| 速度相位校正 + 低通 | 两次采样的间隔是 `1 + p - p_prev` tick，用它求导；再一阶低通 `v ← v + (v_raw - v)·tip_smoothing`（0.35 ≈ 2.5 tick 时间常数）。同时用**最新一次实测**的模长给外推封顶 `min(平滑值, 实测值)`，减速时立刻收敛 |
| 平滑收尾 | 若本 tick 没有新采样（门限关闭 / 方块停用）→ 2 tick 内 `smoothstep` 收回；加速时平滑值本来就小于实测值，所以只会"略短"、绝不"超前" |

速度门限也一起滤波（`aerodynamic` 段）：

| 键 | 默认 | 作用 |
|---|---|---|
| `speed_smoothing` | 0.45 | 实测速度的一阶低通系数（越大越灵敏） |
| `speed_hysteresis` | 0.85 | 低于 GUI 门限的这个比例 → 立即停（真减速） |
| `speed_release_ticks` | 4 | 落在门限~85% 带内时先保持 4 tick 再停（抑制抖动，不再一闪一闪） |
| `tip_smoothing` / `tip_reach_scale` / `tip_retract_ticks` | 0.35 / 0.98 / 2.0 | 尖端速度低通系数、外推比例、收尾时长 |

数值验收（离散发帧仿真：帧长 0.22~0.77 tick 随机、采样相位随机、基准速度 3 格/tick）：

| 场景 | 旧：尖端超前 | 新：尖端超前 | 旧：逐帧抖动 | 新：逐帧抖动 |
|---|---|---|---|---|
| 匀速 3.0 格/tick | 2.19 格 | **0.00 格** | 1.39 | **0.05** |
| 加速 1.5→4.0 | 3.27 格 | **0.00 格** | 1.74 | **0.14** |
| 减速 4.0→1.5 | 1.68 格 | **0.01 格** | 1.34 | **0.05** |
| 采样带 ±0.25 格噪声 | 2.24 格 | **0.25 格**（= 噪声本身） | 2.11 | **0.84** |
| 产生器突然停止 | 1.85 格 | **0.23 格**（2 tick 收回） | 2.29 | 1.00（收回过程，单调） |
| 低速 0.6 格/tick | 0.54 格 | 0.16 格 | 0.52 | 0.50 |

### 3.2 粗细/浓度"闪回"的根因与修法

两种"闪回"，两个不同的根因，共同点是：**整条带乘了一个会随时间/外部状态跳变的全带标量**。

| 现象 | 根因 |
|---|---|
| 单段：拉出后很快变粗 → 闪回新生态 → 再变粗（周期 ≈ 渐显时长） | `TrailStore.push()` 里的 `if (now - lastAcceptedTick > 5) birthTick = now;`：只要采样流断 5 tick（速度门限抖动、方块瞬时停用、暂停/掉帧），整条带的渐显 `grow` 就从头再来（1 → 0），而 `grow` 同时乘在**宽度和 alpha** 上 → "粗细/浓度"一起闪回 |
| 整条：约 30 格时周期性变粗/变细 | `lifetimeTicks()` 每帧都可能变：它来自 `aeroLifetimeNear()` 的**位置匹配**，而该匹配拿"方块 plot 局部坐标"去比"发射器世界坐标"，只在 GUI 被使用的那一小片区域偶然成立。飞机飞到附近时 `lifetime` 在 20 / 200 之间跳，而 `t = age / lifetime` 会让**所有采样点同时重新标定** → 整条带变粗/变细 |

修法（全部在"每条带只由自己年龄决定"这一条原则下）：

| 机制 | 实现 |
|---|---|
| 渐显只在新带开始时武装 | `if (samples.isEmpty()) armEaseIn(now, lifetime)`；删掉 `lastAcceptedTick > 5` 的重新武装 |
| 渐显**单调不可回退** | `Trail.grow(now)` 返回 `max(该带曾达到的最大值, appear(trailAge))` —— 带宽只可能变粗、不会变细，任何时钟抖动/重复采样都无法造成闪回 |
| 生命期**冻结** | 每条带开始时冻结 `frozenLifetime`；`trim()` 与 `t = age / frozenLifetime` 用同一个值，只有带完全消散（samples 空）才重新取 |
| 查找**粘性** | `aeroLifetimeFor(emitterKey, world)`：首次位置匹配后把结果记在发射器 key 上，之后不再每帧重查 |
| GUI 改动即时生效 | `cycleAeroLifetime()` 与重新加载 `trail_rework_aero.json` 时清掉粘性缓存 |

数值验收（离散发帧仿真，测"头部区域半宽"，直接反映 `grow`；只统计渐显完成之后）：

| 场景 | 修前最大跳变 | 修后 |
|---|---|---|
| 采样连续（基线） | 0.011 | 0.075–0.093，跳变 **0.018** |
| 采样流中断 12 tick | **0.483**（塌到新生态再长回来） | 0.075–0.093，跳变 **0.018** |
| 生命期在 30 / 200 之间抖动 | **0.255**（整条重新标定） | 0.075–0.093，跳变 **0.018** |
| 新带渐显 | — | 0.000→0.096，20 tick 单调，单 tick 最大回落 **0.0000** |

### 3.3 气动尾迹改为**按长度渐变**（并移除时间驱动渐变）

旧逻辑：`t = age / lifetime`（时间），再乘整条带的 `grow = appear(带龄)` 做 1 秒渐显。两个问题：
数值上依赖年龄/带龄这类"会被重置、被冻结、被重采样"的量，即使加了单调下限也总有新的边角情况。

新逻辑：**粗细/浓度只由"距产生处的长度"决定**。

| 量 | 来源 | 说明 |
|---|---|---|
| 距产生处的长度 | `Sample.cumulativeDistance` 之差 | 每加一个采样点就把**相邻采样点的欧氏距离**累加进去，单位是**方块（格）**，1 格 = 1 世界单位。它是沿条带的**弧长**（不是直线距离），转弯时也稳定，并且是绝对累计值：裁剪队首、重置都不会改变它 |
| 渐变参数 | `u = clamp(距产生处长度 / ramp_length)`，再取 `t = u^ramp_exponent` | 产生处 `u=0`；`ramp_length = 40` 格处 `u=1`；之后 `u` 被夹在 1（平滑保持，无跳变）。`ramp_exponent = 2.0` 让前段保持"细烟"（见 3.4） |
| 粗细 | `width(u) = width_start + u·(width_end − width_start)` | `0.08 → 0.62` 格半宽，40 格到顶后恒定 |
| 浓度 | `alpha = alpha_max · shape(u) · lifeFade`，`shape(u)=u^1.25`（`alpha_curve: fade_in`），并在 `u=0` 处保留 `head_alpha_fraction = 0.12` 的底值 | 产生处 14/255，40 格处 120/255，之后恒定；保留底值是为了**产生处仍然贴住产生器**（否则尖端全透明，视觉上会离开产生器几格） |
| 消散 | `dissolve = smoothstep(life_fade_start, 1, age / 冻结寿命)`，浓度 ×`(1−dissolve)`、宽度 ×`(1 + dissolve_spread·dissolve^0.75)` | 生命最后 35% 内边变淡边扩散（见 3.4）。寿命是**冻结值**，`age` 单调 → 不会闪回 |

旧的时间驱动逻辑移除位置：

- `TrailRenderer.renderTrail` / `renderHead`：`gradient == LENGTH` 时**不再调用** `trail.grow(now)`
  （整条带 1 秒渐显），宽度因子固定为 1，`u` 由长度算出；`neck`（按采样点年龄收窄）也在配置里置 0
  （`TrailSettings.neck()` 在 `neck_ticks <= 0` 时直接返回 1）
- 配置：`profiles.aero.fade_in_ticks = 0`、`neck_ticks = 0`、`gradient_mode = "length"`

数值验收（离散发帧仿真，按"距产生处长度"分箱）：

| 距产生处 | 0 | 8 | 16 | 24 | 32 | 38 | **40** | 44 | 60+ |
|---|---|---|---|---|---|---|---|---|---|
| 半宽（格） | 0.10 | 0.21 | 0.32 | 0.42 | 0.53 | 0.61 | **0.62** | 0.62 | 0.62 |
| 浓度（/255） | 16 | 32 | 52 | 75 | 99 | 118 | **120** | 120 | 120 |

- **与速度/时间无关**：0.5 / 1.5 / 3.0 格每 tick 三种速度下，曲线逐箱一致（差异 ≤ 0.004 来自分箱）
- **无跳变**：40 格处相邻 2 格分箱最大变化 0.027（= 0.54/20，纯线性），之后为 0
- **无闪回**：固定"距头部 5 格"处测得半宽连续 240 tick 变化 **0.00000**；
  采样流中断 12 tick、寿命在 30/200 之间逐 tick 抖动，结果同样是 **0.00000**（长度参数不受这两者影响）
- **按时间消散**：见 3.4（浓度 1.00→0，宽度 1.00→2.80×，全程平滑）

### 3.4 消散"变淡 + 扩散"与出现时的"细烟"过渡

#### (1) 末端消散：从"均匀线条被删掉"改成"烟变淡并扩散"

旧行为：宽度只由长度决定，40 格之后恒为 `0.62`，生命末段只有 alpha 在掉。于是尾端看起来是一条
**粗细不变**的线，随 `trim()` 一格一格地被"删掉"。

新行为：在生命末段（`life_fade_start` 之后）同时做两件事，都来自同一个 `dissolve` 进度：

```java
dissolve      = smoothstep(life_fade_start, 1.0, age / 冻结寿命)   // 0 .. 1
alpha        *= 1 - dissolve                                        // 变淡
halfWidth    *= 1 + dissolve_spread * dissolve^0.75                 // 扩散（指数 0.75 让云先鼓起来）
```

- 参数：`life_fade_start = 0.65`（末段 35% 开始消散，总消散时长不变，只是提前开始变淡）、
  `dissolve_spread = 1.8`（末端半宽 ×2.8 = 1.74 格）
- 消散到 `age = 寿命` 时 alpha 已经 = 0，`trim()` 那一刻把它删掉**看不见切口** ✓
- 实测（1.5 格/tick，稳态，按"距产生器长度"分箱）：

| 距产生器 | 225-240 | 240-255 | 255-270 | 270-285 | 285-300 | 300+ |
|---|---|---|---|---|---|---|
| 半宽(格) | 1.178 | 1.390 | 1.568 | 1.691 | 1.736 | （已删） |
| 浓度(/255) | 95 | 72 | 46 | 23 | 6 | 0 |

即：越靠后越宽、越淡，最后淡出，全程连续。`dissolve` 与宽度的表：
`70%:0.94/1.21× 75%:0.80/1.53× 80%:0.61/1.89× 85%:0.39/2.24× 90%:0.20/2.53× 100%:0.00/2.80×`。

#### (2) 出现过渡：先一条细烟，再"从后往前"变粗

旧行为：长度渐变是线性的，达到速度的那一瞬间尾迹虽然只有几格长，但已经按 `u` 站到了某一档粗细，
一两秒内就长成完整锥形 —— 观感是"锥形直接闪出来"。

新行为：把长度渐变**改成凸曲线**，前段保持细烟：

```java
u = clamp(距产生处长度 / ramp_length);   // 0 .. 1
t = u ^ ramp_exponent;                    // ramp_exponent = 2.0
width = lerp(width_start, width_end, t);  // 0.08 -> 0.62
alpha = alpha_max * (head_alpha_fraction + (1-head_alpha_fraction) * t^fade_exponent)
```

- 因为 `t = u²`，靠产生器的一小段 `t≈0` → 恒为 0.08 格细线；**只有落到后面（`u` 大）的那部分才变粗**，
  而每个采样点的 `u` 随时间自然增大，于是观感就是"细烟被拉出来，它的后段逐渐变粗变浓"，
  1.3 秒左右平滑长成 40 格渐变，没有任何闪现
- 实测（1.5 格/tick，tick:最大半宽/最大浓度）：

| tick | 1 | 5 | 10 | 15 | 20 | 27 |
|---|---|---|---|---|---|---|
| 新（exp=2.0） | 0.081/14 | 0.099/16 | 0.156/23 | 0.251/39 | 0.384/66 | 0.62/120 |
| 旧（exp=1.0） | 0.100/16 | 0.181/27 | 0.282/45 | 0.384/66 | 0.485/88 | 0.62/120 |

前 5 tick 只有 0.08~0.10 格（细烟），之后加速变粗，且每一 tick 的增量是**单调递增**的（无跳变）。

参数取舍：`ramp_exponent = 2.0` 是在"细烟够长"与"1.3 秒内成形"之间的折中；想更"慢热"可调到 2.5，
想更接近原来的线性可调到 1.0~1.3。40 格处仍然是精确的 0.62 / 120（端点不变），之后恒定，
再往后才进入 (1) 的消散段 —— 两段互不重叠，不会叠加出异常。

### 3.5 产生位置后移 4 格 + 起始端尖状

#### (1) 后移 4 格（`SonicAerodynamicTrailMixin` + `TrailConfig`）

- 位置：`SonicAerodynamicTrailMixin.trailrework$takeOverAerodynamicTrail()`，在推采样点之前：
  ```java
  Vec3 heading = TrailConfig.aeroTravelDirection(key);   // 单位向量，由 aeroFastEnough 里的每 tick 位移算出
  world = world.subtract(heading.scale(aero.trailOffset));   // trailOffset = 4.0
  ```
- 单位换算：`worldEmitter` 是 `Vector3d`，与本模组的 `Vec3` 都是**世界单位**，1 世界单位 = 1 方块 = **1 格**，
  所以"4 格"就是 `4.0`，`aerodynamic.trail_offset = 4.0` 直接生效，没有额外换算系数。
- 方向取"上一 tick → 这一 tick 的位移"（`aeroFastEnough` 里本来就在算 `dx,dy,dz`），是**实际运动方向**，
  转弯时会跟着转，所以后移是"沿尾迹自身延伸方向"而不是固定世界轴。
- 贴合关系：头部外推逻辑（3.1）不变，所以尖端仍然**无滞后、无超前**地贴住产生点——只是产生点整体后移了 4 格。
  也就是说：**4 格间隙是这次改动本身的预期结果**，而不是贴合失效；`aerodynamic.trail_offset = 0` 可随时恢复原样。
- 刚出现的第一 tick 拿不到方向，**跳过这一次采样**（否则会画出一段从产生器到后移点的"回勾"），
  反正那一 tick 只有 1 个采样点、宽度还是 0，本就看不见。
- 实测（8°/tick 的转弯上连续 200 tick）：头部到产生器的距离恒为 **4.000 格**（4.000..4.000），
  沿航向的分量抖动 **0.0000** → 无折叠、无抖动。

#### (2) 起始端尖状（`TrailSettings.taper()` + `TrailRenderer`）

做法：给长度渐变的**起始段**加一个独立的收尖系数，而不是改 `width_start`：

```java
// TrailSettings
taper(behind) = smoothstep(0, taper_length, behind)     // 0 在产生点，taper_length 格之后为 1

// TrailRenderer.renderTrail (length 分支)
widthFactors[i] = dissolveWiden(life) * taper(behind);
// renderHead：尖端的 behind = 0 -> taper = 0 -> 宽度 0，真的收成一个点
```

- 参数：`profiles.aero.taper_length = 2.0`（2 格内从 0 收到满宽）。取值理由：2 格 ≈ 1.3 tick 的航程，
  比采样间距（1.5 格）略长，保证任何速度下都至少有 1~2 个采样点参与收尖，不会因为采样太稀而"跳"；
  同时 2 格只占 40 格渐变的 5%，不影响既有渐变观感。
- 衔接：`taper` 在 `behind >= taper_length` 处正好等于 1.0，与原有 `width(u)` 相乘不产生台阶；
  实测（0.25 格/tick，逐 0.25 格采样）：

| 距产生点(格) | 0 | 0.25 | 0.5 | 0.75 | 1.0 | 1.5 | 2.0 | 2.5 | 3.0 | 6.0 |
|---|---|---|---|---|---|---|---|---|---|---|
| 半宽(格) | **0.0000** | 0.0034 | 0.0125 | 0.0254 | 0.0402 | 0.0681 | 0.0813 | 0.0821 | 0.0830 | 0.0922 |

  相邻 0.25 格最大台阶 0.0149（平滑 S 形），2 格后完全并入原有 40 格渐变（0.08→0.62）。
- 不影响消散：`taper` 只作用于 `behind < 2`，消散段在 200+ 格处，两者没有交集。

### 3.6 尾迹号隔离（治"齐射织网"）与超视距爆炸

**问题一：两发同类弹并排飞，两条尾迹互相串成 Z 字。**
根因在 `ParticleTrailFeed`：粒子链原来按 profile 做"全局最近链归并"，`link_radius = 24`，链接半径还会随
链自身步长放大、10 tick 无更新才超时。两发同型弹同时在飞时，一个断点被吸到"另一条"链上就立刻折返。

修法（按弹体编号隔离）：

| 规则 | 实现 |
|---|---|
| 每条链带**尾迹号** `owner = 0x4000_0000 \| entityId` | `Chain.owner`，与身份带、TaoV 尾迹同一套号 |
| **异号永不相连** | `selectChain()`：`chain.owner != owner → continue`（距离再近也不收） |
| **归属判得更准** | 邻近半径 `max(6, speed*4)` + 新增排气走廊 `ownerKeyBehind()`（后方 `speed*3`、横向 `max(3, speed*0.6+2)`） |
| **同号无论多远都相连** | `owner != 0` 时完全跳过距离/超时判定：一个号只有一条链，断点一律接回去（`TrailStore` 自己画断点） |
| 无主点（号解析不出来） | 只能并无主链，且必须沿该链自身走向往前（点积 ≥ 0.5）；无主链仍保留 10 tick 超时 |

诊断：`/trailrework trails` 现在打出 `chain owner=12` / `chain owner=-`。
回归测试：`tests/OwnerLinkTest.java`（17 条断言，含"5000 格外同号仍相连""异号 5000 格外仍不相连"）。

> **0.2.1 的尝试已回退**：曾加过一道"速度+方向"的预测门（预测位置/转向上限/速度窗口，并把最大连段距离收到
> 12 格）。实测结果是严重断线 + 长度渐变闪回 —— 因为断点会重置 `cumulativeDistance`，渐变从头开始。
> 现已整体回退到 0.2.0 的行为；那道门本身的成本只有 ~7 ns/次，问题不在性能，而在它打断了采样连续性。

**问题二：导弹爆炸超视距（> 64 格）完全看不到。**

两个事实决定了这件事：

1. 原版 `ClientboundExplodePacket` 只发给 64 格内的玩家 —— 所以远处的 `Explosion` 钩子**根本不会触发**。
2. 面包的爆炸粒子是 `ExplosionParticles.send(...)` 里把 `force=true` 传给
   `ServerLevel.sendParticles(player, ...)`，并且它对**服务器上每个玩家**都发一遍 —— 也就是**无论多远都会到客户端**。
   但它每发弹的爆炸只发 **1 个**粒子（`Rocket_explodeProcedure` 等）。
   CBC/TaoV 走的是另一条路：`ClientboundCBCExplodePacket` 发给 512 格内（`distSqr < 263000`）的玩家，
   客户端自行构造 `ShellExplosion` → `addParticle(..., true, ...)`，所以 Taov 的爆炸超视距可见。

而我们的 `ExplosionFx` 原来要求"一个 tick 内至少 3 个爆炸粒子"才算爆炸（`min_burst_particles = 3`），
用来挡掉"某些导弹沿航迹每 tick 发 1 个 explosion 粒子"的拖尾标记 —— 于是超视距的那**唯一 1 个**粒子被丢掉，
表现就是"远处什么都没有"。

修法：**单粒子判定 + 等 6 tick 确认**。

- `explosion.single_particle_blasts = true`（新配置项）：带 `power_hints` 的单个爆炸粒子也算爆炸。
- `ExplosionFx` 把它放进"待定流"（96 格内视为同一条流）：**6 tick 内没有后续同流粒子**才判定为爆炸并生成烟云；
  有后续就说明那是航迹标记，吞掉。最后一个标记之后自然静默，于是"命中点"总会被画出来。
- 尺寸仍用 `power_hints`：`explosionsmall = 14` → 半径 28 格。

回归测试：`tests/BlastScopeTest.java`（10 条断言：单粒子+提示=爆炸、单粒子无提示=标记、≥3 粒子=爆炸、
流合并半径 96 格）。

---

### 3.7 热诱弹（flare）：颜色偏暗 / 太细 / 四芒星偏小

0.2.2 调的全是**配置**，没有改渲染代码：

| 项 | 旧值 | 新值 | 效果 |
|---|---|---|---|
| `profiles.flare.width_start` | 1.7 | **2.6** | 条带整体变粗 |
| `profiles.flare.width_end` | 1.0 | **2.0** | 尾段也保持粗，不再收成细线 |
| `profiles.flare.alpha_max` | 215 | **240** | 更实、不再发灰 |
| `profiles.flare.color_start_rgb` | 150,150,155 | **215,215,222** | 去掉灰暗的深色起点 |
| `profiles.flare.color_stops` | 150 / 205 / 255 | **215 / 240 / 255** | 整条更亮，末端仍纯白 |
| `profiles.flare.puff_*` | 2.4 / 0.7–2.8 / 0.6 | **3.0 / 1.0–3.4 / 0.75** | 烟团更大更密 |
| `flare_glow.size` | 1.0 | **1.45** | 四芒星整体放大 |
| `flare_glow.spike_length` | 3.2 | **4.2** | 星芒半长 3.2 → 6.1 格 |
| `flare_glow.spike_thickness` | 0.42 | **0.55** | 芒更粗，远处也看得见 |
| `flare_glow.alpha` | 210 | **240** | 更亮 |
| `flare_glow.color_rgb` | 255,186,64 | **255,200,90** | 偏亮的暖黄，不再偏橙红 |
| `flare_glow.distance_scale(_max)` | 0.03 / 2.5 | **0.045 / 3.0** | 远处放大更多 |

这些都是热加载项：改 `config/trail_rework.json` 存盘即生效，不用重启、不用重编。

---

### 3.8 「断线」问题的结论（实机验收通过）

0.2.1 那道「速度 + 方向」的轨迹预测门造成严重断线和长度渐变闪回，已经整段回退（0.2.2 的代码就是回退后的
0.2.0 连接语义）。**实机跑完单发导弹全程，断线消失**，因此这条问题结案：

| 项 | 状态 |
|---|---|
| 源码 / 配置 | 与 0.2.2 首版**逐字节相同**（18 个 java、默认配置 34883 字节） |
| jar | 不变：38 个条目、90787 字节（本包只是文档更新，jar 原样复用） |
| 本次改动 | 只在文档里补记结论：第 3 节新增 #10、第 4 节 ① 状态更新、`TRAIL_REWORK_ARCHITECTURE.md` 4.6 复验结论，并顺手修掉 `README.md` 里 3 处历史乱码 |

**断线的判定口径**（接手后照这个标准验收）：

- 带号的采样点**跳过全部距离/超时判定**，一个号只有一条链 —— 这是需求，不是疏漏；
- `MAX_CONNECTED_DISTANCE = 96` 只对**无主链**（`owner == 0`）生效，别把它降到十几格：0.2.1 就是这么断的；
- 单发导弹上 `/trailrework trails` 的 `breaks=` 应**恒为 0**；出现非 0 就是断线回来，先看 `owner` 是不是 `-`。

---

## 四、配置速查（`config/trail_rework.json`）

| profile | 用途 | 半宽 | 寿命 | 颜色 | 说明 |
|---|---|---|---|---|---|
| `missile` | 面包导弹 | `0.6 → 4.5` | 200t (10s) | **纯白** | 渐扩锥形，`fade_out` |
| `rocket` | 火箭弹/炸弹/迫击炮 | `0.55 → 4.2` | 200t (10s) | **纯白** | 同上 |
| `taov_rocket` | TaoV 自己的火箭 | `0.11 → 1.26` | 100t (5s) | 104→68 灰 | **= TaoV 原版数值** |
| `flare` | 热诱弹 | `2.6 → 2.0` | 150t (7.5s) | 亮灰→白（3 色标） | 粗、亮、四芒星放大（0.2.2） |
| `aero` | 气动尾迹 | `0.08 → 0.62` | 200t (10s) | **纯白** | 颜色/粗细/最小速度跟随方块 GUI；**粗细/浓度按"距产生处长度"**（40 格到顶，之后恒定） |

常用键：

```jsonc
"width_start" / "width_end"   // 半宽：t=0 是最新（靠喷口），t=1 是最老；上限已放到 64
"lifetime_ticks"              // 20 = 1 秒
"fade_in_ticks"               // 整条带渐显（仅 gradient_mode=time；气动 = 0，已停用）
"neck_ticks"                  // 喷口处收窄段长度（气动 = 0，由长度渐变代替）
"gradient_mode"               // "time"(默认) 按年龄 | "length" 按"距产生处长度"（气动）
"ramp_length"                 // length 模式：多少格到最大粗细/浓度（气动 = 40 格）
"head_alpha_fraction"         // length 模式：产生处保留的浓度底值（气动 = 0.12）
"ramp_exponent"               // length 模式：长度渐变的曲率（气动 = 2.0，前段保持细烟）
"life_fade_start"             // length 模式：生命到多少比例开始按时间消散（气动 = 0.65）
"dissolve_spread"             // length 模式：消散时宽度扩散到多少倍（气动 = 1.8，即 2.8×）
"taper_length"                // length 模式：产生端起收成尖状的过渡长度（气动 = 2 格）
// aerodynamic.trail_offset   // 气动：产生点沿航向后移多少格（默认 4.0，0 = 贴住产生器）
"alpha_curve"                 // "fade_out"(默认) | "fade_in" | "rise_fall"（气动 = fade_in：浅→深）
"alpha_max"                   // 0-255
"color_start_rgb"/"color_end_rgb"   // 两色标（默认用缓动过渡）
"color_stops"                 // 多色标：[{at, rgb}]，更精细的平滑渐变
"resample_step"               // 等距重采样步长，0 = 关闭
"render_distance"             // 16384 ≈ 不做距离裁剪
"min_speed"                   // 低于此速度(格/tick)不采样

// 尖端（气动等无实体产生器）
"tip_smoothing"               // 尖端速度一阶低通系数，0.35
"tip_reach_scale"             // 外推比例，0.98（< 1 保证永不超过产生器）
"tip_retract_ticks"           // 产生器停止后收回时长，2 tick

// 粒子归属
"particle_trails.source_patterns"   // 尾迹粒子 id 通配（默认 *trailsmoke* / *rocketmissiletrail* / ...）
"cleanup_radius"                    // 喷口后方这个半径内的残留粒子一律隐藏（默认 3.5）
"suppress_particles"                // 无条件删除的粒子 id

// 爆炸
"explosion.min_power"               // 视觉威力**下限**（不再是过滤阈值）：面包火箭写死 power 3 也照样有大爆炸
"explosion.min_visual_radius"       // 任何爆炸的视觉半径下限（默认 18 格）
"explosion.blast_spread"            // 视觉半径 = power * blast_spread（2.0 = 原版伤害半径）
"explosion.core_scale"              // 单朵 CBC 火球 power = 视觉半径 * core_scale（默认 0.22）
"explosion.clouds_base"/"cloud_spacing"/"clouds_max"   // 火球朵数 = base + 半径/spacing（上限 max）
"explosion.power_hints"             // 按粒子 id 指定威力：超视距时爆炸包不发送，只能靠粒子判定大小
"explosion.min_burst_particles"     // 一次爆炸至少这么多粒子才算爆炸（尾迹里的单颗爆炸粒子不会被当成爆炸）
```

接管开关：`taov_rocket_trail.enabled` / `aerodynamic.enabled` / `explosion.enabled` / `particle_trails.enabled`
置 `false` 即把该部分完全交还原模组。

游戏内自检：`/trailrework status` 会打印 `aero speed last=… m/s smoothing=… hysteresis=… release=…t`，
即门限当前看到的**滤波后速度**，可直接对照方块 GUI 里设的最小速度。

## 五、复现构建

```powershell
# 生成内置默认配置（读 trail_table.md 的实体/粒子清单）
powershell -ExecutionPolicy Bypass -File gen-default-config.ps1
# 编译并打包到 dist/
powershell -ExecutionPolicy Bypass -File build-trail.ps1
```

源码：`trail_rework/src/main/java/com/trailrework/`

| 文件 | 职责 |
|---|---|
| `TrailRenderer` | 条带几何：逐点朝向、等距重采样、**头部粘死产生器**、整体渐显 |
| `TrailStore` | 采样点队列、漂移、裁剪、**身份条带 / 活体头部 / 尾流判定** |
| `TrailSettings` | 单 profile 的所有可调项与曲线（`appear` / `neck` / `alpha` / `color`） |
| `TrailConfig` | 配置解析、热加载、粒子路由与抑制、爆炸尺寸 |
| `ParticleTrailFeed` | 粒子 → 条带（按 profile 分链，身份条带覆盖时不再建链） |
| `ExplosionFx` | 反射生成 CBC 爆炸粒子；一次爆炸 = 多朵不同大小的云 + 大量烟团 |
| `EmitterIndex` | 每 tick 的弹体位置/速度索引，用于粒子归属 |
| `mixin/*` | TaoV 尾迹 / 气动尾迹 / 粒子拦截三处注入 |
| `TrailCommand` | `/trailrework status|trails|blast|debug` |

## 六、已知边界

- 旧粒子清理只看**喷口后方**（尾流方向），喷口本身和弹体前方的火焰/muzzle flash 不会被吃掉
- 超视距时服务端的 `ClientboundExplodePacket` 只发给 64 格内的玩家，此时爆炸大小只能由
  `explosion.power_hints` 推断（可按 id 调）
- 极近的两枚导弹若尾迹粒子间距 < `link_radius`，会被链成同一条带（有实体时不会，因为走身份条带）
- 只做客户端视觉，服务端零改动；爆炸**伤害/破坏**仍由原模组决定，仅替换特效
- `taov_weapons` 原 jar **未被修改**（哈希校验一致）
## 七、版本与回退记录

| 版本 | 状态 | 说明 |
|---|---|---|
| `0.2.2` | **当前安装** | 一条连续的条带；`dist\trail_rework-0.2.2.jar`，90787 字节，sha256 `729052de6ad291bcaceeb5b78fc3003776fb8a09ccb9dce9dbae91a0221d722b` |
| `0.2.3` – `0.3.1` | 已回退 | 逐轮机理与实测见 `dist\versions\0.3.1\docs\README-trail-rework.md` 的 3.9 – 3.17 节 |

2026-11-17 回退原因：实机里 0.3.1 的导弹尾迹是断断续续的，而 0.2.2 是连续的一条。回退动作：

- 源码 / 默认配置 / 文档：`restore-version.ps1 -Version 0.2.2`（快照 `dist\versions\0.2.2`）
- `mods\`：删掉 `trail_rework-0.3.1.jar`，换回 `trail_rework-0.2.2.jar`（逐字节取自快照，没有重新编译，哈希一致）
- 运行配置：`config\trail_rework.json` 换成 0.2.2 默认（34883 字节）；回退前的配置留在 `trail_rework.json.bak-pre-rollback-0.3.1`

### 0.2.2 与 0.3.1 的行为差异（下次改动前先读）

| 机制 | 0.2.2 | 0.3.1 |
|---|---|---|
| 粒子 → 链 | 只有 `!owned && !identityCovers` 才喂 | 同判据，另加 `particle_trails.enabled` 开关和 `SourceAction`（`FEED` / `HIDE`） |
| 同 tick 多站 | 一个 tick 可以塞多个站点（`ChainMergeTest` 实测 4 个） | 每 tick 折叠成一个站点 |
| 一股弹两股烟 | 两条链并存 | `mergeDuplicateChains()` 保留稠密那条 |
| 侧向续链 | 严格（只认前方锥） | 2.5 格内允许侧向续链 |
| 渲染 pass | 不去重 | 跳 shadow pass + 1.5 ms 同帧去重 |

无头测试：15 个用例里 4 个（`ChainStreamMergeTest` / `ParticlePolicyTest` / `RibbonSmoothTest` / `SingleTrailTest`）用到 0.2.2 不存在的 API，编译不过；其余 11 个里 9 个通过。`ChainMergeTest`（要求同 tick 折叠）和 `OwnerLinkTest` 的 `unowned, right next to it`（要求放宽续链）是 0.3.x 才成立的不变量，在 0.2.2 上失败属预期，不是坏味道。

## 八、0.4.0：一枚导弹只画一条尾迹（回退 0.2.2 后重做）

第七节那条“回退到 0.2.2”是 2026-11-17 的状态记录。当前安装的是 **0.4.0**：以 0.2.2 为基线，只修“两条尾迹叠在一起”这一件事，没有再把每 tick 折叠、粒子策略开关这些 0.3.x 的机制带回来。

### 8.1 结论：两条尾迹是两个生产者各画了一条

0.2.2 实机的 `/trailrework status` 原文（聊天栏会写进 `latest.log`，我是从日志里读到的）：

```
takeover  taov=true  aero=true  explosion=true
trails=4  samples=633  nearestTrail=652.7m
emitters matched=0 pushed=0
```

**打了两发导弹 → `trails=4`**：一枚弹有两条链，每条 ~158 个采样点，两条都够稠密，所以看起来是“两条一样的条带叠在一起”，不是实线 + 虚线。

两条链的来源：

| 生产者 | 采样位置 | 每 tick |
|---|---|---|
| `virtual_trail`（火控的虚拟尾迹，无实体导弹只有它） | 弹头位置 `position - velocity * 0.25` | 1 个 |
| `particle_trails`（面包导弹自己喷的尾迹粒子） | 弹体尾部 | 1 个 |

两者都进 `ParticleTrailFeed`，因此**同一枚弹同一 tick 被喂了两个点**。而 0.2.2 的 `selectChain()` 对没有实体归属的点（`owner=0`，实机 `matched=0` 说明全是这种）要求：**新点必须在前方**（`continues()`，方向点积 ≥ 0.5）才允许续链。尾后那一股每一步都是“向后”，于是每一步都被拒 → 另建一条链 → 第二条条带。这也解释了为什么它一直跟着第一条走却始终不合并。

### 8.2 修法：三处，全部“只隐藏、不删除”

1. **同 tick 去重（主修）** — 新增 `ParticleTrailFeed.feedVirtual()`，火控的采样带 `virtual` 标记。每 tick 收点后，凡是同一 tick、且 6 格内已有虚拟采样的普通尾迹粒子，直接丢弃（`virtual_trail.dedupe_radius`）。一枚弹每 tick 只剩一个站点，从一开始就建不出第二条链。
   - 只比同一 tick：快弹不会丢掉下一个站点；
   - 只有虚拟采样能吞掉粒子：齐射的两枚弹互不影响；
   - `/status` 的 `feedDeduped=` 就是丢掉的点数。
2. **近距离续链放宽（辅修）** — `selectChain()`：2.5 格内不再要求“必须在前方”。同 tick 去重漏掉时（比如失步一 tick），尾后那股也能接回同一条链。
3. **隐藏重复条带（安全网）** — `TrailStore.hideDuplicateRibbons()`：同 profile、两条头相距 ≤ 2.5 格、且稀疏那条 60% 的采样落在对方线上 → 把稀疏那条标 `shadowed`，**渲染时跳过，样本全留**。0.2.5–0.3.1 是“删除”，结果被删的那股继续喷、继续建新链，条带就断成一段一段；`0.4.0` 只翻一个渲染开关，胜负一旦反转会立刻自己换回来。`flare` 在 `exempt_profiles` 里，干扰弹群不会被吞。

### 8.3 新增配置（`config/trail_rework.json`）

| 键 | 默认 | 含义 |
|---|---|---|
| `virtual_trail.dedupe_radius` | `6.0` | 火控已经报过这枚弹时，这个半径内的自家尾迹粒子丢弃；`0` = 关闭去重 |
| `one_ribbon.enabled` | `true` | 打开“重复条带只隐藏不删除” |
| `one_ribbon.head_radius` | `2.5` | 两条头超过这个距离就认为不是同一股排气（齐射不会被合并） |
| `one_ribbon.overlap_radius` | `2.0` | 稀疏那条的采样离对方条带多近算“同一股” |
| `one_ribbon.min_samples` | `4` | 少于这么多点的条带不做判断 |
| `one_ribbon.exempt_profiles` | `["flare"]` | 永不合并的 profile |

### 8.4 进游戏怎么确认

重启后打两发，然后：

- `/trailrework status` 多出一行 `one ribbon  hidden=N  feedDeduped=M  (dedupe_radius=6.0, head_radius=2.5)`；正常情况下 `trails` 应该等于**导弹数量**，不再翻倍；
- `/trailrework trails` 每条会带 `src=virt` 或 `src=part`（谁建的链），被隐藏的那条末尾有 `HIDDEN`；
- 仍然两条的话，把这两条的输出发我：`src=` 能直接区分“同 tick 去重没生效”和“又是第三个生产者”。

### 8.5 无头验收

```
TrailMath / Scope / ChainMerge / HeadGlue / Ramp / RibbonFlash / RibbonCycle /
OwnerLink / BlastScope / AeroTip / LengthGradient / OneRibbon / VirtualDedupe   13/13 通过
```

新增两个用例：

- `OneRibbonTest`：同一股排气（相距 0.4 格）→ `hidden=1` 且两条都还在、样本一个不少；六格并飞的齐射 → `hidden=0`；不同 profile、`flare`、点数不足 4 → 都不合并。
- `VirtualDedupeTest`：同 tick 同位置 → 只留虚拟那个；下一 tick 的点一定保留；9 格之外不丢；两个粒子之间绝不互吞；`dedupe_radius=0` 等于关闭；计数器加 1。

另有 4 个 0.3.x 专属用例（`ChainStreamMergeTest` / `ParticlePolicyTest` / `RibbonSmoothTest` / `SingleTrailTest`）用到了 0.4.0 不存在的 API，跑测试时用 `-Skip` 排除；`ChainMergeTest` 里“每 tick 折叠成一个站点”那段是 0.3.x 的机制，现在由 `-Dtrailrework.folding=true` 守着（不传就跳过）。

### 8.6 回退方式

- 回 0.2.2：`restore-version.ps1 -Version 0.2.2`，再装 `dist\trail_rework-0.2.2.jar`；
- 回 0.4.0：快照在 `dist\versions\0.4.0`；
- 回退前那份运行配置：`config\trail_rework.json.bak-pre-0.4.0`（0.2.2 默认）与 `…bak-pre-rollback-0.3.1`（0.3.1 默认）。

> 顺带记一笔：0.2.2 的默认配置里 `taov_rocket_trail` 和 `aerodynamic` 都是 `true`，0.4.0 按“只改面包导弹”的约定把它们改回 `false`；`particle_trails` 和 `virtual_trail` 必须保持 `true`，因为无实体的超视距弹只有这两条路会给它尾迹。

## 九、0.4.1：一发弹只有一个生产者（火控标记）

第八节做的是“同 tick 去重”，只能挡住同一 tick 里相距 6 格内的那一份；粒子晚一 tick 生成、或者喷口离弹头远一点，还是能漏过去建第二条链。这次按需求把规则写死：

> **火控发射的弹 → 只出火控的虚拟尾迹，面包自己不喷。**
> **面包直射（没走火控）→ 只出面包自己的尾迹粒子，火控本来也没有这条尾迹。**

### 9.1 怎么区分这两种情况

`VirtualRocketParticlesMixin` 注入的是 create-fire-control 的 `VirtualRocketParticles.trail(...)`——**只有火控那套“虚拟弹药”视觉才会调用它**，而且每 tick 每枚弹一次。所以在喂完虚拟采样之后顺手记一个标记：

```java
ParticleTrailFeed.markVirtual(position, velocity, level.getGameTime());
```

标记里存的是**弹头位置 + 速度 + tick**。之后凡是面包自己的尾迹粒子进来（`ParticleTrailFeed.enqueue`，非虚拟来源），先问一句 `virtualCovers(...)`：

- 命中 → **直接不喂**，计入 `virtBlocked`，这一 tick 这条弹不再产生任何条带样本；
- 没命中 → 照旧喂进链里。

火控那条尾迹本身是**每 tick 一个采样**，所以整条带依旧连续；被挡掉的只是“第二份”。

### 9.2 命中判据用的是“排气走廊”，不是点到点距离

面包从**尾部**喷，火控报的是**弹头**，两者差一到几格；快弹这个差更大。所以判据是把点投到尾流线上再量横向距离：

```
along  = clamp((弹头 − 采样点) · 前向单位向量, 0 .. max(6, |速度|×2))
最近点 = 弹头 − 前向 × along
命中    = |最近点 − 采样点| ≤ block_radius
```

只认 `block_ticks`（默认 3 tick）内的标记：一是火控的调用有抖动会晚一 tick，二是导弹被打掉之后 3 tick 内面包就能自己接管。

### 9.3 新增配置（`virtual_trail.*`）

| 键 | 默认 | 含义 |
|---|---|---|
| `block_particles` | `true` | 火控发射的弹，面包自己的尾迹粒子不再喂进条带（`false` = 退回第八节的同 tick 去重） |
| `block_radius` | `4.0` | 排气走廊的半宽（格）；并飞齐射横向通常 ≥5 格，不会被误吃 |
| `block_ticks` | `3` | 标记的有效 tick 数 |

`dedupe_radius`（第八节）保留为第二层保险：万一粒子比标记先到（同一 tick 内的调用顺序不确定），`flushPending` 里的同 tick 去重仍会把它合并掉。

### 9.4 怎么验证

`/trailrework status` 那一行现在长这样：

```
one ribbon  hidden=0  feedDeduped=0  virtBlocked=126  (dedupe_radius=6.0m, block=4.0m/3t, head_radius=2.5m)
```

- **火控发射**：`virtBlocked` 持续上涨、`trails` 等于导弹数；
- **面包直射**：`virtBlocked` 不动、`trails` 也等于导弹数（这条来自粒子链）。

无头用例 `VirtualMarkTest` 把两半都钉住了：

```
火控弹：尾部 3 格 / 弹头位置本身 / 晚一 tick —— 都挡住
走廊外：30 格之后 / 侧面 6 格 / 标记过期 —— 都不挡
直射：没有任何标记 —— 完全不挡
同 tick 两个来源 —— 只留一个站点
```

全套 **14/14 通过**（`TrailMath / Scope / ChainMerge / HeadGlue / Ramp / RibbonFlash / RibbonCycle / OwnerLink / BlastScope / AeroTip / LengthGradient / OneRibbon / VirtualDedupe / VirtualMark`）。

### 9.5 留档

- jar：`dist\trail_rework-0.4.1.jar`，98045 字节，sha256 `cc380ee3…469b`；快照 `dist\versions\0.4.1`
- 回退：`restore-version.ps1 -Version 0.4.0`（或 `0.2.2`）
- 装之前那份运行配置：`config\trail_rework.json.bak-pre-0.4.1`

> 注意：如果哪天想让某枚弹“两边都喷”（比如近距离实弹也要面包的烟团做体积感），把 `virtual_trail.block_particles` 设 `false` 即可，只保留同 tick 去重；改完存盘就热生效，不用重启。

## 十、0.4.2：气动尾迹发生器重新接管

0.4.0 为了“只改面包导弹”的约定，把 `aerodynamic.enabled` 关成 `false`，结果飞控学（Create: Flight Control）的**气动尾迹发生器**又回落到那个模组自己的粒子效果了。这一节把它整套拿回来。

### 10.1 关掉的只是一个开关，代码一直都在

接管点在 `SonicAerodynamicTrailMixin`：注入 `SonicBoomClientEffects.sampleAerodynamicTrail(key, position, length, thickness, r, g, b, a, minSpeedMps, densityPercent)`——这是该模组**唯一的尾迹采样入口**——取走它的颜色/粗细/最低速度，忽略它的长度（改用时间淡出），然后 `ci.cancel()` 让它自己的粒子喷雾停下来。整个方法体第一行就是：

```java
if (aero == null || !aero.enabled || position == null) { return; }   // 不取消 = 原版粒子照喷
```

所以 `enabled: false` 的后果就是“原封不动地喷它自己的粒子”。改成 `true` 即恢复，其余代码一行没动。

### 10.2 这次一并核对过的“设置功能”

| 区块 GUI 上的东西 | 我们的处理 |
|---|---|
| 颜色 RGB | `use_block_color: true` → 作为 `solidColor` 传给条带（`-1` 时用 profile 渐变） |
| 粗细 thickness | `widthScale = thickness / reference_thickness`（基准 0.2）→ 0.4 就是 **2 倍宽**，0.05 是 0.25 倍 |
| 透明度 alpha | `alphaScale = alpha / reference_alpha`（基准 118） |
| 最低速度 minSpeedMps | `aeroFastEnough()`：一阶低通（`speed_smoothing 0.45`）+ 回差（`speed_hysteresis 0.85`）+ 释放延时（`speed_release_ticks 4`），按采样点自身的相位差换算成 m/s，不是简单比阈值 |
| 长度 length | 该模组的长度滑条不再驱动任何东西，条带按时间淡出；GUI 上那一行改标“长度: 不可用” |
| 留存时间（我们加的一行） | `AeroCreatorScreenMixin` 在 GUI 里加“−/+/留存: x.xs”，存客户端（按方块坐标），10 tick 一档，默认 200 tick |
| 位置偏移 trail_offset | 沿**行进方向**把整条带往后推 4 格（1 世界单位 = 1 格） |

### 10.3 顺手补的两处

1. **`aeroFastEnough()` 空指针**：原来是 `Minecraft.getInstance().level`，无头环境下 `getInstance()` 为 `null` 会 NPE。改成先取实例再取 `level`，游戏内行为完全不变，但这条速度门现在可以被无头用例覆盖。
2. **`one_ribbon` 不再吞发生器条带**：隐藏重复条带的清扫现在**跳过所有 identity 条带**（气动尾迹、火控虚拟弹、按实体 id 的条带都是一发一条，两个就真的是两条），并且 `exempt_profiles` 默认加上 `aero` 和 `taov_rocket`，双保险。

### 10.4 无头验收：新增 `AeroScopeTest`

```
aerodynamic.enabled / profile / use_block_color / reference_thickness / reference_alpha /
trail_offset / speed_smoothing / speed_hysteresis / speed_release_ticks     全部读回原值
profiles.aero: width 0.08 -> 0.62, alpha_max 120, lifetime 200, render_distance 8192
粗细换算: 0.2 -> 1.0x   0.4 -> 2.0x   0.05 -> 0.25x
透明度换算: 118 -> 1.0x   59 -> 0.5x
速度门: 无历史时关闭 / 24 m/s 过 20 m/s 门 / 1 m/s 不过 / min_speed 0 永远通过
方向与偏移: 行进方向 +z，条带被推后 4 格
留存: 默认 200 -> +10 = 210 -> -20 = 190
```

全套 **15/15 通过**（新增 `AeroScopeTest`；`ScopeTest` 里“气动尾迹关着”这条断言随之改成“开着”，因为这是**你用的发生器**，属于明确要覆盖的范围；TaoV 火箭尾迹仍然保持 `taov_rocket_trail.enabled: false`）。

### 10.5 留档

- jar：`dist\trail_rework-0.4.2.jar`，98102 字节，sha256 `a5828059…d415`；快照 `dist\versions\0.4.2`
- 运行配置：`config\trail_rework.json`（旧的 `…bak-pre-0.4.2`）
- 回退：`restore-version.ps1 -Version 0.4.1`

> 如果哪天想让 TaoV 火箭尾迹也走我们的条带，把 `taov_rocket_trail.enabled` 改 `true` 即可——它的 profile（`taov_rocket`：0.11→1.26 宽、深灰 104/68）和驱动都还在，只是默认按“只改面包导弹”的约定关着。

## 十一、0.4.3：导弹尾迹照气动尾迹重做（浓度 / 形状 / 消散 + 团状烟）

反馈：导弹尾迹“像很多个面组成的一样”，气动尾迹却柔顺、消散自然；要求按气动尾迹的参数改（浓度、形状、消散方式），**粗细不变**，并且加**团状烟**。

### 11.1 为什么一个是“面”，一个是“烟”

两条条带用的是同一个渲染器，差别在 profile 参数：

| | 旧 missile | aero |
|---|---|---|
| 渐变方向 | `time`（整条按年龄淡出） | `length`（按离发射点的距离分级） |
| 头端密度 | 满密度（`fade_out`） | `head_alpha_fraction 0.12`（喷口处几乎透明，往后才浓） |
| 尾端消散 | 无（到寿命直接消失） | `life_fade_start 0.65` + `dissolve_spread`（先变淡、同时变宽） |
| 起点 | 齐头（宽度直接满） | `taper_length 2`（针尖收进去） |
| 实测：宽 9 格 | 硬边、整块 | 宽 1.2 格，看不出边缘 |

换句话说：**宽度 9 格的条带 + 恒定 alpha + 无消散**，看上去就是一片一片的硬边大面。同样的参数在 1.2 格宽的气动尾迹上根本看不出来。

### 11.2 新的 missile profile（粗细不变）

`profiles.missile` 直接套气动尾迹那套形状/消散，宽度保持 `0.6 → 4.5`：

| 键 | 旧值 | 新值 | 依据 |
|---|---|---|---|
| `gradient_mode` | （默认 time） | **length** | aero |
| `ramp_length` / `ramp_exponent` | 40 / 1 | **40 / 2** | aero |
| `head_alpha_fraction` | 0 | **0.12** | aero |
| `life_fade_start` | 0.75 | **0.65** | aero |
| `dissolve_spread` | 0 | **0.6** | aero 是 1.8，按宽度等比缩小（4.5/0.62 ≈ 7 倍宽，1.8 会把尾巴撑到 25 格） |
| `taper_length` | 0 | **2** | aero |
| `alpha_curve` / `fade_exponent` | fade_out / 1.1 | **fade_in / 1.25** | aero |
| `alpha_max`（浓度） | 185 | **120** | aero |
| `fade_in_ticks` / `neck_ticks` | 3 / 2 | **0 / 0** | aero（长度分级下这两个时间渐变会打架） |
| `lifetime_ticks` | 200 | **45** | 见下 |
| `width_start` / `width_end` | 0.6 / 4.5 | **0.6 / 4.5** | **粗细不变** |
| `drift_*` | 0.0015–0.008 | **0.0005–0.0015** | aero（原来的横向抖动是“面在抖”的帮凶） |

`lifetime_ticks 200 → 45` 是关键的一步：尾巴的“消散”由 `life_fade_start × lifetime` 决定，200 tick（10 s）乘 0.65 就是 130 tick，而 80 格的条带在导弹速度下只活 ~27 tick —— 永远等不到消散。改成 45 tick 后，第 29 tick 开始消散，正好落在条带尾部，看上去就是**尾巴慢慢化开**，而不是被一刀切掉。

### 11.3 团状烟：三个改动

1. **软边烟团**：新增 `puffBlob()` —— 6 个扇区、两圈顶点（芯 → 内环 82% alpha → 外环 alpha 0）。原来是一张 billboard 四边形、四角同 alpha，在导弹尺度上就是一片硬边纸片；现在是**边缘渐隐到 0 的圆团**。
2. **随年龄张开**：`puff_size_growth 1.6`、`puff_spread_growth 1.0`，用渐变参数 t（0=喷口，1=尾端）放大，所以紧贴导弹的烟是紧凑的，越往后越散成云。
3. **按条带宽度铺开**：新增 `puff_width_fraction` / `puff_size_fraction`。原来烟团只撒在中心线 ±0.7 格内，而条带宽 9 格 —— 烟团整块被条带吃掉，等于看不见。现在横向散布 = `puff_spread + puff_width_fraction × 半宽`（1.0 = 和条带一样宽），尺寸也按半宽放大（0.55），烟团就会从条带两侧鼓出来。

### 11.4 验收

无头渲染（真实 `renderTrail` 几何 + 软件光栅化，俯视看 60 tick 的弧形航迹）：

```
01-new-aero-style     stations=301  quads=3684   ← 新 profile（含烟团）
02-new-particle       stations=520  quads=8160   ← 粒子输入（更密的采样）
03-old-flat-band      stations=301  quads=1182   ← 旧：只有条带，没有烟团
04-puffs-only         quads=3684  05-length-fade-only  quads=1200
```

图：`build\visual\out\01-new-aero-style.png`（旧版对照 `03-old-flat-band.png`）。软边与消散已经由视觉复核确认：边缘没有多边形折面、尾部自然淡化；这一版再把烟团铺满条带宽度，使它们在图上和游戏里都能数得出来。

全套 **15/15 通过**。

### 11.5 留档与调参

- jar：`dist\trail_rework-0.4.3.jar`，98930 字节，sha256 `94d866cd…be8f`；快照 `dist\versions\0.4.3`
- 运行配置：`config\trail_rework.json`（旧的 `…bak-pre-0.4.3`）；**改完存盘即热生效**
- 常见微调：
  - 烟团太密/掉帧 → `puff_density`（0.7）调低，或 `puff_width_fraction` 调小；
  - 尾巴散得太快 → `dissolve_spread`（0.6）或 `life_fade_start`（0.65）；
  - 想更浓 → `alpha_max`（120）；
  - 想要更长的残留 → `lifetime_ticks`（45），注意要同步看 `life_fade_start`。

## 十二、0.4.4：烟团收小、尾巴拖长、超视距也看得见

三条反馈，逐条对应：

### 12.1 烟团太大 → 整条尾迹变粗

0.4.3 的烟团尺寸和散布都按“半宽的比例”给得太狠，算一下当时最外沿：

```
半宽 4.5，dissolve 0.6 → 尾部最宽 4.5 × 1.6 = 7.2 格
横向散布 = 1.4 × 2 + 1.0 × 7.2 = 10.0 格  → 每侧 ±5.0
烟团直径 = (1.0..2.4) × 2.6 + 0.55 × 7.2 × (0.6..1.4) = 2.6..6.2 + 2.4..5.5 ≈ 最多 11.7 格
最外沿 = 5.0 + 5.9 ≈ 10.9 格半宽（22 格宽）  ← 这才是“整条尾迹好粗”的来源
```

0.4.4 把烟团压进条带里，并削掉尾部膨胀：

| 键 | 0.4.3 | 0.4.4 |
|---|---|---|
| `puff_size_min` / `puff_size_max` | 1.0 / 2.4 | **0.7 / 1.6** |
| `puff_size_growth` | 1.6 | **0.9** |
| `puff_size_fraction` | 0.55 | **0.18** |
| `puff_width_fraction` | 1.0 | **0.55** |
| `puff_spread` / `puff_spread_growth` | 1.4 / 1.0 | **0.8 / 0.5** |
| `dissolve_spread` | 0.6 | **0.3** |

现在尾部最宽 `4.5 × 1.3 = 5.85` 格半宽，烟团最外沿约 `(0.8×1.5+0.55×5.85)/2 + 2.2 ≈ 4.5` 格 —— **烟团落在条带里面**，只在边缘鼓一点点，不再把轮廓撑大 2.4 倍。

### 12.2 消散太快

0.4.3 为了“让消散落在 80 格之内”把寿命压到 45 tick（2.25 s），代价是残留时间太短。0.4.4 把**长度上限一起放大**，让消散有地方发生：

| 键 | 0.4.3 | 0.4.4 |
|---|---|---|
| `lifetime_ticks` | 45 | **90**（4.5 s） |
| `life_fade_start` | 0.65 | **0.55** |
| `max_length` | 80 | **200** |

于是消散从第 0.55×90 ≈ 50 tick 开始，在 3 格/tick 的弹上大约是“148 格 → 200 格”这一段慢慢化开，而不是 27 格就开始掉、一会儿就没了。慢弹则按寿命走（90 tick 内飞不了 200 格，条带由寿命收尾）。

### 12.3 超视距看不见烟团

原因很直接：**烟团只有 1–3 格，几百格外只有亚像素**，条带还在（9 格宽），烟却没影了。新增按距离放大：

```
factor = clamp(1 + (距离 - puff_distance_min) × puff_distance_scale, 1 .. puff_distance_scale_max)
size  *= factor
```

| 键 | 默认（missile） | 说明 |
|---|---|---|
| `puff_distance_scale` | `0.02` | 每远 50 格多 1 倍，0 = 关闭 |
| `puff_distance_scale_max` | `6.0` | 最多放大 6 倍 |
| `puff_distance_min` | `80` | 80 格内完全不变，近处观感不动 |

例：500 格外 `1 + (500-80)×0.02 = 9.4` → 封顶 6 倍，2 格烟团变成 12 格，在 500 格处约 30 像素宽 —— 能看见了。100 格外只有 1.4 倍，基本无感，所以贴脸时不会变成大气球。

### 12.4 验收与调参

- 无头渲染：`01-new-aero-style stations=301 quads=4812`（更长条带 + 更小烟团），旧版对照 `03-old-flat-band`。
- 全套测试 **15/15 通过**。
- 手感微调（存盘热生效）：
  - 还是觉得轮廓粗 → `dissolve_spread`（0.3）↓，或 `puff_width_fraction`（0.55）↓
  - 尾巴还想更长 → `lifetime_ticks`（90）↑ 并同步 `max_length`（200）↑
  - 超视距烟团还想更明显 → `puff_distance_scale`（0.02）↑
  - 烟团密度 → `puff_density`（0.6）

留档：`dist\trail_rework-0.4.4.jar`（99229 字节，sha256 `d1c7765d…660d`），快照 `dist\versions\0.4.4`，运行配置备份 `config\trail_rework.json.bak-pre-0.4.4`。

## 十三、0.4.5：烟团挪到条带边缘并上一点灰，轮廓不再被撑大

0.4.4 把烟团整块压进条带里之后，它们**看不见了**（白烟叠在白条带上），视觉复核的原话是“融合成连续、边缘模糊的条带”。0.4.5 换了个方向：不再靠放大，而是把烟团放到**条带的边缘**，并且比条带**稍暗一点**，让轮廓变成绒边而不是粗管子。

| 键 | 0.4.4 | 0.4.5 | 作用 |
|---|---|---|---|
| `puff_width_fraction` | 0.55 | **1.15** | 散布中心推到半宽的 ~0.7 处，烟团一半在里一半在外 |
| `puff_size_min` / `puff_size_max` | 0.7 / 1.6 | **0.8 / 1.8** | 稍微大一点点，能数出来 |
| `puff_size_fraction` | 0.18 | **0.22** | 大条带处的烟团跟着略大 |
| `puff_alpha` | 0.55 | **0.7** | 单团更实，不至于一叠就糊平 |
| `puff_density` | 0.6 | **0.5** | 少而清楚，不是一片均匀的雾 |
| `puff_color_rgb`（新键） | — | **238, 238, 238** | 比 255 的条带略暗，白烟才有明暗层次 |

`puff_color_rgb` 是这一轮唯一的新代码：`-1`（默认）= 用条带颜色（气动/干扰弹不受影响），给了值就用这个色，这样烟团在白色条带上有**明暗结构**，而不是同样的白叠同样的白。

轮廓复核（无头渲染 + 视觉）：边缘是柔和绒边、没有硬边、尾部自然渐隐；整体宽度被读成“烟雾的体积感”而不是“被撑粗的管子”。最外沿估算 `≈ 条带半宽 × 1.2`（0.4.3 是 ×2.4）。

留档：`dist\trail_rework-0.4.5.jar`（99429 字节，sha256 `06e3d2d9…6ed6`），快照 `dist\versions\0.4.5`，配置备份 `config\trail_rework.json.bak-pre-0.4.5`。

> 若还是觉得烟团露不出来：把 `puff_width_fraction` 再往上（1.4）或 `puff_color_rgb` 压暗到 `[220, 220, 220]`；反过来嫌粗就回到 0.9 并把 `puff_density` 降到 0.4。这些都在运行中的 config 里，存盘即生效。

## 十四、0.4.6：烟雾寿命 10 秒 + 浓淡严格单调（不会“消散又闪回”）

### 14.1 寿命拉到 10 秒

| 键 | 0.4.5 | 0.4.6 |
|---|---|---|
| `lifetime_ticks` | 90（4.5 s） | **200（10 s）** |
| `max_length` | 200 格 | **1200 格** |
| `life_fade_start` | 0.55 | 0.55 |
| `dissolve_spread` | 0.3 | **0.2** |

`max_length` 必须一起放大，否则“寿命”是假的：条带按**弧长**裁剪，10 秒在 6 格/tick 的弹上要走 1200 格，长度上限小于这个数就会在烟还浓的时候被一刀切掉。现在长度上限（1200 格）大于寿命能走的最大距离，所以**收尾一律由寿命决定**：第 110 tick（0.55 × 200）开始变淡，第 188 tick（≈9.4 s）alpha 归零。

### 14.2 “消散又闪回”的两个来源，都堵掉了

1. **尾部膨胀**：`dissolveWiden()` 让烟在变淡的同时**变宽**（0.3 时尾部宽 1.3 倍）。宽了 + 依稀还有 alpha，看上去就是“淡了又回来”。→ `dissolve_spread` 降到 0.2（尾部只宽 1.2 倍，且 alpha 已接近 0，视觉上不再有回弹）。
2. **构造性保证**：新增 `TrailRenderer.enforceMonotoneFade()`，每帧发出条带前跑一遍——从最新采样往老采样走，**只要已经过 ramp 段（`parameter ≥ 1`），老采样的 alpha 因子一律不超过新采样的**。

```
alpha = alphaMax × shape(parameter) × factor
```

过了 ramp 之后 `shape` 恒等于 1，所以夹住 factor 就等于夹住最终 alpha：**无论曲线、漂移、寿命、缩放怎么组合，老采样都不可能比新采样更浓**。头部（`parameter < 1`）故意不夹，因为那里本来就该从 `head_alpha_fraction` 涨到满密度，否则尾巴会“从 0 开始”。

烟团的 alpha 也跟着采样 alpha 走，所以同样的保证覆盖团状烟；烟团尺寸只随**位置**（离喷口多远）变化，不随年龄反弹。

### 14.3 无头验收：新增 `MonotoneFadeTest`

```
lifetime = 200.0 ticks (10.0 s), fade start = 0.55
  ok  life fade never rises                      (400 段采样，最大回升 0)
  ok  life fade ends at zero
  ok  tail alpha steps that go up                0  ← 整条尾巴逐 tick 只降不升
  ok  tail alpha ends at zero                    alpha(10 s) = 0
  ok  no rise left in the tail                   ← 故意喂 0.90 / 0.20 / 0.85 / 0.40 / 0.10 的乱序因子，
                                                   夹完得到 0.10 0.10 0.10 0.10 0.10，一处回升都没有
  ok  the newest tail sample is untouched        最老的样本不会被抬高
  ok  the head is left alone                     头部不被夹
  ok  lifetime is 10 s
  alpha reaches zero at 188.0 ticks (9.4 s)      ← 收尾在寿命内完成，不会被长度上限切
  ok  max_length covers the whole fade
```

全套 **16/16 通过**（新增 `MonotoneFadeTest`）。

### 14.4 留档与调参

- jar：`dist\trail_rework-0.4.6.jar`，99546 字节，sha256 `cc612f6a…6ce4`；快照 `dist\versions\0.4.6`
- 运行配置：`config\trail_rework.json`（旧的 `…bak-pre-0.4.6`），改完存盘即生效
- 想更快消散 → `life_fade_start` 上调（0.55 → 0.7 表示“活到 70% 才开始淡”），或 `lifetime_ticks` 下调
- 想要更多扩散感 → `dissolve_spread` 0.2 → 0.3（注意：>0.4 时尾部变宽会重新带来“回弹”的观感）

## 十五、0.4.7：导弹尾迹改套热诱弹的设计（更细、纯白）

按“套用热诱弹的尾迹设计”重做 `profiles.missile`：形状/消散/浓度全部照 `profiles.flare`，只改三处——**更细**、**纯白**、**保持 10 s 寿命**。

### 15.1 从热诱弹搬过来的

| 键 | 热诱弹 | 新 missile |
|---|---|---|
| `gradient_mode` | time（默认，无长度分级） | **time** |
| `alpha_curve` / `fade_exponent` | fade_out / 1.15 | 同 |
| `alpha_max` | 240 | **240** |
| `neck_ticks`（喷口收细） | 2 | **2** |
| `fade_in_ticks` | 0 | 0 |
| `drift_h` / `drift_v` | 0.002–0.006 / 0.004–0.01 | 0.0015–0.004 / 0.003–0.007（按导弹速度略收） |
| `interpolation_*` | 0.8 / 8 | 同 |
| 烟团 | 密度 3、尺寸 1–3.4、散布 0.9、alpha 0.75 | **1.5 / 0.9–2.6 / 0.9 / 0.75** |

关键差别：热诱弹走的是 **time 渐变 + fade_out**，也就是**喷口最浓、沿条带一路淡下去**，靠 `neck` 把最新那一小段收细；这正是它看起来“一蓬白烟、越往后越散”的原因。之前 missile 用的是 length 分级 + fade_in（喷口透明、40 格后才浓），观感完全不同。

### 15.2 三处按你的要求改的

1. **更细**：宽度 `2.6 → 2.0`（热诱弹的半宽，约 5.2→4.0 格宽）改成 **1.9 → 1.5**（约 3.8→3.0 格宽），整体比热诱弹窄三成左右，比原来的 missile（0.6→4.5）也细得多、宽度更均匀。
2. **纯白**：热诱弹是 `215,215,222 → 255,255,255` 三段灰白渐变（有体积感但偏灰）；导弹直接**平涂 255,255,255**，没有 `color_stops` 渐变。
3. **10 s 寿命保留**：`lifetime_ticks 200`、`max_length 1200`（热诱弹是 150 / 80，但它是慢速抛射体，导弹按 10 s 走，否则又会被长度截断）。

烟团沿用 0.4.5 的设定：贴边缘（`puff_width_fraction 0.85`）、无灰色偏（tint 已去掉，跟随条带纯白）、按距离放大（`puff_distance_scale 0.02`）。

### 15.3 单调性仍然成立

`time + fade_out` 的密度是**沿条带空间单调下降**（`alpha(0)=240 → alpha(1)=0`），叠加上一版加入的 `enforceMonotoneFade()` 兜底，仍然满足“只会变淡、不会闪回”。

`MonotoneFadeTest` 相应改成**按 profile 自己的曲线**验证（不再是 length 专用假设）：

```
curve = fade_out, alpha(0)=240, alpha(1)=0
  ok  along-trail density is monotone        0 处回升
  ok  head alpha is dense
  ok  no rise left in the tail               ← 乱序因子被夹成单调
  ok  lifetime is 10 s
  ok  max_length covers the whole fade
```

全套 **16/16 通过**。

### 15.4 留档

- jar：`dist\trail_rework-0.4.7.jar`，99512 字节，sha256 `dbfc0cc0…cb5b`；快照 `dist\versions\0.4.7`
- 运行配置：`config\trail_rework.json`（旧的 `…bak-pre-0.4.7`）
- 想再细一点 → `width_start` / `width_end` 各减 0.3；想更蓬 → `puff_density` 1.5 → 2.5（注意 3 就是热诱弹的密度，几何量大约每发 6k 面）
- 想更白（不可能更白了）→ 已是 255,255,255；若觉得太亮刺眼，把 `alpha_max` 240 降到 210

## 十六、0.4.8：一层白烟 + 一层 0.4.2 那条连续细线（叠着画）

“把 0.4.2 那条顺滑不断的尾迹也叠加进来”——做成**同一个 profile 里的第二层**：`profiles.missile.core`。

### 16.1 机制：一份采样，画两遍

新增嵌套块 `core`，解析成一套独立的 `TrailSettings`。渲染时 `renderTrail` 先用主 profile 画烟团那一层，再用 `core` 的设置**从同一批采样点**再画一遍：

```java
if (override == null) {
   TrailSettings core = trail.settings().core();
   if (core != null) renderTrail(matrix, consumer, trail, camera, now, partial, core);
}
```

因为用的是**同一条 trail 的同一批样本**，两层不可能漂移、也不可能被“一弹一条尾迹”的清扫当成两发弹；宽度/颜色/淡出曲线各自独立。

### 16.2 两层的参数

| | 主层（热诱弹那套，0.4.7） | `core`（0.4.2 那条线） |
|---|---|---|
| 渐变 | `time` + `fade_out`（喷口最浓） | **`length` + `fade_in`**（40 格内渐浓，之后按寿命淡出） |
| 宽度（半宽） | 1.9 → 1.5 | **0.45 → 0.85**（细线，约为烟层的 1/3） |
| `alpha_max` | 240 | 210 |
| `fade_exponent` | 1.15 | 1.4 |
| `head_alpha_fraction` | — | 0.35（喷口处也留一点，线不会断） |
| `taper_length` | — | 2（起点收成针尖） |
| 抖动 | 0.0015–0.007 | **0（线不抖）** |
| 烟团 | 1.5 | 0 |
| 寿命 | 200 tick | 200 tick |

效果上就是：**外面一团逐渐散开的纯白烟，里面一条不会断的白线**，烟散了线还在（`length` 渐变 + `life_fade_start 0.75` 才收尾），也就是 0.4.2 那个“不断”的观感。

### 16.3 单调性仍然成立

- 主层：`fade_out` 沿条带单调下降（240 → 0）；
- `core`：`length` 渐变下 `head_alpha_fraction 0.35 → 1.0` 在前 40 格上升，之后只降；
- 每层都过一遍 `enforceMonotoneFade()`，老采样不可能比新采样更浓。

### 16.4 验收

- 无头渲染：`01-new-aero-style stations=301 quads=7096`（0.4.7 是 5912，多出来的就是 core 那层）；`03-old-flat-band` 也从 1182 → 2364，说明 core 层在**所有变体里都跟着画**。
- 全套 **16/16 通过**。

### 16.5 留档与调参

- jar：`dist\trail_rework-0.4.8.jar`，100064 字节，sha256 `21e98f18…a42f`；快照 `dist\versions\0.4.8`
- 运行配置：`config\trail_rework.json`（旧的 `…bak-pre-0.4.8`）
- 想换掉那层线或调整它：改 `profiles.missile.core.*`（`width_start/width_end` 管粗细、`alpha_max` 管亮度、`gradient_mode` 换渐变方式）；不想要就**整块删掉**（或设 `"puff_density": 0` 之外再把两层宽度设为一样即可并成一层）
## 十七、0.4.9：整条尾迹按 0.6 倍收细

所有**横向**尺寸乘以 0.6（不只是条带宽度，烟团和散布也一起收，否则烟团会比条带还宽、看起来仍然很粗）：

| 键 | 0.4.8 | 0.4.9 |
|---|---|---|
| 主层 `width_start` → `width_end`（半宽） | 1.9 → 1.5 | **1.14 → 0.9** |
| `core` `width_start` → `width_end` | 0.45 → 0.85 | **0.27 → 0.51** |
| `puff_size_min` / `puff_size_max` | 0.9 / 2.6 | **0.54 / 1.56** |
| `puff_spread` | 0.9 | **0.54** |

`puff_width_fraction` 0.85、`puff_size_fraction` 0.3 这两个是**比例**，不用改：半宽缩到 0.6 后它们自动跟着缩。热诱弹自己的 `puff_spread 0.9` 没动。

无头渲染的横向偏差（spine-dev）随之从 mean 1.205 / max 7.004 降到 **0.729 / 4.233**，正好是 0.6 倍左右，说明收缩是按比例落到像素上的。全套测试 **16/16 通过**。

- jar：`dist\trail_rework-0.4.9.jar`，100076 字节，sha256 `f539cdb4…13cc`；快照 `dist\versions\0.4.9`
- 运行配置：`config\trail_rework.json`（旧的 `…bak-pre-0.4.9`）
- 还想更细：再乘一次即可（`plume` 与 `puff_size_*`、`puff_spread` 一起改，别只改宽度）
## 十八、0.5.0：给每枚弹一个 id，只有同 id 的簇才能相连

问题：不同簇会互相串联。原因是这些弹**没有客户端实体**，尾烟数据里只有坐标——链只能按“离谁近”来接，于是两枚弹交错、或一枚弹的两股烟靠近时就被缝成一条。

### 18.1 加 id：`EmitterTracker`

火控每次上报 `position + velocity` 时，先过一遍追踪器：

```java
long streamId = EmitterTracker.track(position, velocity, level.getGameTime());
ParticleTrailFeed.feedVirtual(level, profile, exhaust, streamId);
```

匹配判据用**沿航向 / 横向**两个分量，而不是点对点距离：

- 沿航向：`|along| ≤ max(4, 速度×2 + 2)` —— 允许“隔几 tick 才报一次”的跳跃；
- 横向：`lateral ≤ 3 格` —— 一枚弹不会横向平移，并飞的两枚弹横向就 6 格以上；
- 朝向点积 ≥ 0.35 —— 迎头交汇不算同一枚。

`id` 存在 `0x5000_0000` 段，40 tick 没上报就注销，**永不复用**。

### 18.2 只有同 id 能相连，隔 tick 也能接上

`streamId` 直接当作链的 owner 传进 `attach/selectChain`：点只能进同 id 的链（这一条是 `selectChain` 里已有的硬规则，以前只有实体弹才享受，现在虚拟弹也有了）。

同 id 还有第二个好处：`ownedChain(profile, owner)` 分支会**无视距离**把点接回自己那条链，并把整段跳跃交给 `appendInterpolated` 填充——

- 断续上报的弹：后一个簇接前一个簇，一条链；
- 每 tick 重建：链头始终是弹这一 tick 的位置，段内缺失的点按 `interpolation_step 0.8 / max 8` 补齐；
- 两枚弹：id 不同，物理上再近也不会串。

### 18.3 验收：新增 `EmitterTrackerTest`

```
  per tick id: 50000000            ok  同一枚弹每 tick 保持一个 id
  intermittent id: 50000000        ok  隔 2 tick 才报一次，id 不变（不新建簇）
  formation ids: 50000000 / 50000001
                                   ok  并飞齐射拿到两个 id，且各自保持
  crossing ids: 50000000 / 50000001 ok  迎头交汇是两个 id
  reuse: 50000000 -> 50000001      ok  过期 id 不复用
  ```

第一版写出来时“并飞齐射”被判成同一枚（因为当时用的是点对点距离 9.5 格），测试当场抓出来，才改成沿/横向分解——横向 3 格的门槛把 6 格外并飞的清开。

全套 **17/17 通过**。

### 18.4 留档

- jar：`dist\trail_rework-0.5.0.jar`，103266 字节，sha256 `82920c82…59ab`；快照 `dist\versions\0.5.0`
- 运行配置：`config\trail_rework.json`（旧的 `…bak-pre-0.5.0`）；本轮无新增配置键
- 横向门槛写死在 `EmitterTracker.LATERAL_TOLERANCE = 3.0`；若你的齐射间距更小（<3 格）需要调小它

## 十九、0.5.1：所有改动收回到导弹这一条，气动尾迹恢复原样

前面几轮有几处改在**渲染器**里（对所有 profile 生效），其中唯一会碰到气动尾迹的是 0.4.6 加的单调淡出夹取 `enforceMonotoneFade()`。现在改成**每个 profile 显式开启**：

```java
if (settings.monotoneFade) { enforceMonotoneFade(alphaFactors, parameters, count); }
```

| profile | `monotone_fade` |
|---|---|
| `missile` | **true** |
| `missile.core`（叠进来的那条线） | **true** |
| `aero` / `flare` / `rocket` / `taov_rocket` | 未设置 = false，完全走原来的代码路径 |

其余几处曾经全局的改动，逐一核对过**对气动尾迹无影响**：

- 烟团（`puffBlob`、`puff_*`、按距离放大）：全在 `puffDensity > 0` 分支里，`aero` 没这个键 → 0 → 直接返回；
- `core` 第二层：只有 profile 里存在 `core` 才画，`aero` 没有；
- `EmitterTracker` / `streamId`：只被 `onVirtualMissileTrail` 使用，气动尾迹走 `SonicAerodynamicTrailMixin → pushInIdentity`，一行都没经过；
- `aeroFastEnough` 的空指针保护：只影响无头环境，游戏内行为不变。

气动尾迹的 profile 数值核对（本轮未动）：`width 0.08 → 0.62`、`alpha_max 120`、`lifetime 200`、`render_distance 8192`、无烟团。

全套 **17/17 通过**（`AeroScopeTest` 仍在守这些数值）。jar：`dist\trail_rework-0.5.1.jar`，103361 字节，sha256 `2befb82d…4245`；快照 `dist\versions\0.5.1`；配置备份 `config\trail_rework.json.bak-pre-0.5.1`。

## 二十、0.5.2 – 0.5.4：关深度 / 同 id 相连（补记）

这三轮的细节都在代码注释里，这里只补一张表，免得后面接手时不知道现状：

| 版本 | 改动 | 状态 |
|---|---|---|
| 0.5.2 | 烟团改用 `debugStructureQuads()`：不写深度（`COLOR_WRITE`），但**仍然测试深度** | 已生效 |
| 0.5.3 | `SmokeRenderType`：反射拼一个 `NO_DEPTH_TEST + COLOR_WRITE` 的类型，给本模组所有尾迹共用 | **未生效**，见下 |
| 0.5.4 | 导弹链只按 emitter id 相连（`chainKey(profile, owner)` + `OWNER_KEYS`） | 已被 0.6.0 取代 |

0.5.3 的反射在实机上抛 `IllegalArgumentException: argument type mismatch`，于是退回 `debugStructureQuads()`：
**尾迹不写深度，但还在测深度**。`/trailrework status` 的 `smoke depth:` 行会原样打印这个原因。下一轮再修。

## 二十一、0.6.0：导弹尾迹的连接方式收敛成唯一一套（一级 ID + 二级 ID）

### 21.0 先说长期约束（以后每次改连接逻辑都要遵守，已写进交接说明）

1. **尾迹只能有一套连接方式。** 每次改连接逻辑，必须先把上一套删干净，不许新旧并存、也不许叠加成两层。
2. **改导弹尾迹的连接时不许动气动尾迹。** 两边共用的代码只许“各走各的”或“只改导弹侧”。
3. 导弹的采样只有两种命运：**属于某个一级 ID 就接进它的链**，否则不接。**没有“就近找一条链”这一说。**

### 21.1 改之前到底有几套连接方式（全量排查）

| # | 位置 / 函数 | 它怎么决定“接哪条” | 处理 |
|---|---|---|---|
| 1 | `ParticleTrailFeed.attach()` → `chainKey(profile, owner)` + `OWNER_KEYS` | 按 emitter id 查映射表 | 思想保留，实现并入 `MissileTrailLink.connect()`（key 直接就是 id，映射表没了） |
| 2 | `ParticleTrailFeed.attach()` → `selectChain()` | **就近匹配**：`link_radius` + `LINK_TIMEOUT_TICKS` + `continues()` 朝向 + `radiusScale` | **删除** |
| 3 | `ParticleTrailFeed.linkExclusive()` | 干扰弹专用：一 tick 内一条链只收一个点（`taken`/`excluded`） | 移到 `ParticleTrailFeed.flareChain()`，只对 `flare` 生效，导弹进不去 |
| 4 | `ParticleTrailFeed.ownedChain()`（两个重载） | 死代码（0.5.4 之后无人调用） | **删除** |
| 5 | `EmitterTracker.track()` | 用“预测位置 + 横向容差”给**导弹**发 id：同点同速齐射会被并成一发 | 改成 `identify()`，**只给没有身份的流**发 id；导弹改用真身份 |
| 6 | `TrailStore.identityCovers()` / `identityCoversIn()` | “附近已有身份带子 → 这颗粒子不喂”（不分弹体） | **删除** |
| 7 | `ParticleTrailFeed.flushPending()` → `sortAlongPath()` | 把一次 flush 的所有点按**一条轴**排序（含上一条的跨段点） | 改成“先分段、段内以上一段末尾为起点最近邻” |
| 8 | `ParticleTrailFeed.dedupe()` | 同 tick 去重，但**不看弹体**：A 弹的虚拟排气会吞掉 6 格内 B 弹的粒子 | 改成按一级 ID 作用域 |
| 9 | `TrailConfig.onVirtualMissileTrail()` 的 `owner != 0 → pushInIdentity` 直推分支 | 和链并存：有实体时绕过链直接写 store | **删除**（统一走链，key 相同，结果一致） |
| 10 | `TrailStore.hasTrailNear()` / `nearestIdentity()` / `EmitterTracker.positionOf()` | 死代码 | **删除** |
| 11 | `TrailStore.hideDuplicateRibbons()` | 同 profile 两条带子重叠就**隐藏**一条 | 保留（隐藏不删除），但导弹链带 `identity` 标记 → 实体/火控弹的带子**永不被隐藏**，只有“铸造”的散烟才会 |

改完之后 `grep selectChain / ownedChain / OWNER_KEYS / identityCovers / hasTrailNear` 只剩注释里的历史说明，没有一处活代码。

### 21.2 一级 ID（弹体级）：就是 store 的 key

| 来源 | key | 生成位置 | 传递 |
|---|---|---|---|
| 真实弹体实体 | `0x4000_0000 \| entityId` | `MissileTrailLink.level1ForEntity()`；`EntityTrailDriver.entityKey()` 与 `EmitterIndex.ownerKey*()` 都在调它 | 直接当 `TrailStore` 的 key |
| 火控虚拟弹（无实体） | `0x6000_0000 \| proxyId` | 新 mixin `VirtualRocketVisualsMixin`：在 `VirtualRocketVisuals.render` 里重定向 `Entity.getDeltaMovement()`，那一处的 `proxy` **就是这发弹** → `MissileTrailLink.rememberVisual(proxyId)` | `identifyVirtual()` → `pendingVisualLevel1()`（一次性 + 同 tick 校验）→ `sampleVirtual()` |
| 没有任何身份的流 | `0x5000_0000 + n` | `EmitterTracker.identify()`（几何判定，但**只发 id、不挑链**） | `sampleFromParticle()` |

**为什么非要用 proxy 不可**：`VirtualRocketParticles.trail(level, pos, velocity, camera)` 的参数里没有任何 id，
0.6.0 之前只能靠“预测位置 + 横向 3 格”猜归属。同一次齐射的两发弹挨得近了就会被猜成同一发，两簇于是串成一条——
这就是“不同簇相互串联”的根因。proxy 实体每发一个（`setId(nextId--)`、`setUUID(state.id())`），是真正的身份，
同点、同速、同一 tick 发射也分得开。`MissileLinkTest` 把这一点钉住了（三发弹 → 三个一级 ID；同一处铸造 → 只能一个）。

**生成的唯一入口是 `MissileTrailLink.sample()`**，之后 `flushPending()` 先按一级 ID 分组——不同弹体的采样从这一刻起
再也没有任何交集；接链时只 `CHAINS.get(level1)` 查表，`connect()` 里没有一处距离 / 朝向 / 超时判断。

### 21.3 二级 ID（段级）：只接相邻段

弹体是数字弹：位置每 tick 刷新一次，尾迹是一段一段拉出来的虚线。同一条链里 `Chain.segment` 就是二级 ID，
由 `MissileTrailLink.nextSegment(segment, currentTick, sampleTick)` 这一个纯函数决定：

| 情况 | 结果 |
|---|---|
| `sampleTick == currentTick` | 同一段（同一 tick 的多个采样属于这一段） |
| `sampleTick > currentTick` | `segment + 1`，**相邻段** |
| `sampleTick < currentTick` | `-1` = **丢弃**（已闭合的旧段晚到的采样不许回补） |

判定位置只有一处：`MissileTrailLink.connect()`；顺序由 `orderSegments()` 保证（先按 tick 分段，段内以上一段末尾为起点
最近邻排序，避免接缝处回头折一下）。因为采样只按段号递增地追加到同一条 `TrailStore.Trail` 上，带子上的接缝天然只有
`N-1 → N` 这一种，不存在 1 → 3 的跨段连接。

### 21.4 与气动尾迹的隔离方式

- 气动尾迹链路：`SonicAerodynamicTrailMixin` → `TrailApi.pushInIdentity()` → `TrailStore.push()`。它**只认 key**，
  一行都没经过 `MissileTrailLink`、`EmitterTracker`、`ParticleTrailFeed` 中的任何一个。
- 两者共用的只有两处，且都是 per-key、无跨 key 行为的：`TrailStore`（按 key 存采样）和 `TrailRenderer`（按 key 画带子）。
- `MissileTrailLink` 里没有一处读 `aerodynamic` 配置，也没有改 `profiles.aero`；`AeroScopeTest` 仍在守
  `enabled / width 0.08→0.62 / alpha_max 120 / lifetime 200 / render_distance 8192`。
- 唯一真正的全局耦合是 `SmokeRenderType`（所有尾迹同一个绘制类型），它属于“关深度”那件事，本轮**没动**（见第二十节）。

### 21.5 验收对照

| 验收标准 | 怎么保证的 | 谁在守 |
|---|---|---|
| 多枚（不同一级 ID）相近位置发射，绝不互连、无 Z 字织网 | 一级 ID 是查链的唯一依据；不同 id 走不同 store key；同点齐射三个 id 互不相同 | `MissileLinkTest`（三发弹 / 实体 key 不变）、`VirtualMarkTest` |
| 单枚虚线尾迹严格按段序相邻连接，无跨段 | `nextSegment()`：递增才接、旧段丢弃；`orderSegments()` 分段排序 | `MissileLinkTest`（相邻段 / 旧段拒绝） |
| 代码中只有一套连接方式，无旧逻辑残留 | 21.1 表里 11 项全部删除或收编；`grep` 只剩注释 | 全套测试 + 代码审查 |
| 气动尾迹既有效果不受影响 | 21.4 的隔离 | `AeroScopeTest`、`AeroTipTest` |

全套 **17/17 通过**（新增 `MissileLinkTest`；删掉 5 个守着已删逻辑的旧用例：`OwnerLinkTest`、`ChainStreamMergeTest`、
`ParticlePolicyTest`、`RibbonSmoothTest`、`SingleTrailTest`，`run-tests.ps1` 不再需要 `-Skip`）。

游戏内自查：`/trailrework status` 看 `missile link  chains=… entity=… visual=… minted=… l1Captured=… segOutOfOrder=…`，
`/trailrework trails` 每条带子会打印 `l1=0x60000001 kind=visual seg=12 src=virt`——
齐射时**每发弹一个不同的 `l1`**、`seg` 单调递增，就是这套规则在起作用的直接证据。

`l1Captured` 是专门为这次改动加的探针：它是 `VirtualRocketVisualsMixin` 抓到 proxy 身份的次数。
打 BVR 弹时它必须增长、并且 `kind=visual` 必须出现；如果它一直是 0，说明那个 mixin 没注进去（目标类被改名 /
fire control 换了版本），此时会自动退回 0.5.x 的识别强度（`kind=entity`/`minted`），能看出这一区别。
状态行里若出现 `(stale=N)` 且 N 很大，说明抓取与消费跨了 tick——那也是同一类问题的信号。

### 21.6 留档

- jar：`dist\trail_rework-0.6.0.jar`，111956 字节，sha256 `b36b7076f8084c5113736a53c06d8bc1ccff9f80576e58ce1587e557f273fc7c`；
  已装进 `mods\trail_rework-0.6.0.jar`（0.5.4 已移除，哈希一致）
- 快照：`dist\versions\0.6.0`（源码 22 个 java、默认配置、文档、`docs\trail_rework_all_sources.md` 已按 0.6.0 重生成）
- 配置：本轮**没有新增/修改配置键**（`link_radius` 现在只作“铸造一级 ID”的起手半径），备份
  `config\trail_rework.json.bak-pre-0.6.0`
- 版本号：`neoforge.mods.toml` 与 `build-trail.ps1` 的默认 `-Version` 都已改成 0.6.0
- 已知遗留（本轮没动，见第二十节）：`SmokeRenderType` 的反射仍失败，尾迹“不写深度但仍在测深度”

## 二十二、0.6.1：转弯中的弹不再被拆 id（虚线 / 互串的第二条成因）

0.6.0 装进游戏后玩家反馈：不同弹体之间**仍然会串**（比之前轻），而且一发弹的多段尾迹**只有前几段连起来，后面一段一段呈虚线**。

### 22.1 为什么会“只有前几段连起来”

源头在 `EmitterTracker`（无身份流的 id 铸造，也是 proxy 捕获失效时的兜底）。原来的预测是
“上一拍位置 + 上一拍的步长”，再要求新采样落在预测点的 `lateral ≤ 3 格`以内。直线飞行时没问题——
**但导弹在进入制导段后每 tick 都在转**，用旧航向预测，新采样会偏到侧边好几十格：
20 格/tick、每 tick 转 20°，只用旧航向预测时残差约 **6.9 格**（`2·v·sin(10°)`），远超 3 格
→ 判成“不是同一发” → 铸新 id → 新链 → 每条链只有一两个采样，于是看起来就是一段一段的虚线，
而且刚发射的那几 tick 是直线，所以“前几段”是连着的。

修法两条，都在 `EmitterTracker`：

1. **梯形预测**：`predicted = 位置 + (上一拍步长 + 本拍速度) / 2`。数字弹是自己积分的，梯形正好是它一步的精确模型，
   于是转弯不再把 id 甩掉。
2. **横向门槛随“转得多厉害”放宽**：`lateralLimit = max(3.0, |v_now − v_prev| × 0.7)`。
   只跟**速度变化量**挂钩，不跟速度绝对值挂钩——所以并排齐射（几乎不转弯，`bend≈0`）仍然守着 3 格那道线，
   不会被放宽；而一发正在拉过载的弹能拿到它需要的那点余量。

`EmitterTrackerTest` 新增一条回归：20 格/tick、每 tick 转 20°，飞 24 tick，**必须始终是同一个 id**，
且不能记成一次 `split`。

### 22.2 顺手修的三处

- **proxy id 0 的哨兵 bug**：火控的 proxy id 是 `nextId--`，**第一发弹的 id 就是 0**，
  而 0.6.0 把 0 当成“没有捕获” → 只有第一发弹会掉回几何识别。现在用独立的布尔位表示“捕获到了”。
- **身份日志**：第一次捕获 proxy 时打一行 INFO（`fire control round identity: proxy … -> 0x…`）；
  若有 200 次排气却一次都没捕获到，打一行 WARN（说明那个 mixin 没注进去，已退回几何识别）；
  有弹在飞时每 5 秒打一行
  `virtual rounds: chains=… entity=… visual=… minted=… captured=… stale=… splits=… segOutOfOrder=… exhausts=…`。
  以后排查**读 `latest.log` 就够**，不用玩家打命令。
- `idSplits`（在还有别的流附近却铸了新 id 的次数）也进了 `/trailrework status`：它 0 = 身份稳，一直涨 = 还在拆。

### 22.3 留档

- jar：`dist\trail_rework-0.6.1.jar`，113058 字节，sha256 `c7a20eaa6aa2fce2c5956369d425ed1cbead84f3d4c720e4e104b6ed07b5ea3d`，
  已装进 `mods\`（0.6.0 已移除）；快照 `dist\versions\0.6.1`；配置备份 `config\trail_rework.json.bak-pre-0.6.1`
- 全套 **17/17 通过**；本轮没有新增/修改配置键；**气动尾迹仍未动**
- 另外：这次实机日志里 `SmokeRenderType` 的反射**成功了**（`smoke type trail_rework_smoke: no depth test, no depth write`），
  第二十节那个“不写深度但仍在测深度”的遗留问题已经自然消失——0.5.4 那次失败应该是类加载时机导致的偶发

## 二十三、光影兼容：改光影包，不动模组（Sundial Lite，vertex-alpha 补丁 v4）

**本轮模组零改动**：`mods\trail_rework-0.6.1.jar` 与 `dist\trail_rework-0.6.1.jar` 哈希仍是
`c7a20eaa…ea3d`，源码树与 `dist\versions\0.6.1\src` 逐文件相同。改的是光影包。

### 23.1 为什么开光影后尾迹的透明度和烟雾感会没

模组的尾迹是 `POSITION_COLOR` 顶点（顶点色 + 每顶点 alpha，无贴图）。Iris **按 vanilla 的 shader 供应器**决定程序：

```
GameRenderer.getPositionColorShader()
  → ShaderKey.BASIC_COLOR → ProgramId.Basic → 光影包里的 gbuffers_basic
```

（证据：`javap` Iris 的 `ShaderKey` / `MixinGameRenderer`，`iris$overridePositionColorShader` 只拦截 vanilla 那几个静态 getter。）

而 deferred 光影包里的 `gbuffers_basic` 是**不透明几何**通道。Sundial Lite 原包的 `Basic.frag`：

```glsl
if (color.w < alphaTestRef) discard;       // 软边（alpha<0.1）被整段切掉
rawData.albedo = vec4(color.rgb, 1.0);     // alpha 强制成 1
packUpGbufferDataSolid(rawData, ...);      // 写进 G-buffer，被 deferred 光照当成实体面照亮
```

再叠加 `shaders.properties` 的 `blend.gbuffers_basic = ONE ZERO ONE ZERO`（不混合），结果就是硬边、纯色、
被场景光照染色——**方向和玩家猜的完全一致：尾迹网格被送进了普通几何通道**。

### 23.2 补丁 v4 怎么做（5 个文件，全在光影包里）

| 文件 | 改动 |
|---|---|
| `programs/gbuffers/Basic.frag` | 不写 G-buffer；`pow(顶点色,2.2) × alpha`（预乘、线性）写进 `colortex8`；`discard` 阈值改为 `alpha <= 0` |
| `programs/gbuffers/Basic.vert` | 去掉 TAA 亚像素抖动（叠加层不参与 TAA，抖动只会让它每帧偏不到 1 像素、边缘闪）；SR 缩放保留 |
| `shaders.properties` | `blend.gbuffers_basic = ONE ONE_MINUS_SRC_ALPHA ONE ONE_MINUS_SRC_ALPHA` |
| `programs/composite/Final.frag` | 在**最后一个 pass（tonemap 之后、写屏之前）**合成：`dst*(1-a) + rgb(预乘)`，带 9 tap 高斯（`TRAIL_OVERLAY_BLUR`，默认 2.0，光影设置里可调） |
| `programs/composite/Composite13.frag` | `colortex8Format = RGBA16F`、`colortex8Clear = true` |

**合成点为什么选 `final`**：这个 pass 的输出就是“显示屏上那张图”，在这一层做预乘 alpha 合成，与**不开光影时
GPU 在 sRGB framebuffer 上做的混合是同一个运算**，所以浓淡、软边、白色程度与无光影时基本逐像素一致。

v3（旧版，仍在 `shaderpacks\Sundial vertex-alpha v3\`）把合成放在 `Composite9`，想让尾迹吃到 bloom / exposure /
tonemap。两个问题：① `Composite9` 的 `colortex3` 是**编码过**的颜色（`enc = 10*(lin/100)^(1/2.2)`），v3 把线性叠加层
直接混进编码域 → 颜色偏暗、混合曲线也不对；② 尾迹会跟着场景 exposure 一起变亮变暗，与无光影时**不一样**。
v4 改成显示空间合成后这两点都没了。

### 23.3 产物与已知限制

- 光影包：`shaderpacks\Sundial Lite v1.2.0 - Glass Fallback v1 (vertex-alpha v4).zip`（361 个条目，包内 `PATCH-vertex-alpha.md` 是完整说明）
- 已知限制：① 叠加层在整场景（含第一人称手持物）之后合成，**尾迹会盖到枪口/手上**；② 尾迹不参与
  DoF / 运动模糊 / bloom / TAA；③ 尾迹不吃雾（与无光影时一致）；④ `basic` 几何不再写 G-buffer（选择框/拴绳也不再
  被光照，观感更接近原版）
- 与包自带的 “Glass Fallback”（`DITHERED_TRANSLUCENCY`，方块实体通道的抖动兜底）互不影响
- 改完必须**重新选一次光影包**（`F3+R` 不会重载 shader）；`TRAIL_OVERLAY_BLUR=0` 可关模糊

## 二十四、0.6.2：导弹烟迹浓度 ×2（纯配置，无代码改动）

「浓度」在配置文件里能真正翻倍的只有一个键：**`profiles.missile.puff_density`**（每个采样点平均喷几个烟团）。

- 代码里 `TrailRenderer.basePuffs()`：`floor(density)` 个必定生成，另外以 `density - floor(density)` 的概率 +1。
  所以 `1.5` = 平均 **1.5 个/站点**，`3.0` = **固定 3 个/站点**，正好 2 倍，且不再是随机（每站点都是 3 个）。
- 改动：`profiles.missile.puff_density` `1.5 → 3.0`（`missile.core` 的 `puff_density` 本来就是 `0.0`，没动；`flare` 的 `3` 也没动）
- 其余与浓度相关的键**刻意没动**，保证是干净的 2 倍：`alpha_max 240`（已接 255 上限）、`puff_alpha 0.75`、`puff_size_*`、`puff_spread`

**还想更浓**（按影响从大到小，都是热加载，存盘即生效）：

| 键 | 现值 | 作用 |
|---|---|---|
| `puff_alpha` | `0.75` | 每个烟团自身的不透明度，调到 `1.0` 相当于再 +33% 覆盖 |
| `puff_size_min/max` | `0.54 / 1.56` | 烟团尺寸，调大是"更胖"而不是"更浓" |
| `alpha_max` | `240` | 条带本体的 alpha，最多到 `255`（只剩 6%） |
| `puff_size_fraction` / `puff_width_fraction` | `0.3 / 0.85` | 烟团跟着条带宽度变胖的比例 |

**代价**：烟团是 6 扇区 × 2 环 = 12 个四边形一个，2 倍浓度 = 烟团几何量 2 倍。屏幕上同时有多枚弹在飞时会明显吃
填充率；要压回去可以调 `puff_distance_min`（`80`，更远才开始放大）、`puff_distance_scale_max`（`6.0`）或 `render_distance`。

留档：jar `dist\trail_rework-0.6.2.jar`，113061 字节，sha256 `ee5a501c…f106`（已装进 `mods\`）；
快照 `dist\versions\0.6.2`；配置备份 `config\trail_rework.json.bak-pre-0.6.2-density`；
默认配置（jar 内）与 `dist\trail_rework.default.json` 同步改成 `3.0`；全套 17/17 通过。

## 二十五、0.6.4：模组侧自带 core shader（光影包之外的第二套保险）

光影包侧已经改到 v4（第二十三节），但玩家实测「还是没解决」，于是按第二十三节的备选方案，把**模组侧**的那套也做上：
让尾迹用自己的 core shader 画，Iris 就没有机会把它换成 `gbuffers_basic`。**两条路可以同时存在**：
模组侧的这套一旦生效，光影包里 `gbuffers_basic` 那段补丁就收不到尾迹了（只剩选择框/拴绳走它），
所以现在**用原版包还是 v4 包都一样**——尾迹都走模组自己的 shader。

### 25.1 原理

Iris 的程序替换发生在 **vanilla 的 shader 供应器**这一层（`MixinGameRenderer.iris$overridePositionColorShader`
只注入 `GameRenderer.getPositionColorShader()` 并把它换成 `ShaderKey.BASIC_COLOR → ProgramId.Basic`）。
所以只要 `RenderStateShard` 里的供应器是我们自己的，就换不掉：

```
SmokeRenderType 的 CompositeState
  └─ ShaderStateShard(() -> trail_rework:smoke)     ← 我们自己的 ShaderInstance
        → Iris 认不出来 → 不替换 → 原版混合状态直接画进场景缓冲
```

- `assets/trail_rework/shaders/core/smoke.{json,vsh,fsh}`：与 vanilla 的 `position_color` **逐行等价**
  （`Position` + `Color`，无贴图/光照/雾，`fragColor = vertexColor * ColorModulator`），所以没有光影包时观感不变
- `TrailShaders`：在 `RegisterShadersEvent`（mod 事件总线）里注册这份 shader；`ShaderInstance` 用的是 NeoForge
  patch 过的 `(ResourceProvider, ResourceLocation, VertexFormat)` 构造器
- `SmokeRenderType`：反射构造 `RenderStateShard$ShaderStateShard`（这个类是 `protected`），供应器指向
  `TrailShaders::shaderOrVanilla`（**绝不返回 null**，注册失败就退回 vanilla 的 `position_color`）

### 25.2 开关与三级兜底

| 层 | 条件 | 结果 |
|---|---|---|
| 1 | `own_smoke_shader = true`（默认）且 shader 注册成功 | 尾迹走 `trail_rework:smoke`，光影包管不到 |
| 2 | 注册失败（资源缺失/版本变动）或 `own_smoke_shader = false` | 退回 vanilla `position_color`（= 0.6.1 的行为，光影下会被塞进 `gbuffers_basic`） |
| 3 | 连 `RenderType` 都拼不出来 | 退回 `debugStructureQuads()`（会写深度，但尾迹不会消失） |

`own_smoke_shader` 只在 `SmokeRenderType` 第一次构造时读一次，**改它要重启游戏**（其它键仍是存盘即生效）。

### 25.3 怎么确认它在生效

`latest.log` 里两行：

```
[trail_rework] core shader trail_rework:smoke registered (independent of any shaderpack)
[trail_rework] smoke quads use trail_rework:smoke instead of position_color (iris: pack on, shader ok)
```

第二行括号里是 Iris 状态（反射读 `IrisApi#isShaderPackInUse`）和 shader 状态；`/trailrework status` 里对应的
是 `smoke type: ok / shader ok`。若第一行缺失，会有 `could not register core shader …` 的 WARN 说明原因。

顺带修了构建脚本的一个坑：`build-trail.ps1` 现在把 **NeoForge 的 `-client.jar` 排到 classpath 最前面**。
NeoForge 的 jar 里是 patch 过的 vanilla 类（`ShaderInstance` 多一个收 `ResourceLocation` 的构造器），
排在后面时 javac 会挑到未 patch 的旧签名，编出来的代码在游戏里会 `NoSuchMethodError`。

### 25.4 留档

- jar：`dist\trail_rework-0.6.4.jar`，117533 字节，sha256 `40b43dab…2274`（已装进 `mods\`）
- 快照 `dist\versions\0.6.4`；配置备份 `config\trail_rework.json.bak-pre-0.6.3`
- 默认配置新增 `"own_smoke_shader":  true`（+ `_notes` 一行说明）；`dist\trail_rework.default.json` 同步
- 全套 **17/17 通过**；烟迹浓度仍是 0.6.2 的 2 倍（`puff_density = 3.0`）
- 0.6.3 是一次中间构建（行为与 0.6.4 相同，只是少了随包的默认配置键），快照保留但不建议使用

---

## 二十六、0.6.5：把深度测试要回来（恢复遮挡），深度写永久关闭

### 26.1 现象

烟迹浓度加到 2 倍（0.6.2）之后，尾迹**不再被任何东西挡住**：穿过地形、穿过 Sable 的物理体（sub-level），
隔着山也能看见烟。

### 26.2 根因：深度有三种组合，0.5.2 起选中的那一档把遮挡一起删了

| 深度测试 | 深度写 | 结果 |
|---|---|---|
| 测 | 写 | 四边形互相遮挡 → 边缘被啃成**硬边**；尾迹的前层深度被写进深度缓冲 → 光影包拿它和水面/云合成 → **反色** |
| 不测 | 不写 | 硬边、反色都没了，但尾迹**穿过一切**（0.6.4 就是这一档） |
| **测** | **不写** | 四边形之间画完就结束（无硬边），但会被深度缓冲里已有的地形/实体/物理体挡住；一个像素都不写深度，光影包拿不到「尾迹的深度」，无从反色 |

0.5.2 为了修硬边和反色，把 `SmokeRenderType` 做成了 `NO_DEPTH_TEST + COLOR_WRITE`——顺手把「被遮挡」也删掉了。
当时反馈里那句「只关闭尾迹的深度**写入**、保留深度**测试**，反色就会消失」说的就是第三档：反色的根因是
**写深度**（Photon 把半透明尾迹的颜色写进 `colortex13`，同时 `debugQuads` 把该像素的前层深度改成了尾迹的距离，
后面拿这个深度和水面材质一起算），不是**测深度**。测试只读不写，四边形之间照样不会互相遮挡，硬边也不会回来。

### 26.3 改了什么

1. **`SmokeRenderType` 拆成两层**，深度状态写进 `CompositeState`（不是靠 `RenderSystem.depthMask()` 的调用顺序——
   那会被渲染层自己的 `setupRender()` 覆盖）：

   | 层 | RenderType 名 | 深度测试 | 深度写 | 给谁用 |
   |---|---|---|---|---|
   | 烟 | `trail_rework_smoke` | `LEQUAL_DEPTH_TEST` | 否（`COLOR_WRITE`） | 所有尾迹四边形 |
   | 闪光 | `trail_rework_glow` | `NO_DEPTH_TEST` | 否（`COLOR_WRITE`） | 闪光弹的星芒 |

   其余状态原样保留：`TRANSLUCENT_TRANSPARENCY`、`NO_CULL`、`POSITION_COLOR`（或我们自己的 `trail_rework:smoke`）、
   `QUADS`、1536 缓冲、`sortOnUpload = true`，仍在 `AFTER_TRANSLUCENT_BLOCKS` 提交，顶点 RGB/alpha 一个没动。

2. **`TrailRenderer` 拆两个批次**：烟 → `getBuffer` / `endBatch`，然后闪光 → 自己的 `getBuffer` / `endBatch`。
   闪光故意留在不测深度的老层：那颗星就画在闪光弹实体自己的位置上，测深度会被实体模型自己啃掉。

3. **画完把 GL 状态还回去**：`RenderSystem.enableDepthTest(); RenderSystem.depthMask(true);`
   我们的类型把深度写关了，不还回去会连累后面的云、天气、粒子。

4. **兜底不变**：任何一环拼不出来（版本改名、访问被拒）就退回 `debugStructureQuads()`——它恰好是「测深度、不写深度」，
   正好是烟层想要的样子，只记一次 WARN。

### 26.4 为什么 Sable 的物理体也能挡住

Sable 的物理体不是单独的渲染阶段，而是作为 **render region** 走进 terrain 管线（`dev.ryanhcode.sable.render.region.*`，
`SimpleCulledRenderRegion` / `SimpleCulledRenderRegionBuilder`），在 solid / cutout 阶段就把深度写好了。
我们在 `AFTER_TRANSLUCENT_BLOCKS` 才画，深度缓冲里已经有它们，`LEQUAL` 直接就生效。
（它自己的 `WaterOcclusionRenderer` 只处理「人在水下看船」那一种情况，和这条无关。）

### 26.5 验收（照给的两步走）

1. **同一条尾迹、同一视角**，看低透明度边缘叠在水面和云上时的反色是否消失；
2. 让尾迹从一面**近处的不透明墙**后经过：墙后完全看不见、墙前正常 —— 这一步专门验深度测试还在。

补充两项：Sable 的船体/机体后面也过一遍；再放一颗闪光弹，确认星芒没有被自己的实体啃掉（闪光层是不测深度的）。

### 26.6 这次**没**覆盖的

- **Voxy / DH 远景地形和体积云**的精确遮挡：尾迹只测 vanilla 的深度缓冲，LOD 地形和体积云在别的缓冲里，
  要精确遮挡得接入光影包的 LOD 深度与云透射数据（单独做）。
- **Sundial 的 `gbuffers_basic`** 透明材质问题：现在尾迹走自己的 core shader（0.6.4），基本绕开了，但那是另一件事。
- **深度写永久关闭**是刻意的：尾迹不再给任何后处理留深度，所以靠深度做的效果（景深、运动模糊、TAA 里的尾迹）里不会有尾迹。
  这是拿「不会被水面/云反色、不会硬边」换来的，改之前先看 26.2 那张表。

### 26.7 怎么确认它生效

日志里这一行（会把两层的名字都写出来）：

```
[trail_rework] smoke type trail_rework_smoke keeps the depth test and drops the depth write; flare glow trail_rework_glow stays depth free
```

`/trailrework status` 里仍是 `smoke type: ok / shader ok`（`status()` 现在描述两层，但格式没变）。

### 26.8 留档

- jar：`dist\trail_rework-0.6.5.jar`，117881 字节，sha256 `98cc29e3…1d3f`，已装进 `mods\`（`0.6.4` 已从 mods 删除）
- 快照 `dist\versions\0.6.5`；`0.6.4` 快照保留（可用于回滚对比）
- 默认配置**没有新增键**（纯代码改动），`trail_rework.default.json` 未动
- 全套 **17/17 通过**（`AeroScopeTest` 仍守着气动尾迹那套数值）

---

## 二十七、0.7.0：音爆搬给所有物理体（飞控计算机的那一圈云雾）

### 27.1 需求

Create: Flight Control（`create_flight_control`）的**飞控计算机**装在物理体上、并且勾了「音爆效果」时，飞机突破音速
会有一圈锥形云雾 + 音爆声。要求：
- 把这套效果**给所有物理体**，不再需要飞控计算机，也不需要勾选；
- 触发条件默认就是**速度 ≥ 340 m/s**（那个 mod 自己的默认阈值，≈ 音速）；
- **样式、朝向全部照搬**；后期要改特效，这一版只做搬运。

### 27.2 原版那条链路（要照搬的东西在哪）

服务端 `ace.flight.neoforge.sonic.SonicBoomPhysicsHandler`：

1. 挂 `SableEventPlatform.onPostPhysicsTick`，每物理帧遍历所有 sub-level；
2. `findSonicBoomSettings()` 反射翻 plot 上的方块实体，找实现了 `SonicBoomSettingsHolder` 的（就是飞控计算机），
   读 `isSonicBoomEnabled()` / 速度阈值（默认 **340**，范围 1..10000）/ 音量倍率（0..3）；
3. **边沿触发**：这一趟超音速只响一次，速度掉到 `阈值 - 15` 以下才重新上膛；同一体两次之间至少 40 tick；
4. **父体抑制**：附近有个更大的体也在超音速时，小的结构件不响（留给父体）；
5. 组一条 `SonicBoomCloudPayload` 发给 `max(128, 半径×16)` 格内的玩家。

尺寸/音量公式（我们逐字照抄）：

| 量 | 公式 |
|---|---|
| 锥口半径 | `clamp(最大边长 × 0.26, 2.5, 14) × 尺寸倍率` |
| 锥长 | `锥口半径 × 0.78` |
| 音量 | `clamp(6.0 + 最大边长 × 0.04, 0, 10)`（客户端再乘它配置里的 1.5） |
| 音高 | `0.94 + rand(0.08)` |
| 存活 | 80 tick（跟着物理体走） |

客户端 `ace.flight.neoforge.client.sonic.SonicBoomClientEffects.addCloud(payload)`：
- 把 payload 里的**体局部**锚点 + 前向按锥面展开成粒子：`1 + 16 × (1 + 4 × 分段)`，分段被夹到 60..68，
  所以一次音爆是 **3857 ~ 4369 个** `create_flight_control:sonic_cloud_particle`；
- 每个粒子的 `t / 尺寸 / 透明度 / 形态抖动` 是在 `ClientCloud` 构造时算好、按顺序塞进**私有队列**
  `PENDING_CLOUD_PARTICLES` 的，粒子类型只是照着队列取参数；
- 每帧用 `renderPose()` 把局部坐标变换到世界，所以云雾是**贴着物理体**飞的，锚点/朝向来自触发那一瞬间的速度方向；
- 声音：`create_flight_control:sonic_boom_external`，玩家站在该体上且第一人称时换 `..._cockpit`。

### 27.3 我们的做法：客户端自己测速，云雾整包借过来画

两个关键决定：

**① 在客户端做判定。** 原版在服务端做是因为它要广播给附近玩家；trail_rework 是 `dist = CLIENT` 的纯客户端 mod，
装在多人服务器上也要看得见，所以**不用服务端装任何东西**：直接读客户端已经有的物理体位姿
（`SubLevelContainer.getContainer(level).getAllSubLevels()` → `logicalPose()` / `boundingBox().toMojang()`）。
代价是每个客户端各自判定（视觉一致，时刻差几个 tick 以内）。

**② 速度用 3 tick 窗口。** `logicalPose()` 是客户端每 tick 更新一次的**插值**位姿，速度 = 最近 ≤3 tick 的位移 ÷ tick 数 × 20。
不用逐 tick 差分：Sable 的位姿按网络快照插值，丢包/成批到达时逐 tick 差分会在 0 和双倍之间跳，阈值判定跟着抖；
3 tick 窗口给的正好是真实平均速度，卡顿后一次追帧也是准的（`SonicBoomTest` 里就有一条「卡两 tick 再追上」的用例）。

**③ 局部坐标自己算。** 音爆锚点/前向必须是体局部坐标，转换公式
`world = orientation × (local - rotationPoint) + position`，反过来
`local = orientation⁻¹ × (world - position) + rotationPoint`；全部用 joml 的 `Quaterniondc` 做完，
只有「拿 position/orientation/rotationPoint」这三步要反射。锚点用**包围盒中心**（客户端拿不到质心），前向用速度方向。

**④ 云雾不重画，整包借给那个 mod 画。** 反射组一条 `SonicBoomCloudPayload` 再调
`SonicBoomClientEffects.addCloud(payload)`。为什么不能用「同样的粒子类型自己 spawn」：见 27.2 第 2 条——
形态参数在它的私有队列里，自己 spawn 出来的是一堆没有形态的默认粒子。好处是样式、朝向、颜色、
驾驶舱音效、每帧跟随全部原样继承；后期要改特效时，把 `SonicBoomBridge` 换成自己的渲染器即可（调用点只有一处）。

### 27.4 触发规则（逐条对齐，另外加了限流）

| 规则 | 原版 | 0.7.0 |
|---|---|---|
| 触发阈值 | 飞控计算机面板（默认 340 m/s） | 配置 `speed_threshold`，默认 **340 m/s** |
| 谁有资格 | 装了飞控计算机并勾选的体 | **所有** Sable 物理体 |
| 上膛 | 掉到 `阈值 - 15` 以下 | 同左（`RELEASE_BAND = 15`） |
| 冷却 | 40 tick | `cooldown_ticks`，默认 40 |
| 父体抑制 | 质量 > 1.35× **或** 体积 > 1.8×，且盒间距 ≤ `max(6, min(32, 子最大边长 × 1.25))`，且速度差 ≤ 20 m/s 或 ≤ 45% | 同左，**只留体积条件**（客户端拿不到质量） |
| 距离裁剪 | `max(128, 半径×16)` 格内的玩家 | `max_distance`，默认 256 格 |
| 限流 | 无 | **每 tick 最多 2 次**（`max_per_tick`）：一整个编队同时破音速时不会一帧撒出上万个粒子，多出来的下个 tick 补上 |

「每 tick 限流」实现上的细节值得记一笔：预算用尽时**不**把该体标记成「已响过」，
所以下一个 tick 它会重试，不会白白吃掉这一趟超音速。

### 27.5 配置（`config/trail_rework.json` 的 `sonic_boom` 块）

| 键 | 默认 | 含义 |
|---|---|---|
| `enabled` | `true` | 总开关 |
| `speed_threshold` | `340.0` | 触发速度 m/s（原版默认值，≈ 音速） |
| `cooldown_ticks` | `40` | 同一体两次音爆的最小间隔 |
| `suppress_child_bodies` | `true` | 父体抑制（结构件让父体去响） |
| `max_distance` | `256.0` | 超过这个距离不响（不撒看不见的粒子） |
| `max_per_tick` | `2` | 每 tick 最多放几次（限流） |
| `radius_scale` | `0.26` | 锥口半径 = 最大边长 × 它 |
| `min_radius` / `max_radius` | `2.5` / `14.0` | 半径上下限 |
| `size_multiplier` | `1.0` | 全局尺寸倍率 |
| `length_scale` | `0.78` | 锥长 = 半径 × 它 |
| `lifetime_ticks` | `80` | 云雾存活 tick |
| `segments` | `24` | 锥面分段（那个 mod 内部会夹到 60..68 圈） |
| `base_volume` / `volume_per_block` / `max_volume` | `6.0` / `0.04` / `10.0` | 音量曲线（客户端还会乘它自己配置的 1.5） |

两份安装（`我的战雷`、`我的战雷1.1`）的 `config\trail_rework.json` 都已经插入这一块，原文件备份为
`trail_rework.json.bak-0.7.0`；不插入也能用（缺这个块就走代码里的默认值）。

### 27.6 怎么确认它生效

日志（第一次看到物理体时各一行）：

```
[trail_rework] sonic boom borrows create_flight_control's cloud: SonicBoomClientEffects.addCloud(SonicBoomCloudPayload) -> ready
[trail_rework] sonic boom ready: 7 physics body(ies) visible via Sable, cloud create_flight_control
```

第一次真的响的时候再补一行（只记一次）：

```
[trail_rework] sonic boom armed: every physics body now booms above 340 m/s (this one 21.0 blocks across -> cone radius 5.5 m)
```

`config.debug = true` 时每次音爆都会打 `speed / radius / length / volume`。缺东西的两种情况也会明说：
`sonic boom needs Sable, ...` / `sonic boom needs Create: Flight Control's cloud effect, ...`。

指令：

- `/trailrework status` 新增一行：`sonic boom=on threshold=340m/s bodies=N booms=M lastSpeed=… cloud=create_flight_control sable=ok`
- `/trailrework sonic` —— **不用真的飞到音速**：在离你最近的物理体上放一次音爆，走的是和自动触发完全相同的代码路径，
  所以看到的就是破音速时那一圈云雾（附近没有物理体时会提示）。

反射契约有专门的检查脚本（不用开游戏、不用存档）：

```
powershell -NoProfile -ExecutionPolicy Bypass -File build\handoff\trail_rework_handoff\tools\check-sonic-contract.ps1
```

它把真实的 `sable-neoforge-*.jar` + `create_flight_control-*.jar` 放进 classpath，直接调用 mod 自己的
`SableSubLevels.present()` / `SonicBoomBridge.available()`，逐条打印 `getContainer / getAllSubLevels /
logicalPose / boundingBox / toMojang / position / orientation / rotationPoint / addCloud / payload 构造器` 是否对上。
那两个 mod 升级之后先跑这个，出问题会明确指到哪一条断。

### 27.7 验收

1. 任何物理体飞到 340 m/s 以上（1 马赫）：出现一圈锥形云雾 + 音爆声，锥尖朝着飞行方向，云雾贴着体；
2. 同一趟超音速**只响一次**；减速到 325 m/s 以下再加速过 340 会再响一次；
3. 大机体 + 挂在上面的一小块：只有大机体响；
4. 站在任何物理体旁边打 `/trailrework sonic`：同样的云雾，锥尖朝你视线方向（体是停着的时候用它验风格）。

### 27.8 这次**没**做的 / 已知边界

- **只管 Sable 物理体**。普通实体、抛射物（导弹、炮弹）不在此列 —— 它们要的是尾迹，不是音爆。
- **完全依赖 create_flight_control** 画云雾。没装就只是不出现（日志会说一句），不会退化成别的效果。
- **客户端各自判定**：多人时每个客户端在自己的 tick 上判，不同玩家的画面差几个 tick；服务端不需要装本 mod，也读不到谁响了。
- **粒子量按原版**（≈3900/次）。这是那个 mod 的设计，搬运阶段不动它；`max_per_tick` 只防同一帧爆量。
- 没做「驾驶舱内减弱」之外的视角处理（原版第一人称在体上时换驾驶舱音轨，这个行为被继承下来了）。

### 27.9 留档

- jar：`dist\trail_rework-0.7.0.jar`，133542 字节，sha256 `390d8511…ecc5b0`，已装进 `我的战雷\mods` 与 `我的战雷1.1\mods`
  （两边的 `0.6.5` 已删除）
- 快照 `dist\versions\0.7.0`；`dist\trail_rework.default.json` 与 handoff 里那份同步更新
- 默认配置新增 `sonic_boom` 块 + `_notes` 四行说明；`neoforge.mods.toml` 新增两条 **optional** 依赖
  （`sable`、`create_flight_control`，软依赖：缺了只是音爆不出现）
- 新增源码：`SableSubLevels`（反射读物理体 + 局部坐标数学）、`SonicBoomBridge`（反射调用云雾）、
  `SonicBoom`（测速 / 触发 / 配置 / 指令入口）
- 测试：新增 `SonicBoomTest`（速度窗口、锥体尺寸、滞回、局部坐标逆变换、父体抑制、随包默认值），全套 **18/18 通过**
- 反射契约：`build\handoff\trail_rework_handoff\tools\check-sonic-contract.ps1` 对着真实 jar 跑通
  （`sable bridge = true` / `cloud bridge = true`，11 条签名全对）
- **本机单人存档没能进游戏验收**：`我的战雷` 里的存档在加载 Sable 的 sub-level 时崩
  （`ServerLevelPlot.load` 里 `Index 65 out of bounds for length 24`）。**已确认与本 mod 无关**——把
  `trail_rework-0.7.0.jar` 改名禁用后，同一个存档用同样的堆栈崩在同一行。真正的画面验收要靠多人服务器
  （那边没有这些坏掉的 plot），或者等 Sable 修存档兼容。

---

## 二十八、0.8.0：音爆云雾换成我们自己的锥（原版粒子全部阻断）

### 28.1 需求

1. 把原来那套音爆粒子效果**全部阻断**；
2. 用和尾迹**同一种渲染方式**，画一个**没有底**的圆锥；
3. 锥尖和原版一样指向**速度方向**，大小也和原版一样 —— **由超音速物理体的尺寸决定**。

### 28.2 阻断：掐在「撒粒子」这一层，不掐整个 `addCloud`

新增混入 `mixin/SonicCloudParticleBlockMixin`，挂在那个 mod 的
`SonicBoomClientEffects.spawnNativeCloudParticles(Minecraft, UUID, ClientCloud)` 的 **HEAD** 上直接 `cancel()`。

为什么不掐整个 `addCloud`：

| 方案 | 粒子 | 音效 | 副作用 |
|---|---|---|---|
| 掐 `addCloud` | 没了 | **也没了**（声音就在这个方法里） | 要自己重放音效 |
| 只让粒子创建失败 | 没了 | 在 | 它的参数队列 `PENDING_CLOUD_PARTICLES` 每响一次留下 3000+ 条**取不出来的垃圾**（内存一路涨） |
| **掐 `spawnNativeCloudParticles`（现在）** | 没了 | 在（含驾驶舱那一版） | 队列根本不会被填 |

两个附带设计：

- **只在 `sonic_boom.enabled = true` 时阻断**。把这个功能关掉就退回原版表现（原版粒子回来），
  出问题时有一步可回退，而不是「关掉开关之后音爆彻底没画面」。
- **`require = 0`**：那个 mod 以后改了这个方法的签名时，本混入静默失效（原版粒子回来、游戏照常启动），
  而不是开局崩。`tools/check-sonic-contract.ps1` 会检查这个描述符（现在 12 条）。

### 28.3 我们自己的锥：`SonicCone`

跟尾迹**同一套渲染层**：`SmokeRenderType.smoke()`（`POSITION_COLOR` + `QUADS`，`LEQUAL` 深度测试、
不写深度），在 `AFTER_TRANSLUCENT_BLOCKS` 的同一个批次里画。所以它被地形/物理体挡住、不自我遮挡、
不给光影包留深度——和 §26 的深度契约完全一致。

形状（逐项对齐原版粒子云，这样「大小一样」）：

| 量 | 值 | 出处 |
|---|---|---|
| 锥尖 | 锚点 + 锥长 × **1.1 × 0.54** × 速度方向 | 原版 `coneOffset` 的 `lengthOffset = length × 1.1 × (0.54 - t)` |
| 锥底 | 锚点 + 锥长 × **1.1 × (-0.46)** × 速度方向 | 同上（所以总跨度正好 = 1.1 × 锥长） |
| 锥口半径 | **1.1 ×** 配置半径 | 原版 `scaledRadius = radius × 1.1` |
| 底座 | **不画**（只有侧面），锥尖也不封口 | 本次要求 |
| 半径来源 | `clamp(物理体最大边长 × 0.26, 2.5, 14) × 尺寸倍率` | 原版公式，`SonicBoom.radiusFor` |
| 透明度 | `alpha × profile(t) × 寿命淡出`，`profile` 就是原版 `smoothPulse`（锥尖 0.82 → 中段 1.0 → 锥口 0.92） | 原版 `particleAlpha` |
| 颜色 | 由 (226,235,238) 过渡到 (255,255,255)，随 `profile(t)` 混合 | 原版 `cloudRed/Green/Blue` |
| 寿命 | 80 tick，最后 25% 线性淡出到 0 | 原版 `directionalLifeFade` |

**跟随**：锚点和朝向存成**体局部**坐标，每帧用 `renderPose(partialTick)` 变换回世界。
用每 tick 的 `logicalPose()` 会明显慢一拍——340 m/s 每 tick 就是 17 格，锥子会直接脱开机体。

### 28.4 新增的配置键（`sonic_boom` 块）

| 键 | 默认 | 含义 |
|---|---|---|
| `size_scale` | `1.1` | 原版的整体缩放（锥口半径与锥长都乘它） |
| `apex_offset` | `0.54` | 锥尖在锚点前方多少个「缩放后的锥长」 |
| `base_offset` | `-0.46` | 锥底在锚点后方多少个「缩放后的锥长」 |
| `axial_steps` | `10` | 沿轴向的圈数（透明度/颜色渐变越细越大） |
| `alpha` | `118` | 锥面基础不透明度（原版粒子的基准值） |
| `color_edge` | `[226,235,238]` | 锥面边缘/锥尖的颜色 |
| `color_center` | `[255,255,255]` | 中段最浓处的颜色 |
| `fade_start` | `0.75` | 寿命到这个比例后开始淡出 |
| `segments` | `24` | 锥面圆周分段（原版是 60..68 个粒子圈，我们用它当圆周分段） |

两份安装的 `config/trail_rework.json` 都已补上这些键（备份 `.bak-0.8.0`）。

### 28.5 怎么验（30 秒）

1. 站到任意物理体旁边，打 `/trailrework sonic` —— 立刻出现一圈**没有底**的锥，尖朝你的视线方向
   （停着的体没有速度，就用视线当朝向）；
2. 真飞到 340 m/s 以上：锥尖朝飞行方向，尺寸跟着机体大小；
3. `/trailrework status` 现在有 `cones=N` 与 `sound=create_flight_control` 两个字段。

### 28.6 这次**没**做的

- 锥面还是**纯顶点色**，没有纹理、噪声、边缘软化 —— 下一步做「我们的效果」就往这里加
  （`SonicCone.draw()` 一个方法里就是全部几何）；
- 双面可见（`NO_CULL`），所以近看会比原版粒子云更「实」，靠 `alpha` 调；
- 原版音爆粒子**彻底不再出现**，包括飞控计算机自己触发的那些（这是要求，也是 `enabled` 开关的语义）。

### 28.7 留档

- jar：`dist\trail_rework-0.8.0.jar`，140292 字节，sha256 `e1516da9…6fdc`，已装进两份安装（`0.7.0` 已删）
- 快照 `dist\versions\0.8.0`；默认配置新增 9 个键 + `_notes` 三行
- 测试 **18/18 通过**（新增：锥尖/锥底距离、1.1 倍锥口、总跨度、`profile` 三点、淡出三点、
  局部→世界→局部往返、方向往返）
- 契约检查 `tools/check-sonic-contract.ps1` 通过，**含混入目标** `spawnNativeCloudParticles`
- 画面验收仍受 27.9 那个 Sable 存档崩溃限制（本机单人进不去），要在服务器上做

---

## 二十九、0.8.1：判定改用 0.5 秒平均速度（0.5 / 0.73 / 0.89 马赫乱响的根治）

### 29.1 现象

0.8.0 在服务器上：**0.5、0.73、0.89、1.0 马赫都会响**，而且在 0.73~1.0 之间「接连响」；飞控计算机只在 1 马赫响一次。

### 29.2 两个根因

1. **拿插值位姿当速度**。0.8.0 用 `logicalPose()` 每 tick 差分。那个位姿是**插值**出来的：
   Sable 的 `SubLevelSnapshotInterpolator.getSampleAt` 在「没有下一条快照」时会做
   `beforeBefore.lerp(before, 1.0 + fraction)` —— **外推**，一次外推就能让位姿多走一整 tick 的距离。
   0.5 马赫 = 8.5 格/tick，一次外推就能测出 17 格/tick = 340 m/s，正好是「半马赫也响」。
2. **单次采样尖峰被当成真实速度**。传送修正、物理子步跳变、网络快照成批到达，都会让某一次差分出现
   几十格的位移，瞬时速度直接翻到 1 马赫以上。

### 29.3 改法（你现在提的那条：按 0.5 秒平均速度）

| | 0.8.0 | 0.8.1 |
|---|---|---|
| 位置来源 | `logicalPose()`（**插值**，含外推） | **服务端快照** `SubLevelSnapshotInterpolator.buffer` 的最新一条（不经插值） |
| 速度 | 3 tick 窗口挑最长跨度 | **时间窗平均**：窗口内最老 → 最新 的位移 ÷ tick 差，默认 **10 tick = 0.5 秒** |
| 窗口没铺满 | 有 1 条样本就开始算 | **不报速度**（刚加载/刚分裂的体不会立刻响） |
| 尖峰 | 直接进均值 | 单段位移 > `max(1000 m/s, 3×阈值)` → 判为传送/修正，**清空历史重铺窗口** |
| 触发 | 一次超阈值就响 | 仍要求**连续两个**窗口平均都在阈值以上 |

数字感：340 m/s 的体在 0.5 秒里走 **170 格**；一个 30 格的尖峰摊进去只值 **0.18 马赫**。

代价：破音速那一下会比实际**晚约 0.25~0.5 秒**（平均的固有延迟）。想更跟手就把
`sonic_boom.average_ticks` 调到 4~5；想更稳就加大。

### 29.4 顺带：认领飞控计算机自己判定的音爆

0.8.1 新增混入 `SonicBoomCloudPayloadMixin`，挂在 `SonicBoomCloudPayload.read(RegistryFriendlyByteBuf)`
的 `RETURN`（这是**客户端解包**的唯一入口，也是唯一一个「不把 payload 类型写进方法签名就能拿到 payload」
的位置：`CallbackInfoReturnable` 的返回值就是那条记录）。

于是这个功能变成真正的「依赖型」：

- **装了飞控计算机且勾了音爆**的体：判定权在它的服务端 handler（真实物理速度，1 马赫准），
  它发 payload → 我们只负责**画锥**，声音由它自己的 `addCloud` 放；
- **其它体**：我们自己的判定（同一套阈值/滞回/冷却/父体抑制 + 0.5 秒平均）画锥、放音；
- 两条路径用 `LAST_BOOM` 互斥：同一趟超音速，谁先响，另一边就跳过，不会出现双锥或双声。

### 29.5 配置

`sonic_boom` 新增一个键：

| 键 | 默认 | 含义 |
|---|---|---|
| `average_ticks` | `10` | 判定用的平均窗口（tick），10 = 0.5 秒 |

### 29.6 怎么验

- `/trailrework status` 多一个字段：`avg=10t`；
- **0.5 / 0.8 马赫巡航：不该响**（这是这一轮的核心验收）；
- 过 1 马赫：响一次；减速到 325 以下、再加速过 340：再响一次；
- 装了飞控计算机的机体：仍然只有**一次**，声音来自它、锥来自我们。

### 29.7 留档

- jar：`dist\trail_rework-0.8.1.jar`，144003 字节，sha256 `4020d311…d5cd`，已装进两份安装（`0.8.0` 已删）
- 快照 `dist\versions\0.8.1`；默认配置新增 `average_ticks`；两份 live config 同步（备份 `.bak-0.8.1`）
- 测试 **18/18 通过**，新增/改写：恒速 340、0.5 马赫 170、窗口未铺满不测、尖峰清窗、尖峰后重新铺满、
  同一快照不重复计数
- 契约检查 **14 条**全过（新增 `getInterpolator` / `buffer` / `Snapshot.gameTick` / `Snapshot.pose` /
  `SonicBoomCloudPayload.read`）

---

## 三十、0.8.2：判定窗口 0.25 秒、锥前移 4 格、整体 0.75 倍

### 30.1 三个改动

| 需求 | 改法 | 键（`sonic_boom`） |
|---|---|---|
| 平均窗口缩到 **0.25 秒** | 默认 `average_ticks` 10 → **5** | `average_ticks: 5` |
| 位置太靠后，**往前移 4 格**（沿锥尖方向） | 新键 `forward_offset`，默认 **4.0 格**，加在**体局部坐标**里（跟着机体转） | `forward_offset: 4.0` |
| 形状太大，缩到 **0.75 倍** | `size_multiplier` 默认 1.0 → **0.75**（半径和锥长一起缩，形状比例不变） | `size_multiplier: 0.75` |

为什么锚点会「偏后」：锚点取的是物理体**外接盒中心**，而机体、喷口、激波面其实都在重心之前，
所以原位置看着落后。前移是在 `SonicCone.spawn()` 里做的（`anchorWithOffset`），
**飞控计算机自己判定的那次音爆也走同一条路**，两条路径的前移量一致。

### 30.2 缩完之后的绝对尺寸（20 格机体）

| 量 | 0.8.1 | 0.8.2 |
|---|---|---|
| 半径 | 5.2 | **3.9** |
| 锥长 | 4.06 | **3.04** |
| 锥口半径（×1.1） | 5.72 | **4.29** |
| 总跨度（锥尖到锥底） | 4.46 | **3.35** |

60 格的巨物：半径夹到 14 后乘 0.75 = **10.5**，锥口 **11.55**。

### 30.3 0.25 秒够不够稳

尖峰防护不依赖窗口长度（单段位移 > `max(1000 m/s, 3×阈值)` 就清窗重铺 + 连续两个窗口才触发），
所以把窗口从 10 tick 缩到 5 tick 只是让**跟手**变好（破音速那一下只晚约 0.12~0.25 秒），
不会把 0.5 马赫乱响带回来。嫌还不够快就调到 3~4 tick；嫌抖就回到 8~10。

### 30.4 留档

- jar：`dist\trail_rework-0.8.2.jar`，144249 字节，sha256 `357962de…75b3`，已装进两份安装（`0.8.1` 已删）
- 快照 `dist\versions\0.8.2`；默认配置新增 `forward_offset`，并把 `average_ticks` 改 5、
  `size_multiplier` 改 0.75；两份 live config 同步（备份 `.bak-0.8.2`）
- 测试 **18/18 通过**，新增：默认窗口 5、默认 0.75 倍、默认前移 4 格、前移沿锥尖方向（+X 与 +Z 两个朝向）、
  0.75 倍之后的半径/锥长/锥口/巨物夹取
- 契约检查 **14 条**全过（反射面这一轮没动）

---

## 三十一、0.8.3：把「前移到底生效没有」变成可观测的

### 31.1 现场

0.8.2 加了 `forward_offset = 4.0`（沿锥尖/速度方向把整个锥前移），实测反馈「没生效」。

### 31.2 先证明代码路径

`SonicCone.spawn()` 是**两条路径（我们自己的触发 + 认领飞控计算机的 payload）唯一的建锥入口**，
前移就加在那里，落在锥的**体局部锚点**上：

```
anchorWithOffset(localAnchor, localForward, settings.forwardOffset, OFFSET_ANCHOR);
```

新增的断言（`SonicBoomTest`）直接钉这一步，而不是只测公式：

```
  default forward offset                         4.0000
  forward offset moves x                        14.0000     （(10,2,-3) 朝 +X 移 4 格）
  forward offset along z                         1.0000     （朝 +Z 时移的是 z）
  spawn keeps a cone                             true
  spawn stores the shifted anchor z              7.0000     （局部 z=3 的锚点，spawn 之后是 7）
```

`spawn stores the shifted anchor z = 7.0` 就是结论：**前移确实写进了锥的锚点**（3 + 4）。
渲染端 `SonicCone.render` 只做 `toWorld(pose, cone.lx, cone.ly, cone.lz)`，没有任何地方会把它减回去。

### 31.3 新增：一眼看出生效值的诊断行

`/trailrework status` 多一行（顺手也能看出锥的朝向和尺寸对不对）：

```
[trail_rework] cone fwd=4.0m anchor=(1.23, -0.40, 6.02) forward=(0.02, 0.01, 1.00) r=3.90 l=3.04 age=17/80
```

- `fwd` = 这一次 spawn 读到的配置值（如果配的是 0 就会显示 0.0m）；
- `anchor` = **已经加上前移之后**的体局部锚点；
- `forward` = 锥尖方向（体局部，单位向量）；
- `r` / `l` = 半径 / 锥长，`age/life` = 已经活了多久。

### 31.4 如果你那边还是看不出来

1. 打 `/trailrework status`：`fwd` 必须是 4.0m。若是 0.0m，说明配置里 `sonic_boom.forward_offset` 被写成 0；
2. 把 `forward_offset` 临时改成 **20** 存盘（热加载），再放一次 `/trailrework sonic`：
   锥会整体跳到机体前方 20 格——看得见就说明链路正常，再改回 4；
3. 注意观察角度：4 格是沿**速度方向**的平移，正前方第一人称看几乎是沿视线方向的，
   前后差别最不明显；开第三人称或从侧面看最清楚。

### 31.5 留档

- jar：`dist\trail_rework-0.8.3.jar`，144897 字节，sha256 `316c572e…cd6b`，已装进两份安装（`0.8.2` 已删）
- 快照 `dist\versions\0.8.3`
- 测试 **18/18 通过**，新增 4 条前移断言（含 spawn 落盘）
- 只加诊断与断言，几何/配置行为与 0.8.2 完全一致


## 三十二、0.8.4：音爆效果调整器（按物理体簇改大小 / 前移 / 实时预览）

### 32.1 要做什么

用户要一个「音爆效果调整器」：放在飞控学物品那一栏、铁锭图标；拿在手上**右键物理体簇**（电机/焊接连起来的
那几个物理体）就打开那个簇的调节页面；页面上三件事：**音爆云大小**、**前移/后移格数**、**预览（勾选框）**。

### 32.2 关键决定：它为什么是「铁锭 + custom_data」，而不是新注册的物品

这个 mod 是纯客户端的（`dist = CLIENT`），而玩家是在**别人没装这个 mod 的服务器**上玩。

真去 `DeferredRegister` 一个 `trail_rework:sonic_adjuster`，等于往客户端物品注册表里多加一个 id：服务端不认识
这个 id，从创造栏往外拖（`ServerboundSetCreativeModeSlotPacket`）或任何一次物品栏同步，轻则物品凭空消失，
重则服务端按「未知注册 id」解包失败直接掉线。

所以调整器是**原版铁锭 + 一个原版数据组件当记号**：

```
minecraft:iron_ingot[custom_data={trail_rework_adjuster:1}]
```

- 图标就是铁锭（正是需求）；
- 服务端把它当「改过名的普通铁锭」原样存进物品栏，怎么同步都不会出事；
- 客户端靠 `custom_data` 里的记号认它，**改名、附魔都去不掉**这个记号（所以玩家改名字也不会弄坏工具）；
- 另加 `custom_name = 音爆效果调整器` 和 `enchantment_glint_override`，一眼能认出来。

「放进飞控物品那一栏」纯属**本地界面行为**：NeoForge 的 `BuildCreativeModeTabContentsEvent` 在客户端打开
创造界面时会触发（`CreativeModeInventoryScreen` → `CreativeModeTabs.tryRebuildTabContents`），
只要往「命名空间 = `create_flight_control`」的那一栏里 accept 一个上面的栈就行（飞控学那一栏的 translation key
是 `itemGroup.create_flight_control.main`，命名空间确认过）。服务器完全不知道这件事。

获取方式：`/trailrework adjuster` —— 创造模式直接塞进当前快捷栏格；生存就打印一条纯净服也能用的命令：

```
/give @s minecraft:iron_ingot[custom_data={trail_rework_adjuster:1}]
```

### 32.3 物理体簇怎么认（客户端只有几何）

服务端物理的约束图（Sable 的 fixed 约束 / Synaxis 的电机）**不会同步到客户端**，客户端只拿得到每个物理体的
位姿和包围盒。所以簇按几何算：

> 两个物理体的**外接盒间距** ≤ `sonic_boom.cluster_link_distance`（默认 2.5 格）就连一条边，然后取连通分量。

焊接是贴着的（间距 0），电机两头一般也就 1~2 格，默认值够用。簇的键 = **簇里最小的 UUID**（按字符串比，跨会话
可复现）；查设置时不是精确匹配一个键，而是按簇成员逐个试，所以簇里加/拆一个体、设置还跟着走。

已知近似：两架停得极近（盒间距 ≤ 2.5）的飞机会被算成一簇。想更严格就把 `cluster_link_distance` 调小
（0 = 只并盒子真的重叠的）。调节页面第一行会写「物理体簇 N 个」，并过头了一眼就能看出来。

### 32.4 页面

300×186 的小面板，居中；**不压暗世界**（`renderBackground` 是空的）、**不暂停游戏**（`isPauseScreen` = false），
因为预览要能看见外面的锥，而且要跟着机体动：

| 控件 | 范围 / 行为 |
|---|---|
| 音爆云大小 | ×0.25 … ×4.00，步长 0.05（乘在全局半径上） |
| 音爆云前移 | −32.0 … +32.0 格，步长 0.5，沿锥尖/速度方向 |
| 预览音爆云 | 勾选框；勾上每帧把当前参数喂给 `SonicCone.preview`，拖动滑块立刻变形 |
| 重置 | 回到全局配置值（等于删掉这个簇的记录） |
| 完成 | 关页面（ESC 同效） |

预览的朝向优先用这个体**当前的速度方向**（和真正音爆时一致）；停着的体没有速度，退回体的局部 +X 轴，
至少能看出「前移」是往哪边挪。

### 32.5 数据存哪

`config/trail_rework_sonic_profiles.json`（纯客户端，不联网、不同步）：

```json
{
  "version": 1,
  "profiles": {
    "0d0a5d3e-....": { "size": 1.250, "forward": 6.000 }
  }
}
```

- `size`：在 `radius_scale / min_radius / max_radius / size_multiplier` 算出来的半径上**再乘一次**；
- `forward`：**替换** `forward_offset`（不是叠加）；
- 改动即时进内存（下一次音爆就用新值），文件最多 1 秒写一次；关页面 / 退出世界立刻写；
- 没有记录的簇一律用全局配置，所以「删掉这个文件」= 全部回到出厂设置。

### 32.6 生效路径

`SonicCone.spawn()` 是**两条触发路径（我们自己的触发 + 认领飞控计算机的 payload）唯一的建锥入口**，
簇参数就加在那里：

```java
double offset = SonicProfiles.forwardFor(body, settings.forwardOffset);  // 簇的前移，没有就全局
double scale  = SonicProfiles.sizeFor(body);                             // 簇的大小倍率，没有就 1.0
anchorWithOffset(localAnchor, localForward, offset, OFFSET_ANCHOR);
... radius * scale, length * scale
```

所以 `/trailrework sonic` 手放的那一发也用簇参数（方便调完立刻验）。

### 32.7 新增配置

`sonic_boom` 块里两个新键（两份安装的 config 都已经补上这两行，值就是默认值）：

```
"cluster_link_distance":  2.5,
"adjuster_tab":  "create_flight_control",
```

`/trailrework status` 多两行：

```
[trail_rework] sonic profiles=1  0d0a5d3e=x1.25 / +6.0m
[trail_rework] adjuster=iron_ingot[custom_data={trail_rework_adjuster:1}]  tab=create_flight_control  added=1  lastPick=0d0a5d3e/5
```

`cone …  preview=on r=4.88 l=3.80 fwd=+6.0` 也会出现在锥那一行里（预览开着的时候）。

### 32.8 测试

`SonicBoomTest` 新增 15 条断言，全部无头：

```
  cluster gap between two welded bodies          2.0000
  cluster of a chain of three                    3.0000
  a stricter link distance splits the chain      1.0000
  the cluster key is the smallest member uuid    true
  stored profile count                           1.0000
  size lookups go through the cluster            2.0000
  an untouched body keeps the global forward     4.0000
  profile survives a reload                      2.0000
  resetting to the global values drops the entry 0.0000
  cluster size doubles the cone radius           6.0000
  cluster forward offset moves the anchor       13.0000
  an unprofiled body keeps the global offset     7.0000
  size slider at the far right                   4.0000
  forward slider round trip (-12.5)            -12.5000
  size slider quantises to 0.05                  1.2500
```

### 32.9 留档

- jar：`dist\trail_rework-0.8.4.jar`，166601 字节，sha256 `30bd290e…d408`，已装进两份安装（`0.8.3` 已删）
- 快照 `dist\versions\0.8.4`
- 配置备份：`trail_rework.json.bak-0.8.3`（两份安装各一份）
- 测试 **18/18 通过**（新增 8 条不变量登记到 `run-tests.ps1`）
## 三十三、0.8.5：锥度（0 = 圆面、1 = 针）与预览锥尖朝向

### 33.1 现场

0.8.4 的调整器能用了（用户：「可以调整」），追加两个功能：
①「预览音爆云」后面要能选**锥尖朝向（东/西/南/北）**；② 圆锥形状要可调**胖瘦**。随后定名：界面上叫**锥度**，
**锥度为 0 就变成一个圆面，为 1 就是一根针**，步长 **0.05**。

### 33.2 锥度怎么参数化

锥度 t ∈ [0, 1]，步长 0.05，默认 0.5（= 出厂外形）。锥长按下式算：

```
锥长 = 半径 × length_scale × 32 × t⁵
```

| t | 锥长倍率 | 看起来 |
|---|---|---|
| 0.00 | 0 | **圆面**（锥长归零，锥面塌成一张垂直于朝向的盘） |
| 0.25 | 0.031 | 几乎还是圆面 |
| 0.50 | 1.000 | **出厂锥形**（和没装调整器时一模一样） |
| 0.75 | 7.594 | 细长锥 |
| 1.00 | 32.0 | **针**（20 格机体约 97 格长） |

- 五次方是刻意的：只有 t⁵ 能同时满足「0.5 正好 = 1.0（否则默认外形得靠硬编码）」+「0 正好 = 0」+「1 到一个明显是针的量级」；
- 锥**口半径不动**，只改锥长，所以「大小」和「锥度」互不干扰；
- 低段（<0.35）是圆面附近的微调，高段（>0.8）才迅速抽长。

**圆面是怎么画出来的**：我们的锥本来就只有侧面、没有底盖。锥长 = 0 时锥尖与锥底重合，那圈同心环就落在同一个
平面上，于是自然成了一张圆盘。0.8.5 里 `SonicCone.draw()` 特意**不再因为「长度为 0」提前 return**：

```java
Vec3 span = base.subtract(apex);
if (span.lengthSqr() < 1.0E-10) {
   span = Vec3.ZERO;          // 锥度 0：退化成一张垂直于朝向的圆面，而不是什么都不画
}
```

烟层是 `NO_CULL`，所以圆面正反两面都看得见。

### 33.3 预览锥尖朝向（东/南/西/北）

「预览音爆云」勾选框右边多一个按钮 `锥尖朝向  东 ▸`，点一下循环 东 → 南 → 西 → 北（+X / +Z / −X / −Z）。

- **只影响预览**。真实音爆永远朝**速度方向**（物理上只能这样：破音速才有锥，那时必然有速度）；
  预览是「如果它朝这个方向飞」，所以能在停机坪上按机头方向摆好再看形状；
- 实现：`SonicCone.preview(..., dx, dy, dz)` 存的是**世界方向单位向量**；渲染时
  `directionToLocal`（转进体坐标）→ 在体坐标里加前移 → `directionToWorld`（转回世界），
  净效果是「世界方向不变，但锚点仍跟着机体的插值位姿走」，所以机体在动时预览不卡顿；
- 顺手补掉了 0.8.4 写的「已知边界」：停着的机体不再退回体局部 +X，而是有确定朝向。

### 33.4 界面

面板从 186 高长到 **200**，三个滑块 + 勾选行（勾选框 + 朝向按钮）+ 重置/完成：

| 控件 | 文案 / 范围 |
|---|---|
| 滑块 1 | `音爆云大小  ×1.00`（0.25…4.00，步长 0.05） |
| 滑块 2 | `音爆云前移  +4.0 格`（−32…+32，步长 0.5） |
| 滑块 3 | `锥度  0.50（0 圆面 · 1 针）`（0…1，步长 0.05） |
| 勾选 | `预览音爆云`（默认勾上） |
| 按钮 | `锥尖朝向  东 ▸`（循环四个方向） |
| 按钮 | `重置` / `完成` |

滑块 3 悬停有 tooltip：「锥度：0 = 塌成圆面，0.5 = 出厂锥形，1 = 细长得像一根针（锥口半径不变）」。

### 33.5 存储

`config/trail_rework_sonic_profiles.json` 升到 v3：

```json
{
  "version": 3,
  "profiles": {
    "0d0a5d3e-....": { "size": 1.250, "forward": 6.000, "taper": 0.450, "apex": "east" }
  }
}
```

- `taper` 直接存 0..1 的锥度（人看/手改都直观）；运行时按 `32 × t⁵` 换成锥长倍率；
- 读文件时若只见到旧键 `"shape"`（0.8.5 中间试验版写过锥长倍率），按反函数 `t = (shape/32)^0.2` 换算；
- 出厂值（size 1.0 / forward = 全局 / taper 0.5 / apex east）不会落盘：改成出厂值就等于删掉这条记录。

### 33.6 测试

`SonicBoomTest` 的调整器用例从 15 条扩到 33 条，新增的关键几条：

```
  taper becomes a length multiplier              7.5938     （t=0.75 → 32×0.75⁵）
  taper 0.5 is the stock cone                    1.0000
  taper 0 has no length at all                   0.0000
  taper 1 is 32x the stock length               32.0000
  stock length maps back to taper 0.5            0.5000
  spawn accepts a flat disc                      true
  taper 0 collapses the cone length              0.0000     （锥长真的是 0，不是「不画」）
  taper 0 leaves the mouth radius alone          3.0000
  spawn accepts a needle                         true
  taper 1 makes the needle 32x long             74.8800     （2.34 × 32）
  taper slider snaps to 0.05                     0.5500
  taper survives a reload                        0.7500
  east is +x / south is +z / west is -x / north is -z
```

`run-tests.ps1` 里登记了 15 条调整器不变量（新增 7 条锥度/朝向）。

### 33.7 留档

- jar：`dist\trail_rework-0.8.5.jar`，169830 字节，sha256 `8ffc8a4d…d29fc`，已装进两份安装（`0.8.4` 已删）
- 快照 `dist\versions\0.8.5`
- 测试 **18/18 通过**
## 三十四、0.8.6：修预览方位循环 + 锥面浓度由深到浅 + 边缘羽化

### 34.1 现场

用户报告两件事（范围界定：只碰预览方位与音爆云视觉，气动尾迹/导弹尾迹不动）：

1. **预览方位循环失效**：本该 东/西/南/北 循环，点到「北」之后再点回不到「东」；
2. **锥面看着是「一张没有厚度的纸」**，边缘突兀。要求浓度由内（锥尖）到外（圆口边缘）由深到浅、连续过渡，
   并且对外部做羽化，让它看起来有厚度。

### 34.2 问题一：方位循环为什么卡死，怎么修的

**根因**（`SonicAdjustScreen.cycleApex()`）：

```java
this.apex = SonicProfiles.clampApex(this.apex + 1);   // ← 错在这里
```

`clampApex` 是「夹到合法范围」的函数（`min(apex, 3)`），不是取模。于是 `3 + 1 = 4` 被夹回 **3**，
到「北」就永远停在那儿了。

**修法**：新增 `SonicProfiles.cycleApex(current, step)`，用 `Math.floorMod`：

```java
static int cycleApex(int current, int step) {
   return Math.floorMod(clampApex(current) + step, APEX_NAMES.length);
}
```

- `+1` = 东→西→南→北→东…；`-1` = 反向；任何越界都绕回来，连 `step = ±1000` 都不会越界；
- 顺带把数组顺序改成用户要求的 **东 / 西 / 南 / 北**（向量 +X / −X / +Z / −Z）：
  `APEX_KEYS = {"east","west","south","north"}`。存档按**名字**读写，所以旧文件里的 `"apex": "south"` 依旧正确对应；
- 按钮换成 `ApexButton extends Button`：**左键下一个、右键上一个**（原版 `Button` 只放行 0 号键，
  `isValidClickButton` 只认左键，所以覆写 `mouseClicked` 接 1 号键）。两个方向都走同一个取模函数。

### 34.3 问题二：浓度分布（锥尖最深 → 锥口最浅）

**代码路径**：`SonicCone.draw()` → `ringAlpha()` / `ringColor()` → 顶点色（`POSITION_COLOR` 四顶点插值）。
**没有改着色器**——浓度本来就是逐顶点 alpha，GPU 在四顶点之间线性插值，天然连续。

老曲线是照抄飞创的 `smoothPulse`：锥尖 0.82 → 中段 1.00 → 锥口 0.92（中段最浓、两头略淡），
所以「内部深、外侧浅」根本看不出来。0.8.6 换成单调的浓度曲线：

```
density(t) = density_apex + (density_mouth − density_apex) × smoothstep(0, 1, t)
锥尖 t=0 → 1.00（最浓）    中段 t=0.5 → 0.65    锥口/圆面边缘 t=1 → 0.30（最淡）
```

- 用 `smoothstep` 而不是线性：两端导数为 0，锥尖和锥口都没有折角，视觉上不会出现「浓度拐点」；
- 颜色也跟着浓度走：`densityBlend` 把浓度归一化，锥尖偏纯白（最浓），锥口回到 `color_edge`（偏冷的白），
  所以「深」不只是更不透明，也更亮；
- 参数：`density_apex = 1.0`（= 用 `alpha`）、`density_mouth = 0.30`。
  取 0.30 的理由：再低（试过 0.15）锥口会在羽化晕边可见之前就消失，边缘开始闪；0.3 还能看清圆口轮廓。

### 34.4 问题三：边缘羽化（让它有厚度）

**做法：几何分层**（不动 shader）。同一根轴上画 `feather_layers` 层同轴锥壳，
第 k 层（`position = k / layers`）：

```
半径倍率 = 1 + feather_spread × position        （外层更宽）
alpha 权重 = (1 − position) ^ feather_falloff    （外层更淡，再按总权重归一化）
```

三层（默认）的归一化权重约 **0.576 / 0.313 / 0.111**，半径 1.000 / 1.073 / 1.147：

- 视线穿过锥面时，**中间（靠近锥尖轴线）会叠到全部三层**，越往外叠得越少、越淡 —— 于是轮廓上出现
  「内深外浅、往外渐隐」的过渡带，单层纸片感消失，看起来是一层有厚度的雾壳；
- 锥口那一圈同理：核心锥口之外还有两层更大的淡锥口 → 圆口边缘自带一圈柔和晕边（20 格机体约 0.9 格）；
- 锥尖处三层收敛于同一点，所以尖部依旧锐利、浓度最大（正好和问题二呼应）；
- 归一化保证**整体浓度不比 0.8.5 更浓**（核心叠加后约 0.41 不透明度，老的单层是 0.46），
  只是把「均匀的一张纸」换成了「中心实、边缘虚」的分布。

参数取值理由：

| 参数 | 值 | 理由 |
|---|---|---|
| `feather_layers` | 3 | 1 = 老的单层硬边；2 能看出层与层的接缝；3 肉眼看不出分层；4 以上几何量翻倍但没差别 |
| `feather_spread` | 0.22 | 最外层锥口比核心宽 22%（20 格机体 ≈ 0.9 格晕边），够软又不糊 |
| `feather_falloff` | 1.5 | 外层权重 0.31 / 0.11，衰减够快才不整体发灰；再大（2.5）外层几乎不可见，等于没羽化 |
| `density_apex` / `density_mouth` | 1.0 / 0.30 | 见 34.3 |

几何量：每帧每锥 `segments × axialSteps × layers = 24 × 10 × 3 = 720` 个 quad（老版 240）。锥只在破音速的那几秒存在，
且每 tick 最多放 2 个，开销可忽略。

### 34.5 新增配置（都在 `sonic_boom` 块）

```
"density_apex":   1.0,
"density_mouth":  0.3,
"feather_layers": 3,
"feather_spread": 0.22,
"feather_falloff": 1.5,
```

把 `feather_layers` 设成 1 就完全回到 0.8.5 的单层外观（用于对比）；
把 `density_mouth` 调到接近 1.0 就是「均匀的一张纸」（老观感）。

### 34.6 测试

`SonicBoomTest` 新增/改写的断言（全部无头）：

```
  density at the apex (deepest)                  1.0000
  density at the mouth (faintest)                0.3000
  density halfway                                0.6500
  density drops from 0.25 to 0.75                0.4812
  largest density jump over 200 steps            0.0052     （0..1 切 200 段，最大跳变 0.5%——连续、无突变）
  density never rises                            1.0000
  colour blend is white at the apex              1.0000
  colour blend is the edge tone at the mouth     0.0000
  feather weight of the core                     1.0000
  feather weight of the outer hull               0.1925
  feather radius of the outer hull               1.1467
  three unnormalised feather weights             1.7368
  normalised core weight                         0.5758
  normalised outer weight                        0.1108
  north wraps back to east                       true       （问题一的验收）
  east wraps back to north backwards             true
  five forward clicks from north land on east    true
  four forward clicks return home                0.0000
  four backward clicks return home               0.0000
  100 forward clicks stay in range               true
  1000 backward clicks stay in range             true
  the cycle runs east then west / west then south / south then north
```

`run-tests.ps1` 里调整器+音爆云的不变量从 15 条扩到 22 条（新增 7 条浓度/羽化）。

### 34.7 留档

- jar：`dist\trail_rework-0.8.6.jar`，172085 字节，sha256 `aa6e3b22…a6eb`，已装进两份安装（`0.8.5` 已删）
- 快照 `dist\versions\0.8.6`
- 测试 **18/18 通过**
- 未改动：气动尾迹、导弹尾迹与连接逻辑、音爆触发判定、锥度/大小/前移的既有行为
## 三十五、0.8.7：云雾沿锥面由锥尖向圆边流动

### 35.1 现场

0.8.6 把浓度做成了「锥尖深 → 锥口浅」的静态分布，用户要的是它**动起来**：云雾由锥尖处向圆边处流动。

### 35.2 做法：在 alpha 上叠一层往外走的波纹

代码路径还是 `SonicCone.draw()` → `ringAlpha()`，在浓度与羽化权重之间**再乘一个流动系数**：

```
flow(t, τ)  = 1 − amount + 2·amount · puff
puff        = 0.5 + 0.5 · sin(2π (flow_waves · t − flow_speed · τ))
alpha       = alpha × density(t) × flow(t, τ) × featherWeight × lifeFade
```

- `τ` = `(游戏 tick + partialTick) / 20` 秒（`SonicCone.flowTime()`），所以 60 fps 下每帧都在走，不是一 tick 一跳；
- 等相位点的位置 `t = 常数 + (flow_speed / flow_waves)·τ`，**随 τ 增大**——波纹朝锥口（外）走，这就是「锥尖流向圆边」；
- 平均值正好 1.0（`puff` 是 0..1 的正弦），所以**整体浓度/外观不变**，只是把静态的浓度分布搅成流动的；
- `t = 0`（锥尖）到 `t = 1`（锥口/圆面边缘）全程都乘，所以锥度 = 0 的那张圆面同样是从中心往外流的同心波纹。

### 35.3 参数（`sonic_boom` 块）

| 参数 | 默认 | 理由 |
|---|---|---|
| `flow_enabled` | `true` | 关掉立刻回到 0.8.6 的静态分布（对比用） |
| `flow_speed` | `0.9` | 每秒扫过 0.9 个波长，约 1.1 秒走完一个完整波长——比这快会看成闪烁，慢于 0.4 又像没动 |
| `flow_waves` | `1.6` | 锥面上同时 1.6 个波长：既有「一波接一波」的节奏，又不会碎成条纹 |
| `flow_amount` | `0.35` | alpha 在 0.65…1.35 倍间起伏；再大锥尖会出现明显的明暗呼吸，再小看不出流动 |

分段数：流动是按**环**算 alpha 的（环与环之间由 GPU 线性插值），所以环太少波纹就成了台阶。
渲染器在流动开启时把 `axial_steps` 自动抬到 **至少 24 段**（`Math.max(steps, 24)`），
`flow_waves` 想开到 3 以上请把 `axial_steps` 也调高（40~64），否则一个波长只落到几个环上。
几何量：24 段 × 24 圈 × 3 层羽化 = 1728 quad/锥（0.8.6 是 720），锥只在破音速那几秒存在且每 tick 最多 2 个，可忽略。

### 35.4 一并修掉的小问题

0.8.5 起「锥度 = 0 的圆面」在**预览**里看不到：`renderPreview` 原来有一道 `previewLength < 1e-3` 就 return 的守卫，
而锥度 0 时预览长度真的是 0。0.8.7 把这道守卫去掉（真正的建锥路径本来就没有），所以现在预览也能看到圆面。

### 35.5 测试

```
  flow low edge is 1 - amount                    0.6500
  flow high edge is 1 + amount                   1.3500
  flow averages to 1.0                           1.0155     （采样偏差，均值≈1 说明整体浓度没被抬高）
  flow drift per second                          0.5625     （= flow_speed / flow_waves）
  flow keeps its phase while travelling outward  0.0000     （0.5 秒后同一相位出现在更靠外的位置）
  the crest moves toward the mouth in 0.25 s     0.1410     （波峰确实朝圆口走）
  flow off is a flat 1.0 / flow amount 0 is flat 1.0000
```

`run-tests.ps1` 里音爆云的不变量从 7 条扩到 12 条（新增 5 条流动）。

### 35.6 留档

- jar：`dist\trail_rework-0.8.7.jar`，173036 字节，sha256 `89b36b87…f611`，已装进两份安装（`0.8.6` 已删）
- 快照 `dist\versions\0.8.7`；两份 config 已补上 4 个 `flow_*` 键（备份 `.bak-0.8.6`）
- 测试 **18/18 通过**
- 未改动：气动尾迹、导弹尾迹与连接逻辑、音爆触发判定、锥度/大小/前移/朝向的既有行为
## 三十六、0.8.8：流动提速（0.9 → 4.0 波长/秒）

### 36.1 现场

0.8.7 的流动做出来了，但用户嫌慢：「流动速度要很快」。

### 36.2 改动

只动一个数（外加它落地的四处）：

```
sonic_boom.flow_speed:  0.9  →  4.0
```

`flow_speed` 的单位是「每秒扫过多少个波长」，所以

| flow_speed | 一波穿过锥面 | 锥面上的流动速度 | 观感 |
|---|---|---|---|
| 0.9（0.8.7） | 1.11 秒 | 0.56 锥长/秒 | 慢慢渗 |
| **4.0（0.8.8）** | **0.25 秒** | **2.5 锥长/秒** | **哗一下冲出去** |
| 10 以上 | 0.1 秒 | 6 锥长/秒 | 开始像频闪，不建议 |

- 空间频率没变（`flow_waves = 1.6`），所以不会因为加速变成条纹；
- 4 Hz 的明暗变化远低于人眼闪烁融合阈值（10~20 Hz），所以看到的是「连续的快速外流」，不是闪烁；
- 想再快就调 `flow_speed`（上限 20），但 10 以上会开始像频闪；想更「湍流」一点就把 `flow_waves` 提到 2.5~3，同时把 `axial_steps` 提到 40 以上。

### 36.3 测试

新增两条锁出厂速度（改动是有意的、不是手滑）：

```
  shipped flow speed                            4.0000
  shipped flow speed in cone lengths per second  2.5000
  config flow_speed                              4.0000   （随包默认配置）
```

相位/波峰那几条断言改成用一套**固定参数**（0.9 / 1.6）的探针实例，
这样以后调出厂速度不会把这些断言带崩（0.8.7 时它们直接吃默认值，提速后波峰会整波错位）。

### 36.4 留档

- jar：`dist\trail_rework-0.8.8.jar`，173025 字节，sha256 `da746e48…5362`，已装进两份安装（`0.8.7` 已删）
- 两份 config 的 `flow_speed` 已改成 4.0（备份 `.bak-0.8.7`）
- 测试 **18/18 通过**
## 三十七、0.8.9：圆锥填满体积（浅→深→浅）+ 噪声不规则流动（取消环带）

### 37.1 先定位：0.8.8 的音爆云到底是什么

| 层 | 实现 |
|---|---|
| 渲染批次 | `SmokeRenderType.smoke()` = `POSITION_COLOR + QUADS`、`TRANSLUCENT_TRANSPARENCY`、`NO_CULL`、`LEQUAL` 深度测试**且不写深度**，配自己的 core shader（不动原版 shader） |
| 几何 | `SonicCone.draw()` 里的圆锥台环带（**没有底盖**） |
| 外观来源 | **只有顶点色 + 圆环排列** —— 没有材质、没有贴图、没有粒子、没有模型 |
| 羽化 | `feather_layers = 3` 层同轴锥壳，半径 ×1.0 / 1.073 / 1.147，权重 0.576 / 0.313 / 0.111 |
| 沿轴浓度 | `density(t)`：锥尖 1.0 → 锥口 0.30（`smoothstep`） |
| 流动 | `flow()`：`alpha × (1 - a + 2a·(0.5 + 0.5·sin(2π(waves·t - speed·time))))` |

两个要害，正好就是本次需求的两条：

1. **空面**：3 层壳之间没有任何几何，一条穿过锥心的视线只穿 6 次壳，所以「内部」和轴向剖面完全是平的
   （0.8.8 的弦上累计不透明度 = 0.646 / 0.646 / 0.646，从轴心到锥面一个数）。
2. **规则环带**：`flow()` 只依赖 `t`，而**一整圈取同一个 t** → 一圈 alpha 完全相同 → 等值线是同心正圆，
   随时间一圈圈往外扩。这就是要禁掉的「规则圆环状扩张」。

### 37.2 改动文件 / 函数

| 文件 | 函数 / 字段 | 作用 |
|---|---|---|
| `SonicCone.java` | `draw()` | 重写：先建**逐顶点网格**（位置 / 颜色 / alpha），再按层连四边形 |
| | `buildShells()` / `volumePosition()` | 把 alpha 预算切成「体积层 + 表面羽化层」两张表 |
| | `radialDensity()` | 径向浓度曲线 `(1 - p²)^falloff` → 浅→深→浅 |
| | `cumulativeOpacity()` | 弦上累计不透明度（纯函数，专门给测试验剖面） |
| | `cloudNoise()` `cloudNoiseCoarse()` `cloudNoiseFine()` | 噪声主入口 + 两个八度（拆开才能精确验流向） |
| | `alongCoordinate()` `aroundCoordinate()` `acrossCoordinate()` | 三个采样维度 |
| | `valueNoise()` `hash3()` `fade5()` | 3D 值噪声内核（纯函数、可对拍） |
| | `noiseGain()` / `wobble()` | 噪声 → 浓度倍率 / 噪声 → 半径抖动 |
| | `azimuthCells()` | 方位向整数格数（无缝的前提） |
| | 删除 `flow()` / `flowDrift()` | 正弦环带的实现整个去掉 |
| `TrailRenderer.java` | `quad(double ×20)` + `vertex(double…)` | 逐顶点写入不想为了几万个点每帧 new `Vec3` |
| `TrailConfig.java` | 新增 `volumeShells / volumeShare / volumeFalloff / volumeInner / flowNoiseScale / flowWobble`；`flowSpeed` 语义改为「锥长/秒」= 2.5；删除 `flowWaves` | 参数 |
| `trail_rework.default.json` | 同上 + `_readme` 两条新说明 | 随包默认值 |
| `SonicBoomTest.java` / `run-tests.ps1` | 新增 `volumeFill()` / `cloudFlow()` 两个用例 + 27 条不变量 | 回归 |

**没有动**：气动尾迹、导弹尾迹、连接逻辑、`SonicBoom` 判定、`SonicProfiles`、调整器页面、方位循环。

### 37.3 不规则流动：噪声类型、采样维度、取值理由

**类型**：3D **value noise**（格点值由整数哈希给出，格内用五次多项式 `fade5` 做三线性插值，C2 连续），
叠**两个八度**（0.68 / 0.32）。不用 Perlin/Simplex 是刻意的：value noise 的格点值逐点独立，
等值线天然更碎、更「团块」，对「云雾」比 Perlin 的规则梯度结构更合适，而且便宜一半。

**采样维度 = 锥自己的柱面坐标**（不是世界坐标，也不是单纯的 t）：

| 维度 | 坐标 | 取值 | 理由 |
|---|---|---|---|
| 方位 | `around = θ/2π × P` | `P = 10`（整数格） | 整数格才能让 θ = 0 与 θ = 2π 落在同一个格点，**绕一圈无缝**（有缝的话锥面会有一条竖棱） |
| 沿母线 | `along = (t - flow_speed·time) × flow_noise_scale` | `flow_noise_scale = 2.6` | 一格 ≈ 1.2 格长；18 圈采样 → 约 7 个采样/格，既不会糊成一片也不会闪 |
| 径向 | `across = r_frac × 2` | `RADIAL_CELLS = 2` | 轴心到锥面之间隔两个格，**每层壳的图案都不同**（否则内部只是表层的复制、边界会沿径向对齐成环） |

其它两个常数：

- `NOISE_GAIN = 2.0`：值噪声三线性插值后分布比 [0,1] 窄得多（±1σ 只有 0.18），不拉伸的话
  `flow_amount = 0.35` 实际只兑现得出一半，看起来「不动」。拉伸后再截断，实测噪声倍率正好落在
  0.650…1.350、均值 0.988（≈1，所以不改整体浓度）。
- `P = round(flow_noise_scale × 4)` 夹在 [6, 12]：默认 24 段圆周至少 2 个采样/格，避免方位向走样（闪烁）。

**为什么必须用锥自己的坐标**：世界坐标采样的话，340 m/s 的机体每秒穿过 17 格噪声场，
图案会逐帧跳变（看起来是频闪）；锥局部坐标下图案跟着机体一起走，只有「流动」这一个运动。

**为什么不会再有环带**（三条一起保证）：

1. 噪声只对 (θ, t, r) 做哈希插值，**没有任何一个维度是单一正弦**，等值线是不规则闭合曲线；
2. 每个顶点单独算，**同一圈上 24 个顶点的 alpha 各不相同**（实测单圈 0.65…1.35），一圈不再是等浓度线；
3. 每层壳的 `r_frac` 不同 → 图案不同（层间相关系数只有 **0.011**），壳与壳的边界互相穿插，
   不会叠出一组同心的「洋葱皮」。

实测（无头）：逐圈平均剖面（去掉方位抖动后的「环」）在 1.6 / 3.2 / 4.8 个周期上的傅里叶幅度分别是
**0.067 / 0.045 / 0.011**，而剖面前后的起伏是 0.30、调制深度是 0.35 —— 也就是**没有任何一个周期结构占主导**，
但确实不规则地在起伏。

### 37.4 体积填充 + 浅→深→浅

**做法**：不加粒子、不加新批次，仍然是这一批锥面环带，但把层数从「3 层羽化壳」变成
「6 层体积壳 + 3 层表面羽化壳」，并把 alpha 预算按 `volume_share = 0.5` 切开：

| 层 | 半径倍率 p | 权重 | alpha（density=1） |
|---|---|---|---|
| 体积 1 | 0.100 | 0.1339 | 15.8 |
| 体积 2 | 0.250 | 0.1228 | 14.5 |
| 体积 3 | 0.400 | 0.1030 | 12.2 |
| 体积 4 | 0.550 | 0.0765 | 9.0 |
| 体积 5 | 0.700 | 0.0463 | 5.5 |
| 体积 6 | 0.850 | 0.0175 | 2.1 |
| 表面（羽化 1） | 1.000 | 0.2879 | 34.0 |
| 羽化 2 | 1.073 | 0.1567 | 18.5 |
| 羽化 3 | 1.147 | 0.0554 | 6.5 |

权重加起来仍然 **1.000000** —— 总不透明度不变，只是把原来摊在 3 层壳上的钱分给了体积，
所以锥不会突然变亮或变暗（弦上累计 0.618 vs 0.8.8 的 0.646）。

**径向曲线**：`radialDensity(p) = (1 - p²)^volume_falloff`（默认 1.6），`p` 是归一化半径
（0 = 轴心，1 = 锥面）。轴心最深、向锥面连续变浅，两端导数都是 0（无跳变、无折角）。

**弦上累计不透明度**（穿过锥心的一条视线，q = 0 轴心 → 1 锥面）：

| q | 0 | 0.25 | 0.5 | 0.75 | 0.95 | 1.0 |
|---|---|---|---|---|---|---|
| 0.8.9 | **0.618** | 0.566 | 0.462 | 0.396 | **0.386** | 0.386 |
| 0.8.8 | 0.646 | 0.646 | 0.646 | 0.646 | 0.646 | 0.646 |

- 单调不升（`opacity never rises towards the surface = true`），
- 相邻采样最大单步 **0.0538**（≤ 0.06，连续，没有环状跳变），
- 轴心比锥面深 **1.60 倍** ——「整体内部深、两侧浅」。

**为什么剖面是「阶梯」而不是严格连续**：每层壳本身贡献一个定值 alpha，剖面本质上是 9 级台阶；
但台阶边界由**逐顶点噪声**决定（每层壳的半径抖动图案都不同），所以在屏幕上看到的是不规则云雾的浓淡，
而不是 9 个同心环。真要更平滑就把 `volume_shells` 提到 8~10（代价是顶点数线性增长）。

### 37.5 流动方向怎么算

母线的定义：**锥尖到底面上某一点的连线**。在柱面坐标 `(t, r_frac, θ)` 里，
母线上的点满足 `r_frac = 常数`、`t` 从 0 到 1 —— 所以「沿母线走」= **t 增大、r_frac 不变**，
采样点只要把 `t` 平移即可：

```
along = (t - flow_speed × time) × flow_noise_scale
```

等相位点的位置是 `t = t₀ + flow_speed × time`：随时间**增大**，也就是从锥尖（t=0，前）流向底面（t=1，后）。
无头测试把它钉成恒等式：`coarse(t + flow_speed·dt, time + dt) == coarse(t, time)`，实测误差 **3.6e-15**。

世界里的速度 = `flow_speed × 母线长`。20 格机体：`span = 3.35` 格（轴长）、`mouth = 4.29` 格，
母线 = √(3.35² + 4.29²) = **5.44 格** → 2.5 × 5.44 ≈ **13.6 格/秒**，0.4 秒走完整个锥。

| flow_speed | 母线速度（20 格机体） | 穿完一个锥 | 观感 |
|---|---|---|---|
| 1.0 | 5.4 格/秒 | 1.0 秒 | 缓缓渗出 |
| **2.5（出厂）** | **13.6 格/秒** | **0.4 秒** | 明显在流，仍看得出团块 |
| 6.0 | 32.6 格/秒 | 0.17 秒 | 很快，接近 0.8.8 的「冲出去」 |
| 20（上限） | 108 格/秒 | 0.05 秒 | 只剩抖动，不建议 |

`flow_speed` 的**语义变了**（0.8.8 = 每秒扫过几个波长 = 4.0），出厂值取 2.5 是因为
`4.0 / 1.6 = 2.5` 正好是 0.8.8 的等效推进速度 —— 手感不变，只是单位换成更直观的「锥长/秒」。
`flow_waves` 随之废弃（旧配置里留着也无害，解析时不再读取）。

### 37.6 参数表（新键 + 调法）

| 键 | 默认 | 含义 / 调法 |
|---|---|---|
| `volume_shells` | 6 | 体积层数。**1 = 关掉体积填充**（退回 0.8.8 空壳），上限 12。唯一的性能旋钮 |
| `volume_share` | 0.5 | 体积层占多少 alpha 预算；剩下留给表面 + 羽化。调大内部更浓、锥面更淡 |
| `volume_falloff` | 1.6 | 径向曲线 `(1-p²)^falloff` 的指数，越大「轴心浓、锥面薄」的反差越强 |
| `volume_inner` | 0.10 | 最内层体积壳的半径倍率（避免在轴心退化成一条线） |
| `flow_noise_scale` | 2.6 | 沿锥长方向跨几个噪声格；想更碎就调大（上限 12），但要同时提 `axial_steps` |
| `flow_wobble` | 0.10 | 几何抖动：半径 ±10%、轴向 ±0.35 个环距。**0 = 完全规则的锥**（想 A/B 对比就用 0） |
| `flow_amount` | 0.35 | 浓度起伏幅度（0.65…1.35 倍，均值 1） |
| `flow_speed` | 2.5 | 沿母线的推进速度，锥长/秒（上限 20） |
| ~~`flow_waves`~~ | — | 废弃（正弦波长），不再读取 |

`surface` 那一族的老键（`feather_*` / `density_*` / `alpha` / `color_*` / `fade_start`）**一个都没改**。

### 37.7 测试

`SonicBoomTest` 新增两个用例（`volumeFill()` 24 条、`cloudFlow()` 25 条），`run-tests.ps1` 里
对应的自动不变量从 12 条扩到 **27 条**。关键几条：

```
  shells in a filled cone                        9.0000
  shell weights keep the alpha budget            1.0000
  radial weights fall toward the surface         1.0000
  radial density on the axis                     1.0000
  radial density at the cone surface             0.0000
  largest radial density jump over 200 steps     0.0075
  opacity through the axis                       0.6181
  opacity at the cone surface                    0.3864
  the axis is deeper than the surface            1.5997
  opacity never rises towards the surface        true
  largest opacity step across the radius         0.0538
  hollow cone has a flat chord                   0.0000
  noise gain low edge                            0.6500
  noise gain high edge                           1.3500
  one ring is not a uniform band                 0.7000
  ring-averaged profile still varies             0.2996
  no sine band at 1.6 cycles                     0.0670
  no sine band at 3.2 cycles                     0.0453
  flow is a pure translation along the generatrix 0.0000
  the noise wraps around without a seam          0.0000
  inner shells are decorrelated from the surface  0.0106
```

`SonicBoomTest` 全绿（`all sonic boom checks passed`），`run-tests.ps1` 的 8 个用例全 `ok`
（只跳过了与本轮无关的旧用例，见下面的命令）。

### 37.8 性能

顶点数 = 圈数 × 段数 × 层数 × 4：

| | 圈（steps） | 段 | 层 | 四边形 | 顶点 |
|---|---|---|---|---|---|
| 0.8.8 | 24 | 24 | 3 | 1728 | 6912 |
| **0.8.9** | **18** | 24 | **9** | 3888 | 15552 |

噪声约 4100 次/锥/帧（19 圈 × 24 段 × 9 层，2 个八度），估算 0.2~0.5 ms/锥。
顶点坐标全部走 `double[]` 静态缓冲 + `TrailRenderer.vertex(double…)`，**逐帧零分配**
（这是加 `quad(double ×20)` 重载的原因：走 `Vec3` 的话一秒几十万个垃圾对象）。
层数多到卡就先把 `volume_shells` 降到 4，其次 `segments` 降到 16。

### 37.9 留档

- jar：`dist\trail_rework-0.8.9.jar`，已装进两份安装（`0.8.8` 已删）
- 两份 config 已同步：`flow_speed 2.5`、新增 `flow_noise_scale / flow_wobble / volume_*`、删掉 `flow_waves`
  （备份 `.bak-0.8.8`）
- 测试：`SonicBoomTest` 全绿，`run-tests.ps1` 8/8 ok
- 默认配置：`dist\trail_rework.default.json` 与 `trail_rework/src/main/resources/trail_rework.default.json` 同步

## 三十八、0.9.0：分块不规则出现 / 消失 + 10~15 秒随机寿命 + 掉速提前散开

### 38.1 现场

0.9.0-pre（也就是第三十七节那一版）的音爆云还有三个「一眼假」的地方：

1. **整团一起出现**：`spawn` 之后第一帧就是满浓度，锥「啪」一下凭空出现；
2. **整团一起淡出**：寿命靠 `lifeFade(age, life, fade_start)` 做**整段线性淡出**——所有顶点乘同一个系数，
   所以是「整体变透明」，不是「一块一块消失」；
3. **寿命太短**：`lifetime_ticks = 80`（4 秒）。超音速一趟飞过去，锥还没看清楚就没了。

需求：出现要「随机一部分一部分、无规则形状」地长出来，消失也一样；寿命 10~15 秒随机；
寿命内机体掉到音速以下，也要按同样的不规则方式散掉。

### 38.2 改动

| 文件 | 函数 / 字段 | 作用 |
|---|---|---|
| `SonicCone.java` | `coverage()` | 成型度 0→1→0：长出 2 秒、保持、自己散掉 3 秒；被驳回时从驳回那一 tick 起 3 秒散完 |
| | `dissolving()` | 当前是「长出 / 保持」还是「散场」（决定用哪张噪声） |
| | `reveal()` | 成型度 → 单顶点可见系数：阈值随 level 平移，`mask` 是空间噪声 → 不规则团块 |
| | `maskNoise()` | 出现/消失用的 3D 值噪声（**不带时间**、频率更低、两个 salt） |
| | `randomLife()` / `keepAlive()` / `dismiss()` / `aliveFor()` | 随机寿命、超音速续命、掉速驳回、防叠第二圈 |
| | `Cone.dismissAt` / `Cone.revealed` | 驳回时刻；预览永远整团可见（不看出现动画） |
| | 删除 `lifeFade()` | 整段线性淡出整个去掉 |
| `SonicBoom.java` | 速度循环里 `keepAlive` / `dismiss`；`fire` 前 `aliveFor` 拦一道 | 触发侧接线 |
| `TrailConfig.java` | `lifetimeMinTicks / lifetimeMaxTicks / growTicks / shrinkTicks / revealBand`；删除 `lifetimeTicks / fadeStart`；`flowAmount 0.35 → 0.12` | 参数 |
| `trail_rework.default.json` | 同上 + `_readme` | 随包默认 |
| 测试 | `SonicBoomTest.lifecycle()`（21 条）+ 18 条自动不变量 | 回归 |

### 38.3 实现：怎么做到「一块一块」

**思路**：不用粒子、不加新批次，还是同一批锥面四边形；把「成型度」变成一个**空间阈值**，
由一张**静止在锥坐标系里的噪声**决定哪一块先亮。

```
coverage(t)  = 0 →1 （长出）→ 1 （保持）→ 1→0（散场）
threshold    = (1 + band) - coverage × (1 + 4·band)
低边 = threshold,  高边 = threshold + 2·band
每顶点： visible = smoothstep(低边, 高边, maskNoise(t, r_frac, θ, salt))
```

- `coverage = 0` → 阈值高过 1（`mask ≤ 1` 永远进不去）→ **一个顶点都不画**（锥完全不存在）；
- `coverage = 1` → 阈值低于 0 → **所有顶点都是 1**（整团都在）；
- 中间：只有 `mask` 大的那一块先出现，`mask` 是 3D 值噪声 → **不规则团块**，随 `coverage` 长大、融合，
  最终铺满整个锥；
- 每条边都是 `2 × band` 宽的软边（band = 0.12），所以团块的边界是柔的，不会像贴图开关。

**为什么 mask 不带时间**：如果让它跟着流动走，出现在 2 秒里就会被流走 1.5 个锥长，
变成「一道波从锥尖扫到锥底」而不是「这块那块亮起来」。所以 mask 只跟 (t, r_frac, θ) 有关 ——
区块位置固定，随时间变化的是**阈值**。

**为什么消失用另一张噪声**：`maskNoise(salt=0)` 长出、`maskNoise(salt=1)` 散掉（两个 salt 只是把采样点
平移几格，等于换了一张独立图案）。实测两张图案的平均绝对差 **0.435**，也就是「消失的顺序不是出现的倒放」，
不会看出倒带动画。

**每层壳都是不同的图案**：`maskNoise` 的第三个维度是 `r_frac × 1.5`，所以 6 层体积壳 + 3 层羽化壳
各自落在不同的格上 → 一个壳先亮、别的壳后亮，读起来是「雾从里往外一层层渗出来」而不是一个平面图章。

实测（无头，`volume_shells = 6`，864 个表面顶点）：

| coverage | 亮起来的顶点 | 平均可见系数 |
|---|---|---|
| 0.0 | 0 / 864 | 0.000 |
| 0.2 | 98 / 864 | 0.102 |
| 0.4 | 272 / 864 | 0.324 |
| 0.6 | 603 / 864 | 0.695 |
| 0.8 | 766 / 864 | 0.900 |
| 1.0 | 864 / 864 | 1.000 |

### 38.4 实现：寿命 / 续命 / 掉速

```
lifetime_min_ticks = 200, lifetime_max_ticks = 300      // 10…15 秒随机（每次音爆各随机一次）
grow_ticks         = 40                                 // 2 秒长满
shrink_ticks       = 60                                 // 3 秒散完
reveal_band        = 0.12                               // 区块边缘软边
```

- **随机寿命**：`randomLife()` 在 `[min, max]` 里均匀取（实测 20000 次：min 200 / max 300 / 均值 249.6）。
  飞控计算机那条路径送来的 `lifetimeTicks`（它的 4 秒）**不再采用**，统一用我们的随机值。
- **超音速续命**：`SonicBoom` 每 tick 对每个速度还在阈值以上的体调 `SonicCone.keepAlive()`，
  把云的寿命延到「现在 + 随机 10~15 秒」。所以**持续超音速不会每 10 秒自己散一次再长一次**
  （那会变成周期性闪烁）；随机寿命只在「速度信号消失」时兜底。
- **掉速驳回**：速度掉到 `阈值-15` 以下（滞回带，和原来判「这一趟超音速结束」是同一个门限）→
  `SonicCone.dismiss(body)` 记下 `dismissAt = 当前 age`，成型度从 1 开始按**同一套不规则区块**散，
  3 秒散完（`tick()` 里也在 `dismissAt + 60` 之后直接丢掉，不用等名义寿命）。
- **不叠第二圈**：这个体的云还活着时，`fire` 前被 `aliveFor()` 拦下（10~15 秒的云叠两圈会明显变白）。
  这里**刻意不置 `track.above`**：云一散，同一 tick 就能补一圈，不留「超音速却没有云」的空窗。

成型度曲线（`life = 200`，dismiss 在 age 40）：

| age | 0 | 10 | 20 | 40 | 139 | 150 | 170 | 200 |
|---|---|---|---|---|---|---|---|---|
| 自然 | 0.000 | 0.156 | 0.500 | 1.000 | 1.000 | 0.926 | 0.500 | 0.000 |
| 驳回(40) | — | — | — | 1.000 | — | 0.926(+10) | 0.500(+30) | 0.000(+60) |

### 38.5 顺带：流动的深浅幅度压小

「流动的深浅变化要相当的小，不然不自然」——`flow_amount` 从 **0.35 收到 0.12**：

| | 浓度起伏 | 同圈 alpha 摆幅（t=0.6 的锥面） | 观感 |
|---|---|---|---|
| 0.8.9 | 0.65 … 1.35（±35%） | 11 … 23 | 像在水下打灯，斑驳太抢眼 |
| **0.9.0** | **0.88 … 1.12（±12%）** | **15 … 19** | 只暗示「有东西在动」 |

第三十七节里 `0.65…1.35`、`0.70`、`0.2996`、`0.0230…` 那几个数字对应的是 `flow_amount = 0.35`，
0.9.0 起按比例缩到 0.24 / 0.1027 / 0.0230 / 0.0155 / 0.0039（测试里的期望值已同步）。
流动的**形态**（噪声、沿母线、无环带、几何抖动）一点没动，只有深浅幅度变小。

### 38.6 参数表（新增 / 变更）

| 键 | 默认 | 说明 |
|---|---|---|
| `lifetime_min_ticks` | 200 | 随机寿命下限（10 秒） |
| `lifetime_max_ticks` | 300 | 随机寿命上限（15 秒） |
| `grow_ticks` | 40 | 长满用时（2 秒）；< 10 会变回「啪一下出现」 |
| `shrink_ticks` | 60 | 散完用时（3 秒）；自然到寿和被驳回都是这个时长 |
| `reveal_band` | 0.12 | 区块软边宽度；≥0.25 太朦胧，≤0.05 像纸片 |
| `flow_amount` | **0.12**（原 0.35） | 流动深浅幅度 |
| ~~`lifetime_ticks`~~ | — | 废弃（固定 4 秒 → 随机 10~15 秒） |
| ~~`fade_start`~~ | — | 废弃（整段线性淡出 → 分块散掉） |

### 38.7 测试

`SonicBoomTest.lifecycle()` 新增 21 条，`run-tests.ps1` 的自动不变量从 27 条扩到 **45 条**。关键几条：

```
  random life minimum                             200.0000
  random life maximum                             300.0000
  random life mean                                249.6
  coverage at birth                               0.0000
  coverage halfway through the growth             0.5000
  coverage once grown                             1.0000
  coverage early in the dissolve                  0.9259
  dismiss half way                                0.5000
  dismiss finishes on time                        0.0000
  nothing is touched at level 0                   0.0000
  level 0 keeps the whole cloud hidden            0.0000
  half of the cloud at level 0.5                  0.5000
  the whole cloud at level 1                      1.0000
  more level never hides anything                 true
  one ring of the reveal mask is not uniform      0.6240
  the fade-out mask is a different shape          0.4350
```

另外用离屏软件光栅化（`build/render-probe-grow.png`，6 个成型度）人工看了一眼：
level 0 全空、0.2 起出现 2~3 块不规则团块、到 1.0 融合成一整团，没有同心环带。
（本轮视觉后端超时，形态确认以数值统计为准：上面那张「亮起来的顶点 0→864」的表。）

### 38.8 留档

- jar：`dist\trail_rework-0.9.0.jar`，178678 字节，sha256 `b44a78fd…a6af`，已装进两份安装（`0.8.9` 已删）
- 两份 config 已同步：新增 `lifetime_min_ticks / lifetime_max_ticks / grow_ticks / shrink_ticks / reveal_band`，
  `flow_amount` 0.12，删掉 `lifetime_ticks` / `fade_start`（备份 `.bak-0.8.9`）
- 测试：`SonicBoomTest` 全绿（`lifecycle()` 21 条），`run-tests.ps1` 18/18 ok、45 条不变量全在范围内
- 补丁（同版本内）：按区块出现/消失时也把 `axial_steps` 抬到 18 圈（`noisy || masked`），否则 10 圈采样不足以表现区块边缘

### 38.9 0.9.1：两处「会闪一下」的边界修正

0.9.0 装机前自己复核新代码，找到两个只会在特定时序出现的可见缺陷（都不影响主流程，但会被一眼看出来）：

**① 还没长满就被驳回 → 先「啪」地涨满再散**

0.9.0 的 `coverage()` 在 `dismissAt >= 0` 时直接按 `1 - smoothstep(progress)` 算，也就是**假设驳回瞬间是整团**。
如果机体在破音速后 1 秒就掉到音速以下（云才长到 ~40%），那一刻浓度会从 40% 跳到 100%，再开始散 —— 一次明显的闪。

修法：`Cone` 里记下驳回瞬间的成型度 `dismissLevel`，散场从它往下走：

```
coverage = dismissLevel × (1 - smoothstep(0, 1, (age - dismissAt) / shrink_ticks))
```

实测：`coverage(20, 200, dismiss@20, 0.5) = 0.5`（不再跳成 1.0）、`+30 tick = 0.25`、`+60 tick = 0`。

**② 驳回那一帧图案整体换形**

0.9.0 让「长出」用 salt 0 的噪声、「散掉」用 salt 1 的噪声。如果驳回发生在**长出中途**，
那一帧图案会从 salt 0 换成 salt 1 —— 已经在的团块瞬间换个排布，也是闪。

修法：`dissolveFromFull(dismissAt, dismissLevel)` 判断散场是不是「从整团开始」：

| 情况 | 用哪张噪声 | 为什么 |
|---|---|---|
| 自然到寿（`dismissAt < 0`） | salt 1 | 开始时 level = 1，两张噪声都等于全可见 → 换图案**看不出来** |
| 驳回时已长满（`dismissLevel = 1`） | salt 1 | 同上 |
| 驳回时没长满 | **salt 0**（沿用长出那张） | 换图案会闪；这时候本来就该是「同一批团块慢慢淡掉」 |

**③ 顺手硬化**：`coverage()` / `dissolving()` 里的散场起点改成 `max(grow_ticks, life - shrink_ticks)`。
配置写歪（比如 `lifetime_min_ticks` 小于 `grow_ticks + shrink_ticks`）时，长出结束那一刻不会再跳一下。

留档：

- jar：`dist\trail_rework-0.9.1.jar`，178921 字节，sha256 `f059d0ba…`，两份安装已换（`0.9.0` 已删）
- 测试：`lifecycle()` 从 21 条加到 **27 条**，`run-tests.ps1` 不变量从 45 条加到 **48 条**，全绿
- 配置：**没有新增键**（只修行为），两份 live config 不用动

## 三十九、0.9.2：浓度 ×2、流动 ×3、把「圆边硬边」改成平滑淡出

### 39.1 现场

| 反馈 | 结论 |
|---|---|
| 浓度不够，要 2 倍 | `alpha` 118 → **236** |
| 流动太慢，要 3 倍 | `flow_speed` 2.5 → **7.5** 锥长/秒 |
| 圆边上有硬边，「是不是你给音爆云设置了深度」 | **不是深度**。音爆云和气动尾迹是**同一个批次、同一个 RenderType**（见下），硬边是几何 + alpha 的过渡问题 |
| 要做和气动轨迹一样的可遮挡性 | 本来就已经是同一套（`LEQUAL` 测深度、只写颜色不写深度、`NO_CULL`），所以地形/实体/Sable 物理体一样挡得住 |

关于「深度」这一条，现场核对（`TrailRenderer.onRenderLevelStage` + `SmokeRenderType`）：

```java
// TrailRenderer 第 60~75 行
RenderType smokeType = SmokeRenderType.smoke();          // 同一条尾迹在用的层
VertexConsumer consumer = buffers.getBuffer(smokeType);
for (TrailStore.Trail trail : ...) { renderTrail(...); }  // 气动/导弹尾迹
SonicCone.render(matrix, consumer, ...);                  // 音爆云——同一个 consumer
buffers.endBatch(smokeType);

// SmokeRenderType.build()
smoke = create(SMOKE_NAME, shader, TRANSLUCENT_TRANSPARENCY, NO_CULL, LEQUAL_DEPTH_TEST, COLOR_WRITE);
//                                                                    ↑ 测深度          ↑ 只写颜色，不写深度
```

所以音爆云**从来没有写深度**，也不存在「单独给它开深度」这回事；它被地形挡住的行为和气动尾迹逐位相同。
真正的硬边来自两处 alpha 过渡：

1. **锥口那条圆边**：`density_mouth = 0.30` 让锥口还留着 30% 的浓度，而几何到 `t = 1` 就结束 ——
   一圈 30% 的雾被一刀切断；
2. **锥面的侧向轮廓**：3 层羽化壳（1.0 / 1.073 / 1.147 倍锥口）在半径 1.0 倍处一口气掉 0.40 的不透明度，
   台阶太粗，看起来就是一条边。

### 39.2 改动

| 项 | 0.9.1 | **0.9.2** | 说明 |
|---|---|---|---|
| `alpha` | 118 | **236** | 浓度翻倍（每个顶点 alpha ×2，累积不透明度 0.618 → 0.858） |
| `flow_speed` | 2.5 | **7.5** | 沿母线快 3 倍；20 格机体母线 5.44 格 → **40.8 格/秒**，0.13 秒穿完 |
| `feather_layers` | 3 | **6** | 侧向轮廓从 3 级台阶变 6 级 |
| `feather_spread` | 0.22 | **0.45** | 晕边从 22% 加宽到 45%（20 格机体 0.94 → **1.93 格**） |
| `rim_fade` | — | **0.18**（新键） | 锥口最后 18% 的锥长里把 alpha 平滑降到 0 |

`feather_falloff` 保持 1.5（6 层时权重 0.343 / 0.261 / 0.186 / 0.122 / 0.066 / 0.023，
最外层的 alpha 只有 2.75，肉眼就是「没有边」）。

### 39.3 「由有到无」现在是什么样

沿半径从轴心（q=0）一路扫到最外层壳之外（q=1.45）的**累积不透明度**：

| q | 0 | 0.15 | 0.30 | 0.45 | 0.60 | 0.75 | 0.90 | 1.00 |
|---|---|---|---|---|---|---|---|---|
| 0.9.1 | 0.618 | 0.566 | 0.462 | — | — | 0.396 | 0.386 | 0.386 |
| **0.9.2** | **0.858** | 0.816 | 0.765 | 0.713 | 0.668 | 0.637 | 0.625 | 0.625 |

| q | 1.05 | 1.10 | 1.20 | 1.25 | 1.35 | 1.40 |
|---|---|---|---|---|---|---|
| 0.9.1 | 0.130 | 0.130 | 0.030 | 0.030 | 0 | 0 |
| **0.9.2** | **0.471** | **0.316** | **0.181** | **0.080** | **0.022** | **0** |

- 最大单步落差：**0.396 → 0.155**（`q=1.10`，也就是从 1.0 倍到 1.075 倍锥口那一档）；
- 0.9.1 只有 4 档（1.0 / 1.073 / 1.147），0.9.2 有 6 档（1.0 … 1.375），并且每档的落差自己也在变小
  （0.154 / 0.155 / 0.135 / 0.101 / 0.058 / 0.022）—— 眼睛读到的是「越来越淡、最后没有了」，
  而不是「一下子没了」。

锥口圆边那条线由 `rimFade` 处理（按 tick 无关的纯几何量）：

| t（沿轴比例） | 0.82 | 0.85 | 0.90 | 0.95 | 1.00 |
|---|---|---|---|---|---|
| 乘的系数 | 1.000 | 0.926 | 0.583 | 0.189 | **0.000** |

也就是说锥口那一整圈（母线上 t=1 的点）alpha 正好是 0，那条圆线不再存在。

### 39.4 参数表

| 键 | 默认 | 调法 |
|---|---|---|
| `alpha` | **236** | 浓度总开关。半透明 118 是原版粒子的基准，236 = 2 倍 |
| `flow_speed` | **7.5** | 沿母线推进速度（锥长/秒），上限 20 |
| `feather_layers` | **6** | 轮廓的台阶数；越多越平滑，顶点数线性涨 |
| `feather_spread` | **0.45** | 晕边宽度（占锥口半径的比例） |
| `rim_fade` | **0.18** | 锥口圆边的淡出长度；0 = 恢复硬圆边（旧观感） |

### 39.5 性能

顶点数 = 圈 × 段 × 层 × 4：18 × 24 × (6 + 6) × 4 = **20736**/锥/帧（0.9.1 是 15552）。
侧向轮廓的平滑度就是拿顶点数换的：真机掉帧就把 `feather_layers` 降到 4（台阶回落但要轻一些）。

### 39.6 测试

`SonicBoomTest` 新增 6 条 `rimFade` 断言；另外把三条「正弦环带」断言从「绝对数值」换成了
**比例判据**（最强谐波 < 剖面起伏的 35%）——上一轮调 `flow_speed` 时踩过一次：
噪声在固定 `time` 上采样到的是另一段相位，绝对数值全漂了，比例判据不受影响。

```
  shells in a filled cone                        12.0000
  opacity through the axis                        0.8584
  opacity at the cone surface                     0.6253
  the axis is deeper than the surface             1.3730
  largest opacity step across the radius          0.0521
  rim fade is untouched in the middle             1.0000
  rim fade is half way at the middle of the band  0.5000
  rim fade reaches zero exactly at the mouth      0.0000
  strongest harmonic over the noise variation     0.1650   （< 0.35 即「无周期环带」）
  along-axis coordinate advances with time       19.5000   （7.5 × 2.6）
```

`run-tests.ps1` 18/18 ok、48 条不变量全在范围内。

### 39.7 留档

- jar：`dist\trail_rework-0.9.2.jar`，179218 字节，sha256 `df374d47…0dc4`，两份安装已换（`0.9.1` 已删）
- 两份 config 已同步 4 个值 + 新键 `rim_fade`（备份 `.bak-0.9.1`）
- 如果还觉得边缘硬：先看是**锥口那圈**（调大 `rim_fade`）还是**侧向轮廓**（调大 `feather_spread` /
  `feather_layers`）；这两件事的成因完全不同，别一起动

## 四十、0.10.0：超视距可见 + 调整器加「浓度」+ 参数随 sable 蓝图保存

这一轮把三件用户提的事一起做完了（0.9.3 的内部分支没单独发布，和 0.10.0 一起出）。

### 40.1 超视距可见（和气动尾迹一样远）

气动尾迹能看很远，靠的是三件事：`profiles.*.render_distance = 8192`（等于不做距离剔除）、
顶点色**不过雾**（不是原版粒子的雾算法）、以及 `puff_distance_scale` 把远处的烟团放大。
音爆云原来卡在第一件上：`sonic_boom.max_distance = 256` 是**触发门限**，超过 256 格连响都不响，
所以根本没有云可看。

| 键 | 旧 | **新** | 说明 |
|---|---|---|---|
| `max_distance` | 256 | **768** | 「还允许这个体响」的距离，对齐尾迹的 `render_distance` |
| `sound_distance` | — | **256**（新） | 音效（飞控那一包 payload）单独的距离门；0 = 不限制。远到听不见就不麻烦服务端了 |
| `distance_scale` | — | **0.0035**（新） | 远距离放大：`1 + (d − distance_min) × scale` |
| `distance_scale_max` | — | **3.5**（新） | 放大上限 |
| `distance_min` | — | **96**（新） | 96 格以内保持真实尺寸 |

放大是**整锥等比**（半径和锥长一起乘），所以形状不变、只是屏幕上够看；而且随距离连续变化，
飞近时不会跳。20 格机体（锥口 4.29 格）：300 格处 ×1.71、800 格处 ×3.46（封顶 3.5）。

### 40.2 调整器页面加「浓度」

`SonicAdjustScreen` 多一栏滑块 **浓度 ×0.25…×3.00**（步长 0.05，出厂 1.00），
放在「锥度」下面，页面高度 200 → 226。三处接线：

- `SonicProfiles.Profile.density`（每簇一份，和大小/前移/锥度/朝向同一张表）；
- `SonicCone.Cone.alphaScale`：`spawn()` 时读 `SonicProfiles.densityFor(body)`，`draw()` 里乘进 alpha；
- 预览锥也带（`preview(..., density)`），所以拖滑块立刻看到浓淡变化。

全局 `alpha`（现在是 236）仍然是「出厂的浓」，调整器是在它上面乘 0.25…3.00。

### 40.3 参数随 sable 蓝图保存（0.10.0 的重点）

**问题**：调整器的参数按**物理体 UUID**记账。sable-photomancy 把物理体存成蓝图、再放出来时
UUID 全是新的 → 参数全丢。

**方案 A（官方 API，数据真的进蓝图文件）**：sable-photomancy 对外开放了蓝图事件
`SableBlueprintEvent` + `SableBlueprintEventRegistry.register(...)`，每个事件拿到的是「自己那一小块
NBT」（按 `id()` 命名空间隔离、跟着蓝图存）。于是：

```
保存：onSaveAfterBlocks(session, tag)
        session.frames() → 每个源体的 UUID → 查 SonicProfiles → 写进 tag["profiles"]
放置：onPlaceAfterBlocks(session, tag)
        读 tag["profiles"] → session.mapSubLevel(源 UUID) → 新 UUID → SonicProfiles.put(...)
```

整段是**反射 + 动态代理**（`SableBlueprintAdapter`）：这个 mod 是纯客户端的，编译期没有
sable-photomancy 的 jar；`SableBlueprintEvent` 又全是 default 方法的接口，用 `Proxy` 实现最省事。
任何一环改名/签名变化 → 只是「蓝图不再带参数」，不会崩。

**方案 B（结构指纹，纯客户端兜底）**：蓝图事件是在**执行保存/放置的那一侧**触发的（会话里是
`ServerLevel`），所以在「客户端装、服务器没装」的远程服上不会触发。为此再加一把钥匙：

`SonicCluster.designKey()` = 只由「体数 + 相对位置 + 各自包围盒尺寸」算出来的字符串：

- 以**质心**为原点 → 蓝图放到哪都一样；
- 枚举绕 Y 轴 0/90/180/270 四个旋转（连同 sx/sz 互换），取字典序最小的那串 → 蓝图转 90° 放下也认得；
- 坐标/尺寸圆整到 0.1 → 吸收浮点误差；
- 镜像翻转不处理（蓝图工具目前不做镜像）。

参数**同时**写两张表（`SonicProfiles.put(key, design, ...)`），查表时先 UUID、再指纹
（`effectiveFor` → `byDesign`）。于是：保存蓝图 → 放出来（UUID 全新）→ 形状没变 → 指纹命中 → 参数自动接上。
复制粘贴、拆了重拼、同型机体同理。`sonic_boom.design_profiles = false` 可以关掉这一半。

**已知取舍**：指纹只看形状，所以「两架尺寸完全一样的飞机」共享同一套音爆参数（这多半是想要的行为）；
反过来「同一架飞机改了一点外形」就不再命中，需要重新调一次。

### 40.4 profile 文件（`config/trail_rework_sonic_profiles.json`）

版本 3 → 4 → **5**，新增 `density` 字段和整块 `designs`：

```json
{
  "version": 5,
  "profiles": { "<最小的成员 UUID>": { "size":…, "forward":…, "taper":…, "apex":"east", "density":… } },
  "designs":  { "2#-2.5,0.0,0.0/10.0,2.0,3.0|2.5,0.0,0.0/4.0,1.5,2.0": { … 同一套字段 … } }
}
```

读旧文件没问题（缺 `density` → 1.0，缺 `designs` → 空表）。

### 40.5 测试

`SonicBoomTest` 新增 12 条（浓度滑块 6 条、远距放大 4 条、结构指纹 8 条里的关键几条），
`run-tests.ps1` 的自动不变量 48 → **60 条**：

```
  density slider at the far left                 0.2500
  density slider at the far right                3.0000
  density slider in the middle                   1.6500
  density discovers ... / density survives a reload 2.5000
  far scale at 300 blocks                        1.7140
  far scale at 800 blocks                        3.4640
  far scale is capped                            3.5000
  the design key ignores uuid order              1.0000
  the design key ignores where the blueprint is placed 1.0000
  the design key survives a quarter turn         1.0000
  a different airframe gets a different key      1.0000
  a lone body still has a key                    1.0000
  the design table got the record                1.0000
  a rebuilt cluster finds the record by shape    2.0000
  the shape lookup keeps the density             2.5000
```

`SonicBoomTest` 全绿、`run-tests.ps1` 18/18 ok。

### 40.6 留档

- jar：`dist\trail_rework-0.10.0.jar`，190295 字节，sha256 `89736666…b319`，两份安装已换
- 两份 config 已同步：`max_distance 768` + `sound_distance / distance_scale / distance_scale_max / distance_min /
  design_profiles`（备份 `.bak-0.9.2`）
- 蓝图桥接状态：日志里有 `sonic profile <-> sable blueprint bridge registered (sonic)` 表示那套 API 在；
  没有就是「没装 sable-photomancy / 版本不对」，此时只靠结构指纹（功能不受影响，只是不跨客户端传递）

## 四十一、0.11.0：从纯客户端改成**双端** —— 音爆云由服务端算、客服端画

### 41.1 为什么必须搬

0.10.0 之前音爆云是纯客户端判定，有三个根因性问题：

1. **别人的超音速看不见**：客户端只拿得到「被同步过来的、附近的」物理体位姿，别人在 700 格外破音速时
   客户端连触发条件都没有（`max_distance` 只是本机的门限）；
2. **参数进不了蓝图**：sable-photomancy 的保存/放置会话跑在服务端（`BlueprintSaveSession.level()` 是
   `ServerLevel`），而纯客户端 mod 的服务端根本没有那份「簇参数」；
3. **判定不可信**：客户端拿到的是**插值/外推过**的快照位姿，`getSampleAt` 的一次外推就能让 0.5 马赫测成
   1 马赫（0.8.1 那一轮就是为此加了 0.5 秒窗口 + 双窗口确认的补丁）。

服务端有真实位姿、真实约束图、真实生命周期，天然适合做这件事。

### 41.2 双端化怎么改的

| 位置 | 改动 |
|---|---|
| `neoforge.mods.toml` | 去掉 `side="CLIENT"`；描述里写明双端 |
| `TrailRework` | `@Mod(TrailRework.MOD_ID)`（不再 `dist=CLIENT`）；构造器里只做**双端共用**的 `TrailConfig.init()` / `SonicNetwork.register()` / 服务端 tick 监听 / 蓝图桥接；客户端那一摊全塞进内部类 `ClientOnly.init()`，用 `FMLEnvironment.dist == Dist.CLIENT` 判断 —— 服务端根本不会加载那个类（Java 懒加载），所以专用服务端不会因为引用渲染类而崩 |
| `trail_rework.mixins.json` | 十个 mixin 全在 `"client": [...]` 里，专用服务端不注入 |
| `SableSubLevels` | `snapshot(ClientLevel, …)` → `snapshot(Level, …)`：`SubLevelContainer.getContainer(Level)` 本来就双端通用，同一段反射服务端也能用 |
| 新增 `SonicPayload` / `SonicNetwork` | 一条 `trail_rework:main` 通道，动作 + NBT 六种（`hello/status/spawn/keep/dismiss/profiles`），`playBidirectional` 一次注册 |
| 新增 `SonicBoomServer` | 服务端权威：测速、触发、寿命、续命、驳回、参数表、蓝图读写 |
| `SonicBoom`（客户端） | 收到 `status(authoritative=1)` 后**停止自己判定**，只保留「采样位姿（渲染要用）」+ 收包建云 |
| `SonicCone` | 新增 `spawnRemote / refreshRemote / dismissRemote`（局部锚点 + 朝向 + 半径/锥长/寿命/浓度） |

### 41.3 协议与判定链

```
服务端（SonicBoomServer.onServerTick，每 tick）
  ├─ 遍历 ServerLevel 的 Sable 物理体（真实 logicalPose + boundingBox）
  ├─ 测速：窗口内位移 / tick 数 × 20（真实位姿，不用插值，所以不需要「双窗口确认」那套补丁）
  ├─ 触发：≥ speed_threshold 且 !above 且冷却到 + 本簇没有活云 + 没被父体抑制 + 每 tick 预算
  │    参数：簇键（最小成员 UUID）→ 客户端推上来的表 → size/taper/density/forward
  ├─ 发 spawn（体局部锚点/朝向 + radius/length/life/density）给**本维度所有玩家**
  ├─ 超音速期间：寿命快到期就发 keep（不重播出现动画，只续命）
  └─ 掉到「阈值 − 15」：发 dismiss（客户端按不规则区块散掉）
客户端
  ├─ 登录 → hello（+ 整张参数表 profiles）
  ├─ 收到 status → 关闭本地判定
  └─ 收到 spawn/keep/dismiss → SonicCone，位姿每帧本地取 → 云跟着机体动
```

**为什么云还是「跟着机体动」**：包里发的是**体局部**锚点/朝向，客户端每帧用 `renderPose(partialTick)`
变换回世界 —— 和 0.8.0 起一直的做法完全一样，340 m/s 也不会慢一拍。

**降级**：服务端没装本 mod 时收不到 `status`，客户端继续用自己的老判定 —— 不会因为升级 mod 就没云。

### 41.4 参数随蓝图（现在真的在服务端了）

- 客户端每次改参数 → `profiles` 包把**整张表**（`profiles` + `designs`）推给服务端，服务端存在内存里；
- 蓝图保存（服务端会话）→ `SableBlueprintAdapter` 走服务端分支，从服务端那张表读参数写进蓝图 NBT；
- 蓝图放置（服务端会话）→ 写回服务端表 + 广播整张表给所有客户端（客户端据此更新自己的文件和界面）。

于是「服务器里存的蓝图也带音爆参数」，换客户端/换玩家都能拿到。

### 41.5 测试

新增 `SonicBoomTest.remoteClouds()`（7 条）——**客户端那半条线的回归**：
服务端 `spawn` 建云并保留 radius/length/局部锚点、重复 `spawn` 只续命不叠加、`keep` 不叠加、
`dismiss` 之后 200 tick 内散完。`run-tests.ps1` 自动不变量 60 → **67 条**。

`SonicBoomTest` 全绿、`run-tests.ps1` 18/18 ok。

### 41.6 留档与下一步

- jar：`dist\trail_rework-0.11.0.jar`，207545 字节，sha256 `a16cfb55…6aa2`，两份安装已换
- **服务端也必须装这个 jar**（同一个文件，双端通用）；只装客户端时行为退回 0.10.0（本地判定 + 结构指纹）
- 下一步（下一轮）：把**导弹尾迹 / 气动尾迹**也搬成服务端权威。这一块比音爆云大得多（5 条输入通道 +
  链式连接 + 一发一条），计划是「服务端只发**采样点事件**（id + 位置 + 速度 + 时间戳），客户端照旧负责
  几何/材质」——把「谁的尾迹、连到哪」这一层从客户端搬到服务端，正是断连/互串的根因所在

## 四十二、0.11.1：云不显示了 —— 把「服务端权威」改成「服务端权威 + 客户端兜底」

### 42.1 现场（用户报「现在音爆云不显示了」）

游戏日志（`logs/latest.log`）能确认的都是客户端这一侧：

```
13:22:53  Connecting to play.simpfun.cn, 21173
13:23:04  [trail_rework] sonic boom is now server driven (server authoritative = true)
13:23:06  [trail_rework] sonic boom ready: 39 physics body(ies) visible via Sable
```

也就是说：**握手是成功的**（服务端确实装了 0.11.0、回了 `status(authoritative=1)`），客户端也看得见 39 个
物理体 —— 但一条 `spawn` 都没收到，日志里也没有任何异常。问题定位在「服务端判定没出结果」或「结果没送到」
这一段，而 0.11.0 在这条链上**没有任何可观测性**：服务端一条日志都不打，客户端除了「我把判定权交出去了」
什么都不知道。

### 42.2 四个根因（前两个是 0.11.0 自己埋的）

| # | 问题 | 后果 |
|---|---|---|
| ① | 0.11.0 收到 `status` 就把客户端判定整段 `return` 掉（`SonicBoom.tick` 末尾的 `if (authoritative) return;`） | 服务端只要有一个环节不成立（看不到物理体 / 没更新 mod / 包丢了 / 判定挂了），云就**彻底没有**，而且玩家端零提示 —— 这正是「昨天还有、今天全没了」 |
| ② | 服务端测速读的是 `boundingBox()` 的中心（`body.cx/cy/cz`） | `globalBounds` 是**世界空间**盒（`ServerSubLevel.tick` 里会 `updateBoundingBox()`），但版本/环境不同就可能不更新：中心不动 → 测出 0 m/s → 永远不破阈值。位姿位置 `logicalPose().position()` 没有这个歧义 |
| ③ | 服务端「父体抑制」也用包围盒中心算距离 | 一旦②发生（所有盒中心挤在原点附近），每一架飞机都会被「附近某个更大的结构」抑制掉 → 一声都不响 |
| ④ | 服务端判定链上引用了 `SonicBoom` / `SonicCone`（客户端渲染类） | 它们今天能加载纯属运气（静态字段是纯 Java 对象）；哪天有人往静态初始化里塞一个渲染类型，服务端会在**第一次音爆那一刻**抛 `NoClassDefFoundError`，直接打崩服务器 |

顺带两个 0.11.0 的回归：

- **音爆的那一声没了**：声音原来在客户端 `fire()` 里请求，0.11.0 不让客户端 `fire` 了，`spawn` 收到后只建云、
  不放声；
- **参数可能被清空**：客户端登录先发 `hello`，服务端回的是一张（新开服/刚重启时）**空表**，客户端的
  `importFromServer` 会把这张空表当成真表，把刚读出来的簇参数 + 结构指纹全清掉，接着又把空的推回服务端。

### 42.3 改法

| 文件 | 改动 |
|---|---|
| 新增 `SonicRules` | 判定用的纯数学（`release` / `radiusFor` / `lengthFor` / `volumeFor` / `randomLife` / `clamp`），**不 import 任何 `net.minecraft.client.*`**；服务端只依赖它 |
| `SonicBoomServer` | 测速与父体抑制改用**位姿位置**；锚点用 `toLocal(pose, pose.position())`（= `rotationPoint`，一定在体内）；改用 `SonicRules`；修 `bodies` 统计（原来把「放了几次」当「几个体」累加）；第一次有玩家上线打一行 `server sonic boom armed: sable=… bodies=…`；第一声必打 INFO；每 20 tick 广播 `probe` |
| `SonicBoom` | ① 服务端权威时**不再关掉自己**：照常测速，超音速满 `fallback_ticks`（默认 10 tick = 0.5 秒）且这个体头上还没有云时自己补一团；② `spawn` 到达时补**音效**（`SonicBoomBridge.spawn`，音量按体积、音高带随机），并计入 `fired`；③ 新增 `onServerProbe` / `serverStatus()`，`/trailrework status` 里显示 `server=<bodies=… booms=… clouds=… speed=… sable=… on>`；④ 服务端回执说 `bodies=0` 而客户端看得见物理体时，**聊天栏提示一次**「音爆云改由客户端判定」；⑤ 续命两种云都做，驳回只驳回本地云（`SonicCone.local`） |
| `SonicCone` | `Cone` 加 `remote` 标记 + `local(UUID)`；`randomLife` 转发到 `SonicRules` |
| `SonicPayload` / `SonicNetwork` | 新增 `probe` 动作；S→C 的六个动作统一丢回主线程（`enqueueWork`）再动 `CONES` |
| `SonicProfiles` | `importFromServer` 收到**空表直接忽略**（服务端有内容才回灌） |
| `TrailConfig` / 默认配置 | 新增 `sonic_boom.fallback_ticks`（默认 10，0 = 立刻自己补 ≈ 0.10.0 的纯客户端判定） |
| `neoforge.mods.toml` | 0.11.1，描述里补一句兜底 + probe |

### 42.4 补云为什么不会和服务端打架

```
t0        客户端测到 ≥340：aboveSince = t0，开始等
t0+2~6    服务端 spawn 到达（一个 RTT）→ 这个体有云了
t0+10     fallback 窗口到：先看 SonicCone.aliveFor(body) —— 已经有云 → continue（不补）
（服务端没反应的情况）
t0+10     aliveFor = false → 走 0.10.0 那套完整判定（streak / 父体抑制 / 距离 / 预算）→ 自己补一团
```

`spawnRemote` 对同一个体是「有就只续命、没有才新建」，所以就算两边都放了，画面上也只有一团。

### 42.5 怎么查「服务端到底在干嘛」

进游戏后 `/trailrework status`，现在会多出两段：

```
mode=server  server=<bodies=39 booms=0 clouds=0 speed=none sable=ok on>  sampling
```

- `bodies=0` → 服务端看不到 Sable 物理体（反射/容器/依赖问题），音爆云只能靠客户端兜底；
- `bodies>0` 但 `booms=0`、`speed` 一直是 none → 测速没出结果（下一个要查的就是这里）；
- `booms>0` 而客户端还是没云 → 包没送到或渲染侧的问题，那时候再查 `cones=`。

### 42.6 测试与留档

- `SonicBoomTest` 新增 `serverAuthority()`：本地/服务端云的来源标记、`probe` 回执进 `status`、空表不覆盖、
  真表会覆盖；`hysteresis()` 增加 `SonicRules` 双端一致性、`FALLBACK_TICKS = 10`、配置默认值、随机寿命范围；
  `bundledDefaults()` 增加 `fallback_ticks = 10`。
- `run-tests.ps1` 自动不变量：SonicBoomTest 一段 112 → **118 条**（全局 130 → 136 条）；18/18 用例 ok，全部在范围内。
- jar：`dist\trail_rework-0.11.1.jar`，211951 字节，sha256 `3e3d6742…4f2`；两份安装已换（客户端 + 备用实例）。
- **服务器那边也要换 0.11.1**：只换客户端时，服务端还是 0.11.0（握手照旧、`probe` 收不到），云由客户端兜底 ——
  能看见，但「别人的超音速」还是要服务端 0.11.1 才画得出来。

## 四十三、0.12.0：云只活 3~5 秒 + 立体饱满 + 前移归零 + 调整器字体 + 蓝图按簇键存

### 43.1 存在逻辑改成「一次性」

需求原文：*跨音速时存在 3~5 秒然后消散；就算一直超音速也只形成 3~5 秒；这期间掉下音速就立即消散。*

| 参数 | 旧（0.9.0~0.11.x） | 新（0.12.0） |
|---|---|---|
| `lifetime_min_ticks` / `lifetime_max_ticks` | 200 / 300（10~15 秒） | **60 / 100（3~5 秒）** |
| 超音速续命 | 有（`SonicCone.keepAlive` + 服务端 `keep` 包） | **删掉**：云的生命期内不再延长；`keep` 分支已从服务端移除，客户端的 `onRemoteKeep` 改成**空实现**，`spawn` 里带的寿命还会被 `SonicRules.clampLife` 夹进本地 3~5 秒 —— 服务器停在 0.11.x 也看不到「一直挂着」 |
| 自然到寿散场 `shrink_ticks` | 60（3 秒） | 20（1 秒） |
| 掉速驳回散场 | 同 `shrink_ticks`（3 秒） | 新增 `dismiss_ticks` = **10（0.5 秒）** |
| 长出 `grow_ticks` | 40（2 秒） | 24（1.2 秒），否则 3 秒的寿命里 2 秒都在长 |

`SonicCone.coverage(...)` 的驳回分支改成用 `dismiss_ticks`（0 = 直接消失），`SonicCone.tick()` 的回收阈值也一起换；
`SonicBoom.tick()` 第 1 步里那句 `SonicCone.keepAlive(...)` 删掉。

效果：破音速 → 长出来（1.2 秒）→ 挂到 3~5 秒 → 自己散掉（1 秒）；期间掉下音速 → 0.5 秒散完。
同一个体在同一趟超音速里只响一次（`track.above` 仍然立着，`aliveFor` 已经是 false 也不会补第二团）。

### 43.2 「一层一层」→ 立体饱满

原因：一层壳就是一张锥面，它的轮廓在侧视时会收成一条边；0.11.x 是 6 层**等间距**的体积壳，于是 6 条等距同心
轮廓叠在一起 —— 读数就是「一层一层的洋葱」。

| 改动 | 数值 |
|---|---|
| 体积壳层数 | 6 → **14**（台阶高度 ≈ 1/14，越低越像连续雾） |
| 壳半径抖动 | 新增 `jitterShell`：等间距之后按固定伪随机错开 ≤0.45 个间距，首尾两层不动（最内仍是 `volume_inner`、最外仍 < 1） |
| 体积占比 | 0.50 → **0.58**（更多预算进内部，更「实心」） |
| 径向曲线 | `volume_falloff` 1.6 → **1.5**（中段更饱满） |
| 最内层 | `volume_inner` 0.10 → **0.05**（轴心也填满） |
| 羽化 | 层数 6 → **8**，`feather_spread` 0.45 → **0.35**，`feather_falloff` 1.5 → **2.0**（更薄更柔的外晕） |

**可量的证据**：`/trailrework status` 测试里那条「径向累计不透明度单步最大值」从 **0.0521 → 0.0293**
（台阶高度几乎减半），同时「轴心 vs 锥面」比从 1.373 → 1.533（更立体、不是平板）。两条都进了自动不变量。

### 43.3 固定 4 格前移删掉

`sonic_boom.forward_offset` 默认 4.0 → **0.0**（云就在机体自身的锚点上）。按下这个键想再加前移，
仍然可以在调整器里按簇调（簇值优先于全局值），所以这个参数没有删、只是不再有出厂前移。

### 43.4 调整器「字体不显示、拖一下才出来」

根因：`AbstractSliderButton` 的构造器**不会**调 `updateMessage()`（原版只在 `setValue/onDrag` 里调），
而 `SonicAdjustScreen` 的四个滑块把标题写在 `updateMessage()` 里、构造完就没人调过 —— 于是标题是空字符串，
直到拖动触发 `applyValue()` 才第一次出现。0.12.0 在四个滑块的构造器末尾各调一次 `this.updateMessage()`。

### 43.5 蓝图为什么存不进去（真根因）

`SonicProfiles` / 服务端那张表都是按**簇键**（簇里最小的 UUID）存的，而蓝图保存回调里能拿到的只有
`SubLevelSaveFrame.sourceUuid()` —— 一串**单体 UUID**。`SonicBoomServer.profileFor(body)` 走
`SonicCluster.membersOf(body)`（客户端几何缓存），服务端根本是空表，于是每个帧都查不到参数 →
`profiles` 列表为空 → JSON 里一个字段都没写。放置时就算读到了，`notePlaced(单体)` 也和查询用的簇键对不上。

改法：

- 新增 `SonicBoomServer.profileForBody(UUID, snapshot)`：先试单体键，再用**调用方给的物理体快照**
  算出这个体的簇 → 按簇键（再按结构指纹）查；
- `SableBlueprintAdapter.onSave` 整次保存只取一次 `session.level()` 的快照，逐帧查，并打一行
  `blueprint saved: N of M body(ies) carry a sonic profile`；
- `onPlace` 写**每个落地 UUID** + **落地后簇键**（所有落地 UUID 里最小的那个），服务端和客户端两条腿都写；
- `probe` 包里加了 `blueprint=`（`SableBlueprintAdapter.status()`），服务端 armed 日志也打一次 ——
  下次「还是存不了」时先看 `/trailrework status` 的 `bp=`，就能分出是「桥没注册」还是「查不到参数」。

### 43.6 导弹尾迹「超视距看不见」：彻查结论

把当前源码和 `dist\versions\0.10.0\src` 逐文件 diff：

```
TrailRenderer.java        identical
TrailStore.java           identical
EntityTrailDriver.java    identical
ParticleTrailFeed.java    identical
MissileTrailLink.java     identical
TrailSettings.java        identical
TrailApi.java             identical
all 10 mixin/*.java       identical
TrailConfig.java          只多 fallbackTicks（其余行序/注释差异）
默认配置                 只多 fallback_ticks 一个键
```

也就是说**尾迹这条链从采样到渲染一个字节都没变**（`render_distance = 16384`、远距 puff 放大、无雾烟的 shader 都在）。
所以这次不是代码回归，得靠现场数据定位。为此 `/trailrework trails` 每行加了：

```
... cam=812m cull=16384 head=live    ← 头部离摄像机多远 / 会被哪个 render_distance 剔掉
trails listed=3 total=3 beyond256=2 beyond768=1 culled=0 farthest=812m
```

- `cam` 有值说明**几何真的存在**（采样/链接没问题），那看不见就是雾、遮挡或尺寸；
- `culled=1` 说明是 `render_distance` 剔的（那个 profile 的键要调大）；
- `beyond256=0` 而屏幕上确实没有 → 采样/链接根本没产生远距离的链，要查虚拟弹/粒子源。

### 43.7 测试与留档

- `SonicBoomTest`：`coneSize`（前移 0 + 显式 4 格验位移）、`volumeFill`（22 层、0.05、0.9321、不透明度一组新数）、
  `lifecycle`（60/100、grow 24 / shrink 20 / dismiss 10、驳回 0.5 秒）、`bundledDefaults`（新增 `dismiss_ticks`、
  体积/羽化新值）；`adjuster` 的两处「出厂值」改成从配置读，不再写死 4.0。
- `run-tests.ps1` 自动不变量 136 → **147 条**（新增 9 条配置项 + 2 条寿命夹取），18/18 用例 ok，无漂移。
- jar：`dist\trail_rework-0.12.0.jar`，213847 字节，sha256 `b85404c4…b9b3`；两份安装已换；
  两份 live 配置的 `sonic_boom` 段已同步成新值（`dismiss_ticks` 也加进去了）。

## 四十四、0.13.0：每次音爆长得都不一样 + 开局「残块闪一下再合成」

需求原文：

> 现在音爆云每次的出现、消失形状变化都是一样的，做一个出现、消失形状变化每次都不同的处理。
> 还有出现时不同时多闪出几块残缺的音爆云，然后再组成完整的音爆云，这个变化要很快，给人一种"闪烁"的感觉

两件事：**① 形状每次不同**（每团云一个种子，管壳间距 + 出现/消失的区块 + 时间轴），
**② 开局 0.4 秒的「残块闪烁」**（几块残缺的锥块闪出来、收拢、合成整团）。

### 44.1 为什么以前每次一模一样

三处都写死了，任何一处单独随机都不够：

| 位置 | 0.12.0 的做法 | 结果 |
|---|---|---|
| `jitterShell` | `fract(sin(layer·12.9898)·43758.5453)`，只跟层号有关 | 每团云内部那 22 层壳的半径**永远同一串** |
| `maskNoise` | 固定种子 `SEED_REVEAL` + `salt 0/1` | 出现/消失的团块**永远同一张图、同一个顺序** |
| `coverage` | 长出 24 / 散场 20 / 驳回 10 tick 写死 | 每团云**节奏也一样**，连"什么时候长满"都不变 |

### 44.2 每团云一个形状种子

`Cone.seed`（0 = 出厂固定形状，预览锥用 0）：

| 用途 | 改动 |
|---|---|
| 壳间距抖动 | `jitterShell(position, layer, shells, inner, seed)`：相位 `+ seed·1e-4`。种子 0 时相位偏移是 0，**和 0.12.0 逐位相同** |
| 出现/消失图案 | `maskNoise(..., salt, seed)`：方位加小数相位（保持绕一圈无缝）、沿轴 + `floorMod(seed·37,4096)·0.913`、径向 + `floorMod(seed·61,4096)·1.371` 整格偏移 → **整张换掉** |
| 时间轴 | `timelineScale(seed, which, settings)` = `1 + (hash01 - 0.5)·0.30·shape_variety`，长出/散场/驳回各一个 → **±15%**（种子 0 严格 1.0） |
| 散场噪声 | `salt = 1 + floorMod(seed, 3)` → 消失用的那张图也跟着换（以前固定是 1 号） |

种子的来源（`SonicCone.effectiveSeed`）：服务端 `spawn` 里新加一个 `seed` 字段 → **同一场空战里所有人看到的形状一致**；
老服务端没带（或者本地判定/客户端兜底）就本地抽一个。`shape_variety = 0` 时强制 0 = 回到 0.12.0 的「每次一样」。

可量证据（已进自动不变量）：

```
distinct shell radii over 64 seeds             64.0000   ← 以前是 1
worst radial opacity step over 64 seeds        0.0293    ← 换种子也没有把「一层一层」带回来（阈值 0.04）
the reveal mask changes with the seed          0.3086    ← 两张图案的平均差
timeline scale low / high edge                 0.8529 / 1.1409
```

### 44.3 开局残块闪烁（`flicker_*`）

时间线（`flicker_ticks = 8` = 0.4 秒，`flicker_fragments = 6`）：

```
age  0 ────────── 3 ────────── 6 ────── 8 ────────── 24 ────────── 60..100
      ↑ 6 块残缺锥块各自错开出场、20 Hz 随机亮暗、从旁边收拢过来
                          ↑ 整团云在窗口后 55% 淡入（assembly）
                                     ↑ 残块 alpha 归零、整团云 = 1（已经"组成完整"）
                                                ↑ 之后就是普通长出/保持
```

- **残**：每块只取整团锥的一小段 —— 方位 `2π·flicker_size·(0.55…1)`（实测 1.59…2.82 rad）、
  轴向 30%~60% 的锥长、再用自己那张噪声掩码把 `level` 压到 `0.45…0.70`（只亮一部分团块）。
  所以是「残缺的锥块」，不是「缩小的整团」。
- **闪**：`blink(index, tick, seed)` 每 tick 掷一次，`1.0` 或 `0.28`（不是 0：全黑会看成丢帧）。
  随机源是 **tick 索引**，一个 tick 之内恒定 —— 20 Hz 才读得出「闪」，逐帧随机会在 240 fps 下糊成灰。
- **不同时**：每块出场时间错开 0…0.35 个窗口（0…2.8 tick），六块的掩码 salt 互不相同。
- **合**：横向散布 `flicker_spread·(1-p)^1.3`（0.55 → 0）、半径倍率 `1+0.30·(1-p)`（1.12 → 1）、
  alpha 在窗口后 45% 淡出；同时整团云按 `assemblyLevel = smoothstep(0.45, 1, p)` 淡入 ——
  **窗口结束那一刻残块 = 0、整团云 = 1**，不会出现「都看不见」的空档，也不会先长满再被盖住。

渲染上残块和整团云走的是**同一段代码**（`Piece` 描述「画锥的哪一段 + 位移 + 透明度 + 掩码」），
所以残块的顶点位置、浓度分布、颜色和整团云严格对齐，合成时不会跳形。残块为了省顶点：不走流动噪声、
轴向 8 圈、但保留一份**静态**噪声的形状起伏（否则像切得整整齐齐的锥面）。

新增配置（`sonic_boom` 段）：

| 键 | 出厂 | 含义 |
|---|---|---|
| `shape_variety` | 1.0 | 形状随机度，0 = 每次完全一样（0.12.0 行为） |
| `flicker_ticks` | 8 | 残块窗口（tick），0 = 关掉 |
| `flicker_fragments` | 6 | 同时闪出几块 |
| `flicker_spread` | 0.55 | 残块横向散布（锥口半径倍数） |
| `flicker_alpha` | 0.8 | 残块相对不透明度 |
| `flicker_size` | 0.45 | 每块占整团多大（方位 × 轴向） |

调整器预览锥固定用种子 0、且 `revealed = true` → **不播闪烁**（页面上要看的是最终形状）。

### 44.4 和 0.12.0 的兼容

- `coverage(age, life, dismissAt, dismissLevel, settings)` 的旧签名保留，内部转发到「三段时长直接给」的新签名，
  所以老不变量（0.5、0.896、驳回 10 tick 一半…）一个都不用改；
- 种子 0 → 壳间距/噪声/时间轴**逐位等于** 0.12.0，预览和 `SonicBoomTest` 的既有期望全部照旧；
- 服务端 `spawn` 多一个 `seed` 字段，老客户端忽略它（`CompoundTag` 多字段无影响），
  新客户端收老服务端的包则本地随机 —— 两个方向都不炸。

### 44.5 测试与留档

- `SonicBoomTest` 新增 `shapeVariety()` 与 `flickerAssembly()`：
  64 个种子的壳半径/时间轴/径向台阶、噪声换种子后的平均差、`shape_variety = 0` 的开关、
  残块的方位/轴向/掩码/散布/纯函数性、闪烁变化率与亮档占比、合体三段进度、长出过程单调不回落、
  散场仍按 `coverage` 走、`spawn` 带来的 `seed` 被保留、无 seed 时本地抽。
- `run-tests.ps1` 自动不变量 147 → **191 条**（新增 44 条），18/18 用例 ok，无漂移。
- jar：`dist\trail_rework-0.13.0.jar`，219115 字节，sha256 `24a80d99…08a3`；两份安装已换；
  两份 live 配置的 `sonic_boom` 段已补上 6 个新键。

## 四十五、0.13.1：残块改成「一波一波」出现（这边一块 → 那边两块 → 另一边三块）

需求原文：

> 音爆云几块残缺的不能同时出现，要像这边出现一块→那边出现两块→另一边又出现几块这样子不同时出现，然后再形成完整的音爆云

### 45.1 0.13.0 为什么还是「一起闪一下」

| 0.13.0 的做法 | 实际效果 |
|---|---|
| 每块随机一个 `0…0.35 × 窗口` 的延迟（8 tick 窗口 = 最多 2.8 tick） | 六块的出场全部挤在 2.8 tick（140 ms）里 |
| 每块的方位是**独立随机**的（`slot + 0.25·hash`） | 六块均匀铺满一圈，没有「这一片 / 那一片」的读法 |
| 每块宽 100°~160°（`flicker_size 0.45`） | 一块就盖住半个锥，几块一叠就糊成整团 |

三条叠在一起：**时间没分开、方位没分组、单块太大** → 眼睛里就是「啪一下闪出一团残缺云」。

### 45.2 改法：按波次出场

`SonicCone` 里新增四个纯函数（都能无头对拍）：

| 函数 | 作用 | 6 块的结果 |
|---|---|---|
| `waveCount(fragments)` | 第 1 波 1 块、第 2 波 2 块、第 3 波 3 块…（最多 4 波） | **3 波** |
| `waveOf(index, waves)` | 哪块属于哪一波 | `0 / 1,1 / 2,2,2` |
| `waveStart(wave, waves)` | 这一波在窗口的哪个位置开始（最后一波 44%，后面留 34% 合成） | **0 / 0.22 / 0.44** |
| `waveCenter(wave, waves, seed)` | 这一波出现在哪一边（整团一个随机转向 + 一圈等分） | 相差 **120°** |

于是 `0.6 秒` 的窗口被切成四拍（12 tick）：

```
age 0 ── 2.6 ──── 5.3 ──── 7.9 ──────── 12
    │1 块      │+2 块    │+3 块        │残块淡出、整团淡入
    │这边      │那边     │另一边        │合成完整的音爆云
    └ 每块 20 Hz 随机亮暗，从自己那一边飞进来（散布 → 0）
```

- **波内不同时**：同一波里每块再晚 `0…0.36 tick`（`0.03 × hash`），两块不会叠成一块；
- **第一块 p = 0 就出**：保证「出现」不延迟（不会先黑 1~2 tick 再闪）；
- **每块自己的进度** `local = (p - start) / (1 - start)`：收拢（散布 0.55 → 0）和缩放（半径 1.12 → 1）
  都按 local 走，所以第二、第三波也看得见「从旁边飞进来」，而不是一出现就在最终位置；
- **合体段后移**：`assemblyLevel = smoothstep(0.66, 1, p)`（0.13.0 是 0.45），三波走完才开始合成；
- **单块收小**：`flicker_size 0.45 → 0.40`（一块 80°~145°），波次之间的分界看得出来；
- **窗口拉长**：`flicker_ticks 8 → 12`（0.6 秒）。8 tick 时三波只隔 90 ms，眼睛还是容易读成一整下；
  嫌慢可以调回 8，但那时建议把 `flicker_fragments` 调小（4 块 = 2 波）。

实测（自动不变量里的数）：

```
waves for six fragments              3
wave start 0 / 1 / 2                 0.00 / 0.22 / 0.44
wave gap in ticks                    2.64        （130 ms）
closest two waves are apart by deg   40.55       （不同波次最近的两块也差 40°）
fragments visible at 2%  / 15%       1 / 1
fragments visible at 30% / 50%       3 / 6
fragments visible at the end         0
assembly at 66% / 83% / 100%         0 / 0.5 / 1
```

### 45.3 测试与留档

- `SonicBoomTest.flickerAssembly()` 扩成五段：波次（`waveCount/waveOf/waveStart`）、
  **各进度上看得见几块**（1/1/3/6/6/0）、残块的尺寸与收拢、闪烁、合体；另加 `visible()/centerOf()/angleBetween()` 三个辅助。
- `run-tests.ps1` 自动不变量 191 → **203 条**（新增 12 条波次/可见块数/合体节点，改了 12 条旧数），18/18 用例 ok、无漂移。
- jar：`dist\trail_rework-0.13.1.jar`，219686 字节，sha256 `cd5f1b00…c59d`；两份安装已换；
  两份 live 配置的 `flicker_ticks` / `flicker_size` 已同步成 12 / 0.40。

## 四十六、0.13.2：残块改成「从锥尖长出来、向外沿延伸」

需求原文：

> 我发现音爆云形成时是从外沿向内部来形成的，要反过来，残缺部分从锥尖处形成，向外沿延伸

### 46.1 「从外沿往内部」是哪儿来的

0.13.0/0.13.1 的残块有两处都是「从外面往中间」：

| 位置 | 旧做法 | 观感 |
|---|---|---|
| `fragment.offsetU/V` | 每块从自己方位**横向散开** `flicker_spread = 0.55` 个锥口半径，再随进度收拢到 0 | 几块从锥**侧外**「扑」到锥面上 —— 就是「从外沿往内部」 |
| `fragment.radiusMul` | 出现时半径 ×1.12，随进度收回 1 | 残块比最终位置**大一圈**，看起来是从外面缩进来 |
| `fragment.ringLo/ringHi` | 轴向在**锥长中间**取一段（`ringLo = 0.35·hash`、跨度 0.31…0.43），和锥尖没关系 | 出场位置在锥的腰上，锥尖是最后才被整团云的掩码补上的 |

三处叠起来，眼睛读到的就是「外面先有、里面后填」。

### 46.2 改法：锚在锥尖、沿轴向外长

| 项目 | 0.13.1 | 0.13.2 |
|---|---|---|
| 轴向范围 | `ringLo = 0.35·hash`、`ringHi = ringLo + 0.31…0.43` | **`ringLo = 0.06·hash`（贴着锥尖）**、`ringHi = tip + (finalReach − tip)·(0.30 + 0.70·local)` |
| 最远端 | 固定约 0.6~0.78 锥长 | 随这一块自己的进度从 **~20%** 长到 **55%~100%** |
| 横向散布 | `flicker_spread = 0.55`（收拢到 0） | **0**（不再从侧面飞进来；键还在，想要旧观感可以调回 0.2~0.5） |
| 半径倍率 | 出现时 ×1.12 → 1 | 只 ×1.032 → 1（去掉「从外面缩进来」） |
| 整团云的淡入 | 掩码阈值全锥均匀 | 新增 `tipBias`：越靠锥尖阈值降得越多，**锥尖先实、锥口最后铺满** |

`Piece.tipFirst` + `SonicCone.tipBias(tipFirst, level, t)` 是整团云那一半：

```
tipBias = tipFirst × 0.9 × (1 − level) × (1 − t)
```

- `level → 1` 时严格归零 → **完整的云不会永久偏心**，也不影响 0.12.0 以来任何「整团可见」的判定；
- 散场（dissolve）时 `tipFirst = 0` → 消失还是全锥一起散，跟以前一样；
- 预览锥 `revealed` → 不参与，形状不变。

实测（同一块 index 0，seed 4242）：

```
age 0%   span 0.2056   hi 0.216    ← 锥尖上一小截
age 10%  span 0.2536   hi 0.264
age 30%  span 0.3495   hi 0.360
age 60%  span 0.4935   hi 0.504
age 90%  span 0.6374   hi 0.648
age 100% span 0.6854   hi 0.696    ← 长到 70% 锥长
```

`ringLo` 在 64 个种子 × 6 块里只落在 `0.0000 … 0.0599`（就是那 6% 的错开，免得六块在锥尖那一个点上叠六层）。
三个波次的出现顺序、方位间隔、20 Hz 闪烁、66% 之后合成 —— 全部沿用 0.13.1。

### 46.3 测试与留档

- `SonicBoomTest`：`fragment spread at birth / half way` 改成 0（不再横向收拢）、`fragment starts a bit too big` 1.1204 → **1.0321**、
  `shortest / longest fragment` 0.3077/0.4254 → **0.1736/0.7248**；新增「残块都锚在锥尖（≤6%）」
  「残块轴向 30% 时 0.3495」「残块轴向结束时 0.6854」「tip bias 在锥尖 0.72 / 锥口 0 / 中段 0.36 / 完成后 0 / 关掉时 0」。
- `run-tests.ps1` 自动不变量 203 → **211 条**，18/18 用例 ok、无漂移。
- jar：`dist\trail_rework-0.13.2.jar`，219929 字节，sha256 `5a1bf41e…1ad3`；两份安装已换；
  两份 live 配置的 `flicker_spread` 已改成 0（`flicker_ticks 12` / `flicker_size 0.40` 沿用 0.13.1）。

## 四十七、0.14.0：别人的音爆云也能看见（世界位姿包 + 超远距放大）

需求原文：

> 现在在服务器还是看不到别人飞机的音爆云，要像气动尾迹那样超远视距可见，要真正渲染出来

### 47.1 根因：云挂在**物理体**上，而别人的飞机根本没有体

音爆云的渲染是这么取位置的（`SonicCone.render`）：

```java
SableSubLevels.Body body = bodies.get(cone.body);   // 0.13.x
if (body == null) continue;                          // ← 整团云直接跳过
Object pose = SableSubLevels.renderPose(body.subLevel(), partialTick);
```

而 `bodies` 是**客户端**从 Sable 的 `SubLevelContainer` 里拿到的物理体集合 —— Sable 只把**附近**的体同步给客户端。
0.11.0 起服务端确实已经把 `spawn` 广播给同维度的所有人（`SonicNetwork.toLevel`），所以：

| 环节 | 状态 |
|---|---|
| 服务端判定 + 广播 spawn | ✅ 早就通了（`/trailrework status` 的 `server=<booms=… clouds=…>` 有数） |
| 客户端收到 spawn、建出一团云 | ✅ 通了（`SonicCone.active()` 里真有这团云） |
| 客户端**画**这团云 | ❌ `bodies.get(uuid) == null` → 跳过（几百格外的飞机体根本没同步过来） |

另外还有两个帮凶：
- `render()` 开头 `if (… \|\| bodies.isEmpty()) return;` —— 客户端一个体都看不到时，连预览和外来的云都不画；
- 远距放大 `distance_scale_max = 3.5` 在 800 格就到顶，更远又退回一个小白点。

### 47.2 修法：服务端把「这团云在世界里的位置」发下来

新增一个动作 `trail_rework:pose`（S→C，0.14.0）：

| 字段 | 含义 |
|---|---|
| `body` | 物理体 UUID（和 spawn 同键） |
| `anchorX/Y/Z` | 这团云**世界**锚点（服务端用体局部锚点 + 体位姿算好的） |
| `forwardX/Y/Z` | 世界朝向（锥尖方向） |
| `vx/vy/vz` | 速度（**格/tick**，来自 `Track` 的时间窗平均） |

服务端在 `SonicBoomServer.tick` 里，每团活着的云每 `pose_ticks`（默认 **2** = 10 Hz）发一次；
客户端 `SonicCone.noteWorldPose(...)` 存进 `WORLD` 表（键 = 体 UUID，附一个 tick 时钟），渲染时：

```java
SableSubLevels.Body body = bodies.get(cone.body);
if (body != null)      { …原来的「挂在体上」的精确路径… }
else if (!worldAnchor(cone.body, partialTick)) continue;   // ← 0.14.0：没有体就用服务端位姿
```

`worldAnchor()` 做**速度外推**：`anchor + v × (clock − receivedAt + partialTick)`，上限 `pose_ticks × 10`
（20 tick）。为什么必须外推：340 m/s 的飞机两 tick 就飞 34 格，不外推的话云会一跳一跳地落后
（帧内还带 `partialTick`，所以 60 fps 下每帧都在动，不会一 tick 顿一下）。

配套：
- `render()` 的 `bodies.isEmpty()` 早退**删掉**（只留「没有云」这一条）；
- 位姿缓存跟着云清：`WORLD.keySet().removeIf(body -> !aliveFor(body))`，
  另外超过 `pose_ticks × 10` tick 没更新的也丢（包断了就不要再外推）；
- `/trailrework status` 的 `cone …` 行末尾多了 `remote=<n>`（缓存了几个体的世界位姿）——
  在服务器上如果自己的云正常、别人的云没有，看这个数字就知道 pose 包到底到没到；
- `distance_scale_max` 3.5 → **6.0**：`1 + (d − 96) × 0.0035` 在 1525 格才封顶，
  8 格宽的锥在 1500 格外是 48 格（≈1.8°），能读出一个团而不是一个点。近处（≤96 格）完全不变。

### 47.3 为什么不用「跨维度同步物理体」那种做法

Sable 同步哪些体是它自己的策略（性能取捨），去改它既越界又脆弱。这条链上真正缺的只是
**「这团云在世界哪里、朝哪」** 三加三个数，服务端本来就知道，直接在已有的通道里加一个动作最省。

### 47.4 测试与留档

- `SonicBoomTest` 新增 `remotePose()`：没有物理体也能建出一团云、`pose` 包进缓存、锚点三个分量、
  **两 tick 外推 34 格**、外推上限 440（= 100 + 17×20）、云散完后缓存清空、时钟在走。
- `run-tests.ps1` 自动不变量 211 → **219 条**（新增 8 条位姿/外推 + 把「远距放大封顶」从 3.5 改成 6.0），
  18/18 用例 ok、无漂移。
- jar：`dist\trail_rework-0.14.0.jar`，222278 字节，sha256 `5dced362…26e3`；两份安装已换；
  两份 live 配置补了 `pose_ticks: 2`、`distance_scale_max` 改成 6.0。

### 47.5 如果服务器上还是没有别人的云，按这个顺序看

1. `/trailrework status` 里 `cone …` 行的 `remote=` 是不是 0：**0 = pose 包没到**（服务端没发/版本不一致），
   非 0 而屏幕还是空的 → 位置/朝向不对（把 `remote=` 和 `server=<… clouds=…>` 一起看）；
2. `server=<bodies=… clouds=…>`：`clouds=0` 说明服务端连自己的判定都没留下东西；
3. 服务器和客户端的 jar 必须都是 0.14.0（`pose` 是新动作，老服务端不会发）。

## 四十八、0.15.0：整层尾迹搬进粒子管线（光影渲染修复）+ 互串修复 + 飞控 0.8.5 气动尾迹重新接管

这一轮回答三个长期问题：①开光影时气动尾迹 / 热诱弹 / 音爆云「发亮、像塑料片、不和场景融合」；
②同种弹不同弹体之间的虚线尾迹互相「织网」；③飞控学（Create: Flight Control）0.8.5 换了气动尾迹实现，
我们的替换静默失效。

### 48.1 别人是怎么解决的（先看清楚再动手）

把三方实现都反编译对过（`create-fire-control-1.0.5beta3`、`mianbaos_modernwarfare-2.7.1beta4`、
`create_flight_control-neoforge-0.8.5`），结论一句话：

> **凡是在光影下看着对的尾迹，都是「一个 `Particle` + 粒子精灵图」画的；凡是我们这种自绘 `RenderType` +
> 自己的 core shader 的，都不对。**

- `create_fire_control`：`BeamMissileParticles`（包一层原版粒子、改 alpha 与尺寸，
  `PARTICLE_SHEET_TRANSLUCENT`）；`Mianbao` 2.7.1 新增 `MissileExhaustRenderer`：`POSITION_TEX_COLOR` +
  `missile_exhaust.png` + 自己的 core shader + `IrisApi.isRenderingShadowPass()` 跳过阴影通道 +
  `AFTER_LEVEL` 用 `MultiBufferSource` 画；身份是**导弹实体 UUID**（`Map<UUID, Track>`）——所以它既不吃错光，
  也不会互串。
- `create_flight_control` 0.8.5：`AerodynamicTrailClientEffects` 每 tick 往 `ParticleEngine` 塞一个
  `TrailBatch` 粒子（`PARTICLE_SHEET_TRANSLUCENT`、`getRenderBoundingBox = AABB.INFINITE`、`tick()` 立刻自删），
  由 `AerodynamicTrailMesh` 在粒子渲染里一次画完所有尾迹；身份是 `body.getUniqueId() ^ rotl(pos)`，历史按
  发射器分开存（`AerodynamicTrailHistory` 的 active/detached）——也没有「最近匹配」。
- 我们自己的 `SmokeRenderType`：`POSITION_COLOR` + 自己的 core shader + `AFTER_TRANSLUCENT_BLOCKS` 用
  `BufferSource` 画。core shader 确实躲过了 Iris 的程序替换（0.6.4 的功劳），但**代价是它也不在任何光影包的
  通道里**：吃不到 lightmap、雾、曝光、云的合成顺序，所以开光影时它永远像一张发亮的塑料片。

`PARTICLE_SHEET_TRANSLUCENT` 走 `GameRenderer.getParticleShader()`，Iris 会把它落进粒子通道；
它的 `begin()` 自带 `depthMask(false)` + 默认混合 + 粒子图集，所以我们只要把顶点写成
`POSITION_COLOR_TEX_LIGHTMAP`（`DefaultVertexFormat.PARTICLE`）就白拿「光和雾」。

### 48.2 改法：一个粒子画整层（新文件 + 小改动）

| 文件 | 作用 |
|---|---|
| `TrailParticles.java`（新） | 注册 `trail_rework:batch`（`SimpleParticleType` 构造器是 `protected` → 子类 `TrailBatchType`），在 `RegisterParticleProvidersEvent` 里拿 `SpriteSet`（`trail_soft` / `trail_flat` 两格），并提供常量 UV 与 `status()`。 |
| `TrailBatchParticle.java`（新） | 唯一载体：`getRenderType() = PARTICLE_SHEET_TRANSLUCENT`、`getRenderBoundingBox = AABB.INFINITE`（否则整层被视锥剔除）、`tick()` 立刻 `remove()`、`render()` 转给 `TrailRenderer.renderAsParticle`。 |
| `TrailRenderer` | 新增 `renderAsParticle`、`pumpBatchParticle`、`lightAt`、`setLight`；`vertex(...)` 在粒子管线里补 `.setUv(常量UV).setLight(light)`；`onRenderLevelStage` 在粒子管线生效时直接 `return`（两层不能同时画）。 |
| `EntityTrailDriver` | 每客户端 tick 末尾调 `TrailRenderer.pumpBatchParticle()`。 |
| `TrailConfig` | 新增 `render_via_particles`（默认 `true`）；关掉即退回 0.14.0 的自绘路径，方便现场对比。 |
| `TrailRework` | `ClientOnly` 里 `TrailParticles.register(modEventBus)`。 |
| 资源 | `assets/trail_rework/particles/batch.json` + `textures/particle/trail_soft.png`（64×64 径向渐隐）、`trail_flat.png`（16×16 纯白）。 |

顶点顺序：`DefaultVertexFormat.PARTICLE` 的元素是 position → color → uv0 → uv2，所以 `vertex(...)` 里必须
`setColor` → `setUv` → `setLight`（顺序错 `BufferBuilder` 会抛）。坐标空间和原版粒子**完全一致**：顶点写
「世界坐标 − 相机坐标」，`ModelViewMat` 由粒子通道给成相机旋转，所以 `renderAsParticle` 传的矩阵是
`new Matrix4f().translation(-camera)` —— 和 0.14.0 那条路径的 `poseStack.translate(-camera)` 等价，
几何一个字没改。

`lightAt` 用 `LevelRenderer.getLightColor(level, pos)`；每条带子取**最新采样**的位置（音爆云取相机位置，
云在天上、天光主导），查询失败一律退 `FULL_BRIGHT`，绝不让光照查询把整层吃掉。

副作用一处：旧光晕层是 `NO_DEPTH_TEST`，粒子管线**一定有深度测试**，所以 `star(...)` 里把星点沿「指向相机」
方向挪 `0.25 + size*0.15` 格，免得被闪光弹自己的模型啃掉半边。

### 48.3 互串：把「离谁近」换成「在谁的尾流轴上」

旧 `EmitterIndex.nearest` 用 3D 距离打分、半径 `max(6, 速度*4)`。编队飞行的两发弹横向只隔两三格，而尾烟是在
**弹尾后方几格**产生的 —— 「A 弹尾巴上的烟」到 B 弹的 3D 距离常常比到 A 弹本体还近：

- 这颗烟被判给 B → A 的带子少一段（**虚线**）、B 的带子多一段（**织网**）；
- 被误判成「有主」的粒子还会被 `interceptParticle` 的 `owned` 分支直接吞掉，所以虚线不会自己长回来。

0.15.0 改成三道门，全过才认领（否则交给粒子链那条路）：

1. `along >= -1.5`：烟必须在弹体**后面**；
2. `along <= max(3, 速度*3)`：太远的烟不是这发的；
3. `lateral <= max(1.25, 速度*0.35 + 0.6)`：到**尾流轴**（沿速度方向的直线）的垂直距离。

外加朝向门 `axis·velocity >= 0.25`（对头飞的两发弹尾流轴是同一条线，必须排除）。候选之间先比 `lateral`
再比 `|along − 喷口距离|`，轴线交叉时也只会挑一个、不会来回跳。

### 48.4 飞控 0.8.5：旧接管目标没了，改挂 `sampleCreator`

0.8.5 删掉了 `SonicBoomClientEffects.sampleAerodynamicTrail(long, Vector3d, …)`，换成
`AerodynamicTrailClientEffects.sampleCreator(ClientSubLevel, Pose3dc, AerodynamicTrailCreatorBlockEntity, long)`，
并且自己也会画 ribbon（`AerodynamicTrailMesh` + `TrailBatch` 粒子）。`@Pseudo` 的 mixin 在目标类不存在时是
**静默跳过**的，所以我们的替换「失效但不报错」。

新 mixin `AerodynamicTrailFxMixin`：

- 注入 `sampleCreator` 的 `HEAD` 并 `cancel`（它自己的 `TRAILS` 因此恒空、`hasSmoke` 恒 false，那个
  `TrailBatch` 粒子根本不会生成 → 不会出现两条气动尾迹）；
- 用 `@Coerce` + 缓存 `MethodHandle` 读飞控的类（`ClientSubLevel.getUniqueId()`、`Pose3dc.transformPosition`、
  `AerodynamicTrailCreatorBlock.FACING`、`creator` 的 `length/thickness/alpha/red/green/blue/minSpeed/isActive`），
  编译期完全不需要飞控的 jar（发布版 `build-trail.ps1` 照旧只吃 MC libraries）；
- key 复刻它自己的 `trailKey(uuid, pos)`（`msb ^ rotl(lsb,21) ^ rotl(pos.asLong,7)`），所以「一个发射器方块 =
  一条带子」，在移动的物理体上也不会错位；
- 发射点用 `pos + 0.5 − facing*0.46875` 再经 `pose` 变换（和它的 `setEmitter` 一致），相位取当帧
  `partialTick`（它只每 tick 采样一次，相位不带上的话尖端会超前/滞后一 tick）；
- 旧 mixin `SonicAerodynamicTrailMixin` **保留**（0.8.3 及更老版本仍靠它），目标缺失时静默不生效。

### 48.5 验证与产物

- 编译：41 个源文件、92 个条目；jar `dist\trail_rework-0.15.0.jar` **233457 字节**，sha256
  `a35fdf0690fc568390a3e15caffe3468aa91eef99ce003255de8b36af9be8a36`。
- 无头测试：18/18 通过、219 条不变量在范围内（这轮没改数学，`render_via_particles` 只影响绘制路径）。
- 两份实例 `mods` 已换成 0.15.0；live 配置不用补键（缺省即 `true`）。
- 快照：`dist\versions\0.15.0\`。

### 48.6 现场判断走到哪条路

1. `/trailrework status` 的 `smoke type:` 行是旧 core shader 的状态；粒子精灵没注册成功时整层自动退回旧路径
   （观感回到 0.14.0，不会崩）；
2. 想对比：把 `trail_rework.json` 的 `render_via_particles` 改 `false` 重启，尾迹立刻回到「发亮的自绘层」；
3. 气动尾迹：`/trailrework status` 的 `aero takeover` 计数在动 = `AerodynamicTrailFxMixin` 挂上了；
   飞控自己的 ribbon 与我们的不会同时出现（它的 `TRAILS` 被我们清空）。

## 四十九、0.16.0：气动尾迹 / 热诱弹尾迹 / 音爆云搬进火控的导弹尾迹通道

### 49.1 目标

0.15.1 能看见尾迹，但**开光影仍然不兼容**。火控 / 面包的导弹尾迹在光影里是正常的，用户的要求因此很直接：
不要再各画各的「差不多像」的通道，把我们的三层（气动尾迹、热诱弹尾迹、音爆云）**搬进和它完全一样的那条通道**。

### 49.2 逐项对照（改前 → 改后）

| 项 | 面包 `MissileExhaustRenderer$ExhaustType` | 我们 0.15.1 | 我们 0.16.0 |
|---|---|---|---|
| 顶点格式 | `POSITION_TEX_COLOR` | `POSITION_COLOR` | **`POSITION_TEX_COLOR`** |
| 程序 | 自己的 core shader `missile_exhaust`（`RegisterShadersEvent`） | 自己的 `smoke`（`POSITION_COLOR`） | 自己的 `smoke`（`POSITION_TEX_COLOR`，含 `Sampler0` + 同样的 blend 块） |
| 贴图 | `textures/effect/missile_exhaust.png`，blur=on / mipmap=off | 无贴图 | `textures/effect/trail_smoke.png`（16×16 纯白），blur=on / mipmap=off，所有顶点取 `(0.5, 0.5)` |
| 透明 / 剔除 / 深度 | `TRANSLUCENT_TRANSPARENCY`、`NO_CULL`、`LEQUAL_DEPTH_TEST` | 同 | 同 |
| 写掩码 | `COLOR_WRITE`（不写深度） | 同 | 同 |
| 阶段 | `RenderLevelStageEvent.Stage.AFTER_LEVEL` | `AFTER_TRANSLUCENT_BLOCKS` | **`AFTER_LEVEL`** |
| 矩阵 | `pushMatrix().identity()` + `applyModelViewMatrix()`，CPU 侧 `ModelViewMatrix * poses.last().pose()` | GPU modelview 原样 + `poseStack.translate(-camera)` | **GPU modelview 压平成单位阵**，CPU 侧 `event.getModelViewMatrix() * translate(-camera)` |
| 阴影通道 | `IrisApi.isRenderingShadowPass()` 跳过 | 无 | **同样的反射跳过** |
| 批次 | `buffers.getBuffer(TYPE)` → `endBatch(TYPE)` | 同 | 同 |

只保留了「不写深度（`COLOR_WRITE`）」这一项我们自己的反色修复，其余全对齐。

### 49.3 为什么顶点格式换了就必须关掉 0.15.0 的粒子路径

`POSITION_TEX_COLOR` 的属性只有 `Position + UV0 + Color`，**没有 UV2（lightmap）**：在这条通道里调
`vertex.setLight(...)` 是往不存在的属性写数据。粒子路径（`DefaultVertexFormat.PARTICLE`）恰恰必须写 lightmap，
两条路不能同时是主路径。所以：

- `render_via_particles` 默认改为 `false`（粒子路径保留为兜底，代码没删）；
- 老配置里的 `"render_via_particles": true` 会被**忽略**：`apply()` 里先看有没有 `flatten_modelview` 键
  （0.16.0 才有的键），没有就认定是 0.16.0 之前的配置，`renderViaParticles` 强制 false —— 否则升级后
  用户配置里那行 `true` 会让新通道永远不被选中，等于这轮白改。

### 49.4 改动的文件与函数

| 文件 | 改动 |
|---|---|
| `SmokeRenderType.java` | `create()` 加 `setTextureState(TextureStateShard)`（`setAccessible` 反射构造，它是 `protected` 内嵌类）；顶点格式 → `POSITION_TEX_COLOR`；新增 `textured()`；`vanillaShader()` 从 `POSITION_COLOR_SHADER` 换成 `GameRenderer::getPositionTexColorShader`（格式必须对上） |
| `TrailShaders.java` | `ShaderInstance` 格式 → `POSITION_TEX_COLOR`；新增 `TEXTURE` 常量、`shaderOrVanilla()` 的兜底换成 `getPositionTexColorShader()`、`shadowPass()`（`IrisApi#isRenderingShadowPass` 的 `MethodHandle`，没装 Iris 时 `CHECK == null` → 直接 false） |
| `smoke.json` | `attributes: Position, UV0, Color`、`samplers: Sampler0`、blend 块补 `srcalpha/dstalpha`（与面包逐字相同） |
| `smoke.vsh` | 传 `UV0 → texCoord` |
| `smoke.fsh` | `texture(Sampler0, texCoord) * vertexColor * ColorModulator`，`a <= 0.001` discard |
| `TrailRenderer.java` | 阶段 → `AFTER_LEVEL`；开头 `TrailShaders.shadowPass()` 早退；`onRenderLevelStage` 只负责矩阵与 try/finally，绘制抽到新的 `drawCameraRelative(...)`；`vertex()` 在 `texturedVertices` 时写 `setUv(0.5, 0.5)`；新增 `texturedVertices` |
| `TrailConfig.java` | `renderViaParticles` 默认 false + 迁移逻辑；新增 `flattenModelView`（默认 true，`flatten_modelview`） |
| `trail_rework.default.json` | `render_via_particles: false`、新增 `flatten_modelview: true` + 两行说明 |
| `TrailCommand.java` | `/trailrework status` 新增一行 `channel: stage=after_level modelview=flattened vertex=position_tex_color particle_fallback=false` |
| `tools/make_trail_texture.py` | 生成 `textures/effect/trail_smoke.png`（16×16 纯白） |

关于贴图为什么是纯白：这条通道的**几何没有可用的 UV**（顶点是逐 sample 的带状四边形和音爆云的环带网格），
硬套一张烟团贴图会让每个四边形各自贴一张小图，近看是「一串珠子」。所以取纯白、所有顶点采同一点，
乘出来是 1 —— 顶点 alpha 的渐变原样保留，观感和 0.14.x 的自绘层完全一致，而通道本身（格式 / 程序 / 状态 /
阶段 / 矩阵）与火控一模一样。贴图留成真实资源而不是去掉 sampler，是为了以后要换真正的贴图时不用再动 RenderType。

### 49.5 矩阵为什么要压平

改成 `AFTER_LEVEL` 之后，GPU 上的 `ModelViewMat` 是「关卡阶段跑完之后残留的那个」——正常流程里它是相机变换，
但光影包 / Sodium 在这一步有没有把它还原，是它们各自的实现细节。面包的做法是把 `ModelViewStack` 压成单位阵
（`pushMatrix().identity()` + `applyModelViewMatrix()`），相机变换改由 CPU 侧的
`event.getModelViewMatrix()` 承担，绘制完再 `popMatrix()` + `applyModelViewMatrix()` 还原。
这样「GPU 上此刻是谁的 modelview」与尾迹无关，两条路（有没有光影）走的是同一段代码。

我们保留了一个开关 `flatten_modelview`：`false` 时回到 0.15.1 的行为（GPU modelview 不动、CPU 侧只做
`translate(-camera)`），万一某个光影包在 `AFTER_LEVEL` 的 modelview 语义和我们预期不同，这是最短的对照实验。

### 49.6 性能

- 顶点数与几何一字未改；
- 每顶点 24 字节（`POSITION_TEX_COLOR`），比 0.15.x 的粒子路径（`POSITION_COLOR_TEX_LIGHTMAP`, 28 字节）小，
  比 0.14.x 的无贴图路径（16 字节）大 50%；
- 一次 `endBatch` = 一个 draw call，与以前一样，但比粒子路径少了每 tick 的粒子对象、每帧的重 tessellate 和
  粒子队列遍历；
- 多一次双线性采样（纯白贴图），fill-bound 的机器上最坏几个百分点；
- 跳过 Iris 阴影通道：省掉整整一遍尾迹几何（音爆云那种体量最明显）。

### 49.7 验证与产物

- 编译：41 个源文件、94 个条目；jar `dist\trail_rework-0.16.0.jar` **236894 字节**，sha256
  `e79cc3dbfd90e7cfe932bfb7120519eb7fa73042abbb144d83a2b36f56f2c1ff`。
- 无头测试：18/18 通过、219 条不变量在范围内（这轮只动绘制通道，没碰数学）。
- 两份实例 `mods` 已换成 0.16.0；老配置不用手改（迁移逻辑见 49.3）。
- 快照：`dist\versions\0.16.0\`。

### 49.8 现场怎么判断

1. `/trailrework status` 的 `channel:` 行应显示 `stage=after_level modelview=flattened vertex=position_tex_color
   particle_fallback=false`；`smoke type:` 显示 `ok / shader ok` = 自定义层 + 自定义 core shader 都在；
2. 日志里应有 `smoke quads use trail_rework:smoke instead of position_color (iris: pack on, shader ok)`；
3. 尾迹位置若整体偏移/不动 → 把 `flatten_modelview` 改 `false` 重启，那是「GPU modelview 语义」的问题，
   不是几何的问题；
4. 若整层尾迹消失 → 先看是不是退到了粒子路径（`particle_fallback=true`），再确认 `render_via_particles`
   确实没被配置改成 true。

## 五十、0.16.2：专用服务器上「音爆参数写不进蓝图」的修复

### 50.1 现象

专用服务器保存 Sable 蓝图时日志里出现一条 WARN，然后蓝图里一个音爆参数都没有：

```
[Server thread/WARN] [co.tr.TrailRework/]: [trail_rework] failed to write sonic profiles into the blueprint
java.lang.RuntimeException: Attempted to load class net/minecraft/client/multiplayer/ClientLevel
    for invalid dist DEDICATED_SERVER
    at RuntimeDistCleaner.processClassWithFlags(RuntimeDistCleaner.java:60)
    at com.trailrework.SonicCluster.membersOf(SonicCluster.java:37)
    at com.trailrework.SonicBoomServer.profileFor(SonicBoomServer.java:399)
    at com.trailrework.SableBlueprintAdapter.entryFor(SableBlueprintAdapter.java:241)
    at com.trailrework.SableBlueprintAdapter.onSave(SableBlueprintAdapter.java:125)
```

调用链是：蓝图保存 → 适配器要按**簇键**查这个体的音爆参数 → `SonicCluster.membersOf(seed)` 拿
`SonicBoom.live().values()` 当快照 → `SonicBoom` 是纯客户端类（它自己 import 了 `ClientLevel`）→
专用服务器上 FML 的 `RuntimeDistCleaner` 直接拦下类加载。

**不是整个服务端兼容没做，而是一条服务端路径顺手拿了客户端的表。** 但它确实是 0.16.0 及更早的真实缺陷，
而且代价不小：异常被 `SableBlueprintAdapter` 兜住 → 蓝图里没有音爆参数；每保存一个物理体就抛一次异常栈（服务端白白付钱）。

### 50.2 架构约定（这轮重新确认）

超视距可见是这套尾迹的核心，分工必须一直是：

| 谁 | 干什么 |
|---|---|
| **服务端** | 读 Sable 物理体快照 → 判超视距音爆触发 → **只发包**（`SonicPayload`：spawn / keep / pose / dismiss / probe / profiles）。不建任何几何、不碰任何渲染类 |
| **客户端** | 收到包之后自己建云、自己画（`SonicCone` / `SonicBoom` 的绘制全在 `Dist.CLIENT` 初始化的 `ClientOnly` 里），尾迹层也全在客户端 |

蓝图书写是**保存时的一次性动作**，不是每 tick；它不属于渲染，只属于「参数表」。

### 50.3 修复

新增 `ClientBodies`（唯一的客户端物理体入口）：

```java
static Collection<SableSubLevels.Body> all() {
   return CLIENT ? SonicBoom.live().values() : List.of();
}
static SableSubLevels.Body get(UUID id) { ... }
```

- 公共代码（`SonicCluster`、`SonicProfiles`、`SonicBoomServer`、`SableBlueprintAdapter`）一律经它取体；
- 服务端 `CLIENT == false` → 空表 → 「簇 = 它自己」，而**引用 `SonicBoom` 的那一行永远不会被执行**
  （JVM 的方法符号解析是首次执行时做的，不是类加载时做的），所以 `ClientLevel` 不会出现在常量池的使用路径上；
- `dist` 的判定是**三档**的，因为无头测试的 JVM 里没有 FML 引导、`FMLEnvironment.dist` 是 `null`：
  ① 有 `dist` 就用它；② 没有就看 `net.minecraft.client.Minecraft` 能不能加载（无头测试 = 能，算客户端）；
  ③ 都失败 = 服务端。
  （0.16.1 的内部构建在无头测试里就是在这里 NPE 的，所以定版是 0.16.2。）

另外两处也跟着改了，都是为了让公共代码**完全不出现** `SonicBoom`：

| 文件 | 改动 |
|---|---|
| `SonicCluster` | `boxSeparation` 的数学搬成 `SonicCluster.separation(...)`；`membersOf` / `describe` / `designKeyFor` 改走 `ClientBodies` |
| `SonicBoom` | `boxSeparation` 变一行委托（保持单一实现，客户端调用点不用改） |
| `SonicProfiles` | `byDesign` 的 `SonicBoom.live().values()` → `ClientBodies.all()` |
| `ClientBodies`（新） | 三档 dist 判定 + `all()` / `get()` / `available()` |

**服务端因此反而更快**：保存蓝图从「每个体抛一次异常 + 建栈」变成普通查表；而且快照本来就是服务端拿得到的
（`SableSubLevels.snapshot(ServerLevel, …)`），于是 `profileForBody` 那条「按几何算簇键」的正路终于能在服务端跑通 ——
蓝图里的音爆参数是**靠簇键 + 结构指纹查到的**，不再依赖客户端那张 live 表。

静态审计（`javap -c`，扫编译产物的常量池）：

| 类 | `net/minecraft/client` 引用 | `SonicBoom` 引用 |
|---|---|---|
| `SonicCluster` | 0 | 0 |
| `SonicProfiles` | 0 | 0 |
| `SonicBoomServer` | 0 | 0 |
| `SableBlueprintAdapter` | 0 | 0 |
| `SableSubLevels` / `SableSubLevels$Body` | 0 | 0 |
| `ClientBodies` | 0 | 2（都在 `CLIENT` 分支里） |
| `SonicNetwork` | 0 | 6（都在 `if (!client) return;` 之后的 `dispatch` 里） |

### 50.4 验证与产物

- 编译：42 个源文件、95 个条目；jar `dist\trail_rework-0.16.2.jar` **237925 字节**，sha256
  `bd8091af3b327ceb07c67b48a8f79eedc28a433fa2793d87942a5de705590e00`。
- 无头测试：18/18 通过、219 条不变量在范围内（`SonicBoomTest` 覆盖 `SonicCone.spawn` → `SonicProfiles.forwardFor`
  → `SonicCluster.membersOf` 这条链，正好是崩掉的那条）。
- 两份客户端实例 `mods` 已换成 0.16.2；**专用服务器那份也要换**（修复在服务端代码里）。
- 快照：`dist\versions\0.16.2\`。

### 50.5 服务端怎么确认好了

1. 保存蓝图时那条 `failed to write sonic profiles into the blueprint` **不再出现**；
2. 蓝图放到新位置后，锥子的大小 / 长度 / 前移量还在（原来是全回默认值）；
3. 服务端每 20 tick 的 PROBE 日志里 `bodies=` 正常、`blueprint=ok`；
4. `/trailrework` 是客户端命令，服务端没有；服务端只会在日志里看到它自己的 `server sonic:` 行。

## 五十一、0.17.0 / 0.17.1：热诱弹尾迹按「实体身份」分开（**只影响热诱弹**）

> ⚠ **先把范围钉死**：有毛病的只有**热诱弹**，而且只在**热诱弹之间**（一次投放的几颗互相串带子，
> 带子在两颗弹之间来回折返，散开后又并成一条）。导弹尾迹、气动尾迹、音爆云、爆炸都不在范围内。
> 0.17.0 交接时我把诊断写错过一次（当成「导弹 ↔ 热诱弹」），还顺手改了导弹侧的文件；**0.17.1 已按本节
> 重写并把导弹侧全部回退**——`MissileTrailLink.java` 现在与 0.16.2 **逐字节相同**。纠偏过程见 §52。

### 51.1 现象与根因：热诱弹 ↔ 热诱弹

现象（玩家原话）：一次投放的好几颗热诱弹，尾迹在彼此的弹道之间**来回跳 / 回退**，投放散开后**并成一条**。

根因不是渲染，是「归属」：火控的虚拟热诱弹在客户端没有实体，它只调
`VirtualRocketParticles.countermeasure(level, position, camera)` —— 参数里<b>只有坐标</b>，没有 id。
0.16.2 拿到坐标以后只能按「本 tick 还没被占用的最近链」分派（`ParticleTrailFeed.flareChain`，
`FLARE_LINK_RADIUS = 24`、`FLARE_LINK_TIMEOUT_TICKS = 10`）：

- 一次投放的几颗干扰弹彼此只隔一两格、速度也几乎一样，**距离判据在这种几何下没有信息量**：
  这一 tick 把 A 的样本算给了 B 的链，下一 tick 又换回来 —— 同一条带子在两颗弹之间折返，
  看上去就是「互串 / 走回头路」；
- 投放散开（或样本找不到“空闲链”）时就另起一条，几条并成一条（并轨）。

所以热诱弹这一路有一条铁律：**几颗几乎重合的弹体之间，「最近」不等于「同一颗」，没有身份就必然互串**，
半径怎么调都不对。

### 51.2 身份在哪儿：`MissileLongRangeEffects.renderCountermeasureTrail(Entity)`

读火控 1.0.5beta3 的源码树（`tmp_fc105_src`）确认了三件事：

- `acceptCountermeasureSalvo` → `acceptRemoteState` 给每颗远程干扰弹建一个 proxy 实体
  （`type.create(level)` + `setId(nextProxyId--)`，从 `-1000000` 往下），但因为
  `detachedFromClientChunks = ... || MianbaoCountermeasureCompat.isCountermeasure(proxy)` 恒为 **true**，
  `level.addEntity(proxy)` 那一行永远不执行 —— **proxy 从不进 level 的实体表**。所以实体驱动看不见它，
  这也是它只有粒子这一条路的原因。
- 每 tick 在 `MissileLongRangeEffects.tick` 里对 `detachedFromClientChunks` 的 visual 调
  `onMissileRendered(visual.entity)`；命中干扰弹类型时进 `renderCountermeasureTrail(Entity countermeasure)`
  （`private static void`，`javap -p` 对 1.0.5beta3 核对过），`LAST_TRAIL_TICK` 保证**一颗干扰弹一 tick 只上报一次**。
- **调用者手里就有那颗 proxy 实体**，就在 `VirtualRocketParticles.countermeasure(...)` 前几行；上报的位置
  `MianbaoMissileCompat.getWorldPosition(countermeasure)` 也是同一次求值的结果。

于是新增 `CountermeasureIdentityMixin`（`@Pseudo` + `require = 0`）：

```java
@Mixin(targets = "com.hooya.stabilizedturret.client.MissileLongRangeEffects", remap = false)
public abstract class CountermeasureIdentityMixin {
   @Inject(method = "renderCountermeasureTrail(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), require = 0)
   private static void trailrework$rememberCountermeasure(Entity countermeasure, CallbackInfo ci) {
      CountermeasureFeed.remember(countermeasure.getId(), countermeasure.position(), level.getGameTime());
   }
}
```

它**不改**原方法的任何行为：位置、相机距离门（`distanceToSqr <= 1024` 时本地那颗仍走自己的粒子）、
`LAST_TRAIL_TICK` 限流全部照旧；紧接着 `VirtualRocketParticlesMixin`（0.6.0 起就有）照旧 `cancel` 掉火控
自己那套粒子并调 `TrailConfig.onVirtualCountermeasure` —— 捕获在这一刻被消费。

### 51.3 号段与消费规则

| 号段 | 谁 | 谁在用 |
|---|---|---|
| `0x8000_0000` | **干扰弹（0.17.x 新增）** | `CountermeasureFeed.flareKey(entityId)`，**只属于热诱弹这一路** |
| `0x4000_0000` / `0x6000_0000` / `0x5000_0000` / `0x7000_0000` | 导弹实体 / 火控虚拟弹 / 铸造 / demo | `MissileTrailLink`（这一轮**一个字节没改**） |

一颗干扰弹 = 一个 key = 一条 `TrailStore` 带子，所以「两颗热诱弹互换带子」在结构上就不可能
（不是靠判定收窄，是靠 key 不同）。

消费规则（`CountermeasureFeed.take`）：

- **只在本 tick 的捕获里找**（`mark.tick() == now`），上一 tick 的捕获不许被下一颗弹拿走；
- 取**位置最近**的那一个（容差 2 格，火控给的是世界位置，可能带物理体变换），取到就**销掉**；
- 于是「捕获 → 上报」严格一一对应：同一次投放的几颗（哪怕同点）也各拿各的 id，不会来回折返；
- 捕获按 `(entityId, tick)` 去重 —— 真实干扰弹实体每帧都会经过这个方法（渲染线程），**一帧不是一次新的投放**；
- **没有捕获就返回 0**，调用方走兜底（51.4），绝不按几何认领；
- 捕获表的过期清理放在 `remember` / `take` 里自己做，**不需要往每 tick 的驾驶循环里加钩子**（少碰一个共享文件）。

### 51.4 没有身份时：一颗样本一条短带子

`ParticleTrailFeed` 被重写成了兜底路径，删掉的东西：`Chain`、`flareChain`、`FLARE_LINK_RADIUS`、
`FLARE_LINK_TIMEOUT_TICKS`、`PENDING`、「最近链」语义。

现在 `feedFlare` 每调一次就铸一个新 key（`0x3000_0000_0000_0000` 号段）+ `lifetime_override = 20 tick`：

```java
TrailApi.pushIn(level, nextKey++, FLARE_PROFILE, point, 1.0, 1.0, -1.0, -1, 0.0, FALLBACK_LIFETIME_TICKS);
```

一条样本也看得见：条带段需要两个采样，但 `renderPuffs` 从**第 0 个样本**就开始铺烟团（`sides[0]` 不为 null），
而 `flare` profile 的 `puff_density = 3`、`fade_in_ticks = 0`（`appear()` 直接返回 1）。所以兜底形态是
**一串各自散掉的独立烟团**，而不是一条假弹道 —— 正是「宁可多条短线，也不要并轨」。

> 只有 capture mixin 没注上（火控换了版本 / 方法改名）时才会走到这里。`require = 0` 保证那是**退化**而不是崩溃。

保留下来的是「最近 40 tick 内出现过干扰弹的位置」环（上限 512），只喂 `interceptParticle` 的两处判断：
`flare_glow.hide_radius` 附近的 vanilla 火苗要不要吞、`suppression_exempt_profiles` 的豁免。
它们关心的是**「这儿有没有干扰弹」**，不是「样本接到哪条带子」，所以判据没有跟着改。

`CountermeasureFeed` 是热诱弹的**唯一**入口，三步：`身份 → 真干扰弹实体保护（8 格，避免和实体驱动画两条）
→ 短带子兜底`。三个计数进 `/trailrework status` 的 `flare=` 段。

### 51.5 这一轮动到的文件（全部是热诱弹文件）

| 文件 | 改动 |
|---|---|
| `CountermeasureFeed.java`（新） | 热诱弹唯一入口 + 身份号段 + 捕获表 + 三步策略 + 计数 |
| `mixin/CountermeasureIdentityMixin.java`（新） | 在火控生成点抓 proxy 实体身份（`require = 0`） |
| `ParticleTrailFeed.java` | 删掉「最近链」分派；改成每样本一条 20 tick 短带子 + 「附近有干扰弹」位置环 |
| `TrailConfig.onVirtualCountermeasure` | 缩成一行委托给 `CountermeasureFeed`；`countermeasureNear` 搬进 `CountermeasureFeed` |
| `TrailRenderer.renderFlareGlows` | 星点只画在**有身份**的 flare 带子上（兜底路径一颗样本一条带子，否则是一片星） |
| `TrailRework` | 退出世界时多一行 `CountermeasureFeed.clear()` |
| `TrailCommand` | 状态行的 `flare=` 段换成身份/兜底/实体/捕获计数（原来那行的 `flareChains=` 已作废） |
| `trail_rework.mixins.json` | 注册 `CountermeasureIdentityMixin` |
| `META-INF/neoforge.mods.toml` | 版本号 + 描述 |

**没动的**（0.17.1 已逐字节核对）：`MissileTrailLink`（= 0.16.2）、`TrailStore`、`EmitterIndex`、
`EmitterTracker`、`EntityTrailDriver`、`TrailApi`、`TrailSettings`、`TrailShaders`、`SmokeRenderType`、
`TrailParticles`、`TrailBatchParticle`、`Sonic*`、`Sable*`、`ExplosionFx`，以及所有 shader/贴图/其它 mixin。
校验命令（两个哈希必须相同）：

```powershell
(Get-FileHash trail_rework\src\main\java\com\trailrework\MissileTrailLink.java).Hash
(Get-FileHash dist\versions\0.16.2\src\java\com\trailrework\MissileTrailLink.java).Hash   # DC7FAD30…
```

### 51.6 验证与产物（0.17.1 为定版）

- 编译：**44 个源文件**（42 → 44：新增 `CountermeasureFeed` + `CountermeasureIdentityMixin`）、**97 个条目**；
  jar `dist\trail_rework-0.17.1.jar` **241411 字节**，sha256
  `f5e88d6e5d7c2036ca806d5629e19fe47e71a361e9344b0b5c151c2b621e7317`。
- 无头测试：**19 个用例 / 224 条不变量**（`CountermeasureTest` 7 组 21 条 check，含一条
  「导弹的 key 号段一个字节没变」），`run-tests.ps1` **19/19 ok**、「不变量：全部在预期范围内」。
- 装机：`我的战雷1.1` 与 `我的战雷` 两份实例的 `mods` 都是 0.17.1（旧 jar 已删除）。
- 快照：`dist\versions\0.17.1\`；交接包 `dist\trail_rework-handoff-0.17.1.zip`。
- 静态审计（`javap -c`，扫编译产物常量池的 `net/minecraft/client` 引用）：`SonicCluster` / `SonicProfiles` /
  `SonicBoomServer` / `SableBlueprintAdapter` / `SableSubLevels` 仍是 **0**（0.16.2 的 dist 约束没被破坏）。

### 51.7 进游戏看这三处（只看热诱弹）

1. **一次投放多颗热诱弹**（连打几发，或对着一串干扰弹）：每一颗都是**自己的一条带子**，不再在彼此之间
   来回跳（回退/折返），也不再并成一条。
2. `/trailrework status` 的 `one feed` 行：`flare=identity=N fallback=0 entity=… captured=M`。
   `fallback` 在涨 = capture mixin 没注上（火控版本不同），此时形态是「一串独立烟团」，同样不会互串。
3. 日志（`logs/latest.log`）里应有且只有一行
   `[trail_rework] countermeasure identity: flare -1000000 -> 0x8ff0bdc0` —— 有它说明身份捕获注上了。

## 五十二、0.17.1：纠偏 —— 只修热诱弹，把 0.17.0 越界改的导弹侧全部回退

### 52.1 用户反馈

> 「不是导弹和热诱弹互串，是热诱弹之间互串，回退回退，只有热诱弹有问题，只修热诱弹的，别碰其他尾迹，一点别碰。」

0.17.0 我犯的错有两处，都不在热诱弹本身：

1. **诊断写错**：把「一次投放的几颗热诱弹互相串带子」理解成了「导弹和热诱弹互串」，还据此在文档和
   交接说明里写了「干扰弹的烟接到了导弹弹道上」这种结论；
2. **范围越界**：为了给热诱弹发一级 ID，往**导弹用的** `MissileTrailLink` 里加了干扰弹号段
   （`COUNTER_BASE` / `level1ForCountermeasure`）、改了 `kind()` / `identified()` / `counts()`、
   在 `tick()` 里加了捕获表清理、改了那条每 5 秒的身份统计日志、在 `clear()` 里多加了两行。

热诱弹的*修法*（在生成点抓 proxy 实体身份）没变，0.17.1 只是把它**收缩到热诱弹自己的文件里**，
并把导弹侧**原样还原**。

### 52.2 回退清单

| 文件 | 0.17.0 的错误改动 | 0.17.1 |
|---|---|---|
| `MissileTrailLink.java` | 新增 `COUNTER_BASE`、`level1ForCountermeasure`、`rememberCountermeasure`、`takeCountermeasureLevel1`、`CountermeasureMark`、`counterCaptures/counterTaken`；改 `kind`/`identified`/`counts`/`tick`/`clear`/周期日志 | **整文件按 0.16.2 快照还原**，哈希 `DC7FAD30…` 与 0.16.2 完全相同 |
| 其余导弹/气动/音爆/爆炸文件 | 未改 | 未改（哈希与 0.16.2 相同） |

### 52.3 身份机制的新家

`CountermeasureFeed` 自带号段常量（`FLARE_BASE = 0x8000_0000`）与捕获表，不再借用 `MissileTrailLink` 的任何
常量和方法；捕获表过期清理放进 `remember` / `take` 自己（不再需要 `MissileTrailLink.tick()` 里的 prune），
所以在每 tick 的驾驶循环（`EntityTrailDriver`）里**没有新增任何钩子**。

`CountermeasureTest` 里专门加了一条不变量守着这件事：
`the projectile key space is untouched`（`MissileTrailLink.level1ForEntity(7) == 0x4000_0007`）。

### 52.4 验证与产物

- jar `dist\trail_rework-0.17.1.jar` 241411 字节，sha256 `f5e88d6e…`；两份实例已装。
- `run-tests.ps1`：19/19 ok、224 条不变量全部在范围内。
- `MissileTrailLink.java` 与 0.16.2 快照逐字节相同（`DC7FAD30EAC68CF0F1C0A79CC24F54B457122AE7DD0AAF476C2AE5B412968531`）。
- 快照 `dist\versions\0.17.1\`、交接包 `dist\trail_rework-handoff-0.17.1.zip`。

### 52.5 教训（写进约束）

- **改哪一层就只碰哪一层的文件**：热诱弹的活儿不要顺手去动 `MissileTrailLink` / `TrailStore` / `EmitterIndex`
  这些导弹共用的地方；需要的常量、捕获表、清理都放进热诱弹自己的类。
- 诊断必须以玩家的原话为准（「热诱弹之间」「回退回退」），不要自己往「导弹 ↔ 热诱弹」上并。
- 每轮改完跑一遍「只碰了该碰的文件」的自检：拿 `dist\versions\<上一个版本>\src` 做哈希对比，
  列出所有变过的文件，逐个解释为什么必须改。
## 五十三、0.18.0：音爆调整器三件事（云高度 / 预览锚点 / 界面 0.5 倍右侧）

### 53.1 需求（用户原话）

1. 音爆效果处理器加「**音爆云高度（Y 位置）**」调整，并把**默认浓度提高到原来 2 倍**；
2. 预览的前移量有问题：预览比实际靠前约 **5 格**（预览的云在机体中心，实际的到了机尾）；
3. 把音爆效果调节界面**缩小到原本的 0.5 倍**，移到**平面右侧**。

### 53.2 ①a 云高度：新字段走完整条链

跟着 `size / forward / taper / density` 那条链走，一环不少：

| 环节 | 位置 | 改动 |
|---|---|---|
| 全局出厂值 | `TrailConfig.SonicBoomSettings.heightOffset` + `trail_rework.default.json` 的 `sonic_boom.height_offset` | 新字段，缺键 0.0，夹 −32…+32 |
| 每簇参数 | `SonicProfiles.Profile.height`（`HEIGHT_MIN/MAX = ∓32`、`HEIGHT_STEP = 0.5`） | 新字段 + `heightFor(body, fallback)` |
| 落盘 | `readProfile` / `profileJson` / `profileToTag` / `profileFromTag` | `"height"`，**缺键回落全局高度**（老存档 / 老蓝图都安全），写盘版本 5 → **6** |
| 蓝图 | `SableBlueprintAdapter.entryFor` / `applyLocally` | 写 `height`；老蓝图没有这一项 → 回落全局高度（= 0），不会把云抬飞 |
| 服务端（真实路径） | `SonicBoomServer.fire` | 读 `height`，锚点用 `toLocal(pose, body.x(), body.y() + height, body.z())` |
| 客户端兜底 | `SonicBoom.fire` | `heightFor(body, settings.heightOffset)`，同样抬 `body.y()` |
| 预览 | `SonicCone.preview(..., height, ...)` + `renderPreview` | `PREVIEW_ANCHOR[1] += previewHeight` |
| 界面 | `SonicAdjustScreen` 新增 `HeightSlider` | 「音爆云高度  +0.0 格」 |

**为什么加在世界 Y 上、而且加在「选锚点」那一步**：锥体几何、物理体位姿、`forward` 的定义全都不用动 ——
世界点抬高 `h` 之后照原路 `toLocal` 一次，服务端发下去的局部锚点在客户端换回世界时**恰好**是 `y + h`
（`world = orientation * (local - rotationPoint) + position` 这条式子对任何世界点都成立），
所以「世界 Y 抬 6 格」在三条路（服务端 / 客户端兜底 / 预览）里是同一件事，测试里就是这么对拍的。

### 53.3 ①b 默认浓度 ×2（含旧存档迁移）

- `SonicProfiles.DENSITY_DEFAULT`：**1.0 → 2.0**；滑条上限 `DENSITY_MAX`：**3.0 → 6.0**（保持「出厂值的 3 倍」余量），
  下限 0.25、步长 0.05 不变；`SonicBoom.onRemoteSpawn` 里「老服务端没带 density」的兜底也从写死的 1.0 改成
  `DENSITY_DEFAULT`。
- **旧存档迁移**（`LEGACY_DENSITY_DEFAULT = 1.0`）：`version < 6` 的 JSON 里，**恰好等于 1.0** 的浓度视为
  「还是旧出厂值」，抬到 2.0；写成别的值（1.5 / 2.5 …）说明是故意调的，原样保留。写盘版本随即变成 6，
  所以这条迁移只会跑一次（测试里专门验了「不重复迁移」）。
  不这么做的后果：调整器每次拖滑块都会把**整套**参数写进存档，几乎所有调过的簇都留着 `"density": 1.0`，
  升级后它们会一直停在旧浓度，看起来像「翻倍没生效」。
- 为什么改「倍率」而不是 `sonic_boom.alpha`：`alpha = 236` 已经贴着 255，直接翻倍会整片饱和成一团白；
  倍率是乘在 `alpha × 形状浓度` 上的，饱和只发生在最浓的锥尖附近，锥口（`density_mouth = 0.30`）、
  羽化层与体积层是**实打实地翻倍**，观感是「更实」而不是「一片糊」。

### 53.4 ②预览锚点：改成「位姿位置」，和服务端同一个点

根因（对拍两条代码就能看出来）：

| 路径 | 锚点 | 结果 |
|---|---|---|
| 服务端（真实、0.11.1 起） | `toLocal(track.pose(), body.x(), body.y(), body.z())` = **位姿位置**（就是 `rotationPoint` 的世界位置） | 云在机尾附近 |
| 调整器预览（0.17.x 及更早） | `toLocal(renderPose, body.cx(), body.cy(), body.cz())` = **包围盒中心** | 云在机体中心 |
| 客户端兜底（0.17.x 及更早） | 同上，包围盒中心 | 云在机体中心 |

两者差的就是「包围盒中心 → 位姿位置」那几格（用户量到约 5 格）。修法：预览改用
`SableSubLevels.poseOrigin(renderPose)`（0.18.0 新加的 4 行 helper，直接读 `pose.position()`），
**服务端一个字没动**；同时把**客户端兜底**也从包围盒中心改成位姿位置，否则「预览 = 服务端、兜底 = 中心」
又是另一种不一致（兜底只在服务端不发包时才用，所以这个改动对正常联机没有观感变化）。

### 53.5 ③界面 0.5 倍 + 右半屏

- **不重排控件**：逻辑布局仍是 300×250（多了一行滑条，226 → 250），`init()` 里的坐标照旧。
- `render()` 里 `pose.translate(offsetX, offsetY).scale(0.5, 0.5, 1)`，然后 `super.render(...)` 传**逻辑坐标**
  （原版控件的 hover / 拖动全按逻辑判定）；`mouseClicked / mouseReleased / mouseDragged / mouseScrolled / mouseMoved`
  统统把屏幕坐标换算回逻辑坐标（`(screen - offset) / 0.5`），点哪中哪、拖动跟手。
- 面板位置：`left = width - 150 - 16`，`top = (height - 125) / 2`（贴右、垂直居中）。
- **tooltip 全部去掉**，改成面板底部两行常驻说明：原版 tooltip 是在屏幕渲染完之后用「控件收到的鼠标坐标」
  统一画的（`GuiGraphics.flush()`），缩放后它会落在逻辑坐标那一套位置上 —— 看起来会跑到屏幕中间。
  两行说明正好把「锥度 0/0.5/1 的含义」「浓度出厂 ×2」讲清楚，信息没丢。
- 新增 `HeightSlider`；⚠ 字段名**只能**叫 `cloudHeight`：第一次编译就撞了 `Screen.height`（屏幕高度），
  `this.height - PANEL_HEIGHT` 当场变成 double 运算、`panelY()` 报「lossy conversion」。

### 53.6 验证与产物

- 编译：**44 个源文件**、**98 个条目**（多一个 `HeightSlider$…` 内部类）；jar
  `dist\trail_rework-0.18.0.jar` **244047 字节**，sha256
  `819464a47664cbfe6c8a47464f06dd0b4ae52a66393b3be7a1dcf54f8f21bd35`。
- 无头测试：**19 个用例 / 236 条不变量**，`run-tests.ps1` 全绿、零漂移。这一轮新增的断言：
  高度滑块左端/零位/右端/吸附 + 往返换算、`heightFor` 的回落、`config height_offset`、
  出厂浓度 2.0 / 滑条上限 6.0 / 中点 3.15 / 吸附 0.85、
  **「世界 Y 抬 6 格 → 换到体局部 → 再换回世界仍是 +6 且水平不动」**（`inversePosition`/`forwardPosition` 对拍）、
  旧存档迁移（1.0 → 2.0、1.5 不动、只跑一次）。
- 装机：两份实例 `mods` 都是 0.18.0；快照 `dist\versions\0.18.0\`；交接包
  `dist\trail_rework-handoff-0.18.0.zip`。
- 布局预览（不是游戏截图，只是按同一套坐标画的 HTML）：
  `build\sonic-ui-preview-0.18.0.html` —— 五行滑条、两块按钮、底部两行说明，面板在屏幕右侧。

### 53.7 进游戏看这三处

1. **调整器页面**：右键物理体打开 —— 面板缩到原来一半、贴在**屏幕右侧**、垂直居中；从上到下五个滑条是
   大小 / 前移 / **高度** / 锥度 / 浓度。拖「音爆云高度」，预览的锥**整体上下平移**（水平位置不动）。
2. **预览 vs 实际**：勾着预览记住云相对机体的位置 → 关页面 → 破音速 → 真实的云出现在**同一个位置**，
   不再比预览靠前约 5 格。
3. **浓度**：挑一架没调过的机体破音速，云明显比 0.17.1 更实（出厂 ×2）；调整器里浓度滑条默认停在
   `×2.00`，可以一路拖到 `×6.00`。老存档里当年没动过浓度（`1.0`）的簇会自动变成 2.0，
   故意调过的值（例如 1.5）不变。

### 53.8 注意

- 0.5 倍之后文字只有原来一半高：GUI 缩放 = 1（例如 1280×720）时字会很小；GUI 缩放 ≥ 2 时相当于 8~9 px，
  正常可读。要再大一档只改 `SonicAdjustScreen.UI_SCALE`（0.65 / 0.75 都试过视觉上没问题）。
- 音爆云高度是**世界 Y**，所以机体侧飞 90° 时「高度」仍然是把云往上抬，不是沿机体自身的上方向 ——
  这是刻意的（用户要的是「Y 位置」），也是它能在三条路里保持同一语义的原因。

---

## 五十四、0.19.0：把「调整器之前」的两个硬补丁删干净（出厂云 = 初版云，形状只归调整器）

### 54.1 你指的是哪两段代码（先考古，免得删错）

音爆云在 0.8.4 才有调整器。在它之前，改「往哪放、多大」只能改全局配置，于是有两次**直接写死**的补丁：

| 补丁 | 出自 | 原值 | 用户当时间的要求 | 0.19.0 前还在不在 |
|---|---|---|---|---|
| `sonic_boom.forward_offset` | 0.8.2（三十节） | **4.0 格**（沿锥尖方向） | 「位置太靠后，往前移 4 格」 | 键在、代码在，值已被 0.12.0（§43.3）改成 0.0 |
| `sonic_boom.size_multiplier` | 0.8.2（三十节） | **0.75**（半径和锥长一起缩） | 「形状太大，缩到 0.75 倍」 | **一直都在**，一路活到 0.18.0 |
| `SonicProfiles.globalForward()` 的 `4.0` 兜底 | 0.8.2 起 | `settings == null ? 4.0 : …` | 同上（当年没有配置文件时的默认值） | **一直都在**，配置读不出来时前移又变回 4 格 |

还有一个更隐蔽的：`isDefault(globalForward, globalHeight)` 会拿**全局前移**当「出厂值」比较，
所以「有没有调过这个簇」这件事本身也掺进了那个 4.0。

### 54.2 它们为什么会影响「预览 vs 实际」

- **尺寸**：`半径 = clamp(最大边长 × 0.26, 2.5, 14) × 0.75 × 簇size`。预览和实际都乘同一个 0.75，
  所以「预览和实际一样大」这条没错，但**调整器里那个 1.00 根本不是原版大小**（是原版的 0.75 倍），
  调参时永远要在心里乘一次 1.333，`重置` 出来的也不是「初版音爆云」。
- **前移**：簇值语义是**替换**全局（`forwardFor(body, global)`），不是叠加。全局现在是 0，所以正常看不出；
  但只要配置文件缺失 / 还是老配置（`4.0`）/ 服务端读到空表，同一架飞机在「调过的簇」和「没调过的簇」
  之间就会差 4 格，看起来像「前移有时候生效有时候不生效」。
- 结论：既然要「初版云 + 全权由调整器调控」，这几段就该整条链路删掉，而不是再给它们调默认值。

### 54.3 删了什么（逐文件）

| 文件 | 改动 |
|---|---|
| `TrailConfig.java` | 删字段 `sizeMultiplier` / `forwardOffset`，删两条 `readDouble(... "size_multiplier"/"forward_offset" ...)` 解析，原地留一行注释说明来历 |
| `SonicRules.java` | `radiusFor()` 去掉 `* settings.sizeMultiplier` —— 公式恢复成原版那一条 |
| `SonicProfiles.java` | `forwardFor(UUID, fallback)` → `forwardFor(UUID)`；新增常量 `FORWARD_DEFAULT = 0.0`；`globalForward()` **整个删掉**（连同 4.0 兜底）；`isDefault(globalHeight)` 不再比较前移；`readProfile` / `profileFromTag` / 读盘 / 服务端同步全部改用 `FORWARD_DEFAULT` |
| `SonicCone.java` | `spawn()` 用 `SonicProfiles.forwardFor(body)`；`describe()` 里 `fwd=` 固定 `0.0`（真值看 `anchor=`，它已经含簇前移） |
| `SonicBoomServer.java` | `readDouble(profile, "forward", SonicProfiles.FORWARD_DEFAULT)` |
| `SonicAdjustScreen.java` | 初值 / `重置` 都用 `FORWARD_DEFAULT` |
| `trail_rework.default.json` | 删两键；`_notes` 新增一条写明「0.19.0 删除，老配置里留着也没事，读的时候不看」 |

### 54.4 保留了什么（这三个最容易被当成「也是补丁」）

- `size_scale = 1.1`、`apex_offset = 0.54`、`base_offset = -0.46`：**这三个是原版粒子云自己的数**
  （原版 `createCloudParticles` 的 `scaledRadius`/`scaledLength` 与 `coneOffset`），0.8.0 自绘锥时逐字照抄。
  删掉就不是「初版云」了（会小 1/1.1 ≈ 9%），所以留着。
- `distance_scale` / `distance_scale_max`：0.9.3 的远距放大，只管「几百格外还看得见」，与形状、位置无关。
- `height_offset`：0.18.0 点名要的高度默认值，出厂 0.0；调整器滑条的出厂值跟它一致。

### 54.5 数值对照（这就是「初版云」到底多大）

| 量 | 0.18.0（有 0.75） | 0.19.0（初版） |
|---|---|---|
| 20 格机体 · 半径 | 3.90 | **5.20** |
| 20 格机体 · 锥长 | 3.042 | **4.056** |
| 20 格机体 · 锥口半径（×1.1） | 4.29 | **5.72** |
| 20 格机体 · 总跨度（1.1 × 锥长） | 3.346 | **4.462** |
| 60 格机体 · 半径（夹到上限） | 10.50 | **14.00** |
| 60 格机体 · 锥口 | 11.55 | **15.40** |
| 1 格小物体 · 半径（夹到下限） | 1.875 | **2.50** |
| 全局前移 | 键存在、值 0.0 | **键与代码都删了**（只剩调整器） |

### 54.6 老存档 / 老配置怎么办

- **每簇存的 `size` 语义变了**：现在是「原版大小的倍数」，原来要再乘 0.75。所以调过的簇会**整体大约 1.33 倍**。
  想保持 0.18.0 的绝对大小：把那个簇的 size 乘 0.75（例如 1.00 → 0.75）。
- 这次装机顺手做了两件清理（都可回滚）：
  1. `config/trail_rework_sonic_profiles.json`（9055 字节、9 段簇参数）备份成 `.bak-0.19.0` 后**清掉** ——
     这样第一眼看到的就是「初版云」。要恢复旧调参：把 `.bak-0.19.0` 改回原名（注意里面的 size 仍是老语义）。
  2. 两份 `config/trail_rework.json` 删掉那两行（备份 `.bak-0.19.0`），并补上原本缺的 `"height_offset": 0.0`。
- 老配置里如果还留着这两个键：**不影响**，读的时候根本不看（测试里专门断言了默认配置里没有它们）。

### 54.7 验证与产物

- 编译：**44 个源文件**、**98 个条目**；jar `dist\trail_rework-0.19.0.jar` **244294 字节**，sha256
  `8801882170e02b7006871dffb959323e5ea17061aa7f882562c29518e4031826`（dist / 两份 mods / 快照四处一致）。
- 无头测试：**19 个用例 / 236 条不变量**，全绿、零漂移。这一轮改的断言：
  半径 5.2 / 锥长 4.056 / 封顶 14.0 / 下限 2.5 / 锥口 15.4 / 锥尖 2.409 / 跨度 4.462、
  `factory forward shift is zero`（出厂前移常量 = 0）、
  `spawn keeps the anchor z (no global shift)`（没调过的体锚点原地不动）、
  `an untouched body has no forward shift`（`forwardFor` 单参版回落 0.0）、
  `config has no size_multiplier` / `config has no forward_offset`、
  `radiusFor forwards to SonicRules` 的期望值 1.95 → 2.6（10 格机体：10 × 0.26）。
  `run-tests.ps1` 里对应的期望区间也同步改了，否则每轮都会报一串「不变量漂移」。
- 快照 `dist\versions\0.19.0\`；`dist\versions\INDEX.md` 已更新；交接包
  `dist\trail_rework-handoff-0.19.0.zip`。

### 54.8 进游戏看这三处

1. **大小**：挑一架没调过的机体破音速 —— 云比 0.18.0 明显大一圈（半径 4.29 → 5.72 的锥口），
   这就是原版粒子云的大小。
2. **1.00 的含义**：调整器里大小滑条停在 `1.00` 时就是初版云；想看 0.18.0 的观感把它拉到 `0.75`。
3. **前移**：滑条 `0.0` = 云就在机尾那个点上，没有任何隐形 4 格；预览和真实依然重合（0.18.0 的锚点修复没动）。

⚠ 唯一需要留意的：`size` 现在相对「原版」而不是相对「0.75 倍原版」，所以以前存过参数的簇看起来都大了一档
（1.33 倍）。要么在调整器里把 size 乘 0.75 还原，要么就按新基线重调 —— 后者才是「初版云 + 全权调整器」的意思。

---

## 五十五、0.19.1：预览默认前移 2 格（**只动预览，实际效果一格不动**）

### 55.1 现象与要求

0.19.0 把锚点统一到「位姿位置」之后，用户实测：**预览还是在实际效果的后面约两格**。
要求（原话）：给预览的音爆云一个默认的两格前移量；而且**预览的位移和实际的位移互不影响** ——
这个前移量只给预览，不改现在的实际效果。

### 55.2 为什么还差这两格（真实云是「从锥尖长出来」的）

| | 锚点 | 成型动画 | 肉眼看到的「云心」 |
|---|---|---|---|
| 真实那次音爆 | 位姿位置（和预览同一个点） | `grow_ticks = 24`，残块按 `tipFirst` 从**锥尖**往外长，`flicker_spread` 也朝锥尖推 | 比锚点**靠前**约两格 |
| 调整器预览 | 同上 | `age = 0 / life = 1`，整团一上来就摆好 | 正好在锚点上 |

也就是说：这两格不是「锚点又算错了」（0.18.0 的修复没问题），而是**预览跳过了成型动画**，而真实云的可见重心
在一次音爆刚开始的那一秒里确实偏前。所以正确的做法是给预览一个**显示补偿**，而不是再去动真实云。

### 55.3 实现：一条只属于预览的加法

```java
// SonicCone
static double previewForwardBias(settings) { return settings == null ? 0.0 : settings.previewForwardBias; }
static double previewShift(sliderForward, settings) { return sliderForward + previewForwardBias(settings); }

// 只有这里用：
renderPreview(...) → anchorWithOffset(ANCHOR, FORWARD, previewShift(previewOffset, settings), OFFSET_ANCHOR);
```

- 新键 `sonic_boom.preview_forward_bias`，出厂 **2.0 格**（沿锥尖方向，朝锥尖为正），夹在 ±8。
- **真实那条路完全不读它**：`SonicCone.spawn` 的 `offset` 仍然来自 `SonicProfiles.forwardFor(body)`（簇参数，
  出厂 0.0）；`SonicBoomServer.fire`、`SableBlueprintAdapter`、存档 JSON/NBT 里都没有这个字段。
- 所以：滑块 `+4.5` → 预览在 `+6.5`、真实云在 `+4.5`；滑块 `0` → 预览 `+2`、真实 `+0`；滑块 `−3` → 预览 `−1`、
  真实 `−3`。两者的**差**恒等于 2.0，各自都还是「滑块说了算」。

### 55.4 独立性是拿字节码证明的，不是嘴上说

`javap -p -c` 数引用（0.19.1 的 class）：

| 类 | 引用 `previewForwardBias` / `previewShift` 的次数 |
|---|---|
| `SonicCone` | 只有 `previewForwardBias()` → `previewShift()` → `renderPreview()` 这一条链 |
| `SonicBoomServer`（真实云的服务端权威） | **0** |
| `SonicBoom`（客户端兜底那条） | **0** |
| `SableBlueprintAdapter`（蓝图存 / 放） | **0** |
| `SonicProfiles`（每簇参数落盘） | **0** |

对应断言（`SonicBoomTest`）：
- 预览侧：`preview shift = slider + bias` = 2.0、`preview shift keeps a positive slider` = 6.5、
  `preview shift carries a negative slider` = −1.0、`a null settings has no preview bias`（传 3.0 得 3.0）；
- 真实侧的老断言原样留着、数值一个没动：`cluster forward offset moves the anchor` = 13.0
  （簇参数 10.0 → 锚点 3+10，**没有**多的 2）、`spawn keeps the anchor z (no global shift)` = 3.0。

### 55.5 怎么调 / 怎么关

- `config/trail_rework.json → sonic_boom.preview_forward_bias`：`2.0` 出厂；`0` = 恢复 0.18.0 的观感；
  负数会把预览往后拉（万一哪天反过来变成「预览靠前」）。
- 两份 live config 已带上这个键（`height_offset` 后面那行）；老配置没有它就用出厂值。

### 55.6 验证与产物

- 编译：44 个源文件 / 98 条目；jar `dist\trail_rework-0.19.1.jar` **244844 字节**，
  sha256 `3dbfed7a951ee9e0dae8445db501ccaa046c8ac58846cc42464af465876a603f`。
- 无头测试：19 用例 / **238 条不变量**（新增两条预览补偿的不变量 + `config preview_forward_bias`），全绿零漂移。
- 装机：两份实例 0.19.1；快照 `dist\versions\0.19.1\`；交接包 `dist\trail_rework-handoff-0.19.1.zip`。

### 55.7 进游戏看这两处

1. 勾上预览、前移滑块归零：预览的锥比锚点**往前两格**；然后破音速 —— 真实的云落在预览那个位置上
   （不再比预览靠前两格）。
2. 把前移滑块拖到 `+4.5`：预览在 `+6.5`，真实的云仍在 `+4.5` —— 两边各自跟滑块走，差量恒为 2 格。
   想关掉补偿（恢复 0.18.0 观感）：`preview_forward_bias` 改成 `0`。

---

## 五十六、0.20.0：热诱弹尾迹 —— 烟团大小波动 + 扩散式消散（最多 3 倍）

### 56.1 需求（原话拆两条）

1. 「现在的热诱弹尾迹的烟团大小还是太均匀了，我要大小更加波动的烟团，以形成更加凹凸不平的尾迹。」
2. 「消散效果做成扩散消散：烟线变宽变淡、烟团变大变淡，然后逐渐颜色渐变消散，烟线和烟团最多扩散至自身大小的
   3 倍，而不是现在像线条擦除一样的不自然的、突兀的消失方式。」

### 56.2 为什么会像「线条擦除」（三个原因，都在 flare 这一条路上）

| # | 原因 | 后果 |
|---|---|---|
| 1 | `dissolveWiden()`（消散变宽）此前**只在 length 梯度分支**里用 —— 全项目只有 `aero` 走那条；`flare` 是 `extent=time` + `gradient=time`，走 else 分支，那里只有 `grow * (0.35 + 0.65 * neck)`，**宽度和寿命无关** | 尾巴始终同宽，只是 alpha 掉到 0 → 一条等宽亮线被「擦」掉 |
| 2 | 烟团大小 = `puff_size_min…max` 均匀随机；`puff_size_growth` flare 没设（=0），没有「成团」这一层 | 一团团大小都差不多，轮廓是光滑的管子 |
| 3 | 颜色 stops 是 `215 → 240 → 255`：**越老越白越亮** | 最亮的一截在尾巴上，然后凭空消失，更像被擦除 |

### 56.3 代码：5 个新键，默认全部「关」（别的 profile 一个字节不变）

`TrailSettings`（读 / 写 / copy 同步）：

| 键 | 默认 | 作用 |
|---|---|---|
| `puff_size_jitter` | 0 | 每颗烟团再乘 `1 ± 该值`（0.6 = 单团大小在 0.4…1.6 倍之间跳） |
| `puff_clump` | 0 | **每个样本**一个倍率（`1 ± 该值`），于是相邻的一串烟团整体偏大或偏小 —— 这才是「凹凸不平」而不是白噪声 |
| `puff_dissolve_growth` | 0 | 消散时烟团长大：`1 + 该值 × dissolve^0.75`（**2.0 = 最多 3 倍**） |
| `dissolve_color_rgb` | 关 | 消散时颜色往这个颜色渐变（`-1` / 缺省 = 不变） |
| `dissolve_mix` | 0 | 到寿命尽头朝 `dissolve_color_rgb` 混多少（0.5 = 混一半） |

新增两个纯函数（无头测试直接打）：`puffDissolveWiden(life)`、`dissolveTint(color, life)`。

`TrailRenderer` 三处：

1. **时间型分支也吃 `dissolveWiden`**：`widthFactors = grow * (0.35 + 0.65*neck) * dissolveWiden(age/lifetime)`。
   `dissolve_spread = 0` 时它严格返回 `1.0`（浮点乘法也精确），所以导弹 / 火箭 / 气动三条一个像素都不变。
2. **烟团**：`size *= clump（每样本） * jitter（每团） * puffDissolveWiden(life)`，`puff_size_growth` /
   `puff_spread_growth` 让尾部的烟团更大更散（这两个键早就存在，只是 flare 以前没设）。
3. **颜色**：烟线与烟团都过一遍 `dissolveTint(color, life)`，尾巴从「最白」改成「越老越暗」。

### 56.4 flare profile 的新参数（对比 0.19.1）

| 键 | 0.19.1 | 0.20.0 | 为什么 |
|---|---|---|---|
| `fade_exponent` | 1.15 | **1.45** | 浓度早点开始掉，扩散阶段还看得见形状 |
| `width_end` | 2.0 | **1.7** | 中段细一点，给尾部 3 倍扩散留出对比 |
| `puff_size_min…max` | 1.0 … 3.4 | **0.7 … 3.8** | 基础大小差 5.4 倍（原来 3.4 倍） |
| `puff_size_growth` | （无）0 | **0.9** | 尾部烟团跟着年龄长大 |
| `puff_spread_growth` | （无）0 | **1.5** | 尾部烟团散得更开 |
| `puff_size_jitter` | — | **0.6** | 单团 ±60% |
| `puff_clump` | — | **0.55** | 成团 ±55% |
| `life_fade_start` | 0.75（默认） | **0.30** | 从寿命 30% 就开始扩散（原来 75% 才开始，那时早就透明了） |
| `dissolve_spread` | （无）0 | **2.0** | 烟线最多 3 倍宽 |
| `puff_dissolve_growth` | — | **2.0** | 烟团最多 3 倍大 |
| `dissolve_color_rgb` / `dissolve_mix` | — | **[176,182,194] / 0.5** | 尾巴颜色变暗 |
| `color_stops` | 215 → 240 → 255 | **236 → 222 → 200** | 越老越暗（原来越老越白，是「擦除感」的一半来源） |

3 倍是这么来的：`1 + spread × dissolve^0.75`，`spread = 2.0` 时上限正好 **3.0**；150 tick（7.5 秒）寿命里
`dissolve` 从 30% 处起步，所以大约第 2.2 秒开始慢慢鼓起来，最后 1 秒最明显 —— 而那时 alpha 已经很低。

### 56.5 验证

- 新增测试组（`CountermeasureTest`）：`flareDissolve()` 15 条 + `flareProfile()` 10 条，其中关键几条：
  - `flare ribbon spreads to 3x` = 3.0、`flare puffs spread to 3x` = 3.0、
  - `no spread right at the flare` = 1.0、`spreading waits for life_fade_start`（life 0.29 时还是 1.0）、
  - `spread never passes 3x`（life 2.0 也不超过 3.0）、
  - **「没有这两个键的 profile 宽度 / 烟团大小 / 颜色必须精确不变」**（`missile` 建一份再断言 1.0 / 1.0 / 原色）、
  - 默认配置里 `missile` / `rocket` 没有 `dissolve_spread` / `puff_dissolve_growth`，`aero` 仍是 1.8。
- 不变量表新增 5 条（`run-tests.ps1`，总数 236 → **243**），全绿零漂移。
- 编译：44 个源文件 / 98 条目；jar `dist\trail_rework-0.20.0.jar` **246032 字节**，
  sha256 `f49b5ea794e31bb758786729bd2827a6f46135c842545c1ad0e2de8af9f9d15c`。
- 两份 live config 的 `flare` 块已同步（备份 `trail_rework.json.bak-0.20.0`）。

### 56.6 进游戏看这三处

1. **烟团大小**：投一颗热诱弹，尾迹两侧的烟团一眼能看出参差（0.7…3.8 再叠 ±60% 抖动、±55% 成团），
   轮廓是凹凸不平的云，不再是一根光滑的管子。
2. **尾巴**：寿命最后 1/3 里，烟线**逐渐变宽**（最宽到 3 倍）、烟团同步**长大**（也到 3 倍），同时整体变淡 ——
   是「散开」而不是「擦掉」，看不出任何一刀切的边界。
3. **颜色**：最亮最白的地方在热诱弹附近，往后逐渐变暗发灰（176,182,194 方向）再淡出；
   不再是「最老的尾巴最白、然后突然没了」。

> 想微调：`profiles.flare.dissolve_spread` = 烟线扩散强度（0 = 关回 0.19.1 的等宽淡出，2.0 = 3 倍）；
> `puff_dissolve_growth` = 烟团扩散；`puff_size_jitter` / `puff_clump` = 大小波动强度；
> `life_fade_start` 越小扩散开始得越早。

---

## 五十七、0.20.1：气动尾迹不再「发光」

### 57.1 现象

气动尾迹发生器（aerodynamic trail creator 方块）拉出来的尾迹**像一根发光的白管子**，夜里尤其明显。
要求：把亮度去掉。

### 57.2 两个原因叠在一起（都在气动这一条路上）

| # | 原因 | 细节 |
|---|---|---|
| 1 | 颜色是**方块 GUI 的颜色**（`aerodynamic.use_block_color = true`），出厂纯白 `255,255,255` | 我们的条带**不打光**（`POSITION_TEX_COLOR` + 自建 core shader，没有 lightmap、没有法线着色），顶点色多少就画多少。纯白 = 屏幕能到的最亮，于是它看起来像**光源**而不是烟 |
| 2 | `alphaScale = 方块alpha / reference_alpha`，而 `reference_alpha = 118`、方块 GUI 的 alpha 出厂是 **255** | 255/118 = **2.16 倍**；`alpha_max 120 × 2.16 = 259 → 夹到 255`，整条尾迹被顶成**完全不透明的白**。这是「发光」最直接的那一半 |

只有气动这条会踩到：导弹 / 火箭 / 热诱弹的颜色在 profile 里（虽然也是白），但它们的 alpha 从来没有这个
2.16 倍放大，也到不了 255。

### 57.3 改法（只动气动尾迹）

1. **新键 `profiles.<name>.brightness`**（0.05…1.5，默认 **1.0 = 原样**）：`TrailSettings.dim()` 把它乘到 RGB 上；
   `1.0` 时**原样返回**（不是乘完再取整），所以没设这个键的 profile 一个字节都不变。应用点只有两处：
   `emit()`（烟线 + 头部）和烟团颜色。`profiles.aero.brightness = 0.62` → 纯白 (255,255,255) 变成
   **(158,158,158)** 的烟灰；其他颜色同比变暗，色相不变。
2. **alpha 不许再被放大**：`AerodynamicTrailFxMixin` 里
   `alphaScale = min(1.0, 方块alpha / reference_alpha)` —— 方块 alpha 只能让尾迹**更淡**，不能超过 profile
   自己的 `alpha_max`（120）。原来那 2.16 倍就是「不透明一根」的来源。
3. `profiles.aero` 其余参数一个没动（`alpha_max 120`、`fade_in`、宽度 0.08→0.62 全保持），
   所以形状、浓度分布、尺寸跟 0.20.0 一样，只是**不再白得发亮**。

### 57.4 想再调

| 想要 | 改哪 |
|---|---|
| 更淡（像很稀的排气） | `profiles.aero.brightness` 往 0.4 走（0.05 是下限） |
| 更亮 / 回到 0.20.0 的观感 | `brightness = 1.0` |
| 更浓（不是更亮） | `profiles.aero.alpha_max` 往上（现在 120）；brightness 只改颜色不改浓度 |
| 用你给发生器设的颜色 | 保持 `aerodynamic.use_block_color = true`；brightness 会照样把它压到 62% |

### 57.5 验证

- 新断言 8 条（`CountermeasureTest`）：`brightness` 解析 / 夹取、`dim(0xFFFFFF) = 158`、逐通道
  （`0xFF8040 → 158 / 79`）、黑色仍是黑、**默认 profile 的 `dim()` 必须原样返回原色**。
- 配置级断言 2 条：`profiles.aero.brightness = 0.62`、`profiles.missile` 没有这个键。
- 不变量表 243 → **245 条**，19 用例全绿零漂移。
- 编译：44 个源文件 / 98 条目；jar `dist\trail_rework-0.20.1.jar` **246688 字节**，
  sha256 `5e933d9c0aa67e6206dd5661961ea74fee1ca411525039de8b6e6f37c473ac57`。
- 两份 live config 的 `profiles.aero` 已加 `brightness: 0.62`（备份 `trail_rework.json.bak-0.20.1`）。

### 57.6 进游戏看这三处

1. **白天**：发生器拉出的尾迹是**灰烟**，不再是白亮条（白色被压到 158 灰）。
2. **夜里 / 逆光**：不再像自发光灯管 —— 和导弹尾迹的观感一致了。
3. **浓度**：形状粗细没变，也不会再有「完全不透明的一根」——最浓处停在 `alpha_max 120`。

> 如果还觉得亮：先看 `aerodynamic.use_block_color` 是不是 true（是的话颜色来自方块，可能你给方块设的就是
> 纯白），再把 `profiles.aero.brightness` 降到 0.45 左右。

## 五十八、0.20.2：气动尾迹的「拉烟器」

要求：给气动尾迹发生器加一个「拉烟器」功能。启用后这条尾迹不再是平滑均匀的细烟，而是在**保持「发生处尖锥、到后方渐变变粗」的基本形状**的前提下，变成像热诱弹尾迹那样：烟线凹凸不平、挂着一堆大小不一的烟团，消散也照 0.20.0 的热诱弹那套（扩散变宽变淡、最多 3 倍）。

### 58.1 开关在哪

| 位置 | 用法 |
|---|---|
| 发生器 GUI 里新加的一行 | `[−] [留存: x.xs] [+] [拉烟器: 关]`，点最后那个按钮变「开」（只影响**你正对着的那一台**发生器） |
| `/trailrework smoker` | 只报状态：功能开关、派生的 profile 名、你正对着的那台是开是关、它现在长什么样（wobble / 烟团密度 / 扩散倍数） |
| `/trailrework smoker toggle` | 不开 GUI 也能切：切的是你正对着的那台发生器 |
| `config\trail_rework.json` | `aerodynamic.smoker` 整块：细节参数（见 58.8 的表） |

开关按**发生器本体**记（尾迹 key = `子物理体 uuid ^ 方块坐标`），落盘在 `config/trail_rework_aero_smoker.json`（`{"<key>": true}`，和 `trail_rework_aero.json` 一个套路）。

### 58.2 为什么「基本形状」变不了

`aerodynamic.smoker` **不是**第二个 profile，而是一层「覆盖」：代码里先 `profiles.<base>.copy()`，再把 `smoker` 这个 JSON 块用**同一套 `TrailSettings.read()`** 读上去。

于是下面这些属性一个字节都没动过（实测断言见 58.7）：

| 属性 | 值 | 来源 |
|---|---|---|
| 起点是不是尖的 | `taper_length 2` → `taper(0) = 0` | 基础 profile |
| 长度渐变 | `gradient_mode length` / `ramp_length 40` / `ramp_exponent 2` | 基础 profile |
| 粗细 | `width_start 0.08 → width_end 0.62` | 基础 profile |
| 浓度曲线 | `alpha_curve fade_in` / `alpha_max 120` / `head_alpha_fraction 0.12` | 基础 profile |
| 颜色 / 亮度 | 方块颜色 + `brightness 0.62`（0.20.1 的去发光） | 基础 profile |
| 寿命 / 渲染距离 | `lifetime_ticks 200` / `render_distance 8192` | 基础 profile |

改 `profiles.aero` 时拉烟器**跟着一起变**（它每次热加载都会重新 copy 一遍）。派生出来的 profile 名字是 `aero+smoke`，只活在内存里，不会写回 config。

### 58.3 烟线是怎么「凹凸不平」的：新键 `ribbon_wobble`

- 范围 0…1，**默认 0**，`0` 时 `ribbonLump()` 返回**严格 1.0**（`x * 1.0 == x`，所以导弹 / 火箭 / 热诱弹 / 普通气动尾迹一个像素都不变）。
- 它是**乘在渐变已经算出来的宽度上**的（`width(t) * dissolveWiden * taper * lump`），所以不会改包络：锥尖还是 0，尾端还是 0.62。
- 噪声坐标是**采样点自己的 `createdAt`**，不是它在队列里的下标 —— 老采样被裁掉时凸起不会顺着带子爬（下标类噪声的经典毛病）。
- 两个八度：周期 2.5 tick + 6.5 tick（按 0.72 / 0.28 混合）。采样是每 tick 一个，所以 100 m/s 时 2.5 tick 的凸起在空间上就是十几格；慢速时自然变短 —— 这才是真烟雾的尺度行为。
- 不用「每个采样一个随机常数」的原因：那会让相邻采样的宽度整段跳变，看着是抖动的锯齿。实测 0.1 tick 内最大变化 **0.034**（连续），随机常数会是 ~0.9。

### 58.4 烟团：为什么不会把尖头毁掉

烟团全部复用 0.20.0 的键（`puff_density 1.8`、`puff_size_jitter 0.6`、`puff_clump 0.55`、`puff_size_growth 0.85`、`puff_spread_growth 1.4`），关键是**尺寸按当地烟线宽度算**：

```
halfWidth = width(param) * widthFactors[index]        // 已经含 taper / lump / 扩散
puffSize  = 绝对下限(puff_size_min/max) * growth + puff_size_fraction * halfWidth * (0.6 + 0.8 * u)
           再乘 clump * jitter
```

锥尖处 `taper ≈ 0 → halfWidth ≈ 0`，烟团也跟着趋近 0（`puff_size_min 0.05` 只是兜底），所以**尖头上不会鼓出一团**。往后 `halfWidth` 到 0.62，烟团直径大约等于整条烟线的宽度，`clump`/`jitter` 让它一会儿戳出去、一会儿缩回来 —— 这就是「大小不均匀」的观感。

### 58.5 消散：照 0.20.0 的热诱弹那一套

| 键 | 值 | 效果 |
|---|---|---|
| `life_fade_start` | `0.30` | 寿命 30% 之后开始扩散（和热诱弹出厂值一样） |
| `dissolve_spread` | `2.0` | 烟线宽度 `1 + 2.0 × dissolve^0.75` → 末段**恰好 3 倍** |
| `puff_dissolve_growth` | `2.0` | 烟团同样的 3 倍 |
| `dissolve_color_rgb` + `dissolve_mix` | `[176,182,194]` / `0.5` | 尾段颜色往冷灰走，再被 `brightness 0.62` 压暗 → 是真在变淡而不是被擦掉 |

注意扩散和烟团尺寸是**同步**长的（烟团跟着 `halfWidth`），所以尾巴不会出现「一条宽烟线包着一堆小团」这种比例错乱。

### 58.6 开关怎么落到「那一台」发生器上（这轮的工程点）

飞控把这个方块的菜单开到客户端时**没有带方块坐标**：`AerodynamicTrailCreatorMenu` 的网络构造器直接传 `blockEntity = null`（拿到的只有一个 10 个 int 的 `ContainerData`）。而物理体上的方块又不在主世界 `ClientLevel` 里 —— 所以 0.4.2 那个「在玩家附近 17³ 里找方块实体、按坐标记」的做法对它**根本不成立**（留存时间那个功能就是这么时灵时不灵的：只有飞机正好停在当初开 GUI 的地方才生效）。

但客户端其实拿得到方块实体本体：飞控自己的 `AerodynamicTrailClientEffects.sampleCreators` 就是遍历
`ClientSubLevel.getPlot().getLoadedChunks()` → `LevelChunk.getBlockEntities()`。`AeroSmoker` 走同一条路（全反射，Sable 仍是软依赖）：

1. `SableSubLevels.snapshot()` 拿到所有物理体（uuid + pose）；
2. 每个体遍历 plot 里已加载的方块实体，挑出 `ace.flight.block.AerodynamicTrailCreatorBlockEntity`；
3. 用位姿把它的 plot 坐标换算到世界坐标；
4. 选**视线 60° 以内、最近的那台**（视线里没有就退化成最近的那台）；
5. key 用 `TrailConfig.aeroKey(uuid, blockPos)` —— 和接管侧 `AerodynamicTrailFxMixin` **同一个函数**（下面 58.7 有一条断言专门钉住这个公式），所以开关一定落在你看着的那台发生器上，并且跟着它飞到哪都在。

几个副作用都是想要的方向：

- 子物理体移动不影响开关（key 里是 plot 坐标 + 体 uuid，不含世界坐标）；
- 蓝图重新粘贴 / 拆了重装 → 新 uuid → 开关回到「关」（不会串到别的飞机上，也不会莫名其妙拉烟）；
- 找不到发生器时按钮显示 `拉烟器: ?`，点它不产生任何状态；
- Sable 换 API 时 `AeroSmoker.resolve()` 只报一次警告，GUI 显示 `?`，其它功能一个都不受影响。

### 58.7 顺手修的一处 GUI 重叠

0.4.2 加的那行控件在 `topPos + 128`，而飞控自己的「默认 / 模型」按钮在 `topPos + 133..151` —— 我们的按钮**正压在上面**（把它挡掉了一半，还抢点击）。这次把整行挪进面板里真正的空带 `topPos + 152..170`（面板 284×299，色板从 171 开始），顺便把放不下的「长度: 不可用」永久标签换成「留存」按钮上的 tooltip。

### 58.8 验证

- **新增 43 条断言**（`AeroScopeTest`）：配置 11 条、派生 profile 保持基础形状 17 条、锥形包络 3 条、`ribbon_wobble` 6 条、消散 4 条、key / 开关状态 5 条（含一次真开关：关 → 开 → 关）。
- 其中三条是这轮的「不许变」：
  - `smoker keeps the cone envelope (tip -> thick tail)`：沿距离 `width(u) × taper(d)` **单调不减**（81 个采样点）；
  - `smoker tip is still a point`：`taper(0) = 0`；
  - `smoker key matches the takeover formula`：GUI 侧算的 key 必须逐位等于接管侧的公式。
- 不变量表 245 → **265 条**，19 用例全绿零漂移。
- 编译：45 个源文件 / 101 条目；jar `dist\trail_rework-0.20.2.jar` **255935 字节**，
  sha256 `f43a9daafd953b0b6664eb844d62dc55410c959021bef5147e1cd078be0dc5d4`。
- 服务端 dist 审计：`SonicCluster / SonicProfiles / SonicBoomServer / SableBlueprintAdapter / SableSubLevels / SonicRules / TrailSettings` 的 `net/minecraft/client` 引用仍是 **0**（`AeroSmoker` 只在客户端）。
- 两份 live config 的 `aerodynamic` 已加 `smoker` 块（备份 `trail_rework.json.bak-0.20.2`，diff 只多了这一个键，`profiles.aero` 逐字节相同）。

### 58.9 想再调

| 想要 | 改哪 |
|---|---|
| 凸得更厉害 / 更平滑 | `aerodynamic.smoker.ribbon_wobble`（0.45 → 0.6 / 0.2；0 = 完全平滑） |
| 烟团更多 / 更大 | `puff_density`（1.8）/ `puff_size_fraction`（1.8，相对烟线宽度） |
| 烟团更「成团」 | `puff_clump`（0.55，整段一起大/小）/ `puff_size_jitter`（0.6，单个团的大小波动） |
| 消散更早 / 更猛 | `life_fade_start` 往 0.2 走 / `dissolve_spread` 往上（别超 2.0，否则不是 3 倍） |
| 尾段颜色 | `dissolve_color_rgb` + `dissolve_mix`（0 = 不渐变） |
| 只改这一条尾迹的粗细 / 颜色 / 寿命 | 还是改 `profiles.aero`（拉烟器继承它） |
| 整个功能关掉 | `aerodynamic.smoker.enabled: false`，或者把 `smoker` 整块删掉（缺块 = 这个版本没有拉烟器，GUI 那行灰掉） |

### 58.10 进游戏看这三处

1. **站到飞机旁边、看着那台气动尾迹发生器**，右键开 GUI：多出来一行 `[−][留存: x.xs][+][拉烟器: 关]`，同时飞控自己的「默认 / 模型」按钮**终于是完整露出来的**了。点「拉烟器」→ 变「开」。
2. **起飞**：发生器处**仍然是尖的**，往后十几格开始变成一根凹凸不平的烟线，上面挂着一团团大小不一的灰烟，越往后越粗、烟团越大。
3. **回头看尾巴末端**：烟线变宽变淡、烟团变大变淡、颜色偏冷灰，最多扩散到自身 3 倍 —— 和热诱弹一样的消散方式。再点一次开关立刻回到原来那条平滑细烟。

> 如果点了「拉烟器」但看不到变化：先 `/trailrework smoker` 看 `state=` 是不是 `on`（不是的话说明按钮没找到发生器，站近一点、正对着它再点），再看 `profile=` 是不是 `aero+smoke`（是 `-` 说明 config 里 `aerodynamic.smoker` 没读到）。

## 五十九、0.20.3：拉烟器的烟**全部照搬热诱弹**

反馈：0.20.2 的拉烟器「烟团太少了」，要求保持基本形状（发生处尖锥 → 到后方变粗）不变，**其余处理全部照搬热诱弹尾迹**。

### 59.1 结论：只改 `aerodynamic.smoker` 的数值，一行代码没动

0.20.2 的机制本来就是「在基础 profile 副本上读一组覆盖键」，所以这轮只是把**烟本身**的 14 个键换成 `profiles.flare` 的出厂值：

| 键 | 0.20.2（我自己调的比例值） | 0.20.3（= `profiles.flare`） |
|---|---|---|
| `puff_density` | 1.8 | **3** |
| `puff_size_min` / `puff_size_max` | 0.05 / 0.18 | **0.7 / 3.8**（绝对格数） |
| `puff_size_fraction` | 1.8 | **0**（不再按烟线宽度缩放） |
| `puff_width_fraction` | 0.55 | **0** |
| `puff_spread` | 0.05 | **1.0** |
| `puff_spread_growth` | 1.4 | **1.5** |
| `puff_alpha` | 0.7 | **0.75** |
| `puff_size_growth` | 0.85 | **0.9** |
| `puff_size_jitter` / `puff_clump` | 0.6 / 0.55 | 0.6 / 0.55（本来就一样） |
| `puff_dissolve_growth` | 2.0 | 2.0（本来就一样） |
| `life_fade_start` / `dissolve_spread` | 0.30 / 2.0 | 0.30 / 2.0（本来就一样） |
| `dissolve_color_rgb` / `dissolve_mix` | `[176,182,194]` / 0.5 | 一样 |

所以现在「烟团密度、尺寸、散布、大小波动、成团、消散扩散、消散变色」**逐个等于热诱弹**，一条断言直接比对两张表（`smoker copies every smoke key of the flare`，13 个数字键 + 消散颜色 RGB，13/13 全等）。

### 59.2 形状仍然是 `profiles.aero` 的（一个字节没变）

`aerodynamic.smoker` 里**没有**任何形状键，它们继续从基础 profile 继承：

- 尖头：`taper_length 2` → `taper(0) = 0`；
- 长度渐变：`gradient_mode length` / `ramp_length 40` / `ramp_exponent 2`；
- 宽度：`width_start 0.08 → width_end 0.62`；
- 浓度：`alpha_curve fade_in` / `alpha_max 120` / `head_alpha_fraction 0.12`；
- 寿命 / 颜色 / 亮度：`lifetime_ticks 200` / 方块颜色 / `brightness 0.62`。

不变量 `smoker keeps the cone envelope (tip -> thick tail)`（沿距离 `width×taper` 81 个采样单调不减）和 `smoker tip is still a point` 仍然是绿的。

### 59.3 两个要留意的副作用（都是「照搬」的直接后果）

1. **烟团比烟线粗得多**：热诱弹的 0.7–3.8 格是配它自己 3.4–5.2 格宽的烟线定的；搬到 1.24 格宽的气动尾迹上，冒出来的烟云比中间那条细线宽好几倍——这正是「拉烟」该有的样子，但如果哪天觉得锥尖那圈糊成一团，把 `puff_size_fraction` 从 0 调到 1.0 左右，烟团就会跟着当地烟线宽度收细（锥尖自动变细）。
2. **几何量变多**：烟团密度 3/采样 × `max_samples 220` ≈ 660 团/台（每团 12 个四边形）。热诱弹那条烟线只有 100 格左右，气动这条能到上千格，所以远处烟团其实已经小于一个像素。真要省性能就把 `aerodynamic.smoker.puff_density` 降到 2、或者调小 `profiles.aero.max_samples`（后者会缩短尾迹长度，形状不变）。

### 59.4 仍然只属于拉烟器、热诱弹没有的那个键

`ribbon_wobble = 0.45`：它管的是**烟线本身**凹凸（乘在渐变宽度上），热诱弹没有这个键（它的凹凸全靠烟团）。这是你前面明确要的「烟线凹凸不平」，留着；想完全照热诱弹就设 `0`。

### 59.5 验证

- `AeroScopeTest` 新增/改写 8 条断言：`puff_density 3` / `puff_size_min 0.7` / `puff_size_max 3.8` / `puff_spread 1.0` / `puff_alpha 0.75` / `puff_size_growth 0.9` / `puff_spread_growth 1.5` / **`smoker copies every smoke key of the flare` = 13.0** / 消散颜色 RGB 相等 / `size_fraction 0` / `width_fraction 0`。
- 不变量表 265 → **270 条**，19 用例全绿零漂移。
- 编译：45 个源文件 / 101 条目；jar `dist\trail_rework-0.20.3.jar` **256370 字节**，
  sha256 `a4260751219bd1092dd59313d27374abfb99e2e3376b687ee892df4e8214e9d2`。
- 两份 live config 的 `aerodynamic.smoker` 已同步成同一组值（备份 `trail_rework.json.bak-0.20.3`；
  diff 只在这一个块里，`profiles.*` 逐字节相同）。

### 59.6 进游戏看这三处

1. **起飞**：发生器处还是尖的，但往后**立刻**是密实的烟团（每采样 3 团、最大 3.8 格），不再是 0.20.2 那种稀稀拉拉的小球。
2. **形态**：烟线本身（那条细带）保持「尖 → 粗」，外面的烟云越往后越大越散（`puff_size_growth 0.9` + `puff_spread_growth 1.5`，和热诱弹一样）。
3. **消散**：尾段烟线和烟团一起涨到 3 倍、颜色偏冷灰，和热诱弹的尾巴一模一样。

## 六十、0.20.4：扩散 1.5 倍 / 母线外凸 / 扩散改成按时间 / 主烟线变淡

四条反馈一起改：

1. 「烟扩散的范围太大了，改完扩散 1.5 倍」
2. 「尾迹烟线从尖到粗形成的圆锥的母线是凹进去的，要稍稍往外凸一些」（拉烟器 + 气动尾迹两个模式）
3. 「拉烟器模式下主烟线应该淡一些，让视觉上认为尾迹由烟团组成」
4. 「尾迹的扩散要随时间而不是随轨迹拉出的长度」（两个模式）

### 60.1 扩散：3 倍 → 1.5 倍

`dissolve_spread` / `puff_dissolve_growth` 都是 `1 + 值 × dissolve^0.75`，所以「1.5 倍」= **0.5**：

| 键 | 0.20.3 | 0.20.4 |
|---|---|---|
| `aerodynamic.smoker.dissolve_spread`（拉烟器烟线） | 2.0（3 倍） | **0.5（1.5 倍）** |
| `aerodynamic.smoker.puff_dissolve_growth`（拉烟器烟团） | 2.0（3 倍） | **0.5（1.5 倍）** |
| `profiles.aero.dissolve_spread`（普通气动模式） | 1.8（2.8 倍） | **0.5（1.5 倍）** |

`profiles.flare` 自己**没动**（它还是 3 倍，0.20.0 已经验收过的那条尾巴）。

### 60.2 母线：凹 → 稍稍外凸

母线 = 宽度随「离尖头的距离」怎么长。原来 `profiles.aero.ramp_exponent = 2.0`，即 `宽度 ∝ (距离/40)²`：

```
  2.0（凹 / 漏斗，原来）        0.8（外凸，现在）
  宽度                           宽度
   │        ___/                  │      __/
   │     __/                      │   __/
   │   _/                         │ _/
   │  /                           │/
   └─────────── 距离              └─────────── 距离
```

改成 **0.8** 之后，尖头后面**先快速鼓出来**、往后才慢慢走到满宽 —— 就是母线往外凸。实测（`AeroScopeTest`）：
半程处半宽 **0.390**，直线插值只有 0.35，所以确实是外凸；2 格处半宽 0.081 → **0.129**（同一处更胖了一点，
`LengthGradientTest` 的期望区间已同步）。

两个模式共用这个键（拉烟器是从 `profiles.aero` 拷贝的），所以一起变。

### 60.3 扩散改成按时间（这轮真正的坑）

原来有两个地方是「随拉出的长度」：

1. **主干宽度/浓度**：`gradient_mode length` + `ramp_length 40` —— 一个采样点只有掉到后面 40 格以外才长到满宽，
   所以形状跟着「飞出多远」走。新键 **`profiles.*.ramp_ticks`**（默认 0 = 保持旧的按距离）：
   `u = 采样年龄 / ramp_ticks`，`profiles.aero` 设 **8 tick（0.4 秒）**。
   8 tick 在 5 格/tick 时正好是 40 格 —— 所以**巡航速度下看着和以前一样**，但它是按年龄算的：
   飞机慢下来，锥就变短（烟雾在原地长大）；快起来，锥就拉长。
2. **烟团的消散**（这才是「扩散像被拉出来」的元凶）：`TrailRenderer.renderPuffs` 里
   `lifeFraction = parameters[index]` —— 拿的是**渐变参数**，对 length 渐变的条带来说就是「离尖头多远」，
   于是烟团在前 40 格内就已经被算成「快死了」，直接涨到最大、变灰。现在改成
   `lifeFraction = 采样年龄 / 寿命`（和烟线同一个口径）。普通气动模式没有烟团，所以这条只影响拉烟器。

!!! 一个必须知道的副作用：按时间之后，**慢速时尖头那截会很快长满**（0.25 格/tick 那种速度下，2 格之外
的采样已经 8 tick 了）。所以 `LengthGradientTest` 里那条「2 格处 0.08」的老断言在旧测试速度下必然变，
那个用例现在**显式把 `rampTicks` 设回 0** 去量距离渐变本身的几何（锥度 / 40 格剖面），时间渐变的行为由
`AeroScopeTest` 的包络用例覆盖。真实飞行（5…15 格/tick）时 8 tick 对应 40…120 格，锥还是那个锥。

### 60.4 主烟线变淡：新键 `profiles.*.ribbon_alpha`

新键 **`ribbon_alpha`**（0…1，默认 **1.0 = 原样**），`TrailRenderer.emit()` 里只乘在**条带**的 alpha 上；
烟团的 alpha 直接取 profile 值，**不受它影响**。`aerodynamic.smoker.ribbon_alpha = 0.5`：

- 主烟线用一半的浓度画 → 视觉上尾迹是「一团团烟」而不是「一条带 + 烟团」；
- 烟团仍然是 0.75 × `alpha_max 120` 的浓度，所以整体不会变淡，只是主次关系换了。

### 60.5 验证

- `AeroScopeTest` 新增/改写 12 条断言：`ramp_ticks 8` / `ramp_exponent 0.8` / 外凸判定（半程 0.390 > 直线 0.35）/
  1.5 倍扩散（线 + 团 + 配置）/ `ribbon_alpha 0.5` / 默认 profile 的 `ribbon_alpha` 必须仍是 1.0 /
  11 个烟团键仍与 `profiles.flare` 全等（扩散两个键是唯一例外，单独断言 0.5）。
- `CountermeasureTest` 的「气动模式保持自己的扩散」1.8 → 0.5；`LengthGradientTest` 显式关掉 `ramp_ticks`
  量距离渐变几何，期望区间 0.05…0.12 → **0.125…0.135**。
- 不变量表 270 → **279 条**，19 用例全绿零漂移。
- 编译：45 个源文件 / 101 条目；jar `dist\trail_rework-0.20.4.jar` **257304 字节**，
  sha256 `2dee76ea381bef39495e1394abaa1a70e8e2ee900027c13d5f543cea6f51d227`。
- 两份 live config 已同步（备份 `trail_rework.json.bak-0.20.4`；只动了 `aerodynamic.smoker` 与
  `profiles.aero` 两个块，`profiles.missile / rocket / flare / taov_rocket` 逐字节相同）。

### 60.6 进游戏看这三处

1. **母线**：站在侧后方看尾迹的轮廓 —— 从尖头往后是「先鼓出来、再慢慢变宽」，不再是「一直细、快到 40 格才张开」的漏斗。普通模式和拉烟器模式都是。
2. **拉烟器**：主烟线明显淡了，看到的主要是一团团烟；尾巴最多只涨到 1.5 倍（以前 3 倍），不再摊成一大片。
3. **按时间**：减速/盘旋时尾迹锥会变短（烟在原地长大），加速时变长 —— 不再是固定 40 格。

> 想调：锥的胖瘦 → `profiles.aero.ramp_exponent`（0.6 更鼓、1.0 直线、2.0 回到旧漏斗）；
> 长满时间 → `profiles.aero.ramp_ticks`（0 = 回到按距离的 40 格）；主烟线浓度 → `aerodynamic.smoker.ribbon_alpha`。

## 六十一、0.20.5：烟团从「一节一节的 ppt」改成连续平滑

反馈：烟团的生成、消散、变化都是「一秒一秒」跳的，像 ppt，要流畅顺滑。

### 61.1 根因：烟团只长在采样点上，而采样点每 tick 一个

飞控每 tick 采样一次发生器位置（20 次/秒），`renderPuffs` 原来是**每个采样点摆一组烟团**（`puff_density` 3 个）。
所以：

- 飞机 5 格/tick 时，烟团是**每 5 格一簇**、簇与簇之间有 2 格以上的空洞 —— 视觉上是一条「一串团子」的虚线；
- 飞机 12 格/tick 时，同样的 3 个团子被摊到 12 格上，空洞 4…6 格（新加的 `SmokeSmoothnessTest` 实测：最长空洞 **6 格**）；
- 每一簇是**同一瞬间整组出生**（20 次/秒一次一批），又在采样被裁掉时整组消失 —— 这就是「ppt」的观感。

### 61.2 改法一：烟团铺在「段」上，不再堆在点上

每个采样点的整组烟团现在**沿它闭合的那一段（上一采样点 → 本采样点）铺开**：第 k 个团子在 `along = (k+0.5)/n`
处，位置、年龄、渐变参数、宽度因子、浓度因子**全部按 along 线性插值**。于是：

- 相邻两簇互相填满对方的空隙 → 尾迹被铺满；
- 每个团子的年龄跟着它的位置走 → 沿尾迹的浓淡/大小是连续的，不是「一簇一簇」的。

### 61.3 改法二：团子数量按**距离**算，不再按采样点算（新键 `puff_step`）

`puff_density` 是「每采样点几组」，所以每格的组数会随速度变化。新键 **`profiles.*.puff_step`**（格/组，
默认 0 = 关，仍用 `puff_density`）：一段的长度除以 `puff_step` 就是这一段的组数（上限 8 组），
拉烟器设 **2.0 格**。实测空洞：

| 速度 | 改之前（每采样点 3 组） | 改之后（`puff_step 2`） |
|---|---|---|
| 5 格/tick | 2 格 | **0 格** |
| 12 格/tick | 6 格 | **1 格** |

### 61.4 改法三：每个团子自己淡入淡出（新键 `puff_fade_ticks`）

新键 **`profiles.*.puff_fade_ticks`**（tick，默认 0 = 关），拉烟器设 **6**：
`puffFade(age, life) = smoothstep(0, fade, age) × smoothstep(0, fade, life - age)`，
既乘在 alpha 上也乘在尺寸上（`0.6 + 0.4 × fade`）。于是新团子是**从 60% 大小慢慢涨出来**、
末尾也是慢慢收掉，不再「啪」一下出现/消失；`alpha <= 4` 那个截断也不再是硬台阶。

### 61.5 改法四：顺手把烟团的绘制改成零分配

`puffBlob` 原来每个团子要 new 三十多个 `Vec3`（6 个扇区 × 6 个点 + 基向量）；660 个团子就是每帧两万多个
临时对象，GC 一顿一顿的（这也是「跳」的一个来源）。现在全部用 double 直接算 + 已有的
`quad(double...)` 重载，**一个对象都不建**；烟团的相机侧向量也提前打包成 `double[]` 传进去
（`storePuffSide`），不再为每个团子 new `Vec3`。几何逐顶点等价，观感不变。

### 61.6 验证

- **新增用例 `SmokeSmoothnessTest`**（第 20 个）：以 3 格烟团 + 0.05 格细带渲染一条直线尾迹，
  只统计「偏离中心线 > 0.6 格」的顶点（也就是烟团），按 1 格切片量**最长空洞**：
  5 格/tick = **0 格**，12 格/tick = **1 格**（旧实现分别是 2 和 6）。
- `AeroScopeTest` 新增 5 条：`puff_fade_ticks 6`、`puffFade` 在 0 时严格 1.0、出生为 0、中段为 1、到寿为 0。
- 不变量表 279 → **283 条**，**20 个用例**全绿零漂移。
- 编译：45 个源文件 / 101 条目；jar `dist\trail_rework-0.20.5.jar` **259113 字节**，
  sha256 `18e1bbc962b3832e0d269a40f58931e7d060fc71f5fc98a6273709cecf21064f`。
- 两份 live config 的 `aerodynamic.smoker` 已加 `puff_fade_ticks 6` / `puff_step 2.0`（备份 `.bak-0.20.5`）。

### 61.7 进游戏看这三处

1. **贴地/侧后方慢速掠过尾迹**：烟团是连续的一片，不再是「一串团子中间有空隙」。
2. **看新团子出生**：从 60% 大小慢慢涨出来、末尾慢慢收掉，不再有「啪」的一下。
3. **高速飞**：速度再快也是连续的（`puff_step` 让组数跟着段长走），不会又变成虚线。

> 想调：`aerodynamic.smoker.puff_step` 越小越密（1.5 更浓、3 更省顶点，单段上限 8 组）；
> 淡入淡出时长 → `puff_fade_ticks`（0 = 关，回到硬出现）；烟团总数还想加 → 同时调小 `puff_step`。

## 六十二、0.20.6：烟团更小更密，并且「服务器只说自己画在哪」

这一轮的反馈其实是三句话，第三句是架构要求，前两句是现象：

1. 服务端那边没换，还是像 ppt 一样，这正常吗？
2. 这些烟团有些太大了，要更小、更密的烟团。
3. 需要的是服务器那边只告诉**在哪里**渲染，渲染的效果、频率都在客户端这边处理，**旨在不增加服务器负担**。

### 62.1 先回答「服务端没换，为什么还是 ppt」：因为服务端根本不参与这件事

尾迹（气动 / 拉烟器 / 热诱弹 / 导弹 / 火箭）**没有一行代码跑在服务端**：

- 采样：`EntityTrailDriver.onClientTick` 在**客户端**每 tick 从实体自己的运动里取一个点，写进 `TrailStore`
  （一个纯内存的静态表，只存在于客户端）。
- 绘制：`TrailRenderer.onRenderLevelStage` 挂在 `RenderLevelStageEvent` 上，**每帧**把存下来的采样点重新算成
  条带 + 烟团顶点。烟团的年龄、参数、宽度、alpha 全都是「当前帧」算出来的，不是 tick 里存好的。
- 注册：这一整条链路只在 `TrailRework.ClientOnly.init()` 里注册，服务端加载这个模组时**这个类根本不会被加载**。

所以：

- 换不换服务端的 jar，对烟长什么样、多久变一次**一点影响都没有**；「服务端没换所以还是 ppt」这个推论不成立，
  但**结果完全可以预期**——因为服务端本来就不发关于烟团的任何东西。
- 如果客户端已经装了 0.20.6 还是觉得像 ppt，那问题只可能在客户端这一侧（旧 jar 没被替换 / 装了两个版本 /
  改的是服务端那份 mods 目录）。现在一条命令就能确认：`/trailrework status` 的**第一行**是
  `trail_rework <版本>`，它是**客户端命令**（`RegisterClientCommandsEvent`），打印的就是**正在画尾迹的那个 jar**。
- 服务端唯一和「在哪」有关的东西是**音爆云**：它发 `spawn / pose / dismiss`，内容是一个位置（和形状种子）。
  音爆云的形状、闪烁、时间轴都在客户端 `SonicBoom` 里算，服务端不参与画，也不参与每一帧。

### 62.2 烟团：更小、更密（只动数值，形状仍然一个字节没变）

`profiles.aero` / `taper` / `ramp` / `width_*` / `alpha_*` / `lifetime` / 颜色 / 亮度**全部没动**，改的只有
`aerodynamic.smoker` 里烟团自己的那几个键（热诱弹 `profiles.flare` 一个字节没动）：

| 键 | 0.20.5 | 0.20.6 | 作用 |
|---|---|---|---|
| `puff_size_min` | 0.7 | **0.45** | 最小团子 |
| `puff_size_max` | 3.8 | **1.5** | 最大团子（**不到原来的 40%**） |
| `puff_size_growth` | 0.9 | **0.5** | 一生中长大的幅度 |
| `puff_size_jitter` | 0.6 | **0.35** | 团子之间的尺寸差 |
| `puff_clump` | 0.55 | **0.35** | 抱团程度 |
| `puff_spread` | 1.0 | **0.6** | 横向散布（不再糊成一团大云） |
| `puff_step` | 2.0 | **1.3** | 每 1.3 格一组（5 格/tick 时 **4 组**，原来是 3 组） |
| `puff_density` | 3.0 | 3.0 | 每组 3 个团子（机制键，仍与热诱弹一致） |
| `puff_fade_ticks` | 6 | 6 | 每个团子自己淡入淡出 |
| `ribbon_alpha` | 0.5 | 0.5 | 主烟线半透明 |
| `dissolve_spread` / `puff_dissolve_growth` | 0.5 | 0.5 | 扩散上限 1.5 倍 |

密度换算：一段 5 格/tick 的采样段，0.20.5 是 `round(5/2.0)=3` 组、每组 3 个 = **9 个团子**；
0.20.6 是 `round(5/1.3)=4` 组 × 3 = **12 个团子**，而且每个团子的体积只有原来的 ~15%（直径不到 40%）。
所以观感是「细密的烟」而不是「几个大棉球」，同时总顶点数只涨了 33%（单段封顶 8 组）。
速度越快段越长，组数自动跟着涨（`puffCount = round(段长 / puff_step)`，封顶 8）——这就是「频率在客户端」的具体做法。

### 62.3 频率与负载：客户端每帧算，服务端一个包都不发

- 烟团的「更新频率」是**渲染帧率**，不是 tick：`renderPuffs` 每帧从采样点重新插值出每个团子的年龄 / 位置 /
  尺寸 / alpha（0.20.5 起还是**零分配**：`puffBlob(double…)` 不 new 任何 `Vec3`）。
- 服务端上没有任何 per-puff 的数据、没有 per-puff 的包、也没有 per-puff 的 tick 工作：
  `TrailSettings.puffFade` / `ribbonLump` 这些烟团数学**只有 `TrailRenderer` 在调**。
- 0.20.6 在服务端 tick 路径上一行代码都没加，服务端成本**与 0.20.5 完全相同**。
- `puff_step` 让「多少个团子」由**客户端**根据段长（也就是速度）自己决定：服务端既不知道、也不需要知道。

### 62.4 新增第 21 个用例：把这套架构钉进回归

新用例 `ClientRenderOnlyTest`：**读编好的 jar**（不是源码），扫每个 class 的常量池：

- 渲染路径（`TrailRenderer` / `TrailStore` / `AeroSmoker` / `TrailParticles` / `TrailShaders` / `TrailCommand`）
  必须**不含**任何服务端 / 网络标记（`SonicPayload`、`SonicNetwork`、`SonicBoomServer`、`ServerLevel`、
  `MinecraftServer`、`ServerPlayer`、`PacketDistributor`、`IPayloadContext`）。
- 服务端必须加载的类（`TrailSettings`、`SonicCluster`、`SonicProfiles`、`SonicBoomServer`、`SonicRules`、
  `SableSubLevels`、`SableBlueprintAdapter`）必须**不含** `net/minecraft/client`，也不许引用 `TrailRenderer`。
- `TrailRenderer` 里必须有 `RenderLevelStageEvent`（= 每帧画，而不是每 tick 画一次），
  `TrailSettings` 里必须有 `puffFade`（= 烟团包络是客户端函数），渲染路径里不许出现 `CustomPacketPayload`。

写这个用例时踩到一个坑，值得记下来：一开始把标记写成 `net/minecraft/server`，`TrailShaders` 立刻报 2 处命中——
它用的是 `net/minecraft/server/packs/resources/ResourceProvider`（**资源包**，不是游戏服务端）。
标记于是收窄成 `net/minecraft/server/level/ServerLevel` + `net/minecraft/server/MinecraftServer`，
真正要防的是「渲染路径去问服务端」，不是「类名里带 server」。

### 62.5 验证

- `AeroScopeTest` 的拉烟器数值断言全部换成 0.20.6 的数：尺寸 0.45 / 1.5、散布 0.6、成长 0.5、抖动与团簇 0.35、
  `puff_step 1.3`、`round(5/1.3)=4` 组；「与热诱弹逐键一致」从 11 个键收成 **5 个机制键**
  （`puff_density` / `puff_spread_growth` / `puff_alpha` / `life_fade_start` / `dissolve_mix`），
  并反过来加了「尺寸/散布**不再**等于热诱弹」两条，防止以后又漂回去。
- 用例 **21 个**（新增 `ClientRenderOnlyTest`）、不变量 **299 条**，全绿零漂移。
- `SmokeSmoothnessTest`：5 格/tick 最长空洞 **1 格**、12 格/tick **1 格**（阈值 1 / 2），烟线连续。
- 编译：45 个源文件 / 101 条目；jar `dist\trail_rework-0.20.6.jar` **260174 字节**，
  sha256 `44c74dd1311e503aacc1746c96e0cd93cf6d4643cd0f324ae9148f3187ec4243`。
- 两份 live config（`我的战雷` / `我的战雷1.1`）的 `aerodynamic.smoker` 已改成 0.20.6 的数值
  （备份 `.bak-0.20.6`），`profiles.flare` 仍为 0.7..3.8 / 散布 1.0。

### 62.6 进游戏看这三处

1. **拉烟器开着的发生器**：团子明显变小、变多，尾迹是细密的一片烟，不再是一串大棉球；
   近看还能看到每个团子自己在淡入淡出。
2. **`/trailrework status` 第一行**：`trail_rework 0.20.6`——这条是客户端命令，打印的就是正在画尾迹的那个 jar；
   服务端装不装、装哪一版都不影响这一行之外的任何观感。
3. **12 格/tick 高速掠过**：烟线仍然连续（团子数按段长自动增加），而且是一帧一帧在动，不是一秒一秒跳。

> 想再小 / 再密：`aerodynamic.smoker.puff_size_max` 往下（1.2）、`puff_step` 往下（1.0，单段上限 8 组）。
> 想回到「大团子」：`puff_size_max` 往 2.5 加、`puff_step` 往 2.5 加即可，形状不会跟着变。

## 六十三、0.20.7：烟团密度 ×5，并且彻底不再按 tick 刷新

反馈两句：①粒子还是太稀疏，密度提高 5 倍；②高速飞行还是一卡一卡地刷新，不要用 tick 做更新，另寻他法做成完全平滑。

### 63.1 密度：`puff_step` 1.3 → 0.26（正好 5 倍）

| 项 | 0.20.6 | 0.20.7 |
|---|---|---|
| 团子间距 `puff_step` | 1.3 格 | **0.26 格**（每 1/4 格一个） |
| 5 格/tick 的一段 | 4 个团子 | **19 个** |
| 单段上限（仅防瞬移爆顶点） | 8 | **48** |
| 80 格烟带上的团子数 | 61 | **≈308** |

`profiles.flare`、`profiles.aero`、尺寸 / 散布 / 抖动 / 颜色 / 形状键**一个都没动**——这轮只动密度和更新方式。

### 63.2 「一卡一卡」的真正来源：烟只铺到**上一个 tick 的采样点**

条带是每帧画的，但烟团原来只沿**真实采样点**铺（采样点每 tick 才来一个）：

- 最新的采样点 = 本 tick 采集的位置，所以**最后一段（最多一整 tick 的行程）里没有烟**。12 格/tick 时那是一个
  12 格宽的空洞，而且每 tick 一次性补上一整排 → 20 Hz 跳动，看起来就是「一卡一卡地刷新」。
- 0.20.5 的时间淡入（`puff_fade_ticks 6`）又把「新烟可见」推后 6 tick：12 格/tick 时等于头后 **72 格**才开始有烟。

### 63.3 改法一：把「活尖端」当成第 count+1 个采样，每帧重算

- 新方法 `computeLive()`（从 `renderHead` 抽出来的同一段逻辑）：算出**当前帧**的尖端位置——实体用
  `Mth.lerp(partial, xOld, x)` 的插值位姿，方块发射器用 `headReachVelocity × frac × tip_reach_scale`——
  以及它对应的 age / parameter / widthFactor / alphaFactor。
- `renderTrail` 的数组多留一格：`positions[count] = 尖端`，`renderPuffs` 遍历 **count+1** 个槽，
  最后一段就是「最新采样 → 活尖端」，**每帧重算**。
- 于是烟头跟着帧走（12 格/tick 时每帧约 0.2 格），不再是每 tick 跳 12 格；`SmokeSmoothnessTest` 里
  最新采样在 z=300 时，最远的烟顶点到了 **z=304.43**（0.9 tick × 5 格 × 0.98 = 4.41，正好是插值尖端）；
  改之前这个数是 300。
- 条带自己的尖端段（`renderHead`）行为不变：仍是零宽度的「针尖」，只是改用同一个 `Live` 值。

### 63.4 改法二：出生淡入改成按「格」——新键 `puff_fade_blocks`

`profiles.*.puff_fade_blocks`（默认 0 = 旧行为，用 `puff_fade_ticks` 按时钟）：

- 大于 0 时，**出生**的淡入改成 `smoothstep(0, puff_fade_blocks, 离活尖端的格数)`，拉烟器设 **2.0 格**：
  烟永远在发射器后 2 格以内开始出现，与速度无关。
- **死亡**淡出仍按 `puff_fade_ticks`（6 tick）——尾部消散是时间现象，不该随速度变。
- 两参数 `puffFade(age, life)` 保留并转发到三参数版本，所以没设这个键的 profile（导弹 / 火箭 / 热诱弹）**逐位不变**。

### 63.5 性能与服务器

- 每条烟带的团子从 61 个涨到约 308 个，每个团子是 6 扇区 × 2 个四边形 = 12 quad / 24 顶点：
  80 格烟带 ≈ 3.7k quad / 15k 顶点，仍在预算内；单段上限 48 仍然防瞬移。
- **服务端一行没改**：整条烟仍然来自客户端自己的采样；`ClientRenderOnlyTest` 继续绿（渲染路径不碰服务端/网络）。

### 63.6 验证

- 用例 **21 个**、不变量 **308 条**，全绿零漂移。
- `SmokeSmoothnessTest`：5 格/tick 与 12 格/tick 的最长空洞都是 **0 格**（0.20.6 是 1 / 1）；
  烟带最远顶点 5 格/tick = **602 格**（尾迹全长 600），12 格/tick = **1445 格**（全长 1440）——烟真的铺到了头。
- `AeroScopeTest` 新增 8 条：`puff_step 0.26`、`round(5/0.26)=19`、密度正好 5 倍、`puff_fade_blocks 2.0`、
  尖端处出生淡入 0 / 后 2 格为 1 / 有格数时忽略时钟 / 死亡淡出仍按 tick。
- 编译：45 个源文件 / 102 条目（多一个 `TrailRenderer$Live`）；jar `dist\trail_rework-0.20.7.jar`
  **262091 字节**，sha256 `cca659b880fa6ef7434c62c2ec4d8d6759f76562f4e41f174cb123a6846bff20`。
- 两份 live config 已加 `puff_fade_blocks 2.0`、`puff_step 0.26`（备份 `.bak-0.20.7`）。

### 63.7 进游戏看这三处

1. **拉烟器开着的发生器**：烟从发射器后 2 格就开始有，整条烟是连续的一片，不再「头后空一截」。
2. **高速（12 格/tick）掠过**：烟头是**一帧一帧长出来的**，没有 20 Hz 的台阶；密度是上一版的 5 倍。
3. **停下来看新烟**：新团子在尖端后 2 格内淡入（不是 6 tick 后），尾部仍按 6 tick 慢慢散掉。

> 想更密：`puff_step` 往 0.15 调（单段上限 48，12 格/tick 时约 80 → 会被截到 48）；
> 想回到「一卡一卡之前」：`puff_fade_blocks` 设 0、`puff_step` 设 1.3 即可，其余键不用动。

## 六十四、0.20.8：烟团不再是千篇一律的六边形

反馈：把拉烟拉出来的粒子改成**随机不规则形状**，不要个个都是标准六边形。

### 64.1 原来的形状：每个团子都是同一把 6 扇区扇子

`puffBlob` 从 0.2.x 起就是「圆心 → 内圈 0.58R → 外圈 R」的 6 个扇区，每扇区 2 个四边形（12 quad / 24 顶点），
半径、角度、内圈比例**全是常量**——同一帧里几百个团子的轮廓逐顶点相同，所以密起来就是一片一模一样的正六边形。

### 64.2 改法：用这个团子自己的哈希把扇子掰歪（新键 `profiles.*.puff_shape`）

`puff_shape`（0..1，默认 **0**，拉烟器 1.0）给每个团子 6 个自由度，全部由 `puffSeed` 决定：

| 参数 | shape = 1 时的范围 | 效果 |
|---|---|---|
| 旋转 | 0..360° | 每个六边形的朝向不同 |
| 横向压扁 `squashX` | 0.88..1.22 | 拉成椭圆 |
| 纵向压扁 `squashY` | 0.88..1.22（与横向独立） | 斜椭圆、扁椭圆 |
| 内圈比例 | 0.48..0.68 | 实心核有大有小 |
| 每个顶点的角度抖动 | ±21°（±0.35 个扇区） | 边缘不再是等角多边形 |
| 每个顶点的半径 | 0.70..1.30 | 边缘凹凸不平 |

两个关键点：

- 角度和半径都是**顶点序号**的函数，相邻两个扇区共用同一个顶点值 → 轮廓永远闭合，不会裂开；
- alpha 仍是「中心 alpha → 内圈 0.82 → 外圈 0」的软边，所以不规则的是**形状**，边缘依旧虚化，不是硬多边形。

`puff_shape = 0` 时旋转 / 压扁 / 抖动全部塌回常量，几何与 0.20.7 **逐位相同**——热诱弹、导弹的烟完全没变。

### 64.3 新增第 22 个用例 `PuffShapeTest`

它反射调用 `TrailRenderer.puffBlob`，收集顶点后比较**半径签名**（排序后的半径，与顶点顺序无关）：

| 检查 | 实测 |
|---|---|
| 顶点数（shape 0 / 1） | 48 / 48（加形状不增加几何） |
| shape 0，两个不同种子 | 0 个半径不同（还是那把标准扇子） |
| shape 1，同一个种子两次 | 0 个不同（**同一个团子不会逐帧闪**） |
| shape 1，两个不同种子 | **36 / 48** 个半径不同 |
| 外圈半径极差 | shape 0 = 1.3e-8，shape 1 = **0.574** |
| shape 0.5 的外圈极差 | **0.298**（介于两者之间，不是跳变） |

### 64.4 验证

- 用例 **22 个**、不变量 **319 条**，全绿零漂移。
- 编译：45 个源文件 / 102 条目；jar `dist\trail_rework-0.20.8.jar` **262976 字节**，
  sha256 `39bfe4c6322da4523ef9fbf2cd9c9af04bc7dc61d64f8b75cefc6dfb78ba8d3b`。
- 两份 live config 的 `aerodynamic.smoker` 已加 `puff_shape 1.0`（备份 `.bak-0.20.8`），`profiles.flare` 没有这个键 → 仍是规则团子。
- 服务端一行没改：形状是纯客户端几何，`ClientRenderOnlyTest` 继续绿。

### 64.5 进游戏看这三处

1. **对着拉烟器开着的发生器**：烟团形状各不相同（有长有圆、有棱有角），不再是一片整齐六边形。
2. **拉远看整条烟**：轮廓是碎的、毛的，不是一排同款多边形拼出来的。
3. **盯着一个团子看几秒**：形状**不会变**（只有大小/透明度在动）——种子固定，绝不逐帧重掷。

> 想更狂野：`puff_shape` 不能超过 1，但可以配合 `puff_size_jitter`（0.35 → 0.6）一起调；
> 想干净一点：`puff_shape` 0.5 就是「稍微不规整」，0 回到旧的正六边形。

## 六十五、0.20.9：尖端不再「一秒一闪」，而是顺着发生器滑过去

反馈：发生器产生处的尾迹尖端是按 tick 更新位置的、一秒一闪；要对尖端做**速度平滑**，让它顺滑地附着在气动尾迹发生器上。

### 65.1 根因：采样、位姿、渲染三者不同频

- 气动尾迹的采样来自飞控的 `AerodynamicTrailClientEffects.sampleCreator`，**每客户端 tick 一次**
  （`onClientTick` 里用 `sampledTick` 去重），位置是 `body.logicalPose()` 变换出来的发射点；
- `logicalPose()` 是物理体的「逻辑位姿」，它的更新节奏不保证跟渲染帧同步；而你在屏幕上看到的是
  `renderPose(partialTick)` 画出来的机体；
- 我们的尖端原来是「最新采样 + 平滑速度 × frac」外推出来的。于是**采样/位姿一跳，尖端就整体平移一次**；
  位姿更新慢的时候，看上去就是尖端每隔一段时间跳一下/闪一下。

### 65.2 改法：尖端 = 临界阻尼跟随器 + 速度前馈（新键 `tip_smooth_ticks`）

`TrailStore.smoothTip(target, feedVelocity, tau, nanos)`，每帧：

```
ω = 2 / tau
a = ω² · (target − p) + 2ω · (feed − v)
v += a · h ;  p += v · h        （帧内再切成若干子步，ω·h ≤ 0.2，最多 8 步）
```

- **速度前馈**用发射器自己的平滑速度（`headReachVelocity`，blocks/tick × 20）：匀速运动时误差恒为 0，
  **完全不滞后**——不会因为「平滑」而让尖端落在发生器后面；
- 目标突然跳变时，前馈预测不到，全部由弹簧项吸收，约一个 `tau` 内收敛；
- 子步进保证掉帧（一帧 100 ms）也不会把弹簧打飞；
- 尖端永远不许落到最新采样后面：一旦落到后面，就夹到「采样点前方 0.05 格」——条带尖端本来就是零宽，
  所以这一帧只是看不见，不会甩出反向线段；
- `tip_smooth_ticks`（根配置，默认 **1.5 tick = 75 ms**，0 = 关闭 = 旧行为）。

实测（`AeroScopeTest`，50 ms 一帧、目标一下跳 10 格）：第一帧只走到 **6.84**、第二帧 **8.65**、
30 帧后 **10.0** 且**不过冲**；`tau = 0` 时严格等于原始目标（旧的逐帧跟随）。

### 65.3 验证

- 用例 **22 个**、不变量 **325 条**，全绿零漂移。
- `AeroScopeTest` 新增 5 条：`tau 0` 等于原始目标、10 格跳变不会一帧到位、跳变后仍在推进、最终收敛、不过冲。
- 编译：45 个源文件 / 102 条目；jar `dist\trail_rework-0.20.9.jar` **264230 字节**，
  sha256 `e0f57a072d5ee4c4b0eb08ff953222d9914cb006d1deff23115a43c9dde3792a`。
- 两份 live config 已加 `tip_smooth_ticks 1.5`（备份 `.bak-0.20.9`）。
- 服务端一行没改：尖端平滑是纯客户端几何，`ClientRenderOnlyTest` 继续绿。

### 65.4 进游戏看这三处

1. **高速掠过拉烟器**：尖端贴着发生器走，不再一跳一跳/一秒一闪。
2. **低速/悬停**：发生器慢速移动时尖端慢慢跟着（约 75 ms 的跟随），不会抖。
3. **急转/加速**：尖端不会甩到前面去，也不会落在发生器后面——前馈让它匀速时零滞后。

> 觉得还是有点跳：`tip_smooth_ticks` 往 2.5 加（125 ms，更黏）；觉得太黏：往 0.8 减；
> 想要旧行为：设 0。
## 六十六、0.21.0：不看效果的地方少画一点（场景 LOD）+ 拉烟器产生处再后移 1 格

两件事：①在不影响观感的前提下做性能优化；②拉烟器的产生处再往后退一格。

### 66.1 先量了一遍（一条气动尾迹，5 格/tick，60 帧平均）

| 场景 | 0.20.9 | 0.21.0 |
|---|---|---|
| 短烟带 150 格，镜头 40–120 格 | 31,448 顶点 / 7,862 quad | **31,419 / 7,855（不变）** |
| 短烟带，镜头 300 格 | 31,427 | **19,877（−37%）** |
| 短烟带，镜头 600 格 | 31,427 | **9,974（−68%）** |
| 短烟带，镜头 1200 格 | — | **5,164（−84%）** |
| 长烟带 1000 格（201 采样，实际上限），镜头 60 格 | 181,585 / 45,396 | **68,241 / 17,060（−62%）** |
| 长烟带，镜头 600 格 | 181,427 | **47,731（−74%）** |

（测的是 `renderTrail` 每帧提交的顶点/四边形，用 `build\bench\TrailPerfBench.java` 量的。）

### 66.2 改法一：按距离的几何 LOD —— 新键 `profiles.*.puff_lod_start`（默认 192 格，0 = 关）

- `lod = 1 + (距离 − 起点) / 起点`，封顶 6；**`lod` 只取决于镜头到烟头（最新采样）的距离**；
- 团子间距 ×lod（远处少画），同时团子尺寸 ×`1 + (lod − 1) × 0.35`，**覆盖度基本不变**；
- 条带的 `resample_step` 也 ×lod（远处不再每 0.1 格切一刀）；
- **192 格以内 lod 严格等于 1**，近场几何逐字节不变（表里前两行就是这个意思）。

### 66.3 改法二：彻底淡透的段不再提交

团子早就有 `alpha <= 4` 的跳过，条带没有：淡到看不见的尾段一直在提交四边形。
现在条带每段先算两端的 alpha，两端都 ≤ 4 就整段跳过（4/255 = 1.6%，任何背景下都看不出来）。
长烟带那一行 −62% 主要就是它——**烟尾本来就已经看不见了**。

### 66.4 改法三：拉烟器产生处再后移 1 格

新键 `aerodynamic.smoker.trail_offset_extra`（默认 0，拉烟器 **1.0**），加在 `trail_offset`（4）之上：
**拉烟的尾迹从发生器后方 5 格开始**，普通气动尾迹仍是 4 格。

### 66.5 验证

- 用例 **22 个**、不变量 **327 条**，全部通过。
- 有一条旧不变量按新行为放宽：`5 格处宽度单 tick 变化` 从 ≤0.0005 改到 ≤0.012（0.20.9 的尖端跟随器在这个位置
  会带进最多 0.008 的抖动，仍远小于当年那个 0.018 的闪烁 bug）。
- 编译：45 个源文件 / 102 条目；jar `dist\trail_rework-0.21.0.jar`（见 HANDOFF 的字节/sha）。
- 两份 live config 已加 `puff_lod_start 192` / `trail_offset_extra 1.0`（备份 `.bak-0.21.0`）。

### 66.6 进游戏看这三处

1. **近距离看拉烟**：和 0.20.9 一模一样（LOD 在 192 格内不生效），烟从发生器后 5 格开始。
2. **拉远看整条烟**：轮廓不变、覆盖不变，只是远端的团子少一点、每颗大一点。
3. **烟带拖长（长航程）**：最老、已经淡到透明的尾段不再画，帧时间更稳。

> 想更省：`profiles.aero.puff_lod_start` 调到 96（更早瘦身）；不想瘦身：设 0（关掉 LOD，回到纯 0.20.9 几何）。

## 六十七、0.21.2：尖端从此长在发生器上（照飞控原版的做法：`renderPose(partialTick)`）

### 67.1 反馈与根因

> 「原版气动尾迹发生器的尾迹有一点可参照：尾迹的发生处完全附着在发生器上，不会一闪一闪更新位置，而是以
> 平滑的速度移动的，特别注意高速的情况——我们的尾迹在高速运动下位置一闪一闪特别明显。」

0.20.9 只是把「一跳一跳的尖端」套了一个临界阻尼弹簧，让它看起来不那么跳；**根因没动**：
发生器每客户端 tick 才采样一次，尖端是「最新采样 + 平滑速度 × frac」**外推**出来的。
外推的误差 = 真实位姿 −（上一点 + 速度 × 时间），只要机体在加速、转向或者位姿在 tick 内不是匀速，
这个误差就不为零；而下一个采样一到，误差被**归零重算** → 尖端每 tick 被弹一次。340 m/s（17 格/tick）
时误差是格量级，所以「高速时最明显」。

### 67.2 飞控原版怎么做的（本次学习的对象）

反编译 `create_flight_control-neoforge-0.8.5.jar` 里三处关键代码：

1. `AerodynamicTrailClientEffects.sampleCreator(...)`：每 tick 只做一件事——把**体局部的发射点**
   （`setEmitter(pos, FACING, trail.localEmitter)`，0.46875 内缩）和那个体本身存进 `Trail`，
   再用这一 tick 的位姿算出一个世界点塞进历史。
2. `AerodynamicTrailClientEffects$Trail.sample(...)`：历史是**每 tick 一个点**，按**弧长**裁剪
   （`AerodynamicTrailHistory.lengthAtSpeed` 让尾迹长度随速度出现），`MAX_SAMPLE_GAP = 5`。
3. `AerodynamicTrailMesh.build(...)` —— 关键在开头这三行：

```java
if (candidate.live) {
   trail.body.renderPose(partial).transformPosition(trail.localEmitter, this.head);
   double extension = this.head.distance(last.position);
   if (extension > 0.001 && extension < 64.0) { headDistance += extension; appendHead = true; }
}
```

也就是说：**历史是每 tick 一个点，但画出来的尖端是「按 partialTick 插值后的位姿」变换出来的**。
它和机体用的是同一条 `renderPose(partial)` —— 渲染机体时那个插值位姿，所以尖端每帧都正好落在发生器上，
沿一条连续轨迹移动；无论 5 格/tick 还是 17 格/tick 都一样。`extension < 64` 只是「体没了 / 传送」的闸门。
（顺带还学到两件事：尖端附近会插几个 `addNozzleStations` 让收口更细；远处按 2/4/6 环降级。这两条与我们
自己的团子管线无关，没有抄。）

### 67.3 我们的改法

| 环节 | 改之前 | 改之后 |
|---|---|---|
| 采样存什么 | 只有世界点 | 世界点 **+ 物理体 + 体局部发射点 + 体局部航向 + 后退距离** |
| 尖端怎么算 | `最新采样 + 平滑速度 × frac`（外推） | 每帧 `body.renderPose(partialTick).transformPosition(localEmitter)`，再沿体局部航向后退 |
| 尖端平滑 | 0.20.9 的弹簧（`tip_smooth_ticks`） | **贴附时 tau = 0**（位姿本来就连续，弹簧只会加滞后）；弹簧只服务退路 |
| 退路 | — | 体没了 / 位姿取不到 / 速度门关了（`headLive`）/ 偏移超 64 格 → 原外推路径，行为与 0.20.9 一致 |

代码落点：

- `mixin/AerodynamicTrailFxMixin`：`TrailApi.pushAttached(...)`，多传 `body + local(x,y,z) + dirLocal(x,y,z) + trailOffset`；
- `TrailApi.localDirection(pose, heading, out)`：世界航向 → 体局部航向（`SableSubLevels` 是包内可见，这里开个口子）；
- `TrailStore.Trail.attachHead(...)`：把上面这些存下来；`detach()` 立刻松手；
- `TrailRenderer.gluedHead(...)`：每帧现算尖端；`computeLive` 里优先用它；
- `SableSubLevels.transformPoint(pose, x,y,z, out)`：按**运行时类**找 `transformPosition(Vector3dc, Vector3d)`
  （和飞控 mesh 同一个方法），这样无头测试用桩也能跑同一条生产路径；`renderPose` 也改成按类缓存。

### 67.4 为什么 4~5 格的后退量要在体坐标系里加

`trail_offset`（气动 4 格、拉烟器 5 格）是「烟从发生器后方几格开始」。改之前它是在**世界坐标**里沿当时航向
减掉的：机体一转向，那个偏移量还挂在旧方向上，尖端就会绕着发生器画圈。现在存的是**体局部航向**，
渲染时和发射点用同一个位姿变换回世界 —— 偏移量跟着机体转，永远在正后方。

### 67.5 验证

- 新增用例 `EmitterGlueTest`（第 23 个，12 条断言），直接跑生产路径（`renderPose` → `transformPoint` → `gluedHead`），
  用只实现 `renderPose(float)` / `transformPosition(Vector3dc, Vector3d)` 的桩体当发生器：
  - 17 格/tick 下，半个 tick 处尖端 = 8.5 格（就是位姿，不是「上一步 × 0.5」）；
  - 位姿在 tick 内加速（`17p + 3p²`）时，半步处 = **9.25**，而外推只会给 8.5 —— 差的这 0.75 格就是每 tick 被丢掉一次的那部分；
  - 机体转 90° 时，4 格后退量指向体坐标系的 −x：`(-3, 0)`，长度仍是 4；
  - 体在 200 格外（传送）、没有体、发生器停了、`detach()` 之后，全部返回「不贴」→ 走外推，不会把烟拖过去。
- 全量 **23 个用例**通过，不变量无漂移。
- 编译 45 个源文件 / 102 条目 → `dist\trail_rework-0.21.2.jar`（字节/sha 见 HANDOFF）。

### 67.6 进游戏看这三处

1. **高速直飞**（340 m/s 以上）：尖端贴着发生器口，不再每秒闪一下；盯住发生器口和烟的连接处看 5 秒。
2. **急转 / 拉起**：尖端跟着机体转，4~5 格偏移始终在正后方（不会绕着发生器画圈）。
3. **关掉发生器 / 掉速**：烟正常收尖，没有残留的「贴住的尖端」。

> 想调回 0.20.9 的手感：`tip_smooth_ticks` 对贴附路径已经不起作用（那是退路用的）；想让尖端更靠后，
> 调 `aerodynamic.trail_offset`（气动 4 格）/ `aerodynamic.smoker.trail_offset_extra`（拉烟器 +1 格）。

## 六十八、0.21.3 / 0.21.4：团子改按弧长布点（tick 级闪动的真根因）+ 密度 2/5、尺寸上限 ×2

### 68.1 反馈

> 「现在烟迹还是有 tick 级的闪动。」（0.21.2 贴附之后）
> 早前同一轮还要求：「烟粒子浓度降为原来的 2/5，烟粒子大小增大至现在的 2 倍。」

0.21.2 已经把**尖端位置**修成每帧 `renderPose(partialTick)` 现算（§67），所以「闪」的不是尖端的位置，
而是**尖端后面那一带烟团本身**在每帧、每 tick 重新洗牌。查下来确实是：

### 68.2 根因：团子是按「采样段」铺的

0.20.5 起团子是这样放的：每个采样段（两个采样点之间）放 `round(段长 / puff_step)` 颗，第 k 颗落在
`along = (k + 0.5) / count` 处，种子是 `hash(该段的采样)`。三段代码叠在一起就是闪动的来源：

1. **段长是 tick 才知道的**：新采样一到，这一段的团子数从 19 变成 20，`along` 全都变 → 整组重铺一遍；
2. **活尖端那一段每帧都在变长**（0 → 一格行程）：它的团子数每 0.65 格就 +1，于是**每一帧**都把整组重新铺一次；
3. 活尖端的种子是 `hash(采样时间, 尖端世界坐标)`，而尖端每帧都在动 → **每帧换一整套形状/大小/偏移**。

340 m/s（17 格/tick）时这一带正好是眼睛盯着的地方，所以看起来就是「烟在尖头附近抖 / 一秒闪二十次」。
0.21.2 修的是尖端那个点，这一层完全没动。

### 68.3 改法：站位钉在**绝对弧长**上

| 项 | 改之前 | 改之后 |
|---|---|---|
| 团子位置 | 每个采样段内按 `(k+0.5)/n` 铺 | 站位 `k` 的弧长 = `(k + 0.5) × puff_step`（从带子起点算），世界点由**整条折线**在弧长处插值 |
| 种子 | `hash(段采样)`，活尖端那段还含尖端世界坐标 | `hash(键, 站位号 k)` —— 一颗团子一生不变 |
| 段长变了 | 整组重铺 | 什么都不发生（站位与段无关） |
| 活尖端带 | 每帧重铺、种子每帧变 | 新站位从**尖头**长出来，出生时 `behind < puff_fade_blocks` 本来就是 alpha 0，淡入 |
| 距离 LOD | 团子间距 ×lod（= 把整张网挪一遍） | **隔一颗画一颗**（stride = round(lod)），被留下的站位一动不动，尺寸 ×`1 + (n-1)×0.35` 补覆盖 |

一句话：**云是静止的，烟从它中间长过去。** 原来反过来 —— 云跟着采样段跑。

回归（`SmokeSmoothnessTest` 新断言，17 格/tick）：

```
stations 1576 / 1585 / 1594   stations that moved or vanished: frame = 0   across a tick = 0
```

同一 tick 的两帧、以及跨一个 tick 边界，**已经在的站位一颗都没动、没消失**；只是尖头多了 9 个新站位。
（老的布点法过不了这条：段一变整组就换位置。）

### 68.4 密度 2/5、尺寸 ×2

只改 `aerodynamic.smoker` 的三个数：

| 键 | 0.21.2 | 0.21.3 |
|---|---|---|
| `puff_step` | 0.26 | **0.65**（每格 3.85 颗 → 1.54 颗，正好 2/5） |
| `puff_size_min` | 0.45 | **0.45（0.21.4 按要求保留，不动）** |
| `puff_size_max` | 1.5 | **3.0** |

`puff_density 3.0` 没动（它是**没有** `puff_step` 的 profile 用的旧路径，拉烟器走 step，改了也不生效）。
热诱弹 / 导弹 / 火箭一个键都没碰。5 格/tick 时每段团子数 19 → 8，单颗直径区间从 0.45~1.5 变成 **0.45~3.0**（只有上限翻倍）。

### 68.5 顺手加的诊断

`/trailrework status` 的 `trails=` 那行现在有 `glued=N`：**尖端真正走贴附路径的带子数**。
贴附任何一环失败（Sable 换了 API、体撤了、位姿取不到）都会静默退回速度外推 —— 那行是 0 就说明退回发生了，
不是「改了没用」。`SmokeSmoothnessTest` 还会打印站位覆盖范围（`stations = …  drawn arcs …`），
发布前一眼看出烟到底铺到哪一段。

### 68.6 验证

- 用例 **23 个**，全部通过；`SmokeSmoothnessTest` 新增 2 条（站位只增不减 / 跨 tick 不动），
  `AeroScopeTest` 6 条按新数值更新（尺寸上限 3.0 / 下限仍 0.45、step 0.65、每 5 格 8 颗、0.20.6 的 2 倍、仍不超过热诱弹）。
- 站位覆盖：5 格/tick 一张 600 格的带子 = 925 颗团子（弧长 0.3..600.9，空洞 0），12 格/tick 1440 格 = 2223 颗，空洞 0。
- `MAX_PUFF_STATIONS = 4096`：从尖头往尾巴走，超了先丢最老的那几颗（它们几乎全透明）。
- 编译 45 个源文件 / 102 条目 → `dist\trail_rework-0.21.3.jar`（字节/sha 见 HANDOFF）。
- 两份 live config 已改这三个键（备份 `.bak-0.21.3`）。

### 68.7 进游戏看这三处

1. **高速直飞**：盯尖端后面那 10~20 格——烟不再抖动/闪，只有新烟从尖头平滑冒出来。
2. **慢速 / 悬停拉起**：烟团更少更大（原来一小团一小团密着，现在是一大团一大团）。
3. `/trailrework status` → `trails=… glued=N`：N ≥ 1 说明尖端贴附路径在跑；`glued=0` 说明退回了外推（告诉我）。

> **0.21.4**：按反馈把 `puff_size_min` 留在 **0.45**，只有上限按「×2」翻到 3.0 —— 所以现在是大小团子混在一起，不是清一色的大团。

> 想改回「小密团」：把 `puff_step` 调回 0.26、`puff_size_max` 调回 1.5 即可，代码不用动。

## 六十九、0.21.5：尺寸带宽跟着「粗度」一起打开（出生只有小团子）

### 69.1 反馈

> 「粗度增加阶段的尾迹的烟团保持小尺寸，这个烟团尺寸的增长上限在后面拉出才体现。」

0.21.4 之后团子的**尺寸区间**是 0.45~3.0，但每颗团子出生时就在这个区间里**随机抽一次**：所以紧贴发生器、
还在「变粗阶段」的那一小段烟里，也可能直接蹦出一颗 3.0 的大团 —— 粗度还没起来，烟团先肥了。
`puff_size_growth 0.5` 只把尺寸再乘 `1 + 0.5×粗度`，管不了「随机区间」这一层。

### 69.2 改法：新键 `profiles.*.puff_size_band`

| 值 | 含义 |
|---|---|
| **0**（出厂，热诱弹/导弹/火箭都是这个） | 出生就允许抽到整个 `puff_size_min .. puff_size_max` —— 老行为，逐字节不变 |
| **1**（拉烟器） | 出生**只有** `puff_size_min`，可用带宽随「粗度进度」线性打开，粗度满了才允许抽到 `puff_size_max` |

「粗度进度」用的是原来那条现成的 `parameter`（`ramp_ticks` 8 tick / `ramp_length` 40 格那条曲线，
`TrailRenderer` 里决定带子宽度的同一个 0..1），不再新开一套时间轴 —— 所以「变粗」和「放开尺寸」永远同步。
实现只有一行：

```java
double band = settings.puffSizeMin
   + unit(...) * (settings.puffSizeMax - settings.puffSizeMin) * settings.puffSizeBandFactor(parameter);
```

`puffSizeBandFactor(progress) = 1 - band + band × progress`（`TrailSettings` 里，可单测）。

### 69.3 观感

- 紧贴发生器那一小段：全是 0.45 左右的小团子（`puff_size_jitter 0.35` 给 ±35% 的个体差），**不再有大团**；
- 被拉到后面、带子已经变到全宽的那一段：才开始出现 3.0 的大团；
- 因为 `puff_size_growth` 还在，最老的尾巴最大能到 `3.0 × 1.5 = 4.5`（和 0.21.4 一样，没变）。

### 69.4 验证

- `AeroScopeTest` 新增 4 条：配置里拉烟器的 `puff_size_band = 1.0`；带宽在进度 0/0.5/1 处分别是 0 / 0.5 / 1；
  没有这个键的 profile 出生就全带宽（= 老行为）。
- 仍然 **23 个用例全绿**，站位「只增不减 / 跨 tick 不动」的不变量不受影响。
- 编译 45 个源文件 / 102 条目 → `dist\trail_rework-0.21.5.jar`（字节/sha 见 HANDOFF）。
- 两份 live config 已补 `puff_size_band: 1.0`（备份 `.bak-0.21.5`）。

### 69.5 进游戏看这三处

1. **紧贴发生器那一小段**：烟团应该都很小、很碎（以前会偶尔蹦出大团）。
2. **往后 1~2 秒的烟带**：团子逐渐变大，大团只出现在后半段。
3. **尾巴**：和 0.21.4 一样，最大能到 4.5 格（`puff_size_growth` 的功劳）。

> 想整条都保持小团：把 `puff_size_max` 调回 1.5（甚至 1.0）即可；想反过来「一开始就肥」：
> `puff_size_band` 设 0（回到 0.21.4 的出生随机区间）。

## 七十、0.21.6 / 0.21.7：历史晚一 tick 入队 —— 尖端永远在历史**前面**（飞控的另一半）

### 70.1 反馈

> 「尾迹其实不是闪动，而是在飞行时，它绘制的方式是一段一段在气动尾迹发生处渲染出来……由于这样一段一段的
> 绘制，有时会突然落在后面，或者突然落在前面，这个段的长度每次也不同，飞得快就这段长一些，慢就短很多……
> 看看飞控学中有没有不这样一段段画尾迹，而是连续不断绘制出来的方法。」

低速时几乎看不出、越飞得快越明显、段长 = 这一 tick 的位移 —— 这三个特征正好把问题钉在「尖端那一段」上。

### 70.2 根因：飞控的做法我们只抄了一半

飞控那条尾迹（反编译 `AerodynamicTrailClientEffects` / `AerodynamicTrailMesh` / `ClientSubLevel`）是**两半配成一对**的：

```java
// 一半一：历史里放的是**上一 tick** 的发射点
void sample(...) { ...
   this.active.append(this.previous, this.previousLight);   // 注意：previous
   this.previous.set(position);                             // 这一 tick 的留到下一 tick
}

// 一半二：画出来的尖端是这个 tick 的**插值**位姿
public Pose3dc renderPose(float pt) {
   renderPose.set(this.lastPose());                          // 从上一 tick
   renderPose.position().lerp(this.logicalPose().position(), pt);   // 插到这一 tick
}
```

0.21.2 我们只抄了「一半二」（尖端 = `renderPose(partial)`），却把这一 tick 的发射点**当场**塞进历史。
于是：历史的新端永远在尖端**前面**，最多超前整整一 tick 的位移（340 m/s = 17 格）。
`renderHead` 又是「从最新采样画到尖端」—— 那一段其实是**倒着画**的，覆盖的是刚刚飞过、带子早就画过的地面：

- 段长 = 一整 tick 的位移 → **飞得快就长，飞得慢就短**（低速时短到看不出来，所以看着像连续的）；
- 每 tick 这段从 17 格缩到 0、再被下一 tick 补回去 → 尖端看起来**一会儿在后面、一会儿在前面**；
- 而且那一段和它下面那条正常段子重合 → 烟头附近总有一点双重、发脏。

### 70.3 改法：`TrailStore.SampleLag`（只有气动/拉烟走这条路）

`TrailApi.pushAttached` 现在传 `lag = true`，`TrailStore.push` 里多一个 `SampleLag`：

| 时机 | 行为 |
|---|---|
| 每 tick 采样 | 这一 tick 的发射点进**延迟队列**，队列里上一 tick 的点真正 `append`（时间戳也用上一 tick 的） |
| 一条带子的**第一次**采样 | 照样当场入历史（见 §70.8：不这么做，带子有一个 tick 是「没有历史」的，会被清理掉） |
| 停烟 / 脱开（`markStopped` / `detach`） | 队列里最后那个点**补上**，尾迹不会短一 tick |
| 队列超过 2 tick 没动静 | 当断流丢弃，避免复活时先补一段旧烟 |

其它生产者（导弹、热诱弹、火箭、粒子链）一律 `lag = false`，走的还是原来那条路，**逐字节不变**。
`/trailrework status` 里 `glued=` 旁边多了一个 `lag=`：正在拉烟时两个数应该相等。

### 70.4 第三件事：尖端那一段根本**是退化的**（所以才只看得见 puffs）

`renderHead` 原来两头都传 `live.widthFactor`。而气动 profile 的 `taper_length = 2`，`taper(0) = 0` ——
两头宽度因子都是 0，这一小段四边形是**退化的**（宽度 0，画了等于没画）。于是带子的前端一直停在上一个采样
（也就是「这一 tick 的发射点」，一 tick 一跳 17 格），真正铺到尖端的只有烟团。

现在拉烟/气动的这一小段从**最新采样自己的宽度因子**（`widthFactors[count-1]`，即 `taper(尖端还差几格)`）
渐变到尖端的点 —— 于是这一段是「每帧从 0 长到一 tick 位移」的可见段，带子前端也跟着连续往前长。
时间渐变（导弹 / 热诱弹）仍然两头都用尖端因子，一个像素都没变。

### 70.5 顺带修掉的第二个 20 Hz 抖动：「离发生器多少格」的零点

所有宽度 / 透明度 / 团子尺寸的渐变都是按 `behind = 零点的弧长 - 这个采样的弧长` 算的，而这个零点原来是
**最新采样的弧长**。气动尾迹上它比真正的尖端落后一整个 tick 的位移，而且每 tick 采样进来时这个零点会
**往回跳一格** —— 整条带子的宽度渐变跟着一抖，二十次每秒。

现在气动/拉烟用**尖端自己的弧长**（`Live.arc`，每帧连续增长）当零点：渐变沿烟柱真正连续变化，跨 tick 不跳。
其他 profile 仍然用老零点（`totalDistance`），所以它们的观感和 0.21.5 完全一致。

### 70.6 验证

- 新用例 `HeadLagTest`（第 24 个），7 条断言：
  - 第一次采样**照样入历史**（历史不能是空的，见 §70.8）；刚采过样的带子不会被 `TrailStore.tick` 清掉；
  - 第二次 push 放进去的是**上一 tick** 的点；
  - 尖端比最新采样超前**正好一 tick 的位移**（17 格）；
  - 尖端弧长跨 tick **不跳**（0 格）；停烟时补上最后一 tick 的点；
  - 对照：旧顺序里最新采样就摆在画出来的尖端前面一格位移（= 那个倒着画的段长）。
- **24 个用例 / 346 条断言全绿**，站位「只增不减 / 跨 tick 不动」、`AeroTipTest`、`EmitterGlueTest` 都不受影响。
- 编译 45 个源文件 / 103 条目 → `dist\trail_rework-0.21.7.jar`（271387 字节，
  sha256 `f178ca06…a5b1`），两份实例已换（记着删掉旧的 0.21.6 jar）。

### 70.7 进游戏看这三处

1. **全速平飞**：贴着发生器的烟头应该一直「长」出来，不再一段一段地补；烟不再跑到机身前面。
2. **减速到低速**：观感和高速一致（以前低速本来就像连续的，现在高速也一样了）。
3. **变粗那一段**：带子宽度 / 透明度不再每 tick 抖一下（原来那种 20 Hz 的脉动）。

> 如果烟头还是一段一段：先 `/trailrework status` 看 `glued=` 和 `lag=` 是不是相等（等于正在拉烟的发生器数）。
> 不相等就说明贴附或延迟有一环没生效 —— 那是有意静默退回的，会在这两个数上露出来。

### 70.8 0.21.7：这条延迟踩到的坑 —— 尾迹**整条消失**（已修）

0.21.6 装进游戏后尾迹完全不见了。原因就在「晚一 tick 入队」和回收逻辑的相互作用上：

```java
// TrailStore.tick
if (seen != null && trail.attached && !seen.contains(trail.key)) trail.attached = false;
trail.trim(now);
if (!trail.attached && trail.samples.isEmpty()) iterator.remove();   // ← 这里
```

`SEEN` 里只有**实体**的 key（导弹/火箭/热诱弹），气动尾迹的 key 是「物理体 UUID + 方块坐标」，**永远不在里面**，
所以每条气动带子每 tick 都会被置成 `attached = false`，能不能活下来全靠「`samples` 非空」。
0.21.5 之前第一次采样就入历史，所以第一个 tick 就有 1 个点，安全；0.21.6 把第一次采样也押后了 → 第一个 tick
` samples` 是空的 → **这一 tick 就被删掉**。下一 tick 重新建一条 → 又是空的 → 又删掉……于是这条尾迹
永远拿不到第二个采样，**一条都画不出来**。

修法两处：

1. 一条带子的**第一次采样照样当场入历史**；延迟从第二次开始（第二个点与它重合，`push` 里的去重直接跳过，
   所以实际的延迟仍然是一 tick，只是带子不会再处于「没有历史」的状态）。
2. `TrailStore.tick` 的清理也不再动「这一 tick 刚采过样」的带子（`now - lastSeen <= 1`）—— 防的是
   `tick()` 排在采样之前/之后的顺序差异。真没发生器的带子 `lastSeen` 会一路变老，两 tick 后照旧被收掉，不漏。

这也是为什么无头测试当时全绿却没抓到：那 24 个用例都不调 `TrailStore.tick`。现在 `HeadLagTest` 里加了
两条专门钉住它的断言（第一次采样入历史 + 刚采过样的带子不被清）。

## 七十一、0.21.8：圆锥变成**刚性形状** + 去掉向后偏移

### 71.1 反馈

> 「① 尖端向后方变粗所形成的圆锥是不是锥度会变化（表现为这个圆锥的高线越来越短，也就是这个圆锥会从底部向尖处
> 变粗形成后端的圆柱，锥度变低），我想要这个圆锥的形状一直不变，无论气动尾迹还是拉烟器模式都是这样，拉出来的
> 尖端圆锥要保持其所有形状，在停止拉烟时也是保持这个圆锥形状然后扩散消散；② 气动尾迹和拉烟尾迹的向后偏移不要了，
> 已经可以完美附在发生器上了。」

### 71.2 根因：圆锥是按**年龄**算的，不是按距离

`profiles.aero.ramp_ticks = 8`（0.20.4 加的）：一个采样点出生后 **8 tick** 长到满宽，与它离尖端多少格无关。
于是「圆锥的轴向长度」= 8 tick × 当前速度：

- 5 格/tick → 圆锥 40 格；
- 17 格/tick → 圆锥 136 格；
- **一减速、一停烟**，同样几格处的采样年龄早就超过 8 tick → 直接满宽 → 圆锥从底部一路塌到尖处，剩下一个圆柱。

这就是「锥度变低 / 圆锥变圆柱 / 高线越来越短」，也是「停烟时保不住形状」的真正原因（停烟后位置不动、年龄一直涨，
8 tick 内圆锥就没了）。拉烟器派生 profile 的形状键全部来自 `profiles.aero`，所以两种模式一起犯。

### 71.3 改法：`ramp_ticks` 8 → 0（按距离，形状刚性）

```java
// TrailRenderer（一直是这段代码，只是配置以前走上面那条分支）
u = settings.rampTicks > 0.0 ? Math.min(1.0, ages[index] / settings.rampTicks)   // 按年龄（0.20.4~0.21.7）
                             : Math.min(1.0, behind / ramp);                     // 按距离（0.21.8）
parameter = Math.pow(u, 0.8);
```

现在圆锥完全由「离画出来的尖端多少格」决定：

| 离尖端 | 半宽（`width_start 0.08` → `width_end 0.62`） |
|---|---|
| 0 格 | 0（`taper_length 2` 把它收成一个点） |
| 20 格 | 0.390 |
| ≥ 40 格 | 0.62（之后就是圆柱） |

- 与速度无关、与时间无关、与停不停无关 —— 一减速、一停烟，圆锥**原样冻住**；
- 停烟之后不再有新的采样，`behind` 全部固定，形状保持不变；接着 `life_fade_start`（拉烟器 0.3）之后
  `dissolve_spread` 才开始起作用 → **先保持形状，然后扩散消散**；
- `puff_size_band`、`puff_size_growth`、`puff_spread_growth` 用的都是同一个 `parameter`，所以烟团那一层也一起变刚性了。

**圆锥长度只有一个旋钮**：`profiles.aero.ramp_length`（现在是 40 格）。40 格内锥底到满宽，锥度 = `0.54 / 40`
（半宽差 ÷ 长度）。想要更长的圆锥就把它调大，比例自然跟着变。

### 71.4 ② 去掉向后偏移

| 键 | 旧 | 新 |
|---|---|---|
| `aerodynamic.trail_offset` | 4 格 | **0** |
| `aerodynamic.smoker.trail_offset_extra` | 1 格 | **0** |

0.21.2 起尖端是每帧 `renderPose(partialTick)` 现算、0.21.6/0.21.7 起历史也永远在尖端后面，这两个后退量本来就是
为「尖端补不上」准备的补丁，现在只会让烟从发生器后面一格开始。代码里 `trailOffset = 0` 时走的是 `attached = true`
那条分支（不再需要把航向转进体坐标系），所以这是纯配置改动，一行 Java 都没动。

### 71.5 验证

- `AeroScopeTest`：`trail_offset 0`、`trail_offset_extra 0`、`ramp_ticks 0`（按距离）、`smoker keeps the distance ramp`、
  「发射点就在发生器上」；锥形包络改成按距离走，并新增 4 条：
  - **同样 20 格处，17 格/tick 和 2 格/tick 的形状完全一样**（差 0）；
  - **停烟（年龄一直涨、位置不动）形状也不变**（差 0）；
  - 对照组：按年龄的老公式在 2 格/tick 下 20 格处已经顶到满宽 1.0，17 格/tick 才 0.147（差 0.853）—— 正是被修掉的行为。
- **24 个用例 / 352 条断言全绿**。
- 编译 45 个源文件 / 103 条目 → `dist\trail_rework-0.21.8.jar`（271603 字节，sha256 `4cda3f3d…0aec`）。
- 两份实例的 live config 已改这三个数（备份 `.bak-0.21.8`）。

### 71.6 进游戏看这三处

1. **高速平飞**：圆锥应该是一个固定的锥（40 格内到满宽），不随速度变长变短。
2. **减速 / 悬停**：圆锥**不会**塌成圆柱，还是那个锥。
3. **松油门停烟**：烟柱保持原来的锥形，然后慢慢扩散、变淡、消失。

> 圆锥总共只有 40 格 —— 这是 0.20.4 之前的老长度（8 tick × 5 格）。觉得短就把 `profiles.aero.ramp_length`
> 调大（比如 60 / 80），锥度按比例变缓，其它都不用动。

## 七十二、0.21.9：发生器 GUI 的「alpha %」真正接管我们的烟浓度

### 72.1 反馈

> 「飞控学的气动尾迹发生器是可以设定烟迹透明度的，但是在我们的尾迹上不生效，让它对我们的烟迹起作用，
> 我们现在的烟浓度设定为透明度 30%」

### 72.2 为什么「不生效」：参考值定在 118，46% 以上全被钳住

飞控那个方块存的是 **0..255**，界面按 **0..100%** 显示（反编译 `AerodynamicTrailCreatorScreen`：
`new NumericRow(106, "alpha", "%", 0.39215686274509803, Setting.OPACITY, ...)`，`0.3921… = 100/255`；
`Setting.OPACITY(5, 0, 255)`，默认 `118` = 界面上的 46%）。

我们 0.20.1 起用的映射是 `alphaScale = min(1, alpha / reference_alpha)`，而 `reference_alpha` 是 **118**：

| 滑条 | 存储 | 旧系数 | 结果 |
|---|---|---|---|
| 0% | 0 | 0 | 没有烟 |
| 30% | 76 | 0.64 | 只淡了三分之一，而且**这就是以前一直看到的浓度** |
| 46%（默认） | 118 | 1.00 | 满浓度 |
| 46%~100% | 118..255 | 1.00 | **完全一样 —— 滑条这一段是死的** |

所以「拉到 30% 没变化」其实是两头都不对：30% 本来就给出 0.64×（接近满），而再往上拉又被 1.0 钳死。

### 72.3 改法：`reference_alpha` 118 → **255**，滑条 1:1 线性

```java
// AerodynamicTrailFxMixin（公式没动，只是参考值换成满量程）
double alphaScale = Math.min(1.0, (double) alpha / aero.referenceAlpha);   // 255
```

`TrailSettings.alpha()` 本来就是 `alphaMax × shape × scale`（scale 线性进乘法），所以现在：

| 滑条 | 系数 | 实际 alpha（`profiles.aero.alpha_max 120`） |
|---|---|---|
| 0% | 0.00 | 0（整条尾迹不画：alpha ≤ 4 的段与 alpha ≤ 3 的团子本来就会被跳过） |
| 30% | 0.30 | 36 |
| 50% | 0.50 | 60 |
| 100% | 1.00 | 120（= 0.20.1 以来那条「满浓度」） |

整条滑条单调、线性、每一格都动。拉烟器还要在 alpha 上再乘 `ribbon_alpha 0.5`（主烟线）与 `puff_alpha 0.75`（团子），
这两条是 profile 自己的设计值，不受滑条影响。

### 72.4 诊断：`/trailrework status` 多一个 `alpha=`

`trails=` 那行现在末尾是 `alpha=0.30 (block GUI alpha / 255; the slider must move this)`：
**拖动方块 GUI 的 alpha 滑条，这个数必须跟着变**。它一直不变就说明取到的还是旧值（方块没同步 / 用错了 profile）。

### 72.5 验证

- `AeroScopeTest`：`reference_alpha = 255`；滑条 100% → 1.0×、50% → 0.50×、30% → 0.298×、0% → 0；
  另外加一条「0%→100% 每一格都不回头」的单调性断言（这就是「滑条生效」的可测形式）。
- **24 个用例 / 355 条断言全绿**。
- 编译 45 个源文件 / 103 条目 → `dist\trail_rework-0.21.9.jar`（272031 字节，sha256 `0027d863…6693`）。
- 两份实例的 live config `reference_alpha` 已改 255（备份 `.bak-0.21.9`）。

### 72.6 进游戏看这三处

1. **把方块 GUI 的 alpha 滑条从 30% 慢慢拉到 100%**：烟应该一路变浓（以前 46% 以上完全没反应）。
2. **拉到 0%**：整条尾迹（条带 + 团子）应该干净消失；回到 30% 再出现。
3. **`/trailrework status` 的 `alpha=`**：拖滑条时这个数跟着动。

> 30% 现在是**真·三成**（以前 30% 已经给出 0.64×）。如果觉得太淡：滑条拉到 60~80%，
> 或者把 `profiles.aero.alpha_max`（120）/ 拉烟器的 `puff_alpha`（0.75）调高。这两处都是「100% 时有多浓」。

## 七十三、0.21.10：拉烟器的烟往前挪 1 格（偏移允许为负）

### 73.1 反馈

> 「将拉烟器模式的尾迹向前移 1 格」

0.21.8 把两个后退量都清零之后，拉烟器的烟正好从发生器那个点开始；按方块面算（发射点是从方块中心沿 `FACING`
内缩 0.46875 格），再加上团子出生那 2 格淡入，看上去像从方块后面一点冒出来。所以这次是把**拉烟器**的发射点
沿航向**往前**挪 1 格（普通气动尾迹仍然是 0 格）。

### 73.2 改法：offset 允许负数（往前）

原来三处都把 offset 钳成「只能往后」：

| 位置 | 旧 | 新 |
|---|---|---|
| `TrailConfig` 读 `trail_offset` | `max(0, min(32, x))` | `max(-32, min(32, x))` |
| `TrailConfig` 读 `trail_offset_extra` | `max(0, min(16, x))` | `max(-16, min(16, x))` |
| `Trail.attachHead` | `headLocalOffset = max(0, offset)` | `max(-32, min(32, offset))` |
| `AerodynamicTrailFxMixin` 分支 | `if (trailOffset > 0)` | `if (trailOffset != 0)`（负值也要把航向转进体坐标系） |
| `TrailRenderer.gluedHead` | `if (offset > 0)` | `if (offset != 0)` |

式子本身不用改：`tip = 发生器点 − 世界方向 × offset`，offset 为负就是往前。尖端仍然每帧贴在同一处（采样点也一起
前移同样的量），所以 0.21.6 的「历史永远在尖端后面」不受影响。

### 73.3 配置

| 键 | 值 | 含义 |
|---|---|---|
| `aerodynamic.trail_offset` | `0` | 普通气动尾迹：就在发生器上 |
| `aerodynamic.smoker.trail_offset_extra` | **`-1.0`** | 拉烟器：在发生器前面 1 格 |

正数 = 往后，负数 = 往前，两个键都是这个约定（`trail_offset` 的范围 ±32 格，`trail_offset_extra` ±16 格）。

### 73.4 验证

- `AeroScopeTest`：`smoker trail_offset_extra = -1.0`；普通气动的 `trail_offset` 仍是 0、发射点仍在发生器上。
- `EmitterGlueTest` 新增 3 条：17 格/tick 下 offset −1 让尖端正好在 z = 1（半 tick 后仍是「位姿 + 1」）；
  转 90° 的体上局部 (0,0,1) → 世界 (1,0,0)，再往前 1 格 → x = 2（负偏移同样绕体转）。
- **24 个用例 / 358 条断言全绿**。编译 45 个源文件 / 103 条目 → `dist\trail_rework-0.21.10.jar`
  （272193 字节，sha256 `0ee6f9e5…27cf`）。两份实例的 live config 已改（备份 `.bak-0.21.10`）。

### 73.5 进游戏看这三处

1. **拉烟器**：烟应该从发生器**前面**一格开始冒（比 0.21.9 靠前 1 格）。
2. **普通气动尾迹**：不变，还是正好长在发生器上。
3. **转向时**：往前那 1 格应该跟着机体转（不会绕着发生器画圈）。

> 想再往前/往后：改 `aerodynamic.smoker.trail_offset_extra`（−2 = 前 2 格，+2 = 后 2 格）。

## 七十四、0.21.11：尖端加深 + 小型团状烟（拉烟器）+ 尖端到后方的浓淡渐变

### 74.1 反馈

> 「现在尖端处太淡了，给尖端处加深颜色（气动尾迹模式和拉烟器模式都要），加多小型团状烟（不要太多影响性能，
> 作用于拉烟器模式），尖端到后方的颜色深浅渐变要做好」

### 74.2 尖端为什么淡：`head_alpha_fraction` 只有 0.12

长度渐变（`gradient_mode: length`）的 alpha 是

```java
// TrailSettings.alpha()
shape = headAlphaFraction + (1 - headAlphaFraction) * shape(t);   // t=0 在尖端
alpha = alphaMax * shape * alphaScale;
```

`head_alpha_fraction` 就是「尖端还剩多少 alpha」（防止尖端完全透明，看起来像断在发生器后面）。它原来是 **0.12**：
`alpha_max 120 × 0.12 = 14`（满量程 255 的 5%），再乘 `puff_alpha 0.75` 和团子的 0.55~1.0 抖动，尖端那几颗团子只有
4~8 —— 基本看不见。拉烟器还要再叠 `ribbon_alpha 0.5`。

### 74.3 改法一：`head_alpha_fraction` 气动 0.45 / 拉烟器 0.58

| 档位 | 旧 | 新 |
|---|---|---|
| `profiles.aero.head_alpha_fraction` | 0.12 | **0.45** |
| `aerodynamic.smoker.head_alpha_fraction` | （继承 0.12） | **0.58** |

尖端 alpha（`alpha_max 120`，滑条 100%）：

| 离尖端 | 旧（0.12） | 新气动（0.45） | 新拉烟器（0.58） |
|---|---|---|---|
| 0 格 | 14 | **54** | **70** |
| 2 格 | 15 | 60 | 75 |
| 10 格 | 22 | 76 | 86 |
| 20 格 | 34 | 92 | 100 |
| ≥ 40 格 | 120 | 120 | 120 |

拉烟器给 0.58 是因为它的主烟线还要乘 `ribbon_alpha 0.5`，团子才是主角。

### 74.4 改法二：拉烟器新增小型团状烟（只在近场）

两个新键（默认 0 = 老行为逐字节不变，只有拉烟器开）：

| 键 | 拉烟器 | 含义 |
|---|---|---|
| `puff_small_chance` | **0.7** | 每个站位有多大概率再冒一颗**小球** |
| `puff_small_size` | **0.5** | 小球的基准尺寸（再乘 0.8~1.2 抖动 × clump × 消散扩散） |

大团子负责体积、小球负责颗粒感。性能是按「**只在近场加**」算的：

- 只有 `stride == 1`（也就是 `puff_lod_start` = 192 格以内）才加；
- 近场站位最多 `192 / puff_step 0.65 = 296` 个，乘 0.7 ≈ **207 颗**小球 ≈ 1 万顶点；
- 远场（长烟柱的绝大部分站位）**一个顶点都不多** —— 这正是原来最花钱的地方。

同时把 `puff_fade_blocks` 2.0 → **1.2**：出生淡入按「离尖端多少格」算，2 格太宽，尖端那一段等于被抹掉了；
1.2 格仍然能防止团子「凭空跳出」，但烟几乎贴着尖端就是实的。

### 74.5 尖端到后方的浓淡渐变

现在整条烟柱的 alpha 只由这一段决定（`t` = 离尖端 0..1 的粗度进度，`ramp_length 40` 格）：

```
alpha(格) = alpha_max × (hAF + (1 − hAF) × (格 / 40)^0.8)
```

- 单调递增：0 格 54 → 20 格 92 → 40 格 120，之后持平（再往后只有 `life_fade_start` 之后的消散变淡）；
- 没有任何回头的台阶（`AeroScopeTest` 里逐格检查 0..60 格）；
- 团子的尺寸带宽（`puff_size_band`）用的是同一个 `t`，所以「越往后越大越浓」是同一条曲线，不会出现浓度和尺寸打架。

### 74.6 验证

- `AeroScopeTest` 新增 9 条：气动 `head_alpha_fraction 0.45`；尖端 alpha = 54 / 拉烟器 = 70；0..60 格逐格单调；
  `puff_small_chance 0.7` / `puff_small_size 0.5`；小球数被近场卡在 207.2；小球远小于大团子上限；别的 profile 不加小球；
  `puff_fade_blocks 1.2`。**24 个用例 / 365 条断言全绿**。
- 编译 45 个源文件 / 103 条目 → `dist\trail_rework-0.21.11.jar`（272890 字节，sha256 `951cd056…b36e`）。
- 两份实例的 live config 已改（备份 `.bak-0.21.11`）。

### 74.7 进游戏看这三处

1. **尖端**：气动尾迹的尖头应该明显更实（不再是淡淡一条）；拉烟器的烟头也应该贴着发生器就是浓的。
2. **拉烟器的烟堆**：应该有明显的「小颗粒」细节（大团子里夹着小球），而不是一片大棉花。
3. **从尖端往后**：应该一路变浓、越往后越厚，没有忽浓忽淡的断层。

> 尖端还想更浓：`profiles.aero.head_alpha_fraction` / `aerodynamic.smoker.head_alpha_fraction`（1.0 = 尖端和尾巴一样浓，
> 会失去锥形感）。小球想更多/更少：`puff_small_chance`（0 = 关，1 = 每个近场站位都加）。

## 七十五、0.21.12：旧配置文件里没有 `aerodynamic.smoker` → 界面显示「停用」（已修）

### 75.1 反馈

> 「我朋友装上 mod 之后，打开界面看到拉烟器模式是停用的怎么回事」

### 75.2 根因：他的 `config\trail_rework.json` 是旧版本写的

配置文件的规则是「**只在不存在时生成一次**」：

```java
// TrailConfig.init()
path = FMLPaths.CONFIGDIR.get().resolve("trail_rework.json");
if (!Files.exists(path)) { 写一份默认配置 }      // 已存在就只读，不合并、不写回
```

`aerodynamic.smoker` 这一块是 0.20.2 才加的。如果那份文件是更早的版本（或者被别人拷来的）生成的，它里面**没有这一块**：

| 环节 | 结果 |
|---|---|
| `apply()` 里 `if (aeroJson.has("smoker"))` | 不成立 → `smoker.configured` 一直是 `false` |
| `buildSmokerProfile()` | 直接 return → `smokerProfile = null` |
| `aeroSmokerFeature()` | `smokerProfile != null` → **false** |
| `AeroSmoker.stateLabel()` | `!aeroSmokerFeature()` → 显示 **「停用」** |

所以那不是「关」（「关」是 `TrailConfig.aeroSmoker(key)` 的按台开关），而是**整个功能不存在**。

### 75.3 改法：缺块时用 jar 里默认配置的那一块顶上

```java
// TrailConfig.smokerBlock(aeroJson)：用户配置里没有 smoker 对象时，读 jar 里的 /trail_rework.default.json
// 的 aerodynamic.smoker（只读一次、缓存），让功能可用、数值就是出货默认值。
JsonObject smokerJson = smokerBlock(aeroJson);
if (smokerJson != null) { ...照旧读取... }
```

- **只顶「缺块」这一种情况**：用户自己写了 `"enabled": false` 仍然尊重（照旧停用）；
- 顶上时日志打一条（只打一次）：`… has no aerodynamic.smoker block (it was written by an older version), so the
  shipped one is used … Delete that file to get the whole current default config.`
- 不需要改任何配置文件；用户那份文件保持原样也能用。

### 75.4 但要提醒朋友：那份文件里的**其它**键还是旧值

缺键时程序用的是**代码里的默认值**，不是出货配置里的值。所以旧配置里可能缺：

| 缺的键 | 会退化成 | 观感差异 |
|---|---|---|
| `aerodynamic.reference_alpha` | 代码默认 118（0.21.9 起出货是 255） | 滑条 30% 只给 0.64×，还是「滑条不灵」 |
| `profiles.aero.ramp_ticks` | 代码默认 0 ✓ 恰好一致 | 无 |
| `aerodynamic.smoker.puff_small_chance` | 顶上的是出货块 → 0.7 ✓ | 无（因为整块是顶的） |
| `profiles.aero.head_alpha_fraction` | 代码默认值（不是 0.45） | 尖端偏淡 |

**最省事的做法：把 `config\trail_rework.json` 删掉（或改名），重启游戏** —— 程序会按当前版本重新生成一份完整默认配置。
（自己调过的数值记得先备份，改完再抄回去。）

### 75.5 验证

- `AeroScopeTest` 新增 4 条：把默认配置里的 `smoker` 块**删掉**再问 `TrailConfig.smokerBlock()`，仍然拿到一块、
  而且是开的、`puff_step` 还是出厂的 0.65；用户自己写了 `enabled: false` 的那份**不会**被顶掉。
- **24 个用例 / 369 条断言全绿**。编译 45 个源文件 / 103 条目 → `dist\trail_rework-0.21.12.jar`
  （273691 字节，sha256 `9a8c8d96…a50b`）。

### 75.6 让朋友这样确认

1. 换 0.21.12 的 jar，**重启游戏**，再看那个界面：应该显示「关」（而不是「停用」）。
2. 点一下那一行变成「开」，拉一段烟看看（新放的发生器默认是关的，这是故意的）。
3. 想要和我们一样的观感：删掉他的 `config\trail_rework.json` 再重启（会重新生成完整默认配置）。
