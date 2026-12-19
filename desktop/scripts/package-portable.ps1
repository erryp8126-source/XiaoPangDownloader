param(
    [switch]$SelfContained,
    [switch]$Offline,
    [switch]$NoZip,
    [switch]$FetchTools,
    [string]$OutputRoot = "dist",
    [string]$ToolsDir = ""
)

$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
Set-Location $repoRoot

function Resolve-DotNet8Sdk {
    $candidates = New-Object System.Collections.Generic.List[string]
    if (-not [string]::IsNullOrWhiteSpace($env:DOTNET_ROOT)) {
        $candidates.Add((Join-Path $env:DOTNET_ROOT "dotnet.exe"))
    }
    $pathCmd = Get-Command dotnet -ErrorAction SilentlyContinue
    if ($null -ne $pathCmd) {
        $candidates.Add($pathCmd.Source)
    }
    if (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
        $candidates.Add((Join-Path $env:USERPROFILE ".dotnet\dotnet.exe"))
    }
    $candidates.Add("C:\Program Files\dotnet\dotnet.exe")

    foreach ($exe in ($candidates | Where-Object { -not [string]::IsNullOrWhiteSpace($_) } | Select-Object -Unique)) {
        if (-not (Test-Path -LiteralPath $exe)) { continue }
        $sdkLines = & $exe --list-sdks 2>$null
        if ($LASTEXITCODE -eq 0 -and ($sdkLines | Where-Object { $_ -match '^8\.' })) {
            $rootDir = Split-Path -Parent $exe
            $env:DOTNET_ROOT = $rootDir
            if (-not (($env:PATH -split ';') -contains $rootDir)) {
                $env:PATH = "$rootDir;$env:PATH"
            }
            return $exe
        }
    }

    throw "未找到 .NET 8 SDK（已检查 DOTNET_ROOT、PATH、%USERPROFILE%\.dotnet 与系统目录；仅含 Runtime 的主机无法编译）。请安装 .NET 8 SDK 后重试。"
}

function Get-Sha256Hex([string]$Path) {
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

$dotnetExe = Resolve-DotNet8Sdk
Write-Host "==> Using .NET 8 SDK: $dotnetExe"

$resolvedToolsDir = if ([string]::IsNullOrWhiteSpace($ToolsDir)) {
    Join-Path $repoRoot "tools"
} elseif ([System.IO.Path]::IsPathRooted($ToolsDir)) {
    $ToolsDir
} else {
    Join-Path $repoRoot $ToolsDir
}

$repoLicensesDir = Join-Path $repoRoot "licenses"
$fetchScript = Join-Path $PSScriptRoot "fetch-tools.ps1"
if (-not (Test-Path -LiteralPath $fetchScript)) {
    throw "缺少工具校验脚本：$fetchScript"
}

if ($FetchTools) {
    if ($Offline) {
        throw "不能同时传入 -Offline 与 -FetchTools；离线模式下请先通过本地目录准备 desktop\tools\{yt-dlp,ffmpeg,ffprobe}.exe 与许可证材料。"
    }
    & $fetchScript -ToolsDir $resolvedToolsDir -LicensesDir $repoLicensesDir
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
} else {
    & $fetchScript -ToolsDir $resolvedToolsDir -LicensesDir $repoLicensesDir -VerifyOnly
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

$distDir = if ([System.IO.Path]::IsPathRooted($OutputRoot)) {
    $OutputRoot
} else {
    Join-Path $repoRoot $OutputRoot
}
$stageName = "XiaoPangDownloader-win-x64-portable"
$stageDir = Join-Path $distDir $stageName
$zipPath = Join-Path $distDir "$stageName.zip"
$projPath = Join-Path $repoRoot "src\XiaoPang.Desktop\XiaoPang.Desktop.csproj"

if (Test-Path -LiteralPath $stageDir) {
    Remove-Item -LiteralPath $stageDir -Recurse -Force
}
New-Item -ItemType Directory -Path $stageDir -Force | Out-Null

$nugetPackagesDir = if (-not [string]::IsNullOrWhiteSpace($env:NUGET_PACKAGES)) {
    $env:NUGET_PACKAGES
} elseif (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
    Join-Path $env:USERPROFILE ".nuget\packages"
} else {
    ""
}

$selfContainedArg = if ($SelfContained) { "true" } else { "false" }
$restoreArgs = New-Object System.Collections.Generic.List[string]
$restoreArgs.Add("restore")
$restoreArgs.Add($projPath)
$restoreArgs.Add("-p:SelfContained=$selfContainedArg")
$restoreArgs.Add("-p:NuGetAudit=false")
if ($SelfContained) {
    # Self-contained builds need RID-specific Microsoft.*.App.Runtime.win-x64 packs during restore.
    $restoreArgs.Add("-r")
    $restoreArgs.Add("win-x64")
}

if ($Offline) {
    if ([string]::IsNullOrWhiteSpace($nugetPackagesDir) -or -not (Test-Path -LiteralPath $nugetPackagesDir)) {
        throw "显式离线恢复（-Offline）失败：本地 NuGet 缓存目录不存在（$nugetPackagesDir）。请先联网恢复或准备本地包缓存，或去掉 -Offline 参数。"
    }
    Write-Host "==> Restoring XiaoPang.Desktop in explicit offline mode from: $nugetPackagesDir"
    $restoreArgs.Add("--source")
    $restoreArgs.Add($nugetPackagesDir)
} else {
    Write-Host "==> Restoring XiaoPang.Desktop from standard NuGet source (api.nuget.org) + local cache ($nugetPackagesDir)..."
    $restoreArgs.Add("--source")
    $restoreArgs.Add("https://api.nuget.org/v3/index.json")
}

& $dotnetExe @restoreArgs
if ($LASTEXITCODE -ne 0) {
    $modeHint = if ($Offline) { "（当前为 -Offline 离线模式）" } else { "（请检查网络连接或本地 NuGet 缓存）" }
    throw "dotnet restore 失败，退出码：$LASTEXITCODE$modeHint"
}

Write-Host "==> Publishing XiaoPang.Desktop (win-x64, self-contained=$selfContainedArg)..."
$publishArgs = @(
    "publish", $projPath,
    "-c", "Release",
    "-r", "win-x64",
    "--self-contained", $selfContainedArg,
    "--no-restore",
    "-p:PublishSingleFile=false",
    "-p:DebugType=none",
    "-p:DebugSymbols=false",
    "-p:NuGetAudit=false",
    "-o", $stageDir
)
& $dotnetExe @publishArgs
if ($LASTEXITCODE -ne 0) {
    throw "dotnet publish 失败，退出码：$LASTEXITCODE"
}

# 同步已核验工具与第三方许可证材料至输出 tools\（即使传入自定义 -ToolsDir 或本地仅预置三个 .exe）
$stageToolsDir = Join-Path $stageDir "tools"
if (-not (Test-Path -LiteralPath $stageToolsDir)) {
    New-Item -ItemType Directory -Path $stageToolsDir -Force | Out-Null
}
foreach ($toolBin in @("yt-dlp.exe", "ffmpeg.exe", "ffprobe.exe")) {
    $srcBin = Join-Path $resolvedToolsDir $toolBin
    if (-not (Test-Path -LiteralPath $srcBin)) {
        throw "绿色包构建失败，缺少必需工具二进制：$srcBin"
    }
    Copy-Item -LiteralPath $srcBin -Destination (Join-Path $stageToolsDir $toolBin) -Force
}

$pinnedLicenseMap = [ordered]@{
    "yt-dlp-LICENSE.txt"             = @{ RepoFile = "yt-dlp-LICENSE.txt"; Sha256 = "7e12e5df4bae12cb21581ba157ced20e1986a0508dd10d0e8a4ab9a4cf94e85c" }
    "yt-dlp-THIRD_PARTY_LICENSES.txt" = @{ RepoFile = "yt-dlp-THIRD_PARTY_LICENSES.txt"; Sha256 = "510233b06ab5222b087d3384ac82ee3f369fde9991fb71e08175d88b72383584" }
    "GPL-3.0.txt"                    = @{ RepoFile = "GPL-3.0.txt"; Sha256 = "8ceb4b9ee5adedde47b31e975c1d90c73ad27b6b165a1dcd80c7c545eb65b903" }
    "ffmpeg-LICENSE.txt"             = @{ RepoFile = "GPL-3.0.txt"; Sha256 = "8ceb4b9ee5adedde47b31e975c1d90c73ad27b6b165a1dcd80c7c545eb65b903" }
}
foreach ($licTarget in $pinnedLicenseMap.Keys) {
    $spec = $pinnedLicenseMap[$licTarget]
    $inTools = Join-Path $resolvedToolsDir $licTarget
    $inRepo = Join-Path $repoLicensesDir $spec.RepoFile
    $srcLic = if (Test-Path -LiteralPath $inTools) {
        $inTools
    } elseif (Test-Path -LiteralPath $inRepo) {
        $inRepo
    } else {
        throw "绿色包构建失败，缺少第三方许可证材料：$licTarget（已检查 $inTools 与 $inRepo）。"
    }
    $dstLic = Join-Path $stageToolsDir $licTarget
    Copy-Item -LiteralPath $srcLic -Destination $dstLic -Force
    $actualSha = Get-Sha256Hex $dstLic
    if ($actualSha -ne $spec.Sha256) {
        throw "绿色包许可证材料 SHA-256 校验失败：$dstLic 期望=$($spec.Sha256)，实际=$actualSha"
    }
}

# 清理不应随绿色包分发的调试符号、运行数据与本地日志
Get-ChildItem -LiteralPath $stageDir -Recurse -Filter "*.pdb" -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue
foreach ($transientDir in @("data", "logs")) {
    $target = Join-Path $stageDir $transientDir
    if (Test-Path -LiteralPath $target) {
        Remove-Item -LiteralPath $target -Recurse -Force
    }
}

Copy-Item -LiteralPath (Join-Path $repoRoot "LICENSE") -Destination (Join-Path $stageDir "LICENSE") -Force
Copy-Item -LiteralPath (Join-Path $repoRoot "README.md") -Destination (Join-Path $stageDir "README.md") -Force
Copy-Item -LiteralPath (Join-Path $repoRoot "NOTICE.md") -Destination (Join-Path $stageDir "NOTICE.md") -Force

$requiredFiles = @(
    "XiaoPang.Desktop.exe",
    "WebView2Loader.dll",
    "LICENSE",
    "README.md",
    "NOTICE.md",
    "tools\yt-dlp.exe",
    "tools\ffmpeg.exe",
    "tools\ffprobe.exe",
    "tools\yt-dlp-LICENSE.txt",
    "tools\yt-dlp-THIRD_PARTY_LICENSES.txt",
    "tools\GPL-3.0.txt",
    "tools\ffmpeg-LICENSE.txt"
)
foreach ($rel in $requiredFiles) {
    $checkPath = Join-Path $stageDir $rel
    if (-not (Test-Path -LiteralPath $checkPath)) {
        throw "绿色包校验失败，缺少必需文件：$rel（可先运行 .\scripts\fetch-tools.ps1 获取并校验工具与许可证材料）。"
    }
}

if (-not $NoZip) {
    if (Test-Path -LiteralPath $zipPath) {
        Remove-Item -LiteralPath $zipPath -Force
    }
    Write-Host "==> Creating portable zip: $zipPath"
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [System.IO.Compression.ZipFile]::CreateFromDirectory(
        $stageDir,
        $zipPath,
        [System.IO.Compression.CompressionLevel]::Optimal,
        $true
    )
}

Write-Host "==> Portable package ready: $stageDir"
if (-not $NoZip) {
    $zipInfo = Get-Item -LiteralPath $zipPath
    Write-Host ("==> Zip archive ready: {0} ({1:N0} bytes)" -f $zipInfo.FullName, $zipInfo.Length)
}
