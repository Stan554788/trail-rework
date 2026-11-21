# Trail Rework

> **NeoForge 1.21.1 附属模组**：把导弹 / 火箭 / 热诱弹 / 气动舵面 / 音爆的烟雾尾迹，从「一堆粒子」换成**柔化条带 + 体积锥**，
> 并且做到**零第三方 jar 修改**（只用 mixin 与事件）。双端（单人 / 局域网 / 专用服务器）都支持。

*English summary: a NeoForge 1.21.1 client+server add-on that replaces the particle based smoke trails of
missiles, rockets, flares, aerodynamic control surfaces and sonic booms with alpha-graded ribbons and a
volumetric cone. Mixin only — no third-party mod jar is modified or bundled. MIT licensed.*

当前版本 **0.14.0**（`dist/trail_rework-0.14.0.jar`）。

---

## 1. 它做了什么

| 对象 | 原来的样子 | 现在 |
|---|---|---|
| 导弹 / 火箭尾迹 | 一串烟雾粒子 | 面向摄像机的柔化**条带**：头部细、40 格处最粗最深、之后按长度渐变消散，超视距仍可见 |
| 热诱弹 | 原版粒子 + 闪光 | 一条归属稳定的条带 + 自绘橙色四芒星 |
| 气动舵面尾迹 | 飞控计算机的粒子 | 同一条带系统（长度改时间制，颜色/粗细跟方块 GUI） |
| 音爆云 | 飞控计算机的 3000+ 粒子锥 | 自绘 **22 层同心锥壳**（14 体积 + 8 羽化）的体积云，3~5 秒一次性存在，20 Hz 闪烁残块合成 |
| 爆炸 | 各自模组的粒子 | 反射调用 Create Big Cannons 的炮口爆炸烟云，按真实爆炸半径缩放 |
| 参数 | 全局写死 | 每个**物理体簇**单独调（游戏内的「音爆效果调整器」物品），并可随 sable-photomancy 蓝图保存 / 放置 |

另有 `/trailrework status`、`/trailrework trails`、`/trailrework sonic`、`/trailrework blast <power>` 等自检命令，
以及一套**无需启动游戏**的无头回归测试（`tests/` + `run-tests.ps1`）。

设计取舍、每一轮的改动原因与实测数字都写在 [`docs/README-trail-rework.md`](docs/README-trail-rework.md)（很长的改动日志），
架构与「改之前必须看」的约束写在 [`docs/TRAIL_REWORK_HANDOFF.md`](docs/TRAIL_REWORK_HANDOFF.md)。

## 2. 环境要求

- Minecraft **1.21.1** + **NeoForge 21.1.228+**
- **JDK 21**（编译用；游戏用自带的 JRE 即可）
- 运行时可选依赖（没有也能跑，只是没有对应的物理体/特效）：
  - **Sable**（物理体是音爆云的载体）
  - **Create: Flight Control**（音效与气动尾迹的挂点）
  - **sable-photomancy**（蓝图里保存音爆参数）
  - Create Big Cannons（爆炸烟云的外观）

## 3. 安装

1. 下载 `dist/trail_rework-0.14.0.jar`（或自己构建，见下一节）；
2. 丢进 `mods/`；
3. **服务端也要装同一个 jar**（音爆云是服务端判定 + 下发，客户端单装只能看到自己的）。

## 4. 构建

```powershell
# -Libs 必填：Minecraft 启动器的 libraries 目录（PCL/HMCL/官方启动器都能找到）
powershell -NoProfile -ExecutionPolicy Bypass -File .\build-trail.ps1 `
  -Jdk  "$env:JAVA_HOME" `
  -Libs "C:\Users\<you>\AppData\Roaming\.minecraft\libraries" `
  -Version 0.14.0
# -> dist\trail_rework-0.14.0.jar
```

也可以先设环境变量 `MC_LIBS`，然后 `.\build-trail.ps1` 即可。脚本做三件事：`javac` 编译 38 个源文件 →
把 `.class` 和 `resources/` 打进 jar → 打印条目数与字节数。

## 5. 无头测试（不用开游戏）

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\run-tests.ps1 `
  -Libs "C:\Users\<you>\AppData\Roaming\.minecraft\libraries"
```

19 个用例（速度窗口 / 条带几何 / 长度渐变 / 单条带去重 / 音爆锥 / 世界位姿外推 …），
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
| `/trailrework trails` | 列出每条带的距离/剔除情况（`cam=` / `cull=` / `beyond256=`） |
| `/trailrework sonic` | 在最近的物理体上手动放一次音爆 |
| `/trailrework blast <power>` | 在面前生成一次替换后的爆炸，看大小 |

## 8. 兼容性与已知限制

- **不修改、不打包任何第三方 jar**：全部通过 mixin / 事件 / 反射调用（`@Pseudo`、`require = 0`）；
- 与 OptiFine/Iris 共存：尾迹用自己的 core shader，避免被重定向到 `gbuffers_basic`；
- 已知限制：别人的飞机如果连物理体都没有同步过来，音爆云只能靠服务端下发的**世界位姿**画（0.14.0 起），
  因此形状/尺寸是服务端算的那一份，不会跟着客户端插值位姿走；
- 性能：音爆云是逐顶点几何（22 层 × 圈数 × 段数），`volume_shells` / `feather_layers` 是唯一的两个性能旋钮。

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

## 10. 许可证与第三方声明

本项目以 **MIT** 发布（见 [LICENSE](LICENSE)）。

它**不包含**任何第三方模组的代码或资源；尾迹与音爆云的外观是参照 Create: Flight Control、
TaoV Weapons、Create Big Cannons 等模组的**观感**重新实现的。这些模组的名称与商标归各自作者所有，
本项目与它们没有隶属关系。
