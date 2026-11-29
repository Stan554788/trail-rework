# trail_rework 无头回归测试

对着编好的 jar 跑，不需要启动游戏、不需要显卡。驱动程序是同目录上一级的 `run-tests.ps1`：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File ..\run-tests.ps1 `
    -Jdk  "D:\java21\jdk-21.0.3" `
    -Libs "F:\航空学\.minecraft\libraries" `
    -Jar  "..\..\dist\trail_rework-0.6.0.jar"
```

退出码 0 = 全绿；`run-tests.ps1` 末尾还会打印一张「不变量漂移」清单（数值偏离预期、
不算失败，但值得看一眼）。

## 用例一览（0.17.0，19 个）

| 用例 | 守住的东西 |
|---|---|
| `TrailMathTest` | 条带几何：截面顶点、宽度、alpha 曲线 |
| `ScopeTest` | 只改面包的 101 个弹种，没有外来的 driver 实体/粒子源 |
| `ChainMergeTest` | 0.3.x 的 per-tick 折叠（默认 SKIP，用 `-Dtrailrework.folding=true` 打开） |
| `HeadGlueTest` | 尖端贴住发射器，不超前一整个 tick |
| `RampTest` | 渐显单调，不会掉头变细 |
| `RibbonFlashTest` | 中段宽度不闪 |
| `RibbonCycleTest` | 尾迹循环（消融→重生成）不闪 |
| `BlastScopeTest` | 爆炸粒子判定（远距离单粒子爆炸也算） |
| `AeroTipTest` | 气动尾迹尖端不超前 |
| `LengthGradientTest` | 气动尾迹的长度渐变、尾部消融、宽度稳定 |
| `OneRibbonTest` | 一个喷口只画一条（隐藏不删除），齐射各留一条 |
| `VirtualDedupeTest` | 同 tick 只留一个站点，且只在同一发弹内部去重 |
| `VirtualMarkTest` | 火控虚拟排气压掉自己那份粒子，标记带一级 ID |
| `AeroScopeTest` | **气动尾迹回归基线**：enabled / 粗细 0.08→0.62 / alpha 120 / 寿命 200 / 视距 8192 |
| `MonotoneFadeTest` | 导弹尾迹浓淡单调，尾巴不会又亮回来 |
| `EmitterTrackerTest` | 铸造一级 ID：同一股流稳定、并排两股分开、迎头分开、过期不复用 |
| `MissileLinkTest` | **0.6.0 的连接规则**：一级 ID 号段/隔离、二级 ID 只接相邻段、段内排序、同 tick 去重按弹体 |
| `SonicBoomTest` | 音爆云全链路：阈值/窗口、锥体几何、簇与蓝图参数、形状种子与残块、远距外推（输出最长，163 条不变量） |
| `CountermeasureTest` | **0.17.0 的干扰弹身份**：`0x8000` 号段隔离、捕获只消费一次、跨 tick 拒绝、同一次投放各拿各的 id、导弹标记↔干扰弹捕获不互相污染、无捕获即无身份 |

## 注意

0.6.0 这一轮整理交接包时误删了本目录（`Remove-Item` 删完才发现它就是唯一副本）。除了下面四个由本次改动
新写/重写的用例之外，其余 13 个 `.java` 是**从上一轮编译好的 `.class` 反编译回来**的（Vineflower），
逻辑与断言完整、编译运行全绿，但原来的 Javadoc 注释和变量名丢了（反编译后是 `var0`/`var1` 这类名字）。
新写/重写的四个是：`MissileLinkTest`、`EmitterTrackerTest`、`VirtualMarkTest`、`VirtualDedupeTest`。

反编译带回的两处小毛病已在源头修掉（`LengthGradientTest` 的 `List<Path>`、`RibbonFlashTest` 的
`List<double[]>` 泛型丢失），另外 `run-tests.ps1` 里有两条「不变量」是按反编译前那份源码的输出格式写的，
已按现在的实际输出重新锚定（`RibbonFlashTest` 的“中段宽度”、`LengthGradientTest` 的“300-315m 尾宽”
—— 后者在重建后的用例里那个距离区间已经没有采样点，改成守“尾部 0-15m 仍有宽度”）。
这些都不影响任何用例的通过/失败判定，只影响漂移提示。
