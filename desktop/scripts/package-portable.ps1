param(
    [switch]$SelfContained,
    [switch]$NoZip,
    [string]$OutputRoot = "dist"
)

$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
Set-Location $repoRoot

$dotnetExe = Join-Path $env:USERPROFILE ".dotnet\dotnet.exe"
if (-not (Test-Path $dotnetExe)) {
    $dotnetCmd = Get-Command dotnet -ErrorAction SilentlyContinue
    if ($null -eq $dotnetCmd) {
        throw "未找到 dotnet CLI，请确认已安装 .NET 8 SDK。"
    }
    $dotnetExe = $dotnetCmd.Source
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

if (Test-Path $stageDir) {
    Remove-Item -LiteralPath $stageDir -Recurse -Force
}
New-Item -ItemType Directory -Path $stageDir -Force | Out-Null

$selfContainedArg = if ($SelfContained) { "true" } else { "false" }
if (-not $SelfContained) {
    $localCache = Join-Path $env:USERPROFILE ".nuget\packages"
    Write-Host "==> Restoring XiaoPang.Desktop offline from local NuGet cache..."
    & $dotnetExe restore $projPath --source $localCache -p:SelfContained=false -p:NuGetAudit=false
    if ($LASTEXITCODE -ne 0) {
        throw "dotnet restore (offline) 失败，退出码：$LASTEXITCODE"
    }
}

Write-Host "==> Publishing XiaoPang.Desktop (win-x64, self-contained=$selfContainedArg)..."
$publishArgs = @(
    "publish", $projPath,
    "-c", "Release",
    "-r", "win-x64",
    "--self-contained", $selfContainedArg,
    "-p:PublishSingleFile=false",
    "-p:DebugType=none",
    "-p:DebugSymbols=false",
    "-p:NuGetAudit=false",
    "-o", $stageDir
)
if (-not $SelfContained) {
    $publishArgs += "--no-restore"
}
& $dotnetExe @publishArgs

if ($LASTEXITCODE -ne 0) {
    throw "dotnet publish 失败，退出码：$LASTEXITCODE"
}

# 清理不应随绿色包分发的调试符号、运行数据与本地日志
Get-ChildItem -LiteralPath $stageDir -Recurse -Filter "*.pdb" -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue
foreach ($transientDir in @("data", "logs")) {
    $target = Join-Path $stageDir $transientDir
    if (Test-Path $target) {
        Remove-Item -LiteralPath $target -Recurse -Force
    }
}

Copy-Item -LiteralPath (Join-Path $repoRoot "README.md") -Destination (Join-Path $stageDir "README.md") -Force
Copy-Item -LiteralPath (Join-Path $repoRoot "NOTICE.md") -Destination (Join-Path $stageDir "NOTICE.md") -Force

$requiredFiles = @(
    "XiaoPang.Desktop.exe",
    "WebView2Loader.dll",
    "tools\yt-dlp.exe",
    "tools\ffmpeg.exe",
    "tools\ffprobe.exe",
    "README.md",
    "NOTICE.md"
)
foreach ($rel in $requiredFiles) {
    $checkPath = Join-Path $stageDir $rel
    if (-not (Test-Path -LiteralPath $checkPath)) {
        throw "绿色包校验失败，缺少必需文件：$rel"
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
