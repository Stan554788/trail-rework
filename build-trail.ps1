# ============================================================================
#  trail_rework  编译 + 打包脚本
#  用法（在本文件所在目录打开 PowerShell）：
#      powershell -NoProfile -ExecutionPolicy Bypass -File .\build-trail.ps1
#      powershell ... -File .\build-trail.ps1 -Jdk "C:\Java\jdk-21" -Libs "D:\mc\.minecraft\libraries"
#  产物：dist\trail_rework-<Version>.jar
# ============================================================================
param(
    # JDK 21 根目录（其下必须有 bin\javac.exe）；默认取 JAVA_HOME
    [string]$Jdk = '',
    # Minecraft 的 libraries 目录（递归收集其中所有 .jar 当 classpath）
    # libraries 目录：用 -Libs 或环境变量 MC_LIBS 指定（没有默认值）
    [string]$Libs = $env:MC_LIBS,
    # 输出 jar 的版本号（只影响文件名，不改 neoforge.mods.toml 里的版本）
    [string]$Version = '0.16.2'
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$proj = Join-Path $root 'trail_rework'
$src  = Join-Path $proj 'src\main\java'
$res  = Join-Path $proj 'src\main\resources'
$cls  = Join-Path $root 'build\trail_classes'
$dist = Join-Path $root 'dist'

# ---- 定位 JDK -------------------------------------------------------------
# 顺序：$Jdk 参数 → %JAVA_HOME% → PATH 上的 java/javac → 报错
if (-not $Jdk -and $env:JAVA_HOME) {
    if (Test-Path (Join-Path $env:JAVA_HOME 'bin\javac.exe')) { $Jdk = $env:JAVA_HOME }
}
if (-not $Jdk) {
    $found = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($found) { $Jdk = Split-Path (Split-Path $found.Source -Parent) -Parent }
}
$javac = if ($Jdk) { Join-Path $Jdk 'bin\javac.exe' } else { $null }
if (-not $javac -or -not (Test-Path $javac)) {
    throw "找不到 javac.exe。请用 -Jdk 指定 JDK 21 根目录，例如：-Jdk `"C:\Program Files\Java\jdk-21`"。当前值：'$Jdk'"
}
& $javac -version

# ---- 定位依赖 jar ---------------------------------------------------------
if (-not (Test-Path $Libs)) {
    throw "找不到 libraries 目录：$Libs。请用 -Libs 指定 Minecraft 启动器的 libraries 目录（含 net\neoforged\... 与 net\minecraft\...）。"
}
$jars = Get-ChildItem $Libs -Recurse -File -Filter *.jar |
        Where-Object { $_.FullName -notmatch 'natives-windows|sources|javadoc' }
if ($jars.Count -lt 10) {
    throw "在 $Libs 下只找到 $($jars.Count) 个 jar，看起来不是完整的 libraries 目录。"
}
# NeoForge 的 -client.jar 里带着被 patch 过的 vanilla 类（例如 ShaderInstance 多一个
# (ResourceProvider, ResourceLocation, VertexFormat) 构造器），游戏里跑的就是这份。必须排在 vanilla
# 的 client jar 前面，否则 javac 会挑到未 patch 的旧签名，编出来的代码在游戏里找不到方法。
$neoforge = @($jars | Where-Object { $_.FullName -match '\\net\\neoforged\\neoforge\\' -and $_.Name -like '*-client.jar' })
$neoforgeAll = @($jars | Where-Object { $_.FullName -match '\\net\\neoforged\\neoforge\\' })
$rest = @($jars | Where-Object { $_.FullName -notmatch '\\net\\neoforged\\neoforge\\' })
$jars = @($neoforge + $neoforgeAll + $rest | Select-Object -Unique)
$cp = ($jars.FullName) -join ';'
Write-Host "JDK   : $Jdk"
Write-Host "libs  : $Libs ($($jars.Count) jars)"

# ---- 编译 -----------------------------------------------------------------
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

if (-not (Test-Path $src)) { throw "找不到源码目录：$src" }
if (Test-Path $cls) { Remove-Item $cls -Recurse -Force }
New-Item -ItemType Directory -Force -Path $cls | Out-Null

$srcs = @(Get-ChildItem $src -Recurse -File -Filter *.java | ForEach-Object { $_.FullName })
if ($srcs.Count -eq 0) { throw "在 $src 下没有找到 .java 文件" }

& $javac -proc:none -nowarn -encoding UTF-8 -cp $cp -d $cls $srcs
if ($LASTEXITCODE -ne 0) { throw "javac 编译失败（exit $LASTEXITCODE）" }
Write-Host "已编译 $($srcs.Count) 个源文件"

# ---- 打包 -----------------------------------------------------------------
New-Item -ItemType Directory -Force -Path $dist | Out-Null
$out = Join-Path $dist "trail_rework-$Version.jar"
if (Test-Path $out) { Remove-Item $out -Force }

$fs = [System.IO.File]::Open($out, [System.IO.FileMode]::Create)
$zip = New-Object System.IO.Compression.ZipArchive($fs, [System.IO.Compression.ZipArchiveMode]::Create)
try {
    $count = 0
    foreach ($f in (Get-ChildItem $cls -Recurse -File -Filter *.class)) {
        $rel = $f.FullName.Substring($cls.Length + 1).Replace('\', '/')
        $e = $zip.CreateEntry($rel, [System.IO.Compression.CompressionLevel]::Optimal)
        $os = $e.Open(); $bytes = [System.IO.File]::ReadAllBytes($f.FullName); $os.Write($bytes, 0, $bytes.Length); $os.Dispose(); $count++
    }
    foreach ($f in (Get-ChildItem $res -Recurse -File)) {
        $rel = $f.FullName.Substring($res.Length + 1).Replace('\', '/')
        $e = $zip.CreateEntry($rel, [System.IO.Compression.CompressionLevel]::Optimal)
        $os = $e.Open(); $bytes = [System.IO.File]::ReadAllBytes($f.FullName); $os.Write($bytes, 0, $bytes.Length); $os.Dispose(); $count++
    }
} finally {
    $zip.Dispose(); $fs.Dispose()
}
Write-Host "已打包 $count 个条目 -> $out ($((Get-Item $out).Length) 字节)"
