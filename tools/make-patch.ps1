# 一键生成 APK 增量补丁（Windows PowerShell 5+）
#
# 用法（旧包省略时自动用 tools/incremental/previous/ 里唯一的 APK）：
#   .\tools\make-patch.ps1 -New D:\new\YGOMobile_3.14.1.apk `
#       -PatchUrl https://files.ygom.top/files/YGOMobile_3.14.0fix2_to_3.14.1.patch
#   .\tools\make-patch.ps1 -Old D:\old\YGOMobile_3.14.0fix2.apk -New D:\new\YGOMobile_3.14.1.apk
#
# 旧包约定：把上一版“发布包”（用户手机上实际装的那一份，CI 里 apksigner 签完的最终文件）
# 放进 tools/incremental/previous/，只放一个；脚本会自动解析它的 versionName 与 sha256。
# 判断旧包有没有放错：
#   1) versionName 与 -From 一致（脚本自动核对）；
#   2) sha256 与新版 ver_code.json 里 incremental.from_sha256 一致（用 -FromSha256 核对）；
#   3) 生成后自检：补丁还原出的包与新包 sha256 一致（工具默认做）。
# 旧包与手机上的包不一致时，客户端会拒绝增量、改下完整包。
#
# 输出：补丁文件（默认 <新APK>.patch）与 ver_code.json 的 incremental 片段（<补丁>.json）。

param(
    # 上一版发布 APK；省略时用 tools/incremental/previous/ 里唯一的 APK
    [string]$Old = "",
    [Parameter(Mandatory = $true)][string]$New,
    [string]$Out = "",
    [string]$PatchUrl = "",
    [string]$From = "",
    [string]$Version = "",
    [string]$Json = "",
    # 选填：预期的旧包 sha256（新版 ver_code.json 里 incremental.from_sha256 的值）
    [string]$FromSha256 = ""
)

$ErrorActionPreference = "Stop"

$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$source = Join-Path $here "incremental\IncrementalPatchTool.java"
$build = Join-Path $here "incremental\.build"
$previousDir = Join-Path $here "incremental\previous"

if (-not (Test-Path $source)) {
    throw "找不到 $source"
}
if (-not $Old) {
    if (-not (Test-Path $previousDir)) {
        New-Item -ItemType Directory -Path $previousDir | Out-Null
        throw "没有指定 -Old：把上一版发布 APK 放进 $previousDir（只放一个），或直接传 -Old"
    }
    $candidates = @(Get-ChildItem $previousDir -File -Filter *.apk)
    if ($candidates.Count -eq 0) {
        throw "没有指定 -Old，且 $previousDir 里没有 APK：把上一版发布 APK 放进去（只放一个），或直接传 -Old"
    }
    if ($candidates.Count -gt 1) {
        throw "没有指定 -Old，且 $previousDir 里有 $($candidates.Count) 个 APK：用 -Old 指定要对比的那一个"
    }
    $Old = $candidates[0].FullName
    Write-Host "使用 $previousDir 里的旧包：$Old"
}
if (-not (Test-Path $Old)) {
    throw "旧 APK 不存在：$Old"
}
if (-not (Test-Path $New)) {
    throw "新 APK 不存在：$New"
}
if (-not $Out) {
    $Out = "$New.patch"
}
if (-not $Json) {
    $Json = "$Out.json"
}

function Find-JdkTool([string]$name) {
    if ($env:JAVA_HOME) {
        $candidate = Join-Path $env:JAVA_HOME "bin\$name.exe"
        if (Test-Path $candidate) {
            return $candidate
        }
    }
    $command = Get-Command $name -ErrorAction SilentlyContinue
    if ($command) {
        return $command.Source
    }
    return $null
}

$javac = Find-JdkTool "javac"
$java = Find-JdkTool "java"
if (-not $javac -or -not $java) {
    throw "找不到 javac/java：请设置 JAVA_HOME（Gradle 能编译就已有 JDK），或把 JDK 的 bin 加进 PATH"
}

function Find-Aapt2 {
    $sdk = $env:ANDROID_HOME
    if (-not $sdk) { $sdk = $env:ANDROID_SDK_ROOT }
    if (-not $sdk) {
        $localProps = Join-Path (Split-Path -Parent $here) "local.properties"
        if (Test-Path $localProps) {
            $line = Get-Content $localProps | Where-Object { $_ -match '^\s*sdk\.dir\s*=' } | Select-Object -First 1
            if ($line) {
                $sdk = $line.Substring($line.IndexOf('=') + 1).Trim()
                $sdk = $sdk.Replace('\\', '\').Replace('\:', ':')
            }
        }
    }
    if (-not $sdk) { return $null }
    $buildTools = Join-Path $sdk "build-tools"
    if (-not (Test-Path $buildTools)) { return $null }
    $dirs = Get-ChildItem $buildTools -Directory | Where-Object { $_.Name -match '^\d+(\.\d+)+$' }
    if (-not $dirs) { return $null }
    $latest = $dirs | Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
    $aapt2 = Join-Path $latest.FullName "aapt2.exe"
    if (Test-Path $aapt2) { return $aapt2 }
    return $null
}

# 打印 APK 的 sha256 与 versionName/versionCode（有 aapt2 才能解析版本）
function Show-Apk([string]$path, [string]$label) {
    $sha = (Get-FileHash $path -Algorithm SHA256).Hash.ToLower()
    $versionName = ""
    $versionCode = ""
    if ($aapt2) {
        #aapt2 遇到不规范的包会把警告写到 stderr；$ErrorActionPreference=Stop 时原生命令的 stderr 会中断脚本，这里临时放宽并合并捕获
        $oldEap = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        try {
            $dump = @(& $aapt2 dump badging $path 2>&1 | ForEach-Object { "$_" })
        } finally {
            $ErrorActionPreference = $oldEap
        }
        $line = $dump | Where-Object { $_ -match '^package:' } | Select-Object -First 1
        if ($line) {
            $m = [regex]::Match($line, "versionCode='([^']*)'")
            if ($m.Success) { $versionCode = $m.Groups[1].Value }
            $m = [regex]::Match($line, "versionName='([^']*)'")
            if ($m.Success) { $versionName = $m.Groups[1].Value }
        }
    }
    Write-Host ("{0}：{1}" -f $label, $path)
    Write-Host ("  sha256：{0}" -f $sha)
    if ($versionName -or $versionCode) {
        Write-Host ("  versionName：{0}，versionCode：{1}" -f $versionName, $versionCode)
    }
    return [pscustomobject]@{ Sha256 = $sha; VersionName = $versionName; VersionCode = $versionCode }
}

$aapt2 = Find-Aapt2
if (-not $aapt2) {
    Write-Host "提示：没找到 aapt2，跳过 APK 版本名解析；旧包是否放错请用 -FromSha256 核对"
}
Write-Host "核对旧包与新包："
$oldInfo = Show-Apk $Old "旧包"
$newInfo = Show-Apk $New "新包"
if ($FromSha256 -and $oldInfo.Sha256 -ne $FromSha256.ToLower()) {
    throw "旧包 sha256 是 $($oldInfo.Sha256)，与 -FromSha256 给的 $FromSha256 不一致：这不是要升级的那一版，客户端会拒绝增量"
}
if ($From -and $oldInfo.VersionName -and $oldInfo.VersionName -ne $From) {
    throw "旧包的 versionName 是 $($oldInfo.VersionName)，-From 给的是 $From：放错旧包会让客户端拒绝增量"
}
if (-not $From -and $oldInfo.VersionName) {
    $From = $oldInfo.VersionName
    Write-Host "incremental.from 用旧包的 versionName：$From"
}
if (-not $Version -and $newInfo.VersionName) {
    $Version = $newInfo.VersionName
}

if (-not (Test-Path $build)) {
    New-Item -ItemType Directory -Path $build | Out-Null
}

Write-Host "编译补丁工具..."
& $javac -encoding UTF-8 -d $build $source
if ($LASTEXITCODE -ne 0) {
    throw "javac 编译失败（退出码 $LASTEXITCODE）"
}

$javaArgs = @(
    "-cp", $build, "IncrementalPatchTool",
    "--old", $Old,
    "--new", $New,
    "--out", $Out,
    "--json", $Json
)
if ($PatchUrl) { $javaArgs += @("--patch-url", $PatchUrl) }
if ($From) { $javaArgs += @("--from", $From) }
if ($Version) { $javaArgs += @("--version", $Version) }

Write-Host "生成补丁..."
& $java @javaArgs
if ($LASTEXITCODE -ne 0) {
    throw "生成补丁失败（退出码 $LASTEXITCODE）"
}

Write-Host ""
Write-Host "补丁：$Out"
Write-Host "JSON：$Json"
Write-Host "下一步：上传补丁，把 $Json 里的 incremental 合并进 ver_code.json（from_sha256 就是旧包的 sha256）"
