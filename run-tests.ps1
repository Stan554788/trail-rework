# ============================================================================
#  trail_rework  无头回归测试
#  直接对着编好的 jar 跑（不需要启动游戏），验证条带几何 / 长度渐变 / 尖端贴头 /
#  宽度不闪烁 / 尾迹消融 这几条改动的关键不变量。
#
#  用法：
#      powershell -NoProfile -ExecutionPolicy Bypass -File .\run-tests.ps1
#      powershell ... -File .\run-tests.ps1 -Jdk "C:\Java\jdk-21" -Libs "D:\mc\.minecraft\libraries"
#      powershell ... -File .\run-tests.ps1 -Jar ".\dist\trail_rework-0.2.2.jar"
#
#  退出码：0 = 全部跑通；1 = 有测试崩溃/编译失败。
# ============================================================================
param(
    [string]$Jdk = '',
    # libraries 目录：用 -Libs 或环境变量 MC_LIBS 指定（没有默认值）
    [string]$Libs = $env:MC_LIBS,
    # 被测 jar；留空则自动取 dist\ 下最新的 trail_rework-*.jar
    [string]$Jar = '',
    # 默认配置文件；留空则自动取 dist\trail_rework.default.json
    [string]$Config = '',
    # 跳过哪些用例（按类名 / 文件名子串匹配），对着旧基线跑时用：
    #   -Skip ParticlePolicyTest,RibbonSmoothTest,SingleTrailTest,ChainStreamMergeTest
    [string[]]$Skip = @()
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot

# -Skip 匹配：类名或文件名里含任一关键字就跳过这个用例
function Test-SkippedName {
    param([string]$Name)
    foreach ($entry in $Skip) {
        foreach ($part in ($entry -split ",")) {
            $part = $part.Trim()
            if ($part -and ($Name -like "*$part*")) { return $true }
        }
    }
    return $false
}

# ---- 定位 JDK -------------------------------------------------------------
# 顺序：$Jdk 参数 → %JAVA_HOME% → PATH 上的 java/javac → 报错
if (-not $Jdk -and $env:JAVA_HOME) {
    if (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe')) { $Jdk = $env:JAVA_HOME }
}
if (-not $Jdk) {
    $found = Get-Command java.exe -ErrorAction SilentlyContinue
    if ($found) { $Jdk = Split-Path (Split-Path $found.Source -Parent) -Parent }
}
if (-not $Jdk -or -not (Test-Path (Join-Path $Jdk 'bin\java.exe'))) {
    throw "找不到 java.exe，请用 -Jdk 指定 JDK 21 根目录。当前值：'$Jdk'"
}
$java  = Join-Path $Jdk 'bin\java.exe'
$javac = Join-Path $Jdk 'bin\javac.exe'

# ---- 定位依赖 -------------------------------------------------------------
if (-not (Test-Path $Libs)) {
    throw "找不到 libraries 目录：$Libs。请用 -Libs 指定 Minecraft 启动器的 libraries 目录。"
}
$jars = Get-ChildItem $Libs -Recurse -File -Filter *.jar |
        Where-Object { $_.FullName -notmatch 'natives-windows|sources|javadoc' }

if (-not $Jar) {
    $Jar = (Get-ChildItem (Join-Path $root 'dist') -Filter 'trail_rework-*.jar' -File |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1).FullName
}
if (-not $Jar -or -not (Test-Path $Jar)) {
    throw "找不到被测 jar。请先运行 build-trail.ps1，或用 -Jar 指定。当前值：'$Jar'"
}
$Jar = (Resolve-Path $Jar).Path

if (-not $Config) { $Config = Join-Path $root 'dist\trail_rework.default.json' }
if (-not (Test-Path $Config)) {
    throw "找不到默认配置 $Config（LengthGradientTest 需要它读 aero profile）"
}
$Config = (Resolve-Path $Config).Path

$cp = (($jars.FullName) + $Jar) -join ';'
Write-Host "JDK    : $Jdk"
Write-Host "jar    : $Jar"
Write-Host "config : $Config"
Write-Host "libs   : $($jars.Count) jars"

# ---- 编译测试 -------------------------------------------------------------
$srcDir = Join-Path $root 'tests'
$outDir = Join-Path $root 'build\handoff-tests'
if (Test-Path $outDir) { Remove-Item $outDir -Recurse -Force }
New-Item -ItemType Directory -Force $outDir | Out-Null

$srcs = @(Get-ChildItem $srcDir -File -Filter *.java | ForEach-Object { $_.FullName })
if ($Skip.Count -gt 0) {
    $srcs = @($srcs | Where-Object { -not (Test-SkippedName $_) })
}
if ($srcs.Count -eq 0) { throw "tests\ 目录下没有 .java" }

& $javac -proc:none -nowarn -encoding UTF-8 -cp $cp -d $outDir $srcs
if ($LASTEXITCODE -ne 0) { throw "测试代码编译失败（exit $LASTEXITCODE）" }
Write-Host "已编译 $($srcs.Count) 个测试源文件`n"

# ---- 运行 ----------------------------------------------------------------
# 类名 -> 期望的关键不变量（只用来看有没有漂移，不改变退出码）
$cases = @(
    @{ cls = 'TrailMathTest';                        invariants = @() },
    @{ cls = 'com.trailrework.ScopeTest'; invariants = @() },
    @{ cls = 'com.trailrework.ChainMergeTest'; invariants = @() },
    @{ cls = 'com.trailrework.HeadGlueTest';         invariants = @(@{ name = '尖端 z 与预期 1.5 的偏差'; pattern = 'tip z \(expected 1\.5\) = ([\d\.]+)'; min = 1.40; max = 1.55 }) },
    @{ cls = 'com.trailrework.RampTest';             invariants = @(@{ name = '渐显后单 tick 最大回落'; pattern = 'largest single tick DIP after ramp = ([\d\.]+)'; min = 0.0; max = 0.002 }) },
    @{ cls = 'com.trailrework.RibbonFlashTest';      invariants = @(@{ name = '基线中段宽度下限'; pattern = 'R1 pushes every tick \(baseline\)\s+([\d\.]+) \.\.'; min = 0.05; max = 0.15 }) },
    @{ cls = 'com.trailrework.RibbonCycleTest';      invariants = @() },
    @{ cls = 'com.trailrework.BlastScopeTest';       invariants = @() },
    @{ cls = 'com.trailrework.AeroTipTest';          invariants = @(@{ name = 'A 稳速 3.0 b/t 尖端超前'; pattern = '^A .*new=\s+([\d\.]+) b'; min = 0.0; max = 0.10 }) },
    @{ cls = 'com.trailrework.LengthGradientTest';   invariants = @(
                                                          @{ name = '2 格处的尖头宽度'; pattern = '2\.00:([\d\.]+)/'; min = 0.05; max = 0.12 },
                                                          @{ name = '4 格后移量'; pattern = 'distance head\.\.emitter = ([\d\.]+) \.\.'; min = 3.9; max = 4.1 },
                                                          @{ name = '5 格处宽度单 tick 变化'; pattern = 'changes at most ([\d\.]+) per tick'; min = 0.0; max = 0.0005 }) }
)

# 0.4.0: one ribbon per exhaust (key_profiles / virtual dedupe)
$cases += @(
    @{ cls = 'com.trailrework.OneRibbonTest'; invariants = @(
        @{ name = 'one missile, two exhausts hides one'; pattern = 'two exhausts\s+hidden=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = 'a salvo keeps both ribbons'; pattern = 'blocks apart\s+hidden=([\d\.]+)'; min = 0.0; max = 0.0 }
    ) },
    @{ cls = 'com.trailrework.VirtualDedupeTest'; invariants = @() }
)
$cases += @(
    @{ cls = 'com.trailrework.VirtualMarkTest'; invariants = @() }
)
$cases += @(
    @{ cls = 'com.trailrework.AeroScopeTest'; invariants = @(
        @{ name = '气动尾迹回归：开启'; pattern = 'aerodynamic\.enabled\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '气动尾迹回归：粗细 0.4 -> 2x'; pattern = 'thickness 0\.4 -> width 2\.0x\s+expected=2\.0 actual=([\d\.]+)'; min = 2.0; max = 2.0 }
    ) }
)
$cases += @(
    @{ cls = 'com.trailrework.MonotoneFadeTest'; invariants = @(
        @{ name = '浓淡单调：尾巴不会变亮'; pattern = 'no rise left in the tail\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 }
    ) }
)
$cases += @(
    @{ cls = 'com.trailrework.EmitterTrackerTest'; invariants = @(
        @{ name = 'id 稳定：同一枚弹一条链'; pattern = 'one missile keeps its id\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '齐射分成两个 id'; pattern = 'a salvo gets two ids\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 }
    ) }
)
# 0.6.0: 唯一一套连接方式（一级 ID + 二级 ID）
$cases += @(
    @{ cls = 'com.trailrework.MissileLinkTest'; invariants = @(
        @{ name = '一级 ID 不变：实体 key 还是 0x40000007'; pattern = 'entity key is unchanged\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '齐射三发弹三个一级 ID'; pattern = 'a three round salvo gets three ids\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '二级 ID：旧段晚到采样被拒绝'; pattern = 'a late sample of a closed segment is rejected\s+expected=-1\.0 actual=([-\d\.]+)'; min = -1.0; max = -1.0 },
        @{ name = '二级 ID：只接相邻段'; pattern = 'segment 2 follows segment 1\s+expected=101\.0 actual=([\d\.]+)'; min = 101.0; max = 101.0 }
    ) }
)
# 0.7.0: 音爆（所有物理体都响，阈值默认 340 m/s，云雾照搬飞控计算机）
$cases += @(
    @{ cls = 'com.trailrework.SonicBoomTest'; invariants = @(
        @{ name = '音爆：恒速 17 格/tick = 340 m/s'; pattern = 'steady 17 blocks/tick\s+([\d\.]+)'; min = 339.5; max = 340.5 },
        @{ name = '音爆：连续两个快照才上膛'; pattern = 'two snapshots at Mach 1 arm the trigger\s+([\d\.]+)'; min = 2.0; max = 2.0 },
        @{ name = '音爆：同一快照不重复计数'; pattern = 'a repeated snapshot does not count twice\s+([\d\.]+)'; min = 2.0; max = 2.0 },
        @{ name = '音爆：0.5 马赫 = 170 m/s'; pattern = 'half mach stays below the threshold\s+([\d\.]+)'; min = 169.5; max = 170.5 },
        @{ name = '音爆：0.5 马赫不上膛'; pattern = 'half mach never arms the trigger\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆：单个尖峰不能触发'; pattern = 'a spike cannot arm the trigger\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆：尖峰清空窗口'; pattern = 'a spike clears the window\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆：尖峰后窗口重新铺满'; pattern = 'the window refills after a spike\s+([\d\.]+)'; min = 169.5; max = 170.5 },
        @{ name = '音爆：刚加载的体不算测量'; pattern = 'a fresh body is not measured yet\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆：20 格机体半径 3.9（0.75x）'; pattern = 'cone radius for a 20 block body\s+([\d\.]+)'; min = 3.89; max = 3.91 },
        @{ name = '音爆：20 格机体锥长 3.042'; pattern = 'cone length for that radius\s+([\d\.]+)'; min = 3.03; max = 3.05 },
        @{ name = '音爆：默认阈值 340'; pattern = 'default speed threshold\s+([\d\.]+)'; min = 339.9; max = 340.1 },
        @{ name = '音爆：默认窗口 0.25 秒（5 tick）'; pattern = 'default speed window\s+([\d\.]+)'; min = 4.9; max = 5.1 },
        @{ name = '音爆：默认整体 0.75 倍'; pattern = 'default size multiplier\s+([\d\.]+)'; min = 0.749; max = 0.751 },
        @{ name = '音爆：默认前移 0 格（固定 4 格已删）'; pattern = 'default forward offset\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆：前移沿锥尖方向'; pattern = 'forward offset moves x\s+([\d\.]+)'; min = 13.9; max = 14.1 },
        @{ name = '音爆锥：锥尖 0.594 倍锥长'; pattern = 'cone apex distance\s+([\d\.]+)'; min = 1.80; max = 1.82 },
        @{ name = '音爆锥：锥口 1.1 倍半径'; pattern = 'cone mouth radius \(1\.1x\)\s+([\d\.]+)'; min = 4.28; max = 4.30 },
        @{ name = '音爆锥：总跨度 1.1 倍锥长'; pattern = 'cone spans 1\.1 lengths\s+([\d\.]+)'; min = 3.34; max = 3.36 },
        @{ name = '调整器：簇里三个体'; pattern = 'cluster of a chain of three\s+([\d\.]+)'; min = 3.0; max = 3.0 },
        @{ name = '调整器：间距收紧拆开链'; pattern = 'a stricter link distance splits the chain\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '调整器：按簇查得到大小'; pattern = 'size lookups go through the cluster\s+([\d\.]+)'; min = 2.0; max = 2.0 },
        @{ name = '调整器：落盘再读回'; pattern = 'profile survives a reload\s+([\d\.]+)'; min = 2.0; max = 2.0 },
        @{ name = '调整器：锥半径乘倍率'; pattern = 'cluster size doubles the cone radius\s+([\d\.]+)'; min = 6.0; max = 6.0 },
        @{ name = '调整器：前移进了锚点'; pattern = 'cluster forward offset moves the anchor\s+([\d\.]+)'; min = 13.0; max = 13.0 },
        @{ name = '调整器：大小滑块右端 4x'; pattern = 'size slider at the far right\s+([\d\.]+)'; min = 4.0; max = 4.0 },
        @{ name = '调整器：前移滑块零位'; pattern = 'forward slider at zero\s+([-\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '调整器：锥度0.75=7.59倍锥长'; pattern = 'taper becomes a length multiplier\s+([\d\.]+)'; min = 7.59; max = 7.60 },
        @{ name = '调整器：锥度0=圆面（锥长0）'; pattern = 'taper 0 collapses the cone length\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '调整器：锥度1=32倍针'; pattern = 'taper 1 makes the needle 32x long\s+([\d\.]+)'; min = 74.87; max = 74.89 },
        @{ name = '调整器：锥度0.5=出厂外形'; pattern = 'taper 0.5 is the stock cone\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '调整器：锥度滑块吸附0.05'; pattern = 'taper slider snaps to 0\.05\s+([\d\.]+)'; min = 0.55; max = 0.55 },
        @{ name = '调整器：锥度落盘读回'; pattern = 'taper survives a reload\s+([\d\.]+)'; min = 0.75; max = 0.75 },
        @{ name = '调整器：北是 -Z'; pattern = 'north is -z\s+([-\d\.]+)'; min = -1.0; max = -1.0 },
        @{ name = '音爆云：锥尖最浓 1.00'; pattern = 'density at the apex \(deepest\)\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：锥口最淡 0.30'; pattern = 'density at the mouth \(faintest\)\s+([\d\.]+)'; min = 0.30; max = 0.30 },
        @{ name = '音爆云：中段 0.65'; pattern = 'density halfway\s+([\d\.]+)'; min = 0.65; max = 0.65 },
        @{ name = '音爆云：浓度最大单步跳变'; pattern = 'largest density jump over 200 steps\s+([\d\.]+)'; min = 0.0; max = 0.006 },
        @{ name = '音爆云：三层羽化权重和'; pattern = 'three unnormalised feather weights\s+([\d\.]+)'; min = 1.735; max = 1.739 },
        @{ name = '音爆云：羽化核心权重'; pattern = 'normalised core weight\s+([\d\.]+)'; min = 0.574; max = 0.578 },
        @{ name = '音爆云：羽化外层权重'; pattern = 'normalised outer weight\s+([\d\.]+)'; min = 0.109; max = 0.113 },
        @{ name = '音爆云：浓度滑块左端 0.25'; pattern = 'density slider at the far left\s+([\d\.]+)'; min = 0.25; max = 0.25 },
        @{ name = '音爆云：浓度滑块右端 3.00'; pattern = 'density slider at the far right\s+([\d\.]+)'; min = 3.0; max = 3.0 },
        @{ name = '音爆云：浓度滑块吸附 0.05'; pattern = 'density slider snaps to 0\.05\s+([\d\.]+)'; min = 0.55; max = 0.55 },
        @{ name = '音爆云：浓度按簇落盘读回 2.5'; pattern = '^\s+density survives a reload\s+([\d\.]+)'; min = 2.5; max = 2.5 },
        @{ name = '音爆云：远距放大 300 格 1.714'; pattern = 'far scale at 300 blocks\s+([\d\.]+)'; min = 1.71; max = 1.72 },
        @{ name = '音爆云：远距放大 800 格 3.464'; pattern = 'far scale at 800 blocks\s+([\d\.]+)'; min = 3.46; max = 3.47 },
        @{ name = '音爆云：远距放大封顶 6.0（0.14.0 从 3.5 提到 6）'; pattern = 'far scale is capped\s+([\d\.]+)'; min = 6.0; max = 6.0 },
        @{ name = '音爆云：世界位姿包被缓存'; pattern = 'a pose packet is cached\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：位姿锚点 x'; pattern = 'the pose anchor is the server anchor\s+([\-\d\.]+)'; min = 100.0; max = 100.0 },
        @{ name = '音爆云：位姿锚点 y'; pattern = 'the pose anchor keeps y\s+([\-\d\.]+)'; min = 64.0; max = 64.0 },
        @{ name = '音爆云：位姿锚点 z'; pattern = 'the pose anchor keeps z\s+([\-\d\.]+)'; min = -50.0; max = -50.0 },
        @{ name = '音爆云：两 tick 后外推 34 格'; pattern = 'the pose extrapolates by velocity\s+([\-\d\.]+)'; min = 134.0; max = 134.0 },
        @{ name = '音爆云：外推上限 20 tick'; pattern = 'the extrapolation is capped\s+([\-\d\.]+)'; min = 440.0; max = 440.0 },
        @{ name = '音爆云：云散完后位姿缓存清空'; pattern = 'the pose is dropped with the cloud\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：配置 pose_ticks 2'; pattern = 'config pose_ticks\s+([\d\.]+)'; min = 2.0; max = 2.0 },
        @{ name = '音爆云：96 格以内不放大'; pattern = 'far scale at the threshold\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：填充层数 22（14 体积 + 8 羽化）'; pattern = 'shells in a filled cone\s+([\d\.]+)'; min = 22.0; max = 22.0 },
        @{ name = '音爆云：层权重和仍是 1.0'; pattern = 'shell weights keep the alpha budget\s+([\d\.]+)'; min = 0.999; max = 1.001 },
        @{ name = '音爆云：最内层体积壳半径 0.05'; pattern = 'innermost volume shell radius\s+([\d\.]+)'; min = 0.0499; max = 0.0501 },
        @{ name = '音爆云：最外层体积壳仍在锥面内 0.9321'; pattern = 'outermost volume shell stays inside the surface\s+([\d\.]+)'; min = 0.9320; max = 0.9322 },
        @{ name = '音爆云：服务端 spawn 建一团云'; pattern = 'a server spawn makes one cone\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：服务端 spawn 保留半径'; pattern = 'the server spawn keeps the radius\s+([\d\.]+)'; min = 3.89; max = 3.91 },
        @{ name = '音爆云：服务端 spawn 保留锥长'; pattern = 'the server spawn keeps the length\s+([\d\.]+)'; min = 3.03; max = 3.05 },
        @{ name = '音爆云：服务端 spawn 保留锚点'; pattern = 'the server spawn keeps the local anchor\s+([\d\.]+)'; min = 7.0; max = 7.0 },
        @{ name = '音爆云：重复 spawn 只续命不叠加'; pattern = 'a repeated spawn refreshes instead of stacking\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：keep 包不叠加'; pattern = 'a keep packet does not stack either\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：dismiss 后云会散完'; pattern = 'a dismissed remote cone is gone in the end\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：结构指纹不看 UUID 顺序'; pattern = 'the design key ignores uuid order\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：结构指纹不看放置位置'; pattern = 'the design key ignores where the blueprint is placed\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：结构指纹扛 90° 旋转'; pattern = 'the design key survives a quarter turn\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：不同机型指纹不同'; pattern = 'a different airframe gets a different key\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：单个体也有指纹'; pattern = 'a lone body still has a key\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：指纹表落盘'; pattern = 'the design table got the record\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：按形状查回参数'; pattern = 'a rebuilt cluster finds the record by shape\s+([\d\.]+)'; min = 2.0; max = 2.0 },
        @{ name = '音爆云：按形状查回浓度'; pattern = 'the shape lookup keeps the density\s+([\d\.]+)'; min = 2.5; max = 2.5 },
        @{ name = '音爆云：圆边淡出中部仍不透明'; pattern = 'rim fade is untouched in the middle\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：圆边淡出带中点 0.5'; pattern = 'rim fade is half way at the middle of the band\s+([\d\.]+)'; min = 0.4999; max = 0.5001 },
        @{ name = '音爆云：锥口 alpha 归零（无硬边）'; pattern = 'rim fade reaches zero exactly at the mouth\s+([\d\.]+)'; min = 0.0; max = 0.0001 },
        @{ name = '音爆云：径向曲线轴心 1.0'; pattern = 'radial density on the axis\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：径向曲线锥面 0.0'; pattern = 'radial density at the cone surface\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：径向曲线连续（无跳变）'; pattern = 'largest radial density jump over 200 steps\s+([\d\.]+)'; min = 0.0070; max = 0.0080 },
        @{ name = '音爆云：轴向不透明度 0.8523（浓度 2 倍）'; pattern = 'opacity through the axis\s+([\d\.]+)'; min = 0.8521; max = 0.8525 },
        @{ name = '音爆云：锥面不透明度 0.5558'; pattern = 'opacity at the cone surface\s+([\d\.]+)'; min = 0.5556; max = 0.5560 },
        @{ name = '音爆云：轴心比锥面深 1.53 倍'; pattern = 'the axis is deeper than the surface\s+([\d\.]+)'; min = 1.532; max = 1.534 },
        @{ name = '音爆云：径向累计不透明度单步 ≤0.030'; pattern = 'largest opacity step across the radius\s+([\d\.]+)'; min = 0.0290; max = 0.0296 },
        @{ name = '音爆云：关掉体积 = 空壳 0.8733'; pattern = 'hollow cone opacity\s+([\d\.]+)'; min = 0.8731; max = 0.8735 },
        @{ name = '音爆云：空壳的弦是平的（无体积）'; pattern = 'hollow cone has a flat chord\s+([\d\.]+)'; min = 0.0; max = 0.0001 },
        @{ name = '音爆云：噪声低沿 0.65'; pattern = 'noise gain low edge\s+([\d\.]+)'; min = 0.86; max = 0.90 },
        @{ name = '音爆云：噪声高沿 1.35'; pattern = 'noise gain high edge\s+([\d\.]+)'; min = 1.10; max = 1.14 },
        @{ name = '音爆云：噪声均值 1.0（不改总浓度）'; pattern = 'noise gain averages to 1\.0\s+([\d\.]+)'; min = 0.97; max = 1.01 },
        @{ name = '音爆云：同一圈不是均匀环带'; pattern = 'one ring is not a uniform band\s+([\d\.]+)'; min = 0.22; max = 0.26 },
        @{ name = '音爆云：最强谐波 < 噪声起伏的 35%（无环带）'; pattern = 'strongest harmonic over the noise variation\s+([\d\.]+)'; min = 0.0; max = 0.35 },
        @{ name = '音爆云：沿母线是纯平移（流向严格）'; pattern = 'flow is a pure translation along the generatrix\s+([\d\.]+)'; min = 0.0; max = 0.0001 },
        @{ name = '音爆云：方位绕一圈无缝'; pattern = 'the noise wraps around without a seam\s+([\d\.]+)'; min = 0.0; max = 0.0001 },
        @{ name = '音爆云：随机寿命下限 60 tick'; pattern = 'random life minimum\s+([\d\.]+)'; min = 60.0; max = 60.0 },
        @{ name = '音爆云：随机寿命上限 100 tick'; pattern = 'random life maximum\s+([\d\.]+)'; min = 100.0; max = 100.0 },
        @{ name = '音爆云：随机寿命均值 79.9'; pattern = 'random life mean\s+([\d\.]+)'; min = 78.5; max = 81.5 },
        @{ name = '音爆云：出生时一个区块都没有'; pattern = 'coverage at birth\s+([\d\.]+)'; min = 0.0; max = 0.0001 },
        @{ name = '音爆云：长出到一半 0.5'; pattern = 'coverage halfway through the growth\s+([\d\.]+)'; min = 0.4999; max = 0.5001 },
        @{ name = '音爆云：2 秒长满'; pattern = 'coverage once grown\s+([\d\.]+)'; min = 0.9999; max = 1.0 },
        @{ name = '音爆云：到寿前一直是满的'; pattern = 'coverage still full before the dissolve\s+([\d\.]+)'; min = 0.9999; max = 1.0 },
        @{ name = '音爆云：自然散场 0.896'; pattern = 'coverage early in the dissolve\s+([\d\.]+)'; min = 0.894; max = 0.898 },
        @{ name = '音爆云：散场一半 0.5'; pattern = 'coverage halfway through the dissolve\s+([\d\.]+)'; min = 0.4999; max = 0.5001 },
        @{ name = '音爆云：散完归零'; pattern = 'coverage at the end of the life\s+([\d\.]+)'; min = 0.0; max = 0.0001 },
        @{ name = '音爆云：掉速驳回立刻开散'; pattern = 'dismiss keeps the cloud whole on the first tick\s+([\d\.]+)'; min = 0.9999; max = 1.0 },
        @{ name = '音爆云：驳回后 1.5 秒一半'; pattern = 'dismiss half way\s+([\d\.]+)'; min = 0.4999; max = 0.5001 },
        @{ name = '音爆云：驳回后 3 秒散完'; pattern = 'dismiss finishes on time\s+([\d\.]+)'; min = 0.0; max = 0.0001 },
        @{ name = '音爆云：半成型被驳回不跳变'; pattern = 'a half grown cloud stays half when dismissed\s+([\d\.]+)'; min = 0.4999; max = 0.5001 },
        @{ name = '音爆云：半成型驳回后继续往下散'; pattern = 'a half grown cloud keeps shrinking from there\s+([\d\.]+)'; min = 0.2499; max = 0.2501 },
        @{ name = '音爆云：半成型驳回也会散完'; pattern = 'a half grown cloud still finishes on time\s+([\d\.]+)'; min = 0.0; max = 0.0001 },
        @{ name = '音爆云：level 0 全隐'; pattern = 'level 0 keeps the whole cloud hidden\s+([\d\.]+)'; min = 0.0; max = 0.0001 },
        @{ name = '音爆云：level 0.5 一半可见'; pattern = 'half of the cloud at level 0\.5\s+([\d\.]+)'; min = 0.48; max = 0.52 },
        @{ name = '音爆云：level 1 全显'; pattern = 'the whole cloud at level 1\s+([\d\.]+)'; min = 0.9999; max = 1.0 },
        @{ name = '音爆云：区块噪声同圈散开'; pattern = 'one ring of the reveal mask is not uniform\s+([\d\.]+)'; min = 0.60; max = 0.65 },
        @{ name = '音爆云：消失用另一张噪声'; pattern = 'the fade-out mask is a different shape\s+([\d\.]+)'; min = 0.41; max = 0.46 }
        @{ name = '音爆云：内层与表层解相关'; pattern = 'inner shells are decorrelated from the surface\s+([\d\.]+)'; min = 0.0; max = 0.35 },
        @{ name = '音爆云：抖动上限 1.1'; pattern = 'wobble tops out at 1 \+ amount\s+([\d\.]+)'; min = 1.09; max = 1.11 },
        @{ name = '音爆云：抖动下限 0.9'; pattern = 'wobble bottoms out at 1 - amount\s+([\d\.]+)'; min = 0.89; max = 0.91 },
        @{ name = '音爆云：出厂 fallback_ticks 10 tick'; pattern = 'config fallback_ticks\s+([\d\.]+)'; min = 10.0; max = 10.0 },
        @{ name = '音爆云：补云等待窗口 10 tick'; pattern = 'the client fallback waits half a second\s+([\d\.]+)'; min = 10.0; max = 10.0 },
        @{ name = '音爆云：配置默认值也是 10'; pattern = 'the config default matches it\s+([\d\.]+)'; min = 10.0; max = 10.0 },
        @{ name = '音爆云：空参数表不覆盖本地'; pattern = 'an empty server table keeps the local profile\s+([\d\.]+)'; min = 2.0; max = 2.0 },
        @{ name = '音爆云：真参数表会覆盖'; pattern = 'a real server table does overwrite\s+([\d\.]+)'; min = 0.5; max = 0.5 },
        @{ name = '音爆云：半径公式 1.95（双端一致）'; pattern = 'radiusFor forwards to SonicRules\s+([\d\.]+)'; min = 1.9499; max = 1.9501 },
        @{ name = '音爆云：配置寿命下限 60 tick（3 秒）'; pattern = 'config lifetime_min_ticks\s+([\d\.]+)'; min = 60.0; max = 60.0 },
        @{ name = '音爆云：配置寿命上限 100 tick（5 秒）'; pattern = 'config lifetime_max_ticks\s+([\d\.]+)'; min = 100.0; max = 100.0 },
        @{ name = '音爆云：配置长出 24 tick'; pattern = 'config grow_ticks\s+([\d\.]+)'; min = 24.0; max = 24.0 },
        @{ name = '音爆云：配置散场 20 tick'; pattern = 'config shrink_ticks\s+([\d\.]+)'; min = 20.0; max = 20.0 },
        @{ name = '音爆云：配置掉速散场 10 tick'; pattern = 'config dismiss_ticks\s+([\d\.]+)'; min = 10.0; max = 10.0 },
        @{ name = '音爆云：配置体积层 14'; pattern = 'config volume_shells\s+([\d\.]+)'; min = 14.0; max = 14.0 },
        @{ name = '音爆云：配置体积占比 0.58'; pattern = 'config volume_share\s+([\d\.]+)'; min = 0.579; max = 0.581 },
        @{ name = '音爆云：配置羽化 8 层'; pattern = 'config feather_layers\s+([\d\.]+)'; min = 8.0; max = 8.0 },
        @{ name = '音爆云：配置羽化展开 0.35'; pattern = 'config feather_spread\s+([\d\.]+)'; min = 0.349; max = 0.351 }
        @{ name = '音爆云：服务端寿命夹到本地 5 秒'; pattern = 'a long remote life is clamped to the local maximum\s+([\d\.]+)'; min = 100.0; max = 100.0 },
        @{ name = '音爆云：服务端寿命抬到本地 3 秒'; pattern = 'a short remote life is raised to the local minimum\s+([\d\.]+)'; min = 60.0; max = 60.0 },
        @{ name = '音爆云：推进坐标 = 7.5×2.6'; pattern = 'along-axis coordinate advances with time\s+([\d\.]+)'; min = 19.49; max = 19.51 },
        @{ name = '音爆云：64 个种子 64 串壳半径'; pattern = 'distinct shell radii over 64 seeds\s+([\d\.]+)'; min = 64.0; max = 64.0 },
        @{ name = '音爆云：换种子后径向台阶仍是 0.0293'; pattern = 'worst radial opacity step over 64 seeds\s+([\d\.]+)'; min = 0.0290; max = 0.0296 },
        @{ name = '音爆云：64 个种子 64 个时间轴倍率'; pattern = 'distinct timeline scales over 64 seeds\s+([\d\.]+)'; min = 64.0; max = 64.0 },
        @{ name = '音爆云：出厂形状的第 8 层壳半径 0.5046'; pattern = 'shell 7 radius of the shipped shape\s+([\d\.]+)'; min = 0.5045; max = 0.5047 },
        @{ name = '音爆云：换种子后第 8 层壳半径 0.5469'; pattern = 'shell 7 radius of another seed\s+([\d\.]+)'; min = 0.5468; max = 0.5470 },
        @{ name = '音爆云：出现图案随种子变化 0.3086'; pattern = 'the reveal mask changes with the seed\s+([\d\.]+)'; min = 0.3080; max = 0.3092 },
        @{ name = '音爆云：出现图案离开出厂那张 0.4653'; pattern = 'the reveal mask moves away from the shipped one\s+([\d\.]+)'; min = 0.4647; max = 0.4659 },
        @{ name = '音爆云：时间轴抖动下限 0.8529'; pattern = 'timeline scale low edge\s+([\d\.]+)'; min = 0.8525; max = 0.8533 },
        @{ name = '音爆云：时间轴抖动上限 1.1409'; pattern = 'timeline scale high edge\s+([\d\.]+)'; min = 1.1405; max = 1.1413 },
        @{ name = '音爆云：出厂形状时间轴严格 1.0'; pattern = 'timeline scale of the shipped shape\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：种子 77 长出 25.06 tick'; pattern = 'grow ticks of seed 77\s+([\d\.]+)'; min = 25.056; max = 25.057 },
        @{ name = '音爆云：种子 77 掉速散场 9.30 tick'; pattern = 'dismiss ticks of seed 77\s+([\d\.]+)'; min = 9.302; max = 9.303 },
        @{ name = '音爆云：shape_variety 0 固定形状'; pattern = 'shape_variety 0 forces the shipped seed\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：真种子原样保留 4242'; pattern = 'a real seed is kept as is\s+([\d\.]+)'; min = 4242.0; max = 4242.0 },
        @{ name = '音爆云：残块窗口 12 tick'; pattern = 'shipped flicker window\s+([\d\.]+)'; min = 12.0; max = 12.0 },
        @{ name = '音爆云：6 块残块分 3 波'; pattern = 'waves for six fragments\s+([\d\.]+)'; min = 3.0; max = 3.0 },
        @{ name = '音爆云：第二波在 22% 处开始'; pattern = 'wave start of the second wave\s+([\d\.]+)'; min = 0.2199; max = 0.2201 },
        @{ name = '音爆云：第三波在 44% 处开始'; pattern = 'wave start of the third wave\s+([\d\.]+)'; min = 0.4399; max = 0.4401 },
        @{ name = '音爆云：波次间隔 2.64 tick（130 ms）'; pattern = 'wave gap in ticks\s+([\d\.]+)'; min = 2.639; max = 2.641 },
        @{ name = '音爆云：不同波次至少错开 40.55°'; pattern = 'closest two waves are apart by degrees\s+([\d\.]+)'; min = 40.55; max = 40.56 },
        @{ name = '音爆云：开局只有 1 块（2%）'; pattern = 'fragments visible at 2% of the window\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：15% 时仍是 1 块'; pattern = 'fragments visible at 15% of the window\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：30% 时 3 块（第二波来了）'; pattern = 'fragments visible at 30% of the window\s+([\d\.]+)'; min = 3.0; max = 3.0 },
        @{ name = '音爆云：50% 时 6 块（第三波来了）'; pattern = 'fragments visible at 50% of the window\s+([\d\.]+)'; min = 6.0; max = 6.0 },
        @{ name = '音爆云：窗口结束残块全没'; pattern = 'fragments visible at the end of the window\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：合体进度 66% 前看不见整团'; pattern = 'assembly at 66% of the window\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：合成到一半 0.5（83%）'; pattern = 'assembly halfway through the merge\s+([\d\.]+)'; min = 0.4999; max = 0.5001 },
        @{ name = '音爆云：窗口内残块平均不透明度 0.2363'; pattern = 'mean fragment alpha over the window\s+([\d\.]+)'; min = 0.2359; max = 0.2367 },
        @{ name = '音爆云：最窄残块 1.412 rad'; pattern = 'narrowest fragment sector\s+([\d\.]+)'; min = 1.4113; max = 1.4121 },
        @{ name = '音爆云：最宽残块 2.506 rad'; pattern = 'widest fragment sector\s+([\d\.]+)'; min = 2.5055; max = 2.5063 },
        @{ name = '音爆云：最短残块 0.174 锥长'; pattern = 'shortest fragment\s+([\d\.]+)'; min = 0.1732; max = 0.1740 },
        @{ name = '音爆云：最长残块 0.725 锥长'; pattern = 'longest fragment\s+([\d\.]+)'; min = 0.7244; max = 0.7252 },
        @{ name = '音爆云：六块残块六张噪声'; pattern = 'fragments use different masks\s+([\d\.]+)'; min = 6.0; max = 6.0 },
        @{ name = '音爆云：残块只亮 0.518'; pattern = 'fragment mask keeps it ragged\s+([\d\.]+)'; min = 0.5180; max = 0.5188 },
        @{ name = '音爆云：残块出现时只大 1.032 倍'; pattern = 'fragment starts a bit too big\s+([\d\.]+)'; min = 1.0317; max = 1.0325 },
        @{ name = '音爆云：残块出生不再横向散布'; pattern = 'fragment spread at birth\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：残块不再横向收拢（散布 0）'; pattern = 'fragment spread half way\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：残块都锚在锥尖（≤6%）'; pattern = 'fragments are anchored at the tip\s+([\d\.]+)'; min = 0.0595; max = 0.0603 },
        @{ name = '音爆云：残块轴向 30% 时 0.3495'; pattern = 'the fragment axis at 30% of its life\s+([\d\.]+)'; min = 0.3491; max = 0.3499 },
        @{ name = '音爆云：残块轴向结束时 0.6854'; pattern = 'the fragment axis when the window ends\s+([\d\.]+)'; min = 0.6850; max = 0.6858 },
        @{ name = '音爆云：锥尖偏置在锥尖 0.72'; pattern = 'tip bias at the tip\s+([\d\.]+)'; min = 0.7199; max = 0.7201 },
        @{ name = '音爆云：锥尖偏置在锥口 0'; pattern = 'tip bias at the mouth\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：锥尖偏置中段 0.36'; pattern = 'tip bias halfway along the cone\s+([\d\.]+)'; min = 0.3599; max = 0.3601 },
        @{ name = '音爆云：整团完成后偏置归零'; pattern = 'tip bias when the cloud is complete\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：关掉时偏置为 0'; pattern = 'tip bias when disabled\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：合成完成残块归零'; pattern = 'fragment alpha when assembled\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：残块是纯函数'; pattern = 'a fragment is a pure function\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：32 个种子的残块方位都不同'; pattern = 'distinct fragment sectors over 32 seeds\s+([\d\.]+)'; min = 32.0; max = 32.0 },
        @{ name = '音爆云：闪烁相邻 tick 变化率 0.5606'; pattern = 'blink flips between ticks\s+([\d\.]+)'; min = 0.5602; max = 0.5610 },
        @{ name = '音爆云：闪烁亮档占比 0.5139'; pattern = 'blink bright share\s+([\d\.]+)'; min = 0.5135; max = 0.5143 },
        @{ name = '音爆云：tick 之内闪烁值不变'; pattern = 'blink is constant inside a tick\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：合体进度 0 时看不见'; pattern = 'assembly at birth\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：合体进度 45% 仍看不见'; pattern = 'assembly at 45% of the window\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：合体进度 72% 时 0.0824'; pattern = 'assembly at 72% of the window\s+([\d\.]+)'; min = 0.0819; max = 0.0829 },
        @{ name = '音爆云：窗口结束合体完成'; pattern = 'assembly when the window ends\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：残块消失时整团已满'; pattern = 'the whole cloud is complete when the fragments go\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：散场仍按 coverage 曲线'; pattern = 'the dissolve still follows the coverage curve\s+([\d\.]+)'; min = 0.4999; max = 0.5001 },
        @{ name = '音爆云：服务端 spawn 带形状种子'; pattern = 'the server spawn keeps the shape seed\s+([\d\.]+)'; min = 424242.0; max = 424242.0 },
        @{ name = '音爆云：配置 shape_variety 1.0'; pattern = 'config shape_variety\s+([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '音爆云：配置 flicker_ticks 12'; pattern = 'config flicker_ticks\s+([\d\.]+)'; min = 12.0; max = 12.0 },
        @{ name = '音爆云：配置 flicker_fragments 6'; pattern = 'config flicker_fragments\s+([\d\.]+)'; min = 6.0; max = 6.0 },
        @{ name = '音爆云：配置 flicker_spread 0（不再从侧面飞来）'; pattern = 'config flicker_spread\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：配置 flicker_alpha 0.8'; pattern = 'config flicker_alpha\s+([\d\.]+)'; min = 0.799; max = 0.801 },
        @{ name = '音爆云：配置 flicker_size 0.40'; pattern = 'config flicker_size\s+([\d\.]+)'; min = 0.399; max = 0.401 }
    ) }
)
$cases = @($cases | Where-Object { -not (Test-SkippedName $_.cls) })
$results = @()
$drift = @()
foreach ($case in $cases) {
    $short = $case.cls.Substring($case.cls.LastIndexOf('.') + 1)
    Write-Host "=== $short ==="
    # java 往 stderr 写东西时，Stop 模式会把它当终止性错误，这里临时放宽
    $ErrorActionPreference = 'Continue'
    $out = & $java '-Djava.awt.headless=true' "-Dtrailrework.config=$Config" -cp "$outDir;$cp" $case.cls 2>&1
    $code = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    $out | ForEach-Object { "  $_" }

    if ($code -ne 0) {
        $results += [pscustomobject]@{ Test = $short; Result = "FAIL (exit $code)" }
        continue
    }
    $results += [pscustomobject]@{ Test = $short; Result = 'ok' }

    foreach ($inv in $case.invariants) {
        $hit = $false
        foreach ($line in $out) {
            if ($line -isnot [string]) { continue }
            $m = [regex]::Match($line, $inv.pattern)
            if (-not $m.Success) { continue }
            $hit = $true
            $value = [double]::Parse($m.Groups[1].Value, [System.Globalization.CultureInfo]::InvariantCulture)
            if ($value -lt $inv.min -or $value -gt $inv.max) {
                $drift += ("{0}: {1} = {2} (期望 {3}..{4})" -f $short, $inv.name, $value, $inv.min, $inv.max)
            }
            break
        }
        if (-not $hit) { $drift += ("{0}: 没找到「{1}」的输出行，可能已被改过" -f $short, $inv.name) }
    }
    Write-Host ''
}

Write-Host '================ 汇总 ================'
$results | Format-Table -AutoSize | Out-String -Width 120 | Write-Host
if ($drift.Count -eq 0) {
    Write-Host '不变量：全部在预期范围内。'
} else {
    Write-Host '不变量漂移（不算失败，但值得看一眼）：'
    $drift | ForEach-Object { Write-Host "  - $_" }
}

$failed = @($results | Where-Object { $_.Result -ne 'ok' })
if ($failed.Count -gt 0) {
    Write-Host "`n有 $($failed.Count) 个测试没跑通。"
    exit 1
}
Write-Host '全部测试通过。'
exit 0
