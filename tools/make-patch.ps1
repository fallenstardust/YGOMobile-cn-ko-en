# 一键生成 APK 增量补丁（Windows PowerShell 5+）
#
# 用法：
#   .\tools\make-patch.ps1 -Old D:\old\YGOMobile_3.14.0fix2.apk -New D:\new\YGOMobile_3.14.1.apk `
#       -From 3.14.0fix2 -Version 3.14.1 `
#       -PatchUrl https://files.ygom.top/files/YGOMobile_3.14.0fix2_to_3.14.1.patch
#
# 输出：补丁文件（默认 <新APK>.patch）与 ver_code.json 的 incremental 片段（<补丁>.json）。
# 旧包必须与用户手机上已安装的发布包逐字节一致（同一份发布文件），否则客户端会拒绝增量，改下完整包。

param(
    [Parameter(Mandatory = $true)][string]$Old,
    [Parameter(Mandatory = $true)][string]$New,
    [string]$Out = "",
    [string]$PatchUrl = "",
    [string]$From = "",
    [string]$Version = "",
    [string]$Json = ""
)

$ErrorActionPreference = "Stop"

$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$source = Join-Path $here "incremental\IncrementalPatchTool.java"
$build = Join-Path $here "incremental\.build"

if (-not (Test-Path $source)) {
    throw "找不到 $source"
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
