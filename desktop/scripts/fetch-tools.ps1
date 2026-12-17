param(
    [string]$ToolsDir = "",
    [string]$SourceDir = "",
    [switch]$VerifyOnly,
    [switch]$Force
)

$ErrorActionPreference = "Stop"

$desktopRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($ToolsDir)) {
    $ToolsDir = Join-Path $desktopRoot "tools"
} elseif (-not [System.IO.Path]::IsPathRooted($ToolsDir)) {
    $ToolsDir = Join-Path (Get-Location).Path $ToolsDir
}

if ([string]::IsNullOrWhiteSpace($SourceDir) -and -not [string]::IsNullOrWhiteSpace($env:XIAOPANG_TOOLS_DIR)) {
    $SourceDir = $env:XIAOPANG_TOOLS_DIR
}

$expected = [ordered]@{
    "yt-dlp.exe" = [ordered]@{
        Version = "2026.12.06"
        Sha256  = "ac8abef21e2c2a6a341cff7969b05497aad40390b22beb5ab1bd1cdcf8792df5"
        Source  = "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.06/yt-dlp.exe"
        License = "Unlicense"
    }
    "ffmpeg.exe" = [ordered]@{
        Version = "9.1-essentials_build"
        Sha256  = "ed8f66cb877087a96f5bbb40a2944f0e764f2ad8870d5cb647360d912e62bc07"
        Source  = "https://github.com/GyanD/codexffmpeg/releases/download/9.1/ffmpeg-9.1-essentials_build.zip"
        License = "GPL-3.0-or-later"
    }
    "ffprobe.exe" = [ordered]@{
        Version = "9.1-essentials_build"
        Sha256  = "df0199f606faa88e9ad192732a7c3987acfb647663534c297772e17730611a08"
        Source  = "https://github.com/GyanD/codexffmpeg/releases/download/9.1/ffmpeg-9.1-essentials_build.zip"
        License = "GPL-3.0-or-later"
    }
}

$ffmpegZipUrl = "https://github.com/GyanD/codexffmpeg/releases/download/9.1/ffmpeg-9.1-essentials_build.zip"
$ffmpegZipSha256 = "b9bbbb3acece000cbeec994f856649354e52c773807841e78908374b24d658fd"

function Get-Sha256Hex([string]$Path) {
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Ensure-Directory([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path)) {
        New-Item -ItemType Directory -Path $Path -Force | Out-Null
    }
}

function Test-ToolReady([string]$TargetPath, [string]$ExpectedSha256, [string]$ToolName) {
    if (-not (Test-Path -LiteralPath $TargetPath)) {
        return $false
    }
    $actual = Get-Sha256Hex $TargetPath
    if ($actual -eq $ExpectedSha256) {
        return $true
    }
    if (-not $Force) {
        throw "工具 $ToolName 校验失败：$TargetPath 期望 SHA-256=$ExpectedSha256，实际=$actual。如确认需覆盖请移除该文件或传入 -Force。"
    }
    Write-Warning "工具 $ToolName 哈希不一致（实际 $actual），将按 -Force 重新覆盖。"
    return $false
}

function Copy-FromSourceIfAvailable([string]$Name) {
    if ([string]::IsNullOrWhiteSpace($SourceDir)) {
        return $false
    }
    $candidate = Join-Path $SourceDir $Name
    if (-not (Test-Path -LiteralPath $candidate)) {
        return $false
    }
    $actual = Get-Sha256Hex $candidate
    $want = $expected[$Name].Sha256
    if ($actual -ne $want) {
        throw "本地源目录中的 $Name 校验失败：$candidate 期望 SHA-256=$want，实际=$actual。"
    }
    Ensure-Directory $ToolsDir
    $dest = Join-Path $ToolsDir $Name
    if ([System.IO.Path]::GetFullPath($candidate) -ne [System.IO.Path]::GetFullPath($dest)) {
        Copy-Item -LiteralPath $candidate -Destination $dest -Force
    }
    Write-Host "==> Verified & staged local $Name ($($expected[$Name].Version)) from $SourceDir"
    return $true
}

function Download-VerifiedFile([string]$Url, [string]$Destination, [string]$ExpectedSha256, [string]$Label) {
    $tmp = "$Destination.tmp.$([Guid]::NewGuid().ToString('N'))"
    try {
        Write-Host "==> Downloading $Label from $Url ..."
        [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12 -bor [Net.SecurityProtocolType]::Tls13
        Invoke-WebRequest -Uri $Url -OutFile $tmp -UseBasicParsing -TimeoutSec 300
        $actual = Get-Sha256Hex $tmp
        if ($actual -ne $ExpectedSha256) {
            throw "$Label SHA-256 校验失败！来源：$Url，期望：$ExpectedSha256，实际：$actual"
        }
        if (Test-Path -LiteralPath $Destination) {
            Remove-Item -LiteralPath $Destination -Force
        }
        Move-Item -LiteralPath $tmp -Destination $Destination -Force
        Write-Host "==> Verified $Label SHA-256: $actual"
    }
    finally {
        if (Test-Path -LiteralPath $tmp) {
            Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue
        }
    }
}

Ensure-Directory $ToolsDir

$needYtDlp = -not (Test-ToolReady (Join-Path $ToolsDir "yt-dlp.exe") $expected["yt-dlp.exe"].Sha256 "yt-dlp.exe")
$needFfmpeg = -not (Test-ToolReady (Join-Path $ToolsDir "ffmpeg.exe") $expected["ffmpeg.exe"].Sha256 "ffmpeg.exe")
$needFfprobe = -not (Test-ToolReady (Join-Path $ToolsDir "ffprobe.exe") $expected["ffprobe.exe"].Sha256 "ffprobe.exe")

if ($needYtDlp) {
    $needYtDlp = -not (Copy-FromSourceIfAvailable "yt-dlp.exe")
}
if ($needFfmpeg) {
    $needFfmpeg = -not (Copy-FromSourceIfAvailable "ffmpeg.exe")
}
if ($needFfprobe) {
    $needFfprobe = -not (Copy-FromSourceIfAvailable "ffprobe.exe")
}

if ($VerifyOnly) {
    $missing = @()
    if ($needYtDlp) { $missing += "yt-dlp.exe (SHA-256 $($expected['yt-dlp.exe'].Sha256))" }
    if ($needFfmpeg) { $missing += "ffmpeg.exe (SHA-256 $($expected['ffmpeg.exe'].Sha256))" }
    if ($needFfprobe) { $missing += "ffprobe.exe (SHA-256 $($expected['ffprobe.exe'].Sha256))" }
    if ($missing.Count -gt 0) {
        throw "工具校验未通过（-VerifyOnly 模式不联网下载），$ToolsDir 缺少：$($missing -join ', ')。请先运行 .\scripts\fetch-tools.ps1 或通过 -SourceDir 提供已校验二进制。"
    }
    Write-Host "==> All desktop tools verified in $ToolsDir"
    exit 0
}

if ($needYtDlp) {
    $ytDest = Join-Path $ToolsDir "yt-dlp.exe"
    Download-VerifiedFile -Url $expected["yt-dlp.exe"].Source -Destination $ytDest -ExpectedSha256 $expected["yt-dlp.exe"].Sha256 -Label "yt-dlp $($expected['yt-dlp.exe'].Version)"
}

if ($needFfmpeg -or $needFfprobe) {
    $workTmp = Join-Path ([System.IO.Path]::GetTempPath()) ("xiaopang-ffmpeg-" + [Guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $workTmp -Force | Out-Null
    try {
        $zipFile = Join-Path $workTmp "ffmpeg-9.1-essentials_build.zip"
        $extractDir = Join-Path $workTmp "unzipped"
        Download-VerifiedFile -Url $ffmpegZipUrl -Destination $zipFile -ExpectedSha256 $ffmpegZipSha256 -Label "ffmpeg 9.1-essentials_build.zip"
        Write-Host "==> Extracting ffmpeg & ffprobe..."
        Expand-Archive -LiteralPath $zipFile -DestinationPath $extractDir -Force

        $ffmpegBin = Get-ChildItem -LiteralPath $extractDir -Recurse -Filter "ffmpeg.exe" -File | Select-Object -First 1
        $ffprobeBin = Get-ChildItem -LiteralPath $extractDir -Recurse -Filter "ffprobe.exe" -File | Select-Object -First 1
        $licenseFile = Get-ChildItem -LiteralPath $extractDir -Recurse -Filter "LICENSE" -File | Select-Object -First 1
        if ($null -eq $ffmpegBin -or $null -eq $ffprobeBin) {
            throw "压缩包结构异常：未在 $ffmpegZipUrl 中找到 ffmpeg.exe 或 ffprobe.exe"
        }

        foreach ($pair in @(
            @{ File = $ffmpegBin; Name = "ffmpeg.exe" },
            @{ File = $ffprobeBin; Name = "ffprobe.exe" }
        )) {
            $actual = Get-Sha256Hex $pair.File.FullName
            $want = $expected[$pair.Name].Sha256
            if ($actual -ne $want) {
                throw "解压后的 $($pair.Name) 校验失败！期望：$want，实际：$actual"
            }
            Copy-Item -LiteralPath $pair.File.FullName -Destination (Join-Path $ToolsDir $pair.Name) -Force
            Write-Host "==> Verified & staged $($pair.Name) ($($expected[$pair.Name].Version)): $actual"
        }

        if ($null -ne $licenseFile) {
            Copy-Item -LiteralPath $licenseFile.FullName -Destination (Join-Path $ToolsDir "ffmpeg-LICENSE.txt") -Force
        }
    }
    finally {
        if (Test-Path -LiteralPath $workTmp) {
            Remove-Item -LiteralPath $workTmp -Recurse -Force -ErrorAction SilentlyContinue
        }
    }
}

foreach ($name in $expected.Keys) {
    $path = Join-Path $ToolsDir $name
    $actual = Get-Sha256Hex $path
    if ($actual -ne $expected[$name].Sha256) {
        throw "最终复核失败：$path SHA-256=$actual，期望=$($expected[$name].Sha256)"
    }
    Write-Host ("==> Ready: {0} | version={1} | license={2} | sha256={3}" -f $path, $expected[$name].Version, $expected[$name].License, $actual)
}
