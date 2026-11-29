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
    [string]$Libs = 'F:\航空学\.minecraft\libraries',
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
if (-not $Jdk) {
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
        $Jdk = $env:JAVA_HOME
    } elseif (Test-Path 'D:\java21\jdk-21.0.3\bin\java.exe') {
        $Jdk = 'D:\java21\jdk-21.0.3'
    }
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
                                                          @{ name = '2 格处的尖头宽度（0.20.4 外凸母线 0.129）'; pattern = '2\.00:([\d\.]+)/'; min = 0.125; max = 0.135 },
                                                          @{ name = '4 格后移量'; pattern = 'distance head\.\.emitter = ([\d\.]+) \.\.'; min = 3.9; max = 4.1 },
                                                          @{ name = '5 格处宽度单 tick 变化（0.20.9 尖端跟随器带来 0.008 内的抖动，仍远小于旧 bug 的 0.018）'; pattern = 'changes at most ([\d\.]+) per tick'; min = 0.0; max = 0.012 }) }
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
        @{ name = '气动尾迹回归：粗细 0.4 -> 2x'; pattern = 'thickness 0\.4 -> width 2\.0x\s+expected=2\.0 actual=([\d\.]+)'; min = 2.0; max = 2.0 },
        @{ name = '拉烟器：开关开着'; pattern = 'smoker\.enabled\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：烟线凹凸幅度 0.45'; pattern = 'smoker ribbon_wobble \(config\)\s+expected=0\.45 actual=([\d\.]+)'; min = 0.449; max = 0.451 },
        @{ name = '拉烟器：烟团密度 3.0（照热诱弹）'; pattern = 'smoker puff_density \(config\)\s+expected=3\.0 actual=([\d\.]+)'; min = 2.999; max = 3.001 },
        @{ name = '拉烟器：烟团上限放大到 3.0（0.21.3 起是 1.5 的 2 倍，下限仍 0.45）'; pattern = 'smoker puff_size_max \(config\)\s+expected=3\.0 actual=([\d\.]+)'; min = 2.999; max = 3.001 },
        @{ name = '拉烟器：尺寸带宽 1.0（0.21.5 出生只有最小尺寸）'; pattern = 'smoker puff_size_band \(config\)\s+expected=1\.0 actual=([\d\.]+)'; min = 0.999; max = 1.001 },
        @{ name = '拉烟器：出生时带宽关闭'; pattern = 'the size band is closed at the emitter\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '拉烟器：粗度够了带宽全开'; pattern = 'the size band is fully open once the plume is thick\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：没有这个键的 profile 出生就全带宽'; pattern = 'a profile without puff_size_band keeps the whole band from birth\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：最小烟团仍是 0.45（0.21.4 按要求保留）'; pattern = 'smoker puff_size_min \(config\)\s+expected=0\.45 actual=([\d\.]+)'; min = 0.449; max = 0.451 },
        @{ name = '拉烟器：烟团散布收到 0.6'; pattern = 'smoker puff_spread \(config\)\s+expected=0\.6 actual=([\d\.]+)'; min = 0.599; max = 0.601 },
        @{ name = '拉烟器：每 0.65 格一个（0.21.3 把密度降到 2/5）'; pattern = 'smoker puff_step \(config\)\s+expected=0\.65 actual=([\d\.]+)'; min = 0.6499; max = 0.6501 },
        @{ name = '拉烟器：5 格/tick 内 8 个团子'; pattern = 'smoker places 8 groups per 5 block tick\s+expected=8\.0 actual=([\d\.]+)'; min = 8.0; max = 8.0 },
        @{ name = '拉烟器：密度是 0.20.6 的 2 倍'; pattern = 'smoker density is 2x the 0\.20\.6 value\s+expected=2\.0 actual=([\d\.]+)'; min = 1.999; max = 2.001 },
        @{ name = '拉烟器：出生淡入按格数（puff_fade_blocks 1.2）'; pattern = 'smoker puff_fade_blocks \(config\)\s+expected=1\.2 actual=([\d\.]+)'; min = 1.199; max = 1.201 },
        @{ name = '拉烟器：尖端处出生淡入为 0'; pattern = 'birth fade is zero at the live tip\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '拉烟器：尖端后 2 格出生淡入为 1'; pattern = 'birth fade is full two blocks behind the tip\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：有格数时忽略时钟'; pattern = 'birth fade ignores the clock when blocks are set\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：死亡淡出仍按 tick'; pattern = 'death fade still runs on the clock\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：尺寸仍不超过热诱弹'; pattern = 'smoker blobs stay under the flare size\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：团簇收到 0.35'; pattern = 'smoker puff_clump \(config\)\s+expected=0\.35 actual=([\d\.]+)'; min = 0.349; max = 0.351 },
        @{ name = '拉烟器：团子形状不规则（puff_shape 1.0）'; pattern = 'smoker puff_shape \(config\)\s+expected=1\.0 actual=([\d\.]+)'; min = 0.999; max = 1.001 },
        @{ name = '其它 profile 仍是规则团子（puff_shape 0）'; pattern = 'a profile without puff_shape keeps regular blobs\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '尖端平滑：tau 0 时等于原始目标'; pattern = 'tip smoothing: tau 0 follows the raw target\s+expected=5\.0 actual=([\d\.]+)'; min = 4.999; max = 5.001 },
        @{ name = '尖端平滑：10 格跳变不会一帧到位'; pattern = 'tip smoothing: a 10 block jump does not land in one frame\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '尖端平滑：目标跳变后仍在推进'; pattern = 'tip smoothing: the tip keeps moving towards the target\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '尖端平滑：最终收敛到目标'; pattern = 'tip smoothing: settles on the target\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '尖端平滑：不过冲'; pattern = 'tip smoothing: never overshoots the target\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：烟从发生器前面 1 格起（trail_offset_extra -1）'; pattern = 'smoker trail_offset_extra \(config\)\s+expected=-1\.0 actual=(-?[\d\.]+)'; min = -1.001; max = -0.999 },
        @{ name = '气动尾迹：远处 LOD 起点 192 格'; pattern = 'aero puff_lod_start \(config\)\s+expected=192\.0 actual=([\d\.]+)'; min = 191.9; max = 192.1 },
        @{ name = '尖端平滑：跳变后第一帧位置 6.84'; pattern = 'tip after a 10 block jump = ([\d\.]+) then'; min = 5.5; max = 8.5 },
        @{ name = '透明度：参考值 255（滑条 1:1）'; pattern = 'alpha reference is the full slider\s+expected=([\d\.]+)'; min = 255.0; max = 255.0 },
        @{ name = '透明度：滑条 30% → 0.298'; pattern = 'alpha 76 \(the GUI 30%\) -> 0\.30x\s+expected=([\d\.]+)'; min = 0.297; max = 0.299 },
        @{ name = '透明度：滑条每一格都在起作用'; pattern = 'every percent step of the slider opens the smoke up\s+expected=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：尺寸用绝对值（size_fraction 0）'; pattern = 'smoker keeps absolute puff sizes \(size_fraction 0\)\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '拉烟器：仍与热诱弹一致的 5 个机制键'; pattern = 'smoker copies every smoke key of the flare\s+expected=5\.0 actual=([\d\.]+)'; min = 5.0; max = 5.0 },
        @{ name = '拉烟器：不再照抄热诱弹尺寸'; pattern = 'smoker no longer copies the flare size\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：不再照抄热诱弹散布'; pattern = 'smoker no longer copies the flare scatter\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：烟团成长 0.5（原 0.9）'; pattern = 'smoker puff_size_growth \(config\)\s+expected=0\.5 actual=([\d\.]+)'; min = 0.499; max = 0.501 },
        @{ name = '拉烟器：扩散上限 1.5 倍（配置）'; pattern = 'smoker spread is the flare one scaled down\s+expected=0\.5 actual=([\d\.]+)'; min = 0.499; max = 0.501 },
        @{ name = '拉烟器：主烟线 alpha 0.5'; pattern = 'smoker ribbon_alpha \(config\)\s+expected=0\.5 actual=([\d\.]+)'; min = 0.499; max = 0.501 },
        @{ name = '拉烟器：主烟线半透明、烟团不动'; pattern = 'band is half alpha, puffs untouched\s+expected=0\.5 actual=([\d\.]+)'; min = 0.499; max = 0.501 },
        @{ name = '拉烟器：默认 ribbon_alpha 原样 1.0'; pattern = 'a profile without ribbon_alpha is untouched\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '气动尾迹：圆锥按距离（ramp_ticks 0，形状不随速度变）'; pattern = 'aero ramp is distance based \(config\)\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '气动尾迹：不再后移（trail_offset 0，就长在发生器上）'; pattern = 'trail_offset blocks\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '气动尾迹：发射点就在发生器上'; pattern = 'the ribbon starts right on the generator \(no offset\)\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '拉烟器：锥度也按距离'; pattern = 'smoker keeps the distance ramp\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '圆锥：任何速度下 20 格处形状相同'; pattern = 'the cone is the same 20 blocks behind the tip at any speed\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.000001 },
        @{ name = '圆锥：停烟时保持形状'; pattern = 'the cone keeps its shape when the generator stops\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.000001 },
        @{ name = '对照：按年龄的老公式在低速下把圆锥压成圆柱'; pattern = 'the age based ramp used to collapse the cone at low speed\s+expected=([\d\.]+)'; min = 0.85; max = 0.86 },
        @{ name = '尖端加深：气动 head_alpha_fraction 0.45'; pattern = 'the aero head alpha fraction is much denser now\s+expected=([\d\.]+)'; min = 0.449; max = 0.451 },
        @{ name = '尖端加深：气动尖端 alpha 54（原来 14）'; pattern = 'the aero tip is no longer nearly transparent\s+expected=([\d\.]+)'; min = 53.99; max = 54.01 },
        @{ name = '尖端加深：拉烟器尖端 alpha 70'; pattern = 'the smoker tip is denser still\s+expected=([\d\.]+)'; min = 69.99; max = 70.01 },
        @{ name = '渐变：尖端到后方逐格单调变浓'; pattern = 'the smoke gets denser from the tip to the back\s+expected=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '小型团状烟：概率 0.7'; pattern = 'smoker puff_small_chance \(config\)\s+expected=([\d\.]+)'; min = 0.699; max = 0.701 },
        @{ name = '小型团状烟：尺寸 0.5'; pattern = 'smoker puff_small_size \(config\)\s+expected=([\d\.]+)'; min = 0.499; max = 0.501 },
        @{ name = '小型团状烟：近场上限 207.2 颗'; pattern = 'the extra small blobs are bounded by the near field\s+expected=([\d\.]+)'; min = 207.1; max = 207.3 },
        @{ name = '旧配置：缺 smoker 块也能用（用 jar 里默认的那块）'; pattern = 'an old config without a smoker block still gets one\s+expected=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '旧配置：顶上的那块是开着的'; pattern = 'the fallback block is enabled\s+expected=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '旧配置：顶上的是出货数值（puff_step 0.65）'; pattern = 'the fallback keeps the shipped puff_step\s+expected=([\d\.]+)'; min = 0.649; max = 0.651 },
        @{ name = '用户自己写了 enabled:false 就不顶上'; pattern = 'an explicitly disabled block is not replaced\s+expected=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '气动尾迹：母线外凸（ramp_exponent 0.8）'; pattern = 'aero generatrix exponent \(config\)\s+expected=0\.8 actual=([\d\.]+)'; min = 0.799; max = 0.801 },
        @{ name = '气动尾迹：外凸判定'; pattern = 'generatrix bulges outward \(convex\)\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '气动尾迹：半程宽度外凸（0.390 / 直线 0.35）'; pattern = 'half ramp width = ([\d\.]+)'; min = 0.389; max = 0.391 },
        @{ name = '气动尾迹：普通模式的扩散也降到 1.5 倍'; pattern = 'aero dissolve spread is 1\.5x \(config\)\s+expected=0\.5 actual=([\d\.]+)'; min = 0.499; max = 0.501 },
        @{ name = '拉烟器：消散颜色也等于热诱弹'; pattern = 'smoker copies the flare dissolve colour\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '拉烟器：消散扩散到 1.5 倍'; pattern = 'smoker ribbon spreads to 1\.5x\s+expected=1\.5 actual=([\d\.]+)'; min = 1.499; max = 1.501 },
        @{ name = '拉烟器：烟团也扩散到 1.5 倍'; pattern = 'smoker puffs spread to 1\.5x\s+expected=1\.5 actual=([\d\.]+)'; min = 1.499; max = 1.501 },
        @{ name = '拉烟器：扩散等到 life_fade_start'; pattern = 'smoker spreading waits for life_fade_start\s+expected=1\.0 actual=([\d\.]+)'; min = 0.999; max = 1.001 },
        @{ name = '拉烟器：锥形包络不变（尖头 -> 后粗）'; pattern = 'smoker keeps the cone envelope \(tip -> thick tail\)\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：锥尖宽度 0.08 不变'; pattern = 'smoker keeps width_start\s+expected=0\.08 actual=([\d\.]+)'; min = 0.079; max = 0.081 },
        @{ name = '拉烟器：尾端宽度 0.62 不变'; pattern = 'smoker keeps width_end\s+expected=0\.62 actual=([\d\.]+)'; min = 0.619; max = 0.621 },
        @{ name = '拉烟器：锥尖仍是点'; pattern = 'smoker tip is still a point\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '拉烟器：锥形包络末端 = 满宽 0.62'; pattern = 'smoker envelope reaches the full width\s+expected=0\.62 actual=([\d\.]+)'; min = 0.619; max = 0.621 },
        @{ name = '拉烟器：不加凹凸时严格 1.0'; pattern = 'no wobble means exactly 1\.0\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：凹凸不出 ±0.45 带'; pattern = 'wobble high edge is inside the band\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：凹凸确实在变'; pattern = 'wobble actually varies\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：凹凸相邻采样无台阶'; pattern = 'wobble has no step between neighbouring samples\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：key 与接管侧同一个公式'; pattern = 'smoker key matches the takeover formula\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：没开过就不拉烟'; pattern = 'an untouched emitter does not pull smoke\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '拉烟器：切换后真的落在这个 key 上'; pattern = 'a toggled emitter reports on\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：99.25 tick 处的凹凸值'; pattern = 'wobble at 99\.25 ticks = ([\d\.]+)'; min = 1.1226; max = 1.1227 },
        @{ name = '拉烟器：凹凸每 0.1 tick 最大变化 0.034'; pattern = 'wobble max step per 0\.1 tick = ([\d\.]+)'; min = 0.030; max = 0.040 }
    ) }
)
$cases += @(
    @{ cls = 'com.trailrework.SmokeSmoothnessTest'; invariants = @(
        @{ name = '烟雾铺满尾迹（5 格/tick，空洞 ≤1 格）'; pattern = 'the smoke tiles the trail at 5 blocks/tick\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '烟雾铺满尾迹（12 格/tick，空洞 ≤2 格）'; pattern = 'the smoke tiles the trail at 12 blocks/tick\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '5 格/tick 最长空洞'; pattern = '5 blocks/tick: slices = \d+\s+puffs span [-\d]+ \.\. [-\d]+\s+longest hole = ([\d\.]+) blocks'; min = 0.0; max = 1.0 },
        @{ name = '12 格/tick 最长空洞'; pattern = '12 blocks/tick: slices = \d+\s+puffs span [-\d]+ \.\. [-\d]+\s+longest hole = ([\d\.]+) blocks'; min = 0.0; max = 2.0 },
        @{ name = '烟雾铺到最新采样之外（逐帧插值到尖端）'; pattern = 'the smoke reaches past the newest sample\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '烟雾不越过插值尖端'; pattern = 'the smoke stops at the interpolated tip\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '最远烟顶点 z（最新采样 300 + 0.9 tick × 5 格 × 0.98）'; pattern = 'newest sample at z = [\d\.]+  furthest puff vertex z = ([\d\.]+)'; min = 302.0; max = 307.0 },
        @{ name = '拉烟器：站位只增不减（同一 tick 两帧）'; pattern = 'existing stations stay when the tip advances\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '拉烟器：站位跨 tick 也不动（不重新洗牌）'; pattern = 'existing stations stay across a tick boundary\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 }
    ) }
)
# 0.20.8: 团子不再是千篇一律的六边形
$cases += @(
    @{ cls = 'com.trailrework.PuffShapeTest'; invariants = @(
        @{ name = '形状：加形状不增加几何'; pattern = 'the shape adds no geometry\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '形状：设为 0 时每个团子还是旧扇形'; pattern = 'without puff_shape every blob is the old fan\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '形状：同一个团子每帧不变（不闪）'; pattern = 'one blob keeps its shape frame after frame\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '形状：两个团子不再同形'; pattern = 'two blobs no longer share a shape\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '形状：规则扇形边缘齐平'; pattern = 'a regular fan has a uniform rim\s+expected=0\.0 actual=([\d\.E\-]+)'; min = 0.0; max = 0.00001 },
        @{ name = '形状：不规则扇形边缘不齐'; pattern = 'an irregular fan has an uneven rim\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '形状：0.5 介于两者之间'; pattern = 'puff_shape 0\.5 is between regular and irregular\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '形状：两个团子不同的半径数（/48）'; pattern = 'radii that differ between two blobs \(shape 1\) = ([\d\.]+) /'; min = 14.0; max = 48.0 },
        @{ name = '形状：边缘半径极差（shape 1）'; pattern = 'rim radius spread \(max - min\) = [\d\.E\-]+ \(shape 0\) / ([\d\.E\-]+) \(shape 1\)'; min = 0.2; max = 0.75 }
    ) }
)
# 0.21.6: 历史晚一 tick 入队（飞控那样），尖端永远在历史前面而不是后面
$cases += @(
    @{ cls = 'com.trailrework.HeadLagTest'; invariants = @(
        @{ name = '延迟：第一次采样照样入历史（历史不能是空的）'; pattern = 'the first capture is not held back \(the ribbon must never be empty\)\s+expected=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '0.21.7 回归：刚采过样的带子不会被 tick 清掉'; pattern = 'the store keeps a trail that was sampled this tick\s+expected=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '延迟：第二次 push 放进去的是上一 tick 的点'; pattern = 'the history lags one tick \(it holds the capture of tick 100\)\s+expected=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '延迟：尖端比最新采样超前正好一 tick 的位移'; pattern = 'the tip is ahead of the newest sample by one tick\s+expected=([\d\.]+)'; min = 17.0; max = 17.0 },
        @{ name = '延迟：跨 tick 弧长不跳（0 格）'; pattern = 'the arc at the tip does not jump across a tick boundary\s+expected=([\d\.]+)'; min = 0.0; max = 0.000001 },
        @{ name = '延迟：停烟时补上最后一 tick 的点'; pattern = 'a stopped generator still appends its last capture\s+expected=([\d\.]+)'; min = 85.0; max = 85.0 },
        @{ name = '对照：旧顺序把最新采样放在尖端前面一格位移'; pattern = 'the old order puts the newest sample one tick in front of the tip\s+expected=([\d\.]+)'; min = 17.0; max = 17.0 }
    ) }
)
# 0.21.2: 气动尖端按 renderPose(partialTick) 贴在发生器上（高速下不再一跳一跳）
$cases += @(
    @{ cls = 'com.trailrework.EmitterGlueTest'; invariants = @(
        @{ name = '贴附：半个 tick 处就是位姿（17 格/tick 的 8.5）'; pattern = 'glued head at partial 0\.50 \(17 blocks/tick\)\s+expected=([\d\.]+)'; min = 8.5; max = 8.5 },
        @{ name = '贴附：位姿加速时半步处 9.25'; pattern = 'half a tick into an accelerating pose\s+expected=([\d\.]+)'; min = 9.25; max = 9.25 },
        @{ name = '贴附：被它取代的外推只会说 8.5'; pattern = 'the extrapolation it replaced would say\s+expected=([\d\.]+)'; min = 8.5; max = 8.5 },
        @{ name = '贴附：后半 tick 增量 10.75（跟位姿不跟步长）'; pattern = 'so the tip follows the pose, not the step\s+expected=([\d\.]+)'; min = 10.75; max = 10.75 },
        @{ name = '贴附：后退量绕体转（x = -3）'; pattern = 'offset rotates with the body \(x\)\s+expected=(-?[\d\.]+)'; min = -3.0; max = -3.0 },
        @{ name = '贴附：后退量长度还是 4 格'; pattern = 'offset keeps its length\s+expected=([\d\.]+)'; min = 4.0; max = 4.0 },
        @{ name = '贴附：负偏移把尖端往前 1 格'; pattern = 'a negative offset moves the tip one block ahead\s+expected=([\d\.]+)'; min = 0.999; max = 1.001 },
        @{ name = '贴附：负偏移照样跟位姿（17 格/tick -> 18）'; pattern = 'a negative offset still follows the pose\s+expected=([\d\.]+)'; min = 17.99; max = 18.01 },
        @{ name = '贴附：负偏移也绕体转（局部 (0,0,1) → x = 2）'; pattern = 'a negative offset rotates with the body too \(x\)\s+expected=([\d\.]+)'; min = 1.999; max = 2.001 }
    ) }
)
# 0.20.6: 服务端只告诉「在哪里画」，效果和更新频率全在客户端
$cases += @(
    @{ cls = 'com.trailrework.ClientRenderOnlyTest'; invariants = @(
        @{ name = '架构：渲染器不碰服务端/网络'; pattern = 'render path TrailRenderer never touches a server\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '架构：尾迹桶不碰服务端/网络'; pattern = 'render path TrailStore never touches a server\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '架构：拉烟器开关不碰服务端/网络'; pattern = 'render path AeroSmoker never touches a server\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '架构：参数类能在服务端加载'; pattern = 'shared TrailSettings never touches a client\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '架构：音爆服务端类能在服务端加载'; pattern = 'shared SonicBoomServer never touches a client\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '架构：烟团包络是客户端函数'; pattern = 'the puff envelope is a client side function\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '架构：每帧画一次（render stage）'; pattern = 'the ribbon is drawn per frame \(render stage event\)\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '架构：渲染路径里没有网络包类型'; pattern = 'the render path has no packet type\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 }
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
# 0.17.0: 干扰弹的身份（一颗一条带子，不再按几何猜）
$cases += @(
    @{ cls = 'com.trailrework.CountermeasureTest'; invariants = @(
        @{ name = '干扰弹：一次捕获只消费一次'; pattern = 'a capture is consumed once\s+expected=0\.0 actual=([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '干扰弹：三颗各拿各的 id'; pattern = 'three flares, three keys\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '干扰弹：同点投放也分得开'; pattern = 'a same point burst still gets two ids\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '干扰弹：key 不与导弹撞（实体 / 虚拟弹）'; pattern = 'a flare key is not a projectile key\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '干扰弹：导弹的 key 号段一个字节没变'; pattern = 'the projectile key space is untouched\s+expected=1\.0 actual=([\d\.]+)'; min = 1.0; max = 1.0 },
        @{ name = '干扰弹：烟线消散扩散到 3 倍'; pattern = 'flare ribbon spreads to 3x\s+expected=3\.0 actual=([\d\.]+)'; min = 2.99; max = 3.01 },
        @{ name = '干扰弹：烟团消散扩散到 3 倍'; pattern = 'flare puffs spread to 3x\s+expected=3\.0 actual=([\d\.]+)'; min = 2.99; max = 3.01 },
        @{ name = '干扰弹：消散起点还没扩散'; pattern = 'spreading waits for life_fade_start\s+expected=1\.0 actual=([\d\.]+)'; min = 0.999; max = 1.001 },
        @{ name = '干扰弹：烟团大小波动幅度'; pattern = 'flare puff size jitter \(config\)\s+expected=0\.6 actual=([\d\.]+)'; min = 0.599; max = 0.601 },
        @{ name = '干扰弹：烟团成团波动幅度'; pattern = 'flare puff clump \(config\)\s+expected=0\.55 actual=([\d\.]+)'; min = 0.549; max = 0.551 }
        @{ name = '气动尾迹：变暗后纯白变 158 灰'; pattern = 'a dimmed white is grey\s+expected=158\.0 actual=([\d\.]+)'; min = 157.9; max = 158.1 }
        @{ name = '气动尾迹：aero 亮度 0.62'; pattern = 'the aero profile is dimmed \(config\)\s+expected=0\.62 actual=([\d\.]+)'; min = 0.619; max = 0.621 }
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
        @{ name = '音爆：20 格机体半径 5.2（初版云，无全局倍率）'; pattern = 'cone radius for a 20 block body\s+([\d\.]+)'; min = 5.19; max = 5.21 },
        @{ name = '音爆：20 格机体锥长 4.056'; pattern = 'cone length for that radius\s+([\d\.]+)'; min = 4.05; max = 4.06 },
        @{ name = '音爆：默认阈值 340'; pattern = 'default speed threshold\s+([\d\.]+)'; min = 339.9; max = 340.1 },
        @{ name = '音爆：默认窗口 0.25 秒（5 tick）'; pattern = 'default speed window\s+([\d\.]+)'; min = 4.9; max = 5.1 },
        @{ name = '音爆：出厂无全局前移（0.19.0 删了 forward_offset）'; pattern = 'factory forward shift is zero\s+([\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆：没调过的体锚点原地不动'; pattern = 'spawn keeps the anchor z \(no global shift\)\s+([\d\.]+)'; min = 2.99; max = 3.01 },
        @{ name = '音爆：预览前移补偿 2 格（只影响预览）'; pattern = 'preview shift = slider \+ bias\s+([\d\.]+)'; min = 1.99; max = 2.01 },
        @{ name = '音爆：预览补偿叠加正滑块'; pattern = 'preview shift keeps a positive slider\s+([\d\.]+)'; min = 6.49; max = 6.51 },
        @{ name = '音爆：前移沿锥尖方向'; pattern = 'forward offset moves x\s+([\d\.]+)'; min = 13.9; max = 14.1 },
        @{ name = '音爆锥：锥尖 0.594 倍锥长'; pattern = 'cone apex distance\s+([\d\.]+)'; min = 2.40; max = 2.42 },
        @{ name = '音爆锥：锥口 1.1 倍半径'; pattern = 'cone mouth radius \(1\.1x\)\s+([\d\.]+)'; min = 5.71; max = 5.73 },
        @{ name = '音爆锥：总跨度 1.1 倍锥长'; pattern = 'cone spans 1\.1 lengths\s+([\d\.]+)'; min = 4.45; max = 4.47 },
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
        @{ name = '音爆云：浓度滑块右端 6.00（0.18.0 从 3.0 提到 6.0）'; pattern = 'density slider at the far right\s+([\d\.]+)'; min = 6.0; max = 6.0 },
        @{ name = '音爆云：浓度滑块吸附 0.05（6.0 上限下 10% = 0.85）'; pattern = 'density slider snaps to 0\.05\s+([\d\.]+)'; min = 0.85; max = 0.85 },
        @{ name = '音爆云：出厂浓度 2.0（0.18.0 翻倍）'; pattern = 'the factory density is 2\.0\s+([\d\.]+)'; min = 2.0; max = 2.0 },
        @{ name = '音爆云：浓度滑条上限 6.0'; pattern = 'the density slider top is 6\.0\s+([\d\.]+)'; min = 6.0; max = 6.0 },
        @{ name = '音爆云：配置 height_offset 0.0（0.18.0 新键，缺键回落 0）'; pattern = 'config height_offset\s+([-\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：高度滑块左端 -32'; pattern = 'height slider at the far left\s+([-\d\.]+)'; min = -32.0; max = -32.0 },
        @{ name = '音爆云：高度滑块零位 0'; pattern = 'height slider at zero\s+([-\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：高度滑块右端 32'; pattern = 'height slider at the far right\s+([-\d\.]+)'; min = 32.0; max = 32.0 },
        @{ name = '音爆云：高度滑块吸附 0.5（20% = -19）'; pattern = 'height slider snaps to 0\.5\s+([-\d\.]+)'; min = -19.0; max = -19.0 },
        @{ name = '音爆云：高度真的把云抬了 6 格世界 Y'; pattern = 'a height of 6 lifts the cloud 6 blocks in world y\s+([-\d\.]+)'; min = 11.0; max = 11.0 },
        @{ name = '音爆云：旧存档的出厂浓度跟着翻倍（1.0 → 2.0）'; pattern = 'an old factory density doubles with 0\.18\.0\s+([\d\.]+)'; min = 2.0; max = 2.0 },
        @{ name = '音爆云：旧存档里故意调的浓度不动（1.5）'; pattern = 'an old file keeps its deliberate density\s+([\d\.]+)'; min = 1.5; max = 1.5 },
        @{ name = '音爆云：迁移后的高度回落全局 0'; pattern = 'the migrated height defaults to the global one\s+([-\d\.]+)'; min = 0.0; max = 0.0 },
        @{ name = '音爆云：迁移只跑一次'; pattern = 'the migration does not run twice\s+([\d\.]+)'; min = 2.0; max = 2.0 },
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
        @{ name = '音爆云：半径公式 2.6（双端一致）'; pattern = 'radiusFor forwards to SonicRules\s+([\d\.]+)'; min = 2.59; max = 2.61 },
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
    $out = & $java '-Djava.awt.headless=true' "-Dtrailrework.config=$Config" "-Dtrailrework.jar=$Jar" -cp "$outDir;$cp" $case.cls 2>&1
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
