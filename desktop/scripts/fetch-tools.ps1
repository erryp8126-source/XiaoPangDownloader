param(
    [string]$ToolsDir = "",
    [string]$SourceDir = "",
    [string]$LicensesDir = "",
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

if ([string]::IsNullOrWhiteSpace($LicensesDir)) {
    $LicensesDir = Join-Path $desktopRoot "licenses"
} elseif (-not [System.IO.Path]::IsPathRooted($LicensesDir)) {
    $LicensesDir = Join-Path (Get-Location).Path $LicensesDir
}

if ([string]::IsNullOrWhiteSpace($SourceDir) -and -not [string]::IsNullOrWhiteSpace($env:XIAOPANG_TOOLS_DIR)) {
    $SourceDir = $env:XIAOPANG_TOOLS_DIR
}

$expected = [ordered]@{
    "yt-dlp.exe" = [ordered]@{
        Version       = "2026.12.06"
        Sha256        = "ac8abef21e2c2a6a341cff7969b05497aad40390b22beb5ab1bd1cdcf8792df5"
        Source        = "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.06/yt-dlp.exe"
        SourceLicense = "Unlicense (https://github.com/yt-dlp/yt-dlp/blob/2026.12.06/LICENSE)"
        License       = "GPL-3.0-or-later (PyInstaller standalone executable combined work; yt-dlp source code is Unlicense)"
    }
    "ffmpeg.exe" = [ordered]@{
        Version       = "9.1-essentials_build"
        Sha256        = "ed8f66cb877087a96f5bbb40a2944f0e764f2ad8870d5cb647360d912e62bc07"
        Source        = "https://github.com/GyanD/codexffmpeg/releases/download/9.1/ffmpeg-9.1-essentials_build.zip"
        SourceLicense = "GPL-3.0-or-later"
        License       = "GPL-3.0-or-later"
    }
    "ffprobe.exe" = [ordered]@{
        Version       = "9.1-essentials_build"
        Sha256        = "df0199f606faa88e9ad192732a7c3987acfb647663534c297772e17730611a08"
        Source        = "https://github.com/GyanD/codexffmpeg/releases/download/9.1/ffmpeg-9.1-essentials_build.zip"
        SourceLicense = "GPL-3.0-or-later"
        License       = "GPL-3.0-or-later"
    }
}

$expectedLicenses = [ordered]@{
    "yt-dlp-LICENSE.txt" = [ordered]@{
        Sha256       = "7e12e5df4bae12cb21581ba157ced20e1986a0508dd10d0e8a4ab9a4cf94e85c"
        Source       = "https://raw.githubusercontent.com/yt-dlp/yt-dlp/2026.12.06/LICENSE"
        RepoFallback = "yt-dlp-LICENSE.txt"
        FromFfmpeg   = $false
    }
    "yt-dlp-THIRD_PARTY_LICENSES.txt" = [ordered]@{
        Sha256       = "510233b06ab5222b087d3384ac82ee3f369fde9991fb71e08175d88b72383584"
        Source       = "https://raw.githubusercontent.com/yt-dlp/yt-dlp/2026.12.06/THIRD_PARTY_LICENSES.txt"
        RepoFallback = "yt-dlp-THIRD_PARTY_LICENSES.txt"
        FromFfmpeg   = $false
    }
    "GPL-3.0.txt" = [ordered]@{
        Sha256       = "8ceb4b9ee5adedde47b31e975c1d90c73ad27b6b165a1dcd80c7c545eb65b903"
        Source       = "https://github.com/GyanD/codexffmpeg/releases/download/9.1/ffmpeg-9.1-essentials_build.zip"
        RepoFallback = "GPL-3.0.txt"
        FromFfmpeg   = $true
    }
    "ffmpeg-LICENSE.txt" = [ordered]@{
        Sha256       = "8ceb4b9ee5adedde47b31e975c1d90c73ad27b6b165a1dcd80c7c545eb65b903"
        Source       = "https://github.com/GyanD/codexffmpeg/releases/download/9.1/ffmpeg-9.1-essentials_build.zip"
        RepoFallback = "GPL-3.0.txt"
        FromFfmpeg   = $true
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

function Test-FileShaReady([string]$TargetPath, [string]$ExpectedSha256, [string]$ItemName) {
    if (-not (Test-Path -LiteralPath $TargetPath)) {
        return $false
    }
    $actual = Get-Sha256Hex $TargetPath
    if ($actual -eq $ExpectedSha256) {
        return $true
    }
    if (-not $Force) {
        throw "工具或证书材料 $ItemName 校验失败：$TargetPath 期望 SHA-256=$ExpectedSha256，实际=$actual。如确认需覆盖请移除该文件或传入 -Force。"
    }
    Write-Warning "文件 $ItemName 哈希不一致（实际 $actual），将按 -Force 重新覆盖。"
    return $false
}

function Copy-FromSourceIfAvailable([string]$Name, [string]$ExpectedSha256, [string]$Label) {
    if ([string]::IsNullOrWhiteSpace($SourceDir)) {
        return $false
    }
    $candidate = Join-Path $SourceDir $Name
    if (-not (Test-Path -LiteralPath $candidate)) {
        return $false
    }
    $actual = Get-Sha256Hex $candidate
    if ($actual -ne $ExpectedSha256) {
        throw "本地源目录中的 $Name 校验失败：$candidate 期望 SHA-256=$ExpectedSha256，实际=$actual。"
    }
    Ensure-Directory $ToolsDir
    $dest = Join-Path $ToolsDir $Name
    if ([System.IO.Path]::GetFullPath($candidate) -ne [System.IO.Path]::GetFullPath($dest)) {
        Copy-Item -LiteralPath $candidate -Destination $dest -Force
    }
    Write-Host "==> Verified & staged local $Name ($Label) from $SourceDir"
    return $true
}

function Copy-LicenseFromFallbackIfAvailable([string]$Name, $Spec) {
    if ([string]::IsNullOrWhiteSpace($LicensesDir)) {
        return $false
    }
    $candidate = Join-Path $LicensesDir $Spec.RepoFallback
    if (-not (Test-Path -LiteralPath $candidate)) {
        return $false
    }
    $actual = Get-Sha256Hex $candidate
    if ($actual -ne $Spec.Sha256) {
        throw "许可证目录中的 $($Spec.RepoFallback) 校验失败：$candidate 期望 SHA-256=$($Spec.Sha256)，实际=$actual。"
    }
    Ensure-Directory $ToolsDir
    $dest = Join-Path $ToolsDir $Name
    if ([System.IO.Path]::GetFullPath($candidate) -ne [System.IO.Path]::GetFullPath($dest)) {
        Copy-Item -LiteralPath $candidate -Destination $dest -Force
    }
    Write-Host "==> Verified & staged license $Name from $LicensesDir\$($Spec.RepoFallback)"
    return $true
}

function Download-VerifiedFile([string]$Url, [string]$Destination, [string]$ExpectedSha256, [string]$Label) {
    $tmp = "$Destination.tmp.$([Guid]::NewGuid().ToString('N'))"
    $oldProgress = $ProgressPreference
    try {
        $ProgressPreference = "SilentlyContinue"
        Write-Host "==> Downloading $Label from $Url ..."
        [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12 -bor [Net.SecurityProtocolType]::Tls13
        $downloaded = $false
        $lastErr = $null
        for ($attempt = 1; $attempt -le 2; $attempt++) {
            try {
                if (Test-Path -LiteralPath $tmp) {
                    Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue
                }
                $wc = New-Object System.Net.WebClient
                try {
                    $wc.Headers.Add("User-Agent", "XiaoPangDownloader-fetch-tools")
                    $wc.DownloadFile($Url, $tmp)
                }
                finally {
                    $wc.Dispose()
                }
                $downloaded = $true
                break
            }
            catch {
                $lastErr = $_
                if ($attempt -lt 2) {
                    Write-Warning "下载 $Label 第 $attempt 次失败（$($_.Exception.Message)），正在重试..."
                    Start-Sleep -Seconds 2
                }
            }
        }
        if (-not $downloaded) {
            throw $lastErr
        }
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
        $ProgressPreference = $oldProgress
        if (Test-Path -LiteralPath $tmp) {
            Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue
        }
    }
}

Ensure-Directory $ToolsDir

$needYtDlp = -not (Test-FileShaReady (Join-Path $ToolsDir "yt-dlp.exe") $expected["yt-dlp.exe"].Sha256 "yt-dlp.exe")
$needFfmpeg = -not (Test-FileShaReady (Join-Path $ToolsDir "ffmpeg.exe") $expected["ffmpeg.exe"].Sha256 "ffmpeg.exe")
$needFfprobe = -not (Test-FileShaReady (Join-Path $ToolsDir "ffprobe.exe") $expected["ffprobe.exe"].Sha256 "ffprobe.exe")

$needLicenses = @{}
foreach ($licName in $expectedLicenses.Keys) {
    $licSpec = $expectedLicenses[$licName]
    $needLicenses[$licName] = -not (Test-FileShaReady (Join-Path $ToolsDir $licName) $licSpec.Sha256 $licName)
}

if ($needYtDlp) {
    $needYtDlp = -not (Copy-FromSourceIfAvailable "yt-dlp.exe" $expected["yt-dlp.exe"].Sha256 $expected["yt-dlp.exe"].Version)
}
if ($needFfmpeg) {
    $needFfmpeg = -not (Copy-FromSourceIfAvailable "ffmpeg.exe" $expected["ffmpeg.exe"].Sha256 $expected["ffmpeg.exe"].Version)
}
if ($needFfprobe) {
    $needFfprobe = -not (Copy-FromSourceIfAvailable "ffprobe.exe" $expected["ffprobe.exe"].Sha256 $expected["ffprobe.exe"].Version)
}

foreach ($licName in $expectedLicenses.Keys) {
    if ($needLicenses[$licName]) {
        $licSpec = $expectedLicenses[$licName]
        $copied = Copy-FromSourceIfAvailable $licName $licSpec.Sha256 "license"
        if (-not $copied -and (-not $VerifyOnly)) {
            $copied = Copy-LicenseFromFallbackIfAvailable $licName $licSpec
        }
        $needLicenses[$licName] = -not $copied
    }
}

if ($VerifyOnly) {
    $missing = @()
    if ($needYtDlp) { $missing += "yt-dlp.exe (SHA-256 $($expected['yt-dlp.exe'].Sha256))" }
    if ($needFfmpeg) { $missing += "ffmpeg.exe (SHA-256 $($expected['ffmpeg.exe'].Sha256))" }
    if ($needFfprobe) { $missing += "ffprobe.exe (SHA-256 $($expected['ffprobe.exe'].Sha256))" }

    foreach ($licName in $expectedLicenses.Keys) {
        if ($needLicenses[$licName]) {
            $licSpec = $expectedLicenses[$licName]
            $fallbackPath = if ([string]::IsNullOrWhiteSpace($LicensesDir)) { "" } else { Join-Path $LicensesDir $licSpec.RepoFallback }
            if (-not ([string]::IsNullOrWhiteSpace($fallbackPath)) -and (Test-Path -LiteralPath $fallbackPath)) {
                $fbActual = Get-Sha256Hex $fallbackPath
                if ($fbActual -ne $licSpec.Sha256) {
                    throw "许可证材料 $licName 回退校验失败：$fallbackPath 期望 SHA-256=$($licSpec.Sha256)，实际=$fbActual。"
                }
            } else {
                $missing += "$licName (SHA-256 $($licSpec.Sha256))"
            }
        }
    }

    if ($missing.Count -gt 0) {
        throw "工具或第三方许可证材料校验未通过（-VerifyOnly 模式不联网下载），$ToolsDir（及回退目录 $LicensesDir）缺少：$($missing -join ', ')。请先运行 .\scripts\fetch-tools.ps1 或补齐对应文本后重试。"
    }
    Write-Host "==> All desktop tools and third-party license materials verified in $ToolsDir (fallback: $LicensesDir)"
    exit 0
}

if ($needYtDlp) {
    $ytDest = Join-Path $ToolsDir "yt-dlp.exe"
    Download-VerifiedFile -Url $expected["yt-dlp.exe"].Source -Destination $ytDest -ExpectedSha256 $expected["yt-dlp.exe"].Sha256 -Label "yt-dlp $($expected['yt-dlp.exe'].Version)"
}

foreach ($licName in @("yt-dlp-LICENSE.txt", "yt-dlp-THIRD_PARTY_LICENSES.txt")) {
    if ($needLicenses[$licName]) {
        $licSpec = $expectedLicenses[$licName]
        Download-VerifiedFile -Url $licSpec.Source -Destination (Join-Path $ToolsDir $licName) -ExpectedSha256 $licSpec.Sha256 -Label $licName
        $needLicenses[$licName] = $false
    }
}

$needFfmpegLicense = $needLicenses["GPL-3.0.txt"] -or $needLicenses["ffmpeg-LICENSE.txt"]
if ($needFfmpeg -or $needFfprobe -or $needFfmpegLicense) {
    $workTmp = Join-Path ([System.IO.Path]::GetTempPath()) ("xiaopang-ffmpeg-" + [Guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $workTmp -Force | Out-Null
    try {
        $zipFile = Join-Path $workTmp "ffmpeg-9.1-essentials_build.zip"
        $extractDir = Join-Path $workTmp "unzipped"
        Download-VerifiedFile -Url $ffmpegZipUrl -Destination $zipFile -ExpectedSha256 $ffmpegZipSha256 -Label "ffmpeg 9.1-essentials_build.zip"
        Write-Host "==> Extracting ffmpeg, ffprobe & LICENSE..."
        Expand-Archive -LiteralPath $zipFile -DestinationPath $extractDir -Force

        if ($needFfmpeg -or $needFfprobe) {
            $ffmpegBin = Get-ChildItem -LiteralPath $extractDir -Recurse -Filter "ffmpeg.exe" -File | Select-Object -First 1
            $ffprobeBin = Get-ChildItem -LiteralPath $extractDir -Recurse -Filter "ffprobe.exe" -File | Select-Object -First 1
            if ($null -eq $ffmpegBin -or $null -eq $ffprobeBin) {
                throw "压缩包结构异常：未在 $ffmpegZipUrl 中找到 ffmpeg.exe 或 ffprobe.exe"
            }

            foreach ($pair in @(
                @{ File = $ffmpegBin; Name = "ffmpeg.exe"; Needed = $needFfmpeg },
                @{ File = $ffprobeBin; Name = "ffprobe.exe"; Needed = $needFfprobe }
            )) {
                if (-not $pair.Needed) { continue }
                $actual = Get-Sha256Hex $pair.File.FullName
                $want = $expected[$pair.Name].Sha256
                if ($actual -ne $want) {
                    throw "解压后的 $($pair.Name) 校验失败！期望：$want，实际：$actual"
                }
                Copy-Item -LiteralPath $pair.File.FullName -Destination (Join-Path $ToolsDir $pair.Name) -Force
                Write-Host "==> Verified & staged $($pair.Name) ($($expected[$pair.Name].Version)): $actual"
            }
        }

        if ($needFfmpegLicense) {
            $licenseFile = Get-ChildItem -LiteralPath $extractDir -Recurse -Filter "LICENSE" -File | Select-Object -First 1
            if ($null -eq $licenseFile) {
                throw "压缩包结构异常：未在 $ffmpegZipUrl 中找到 GPL LICENSE 文件"
            }
            $licActual = Get-Sha256Hex $licenseFile.FullName
            $licWant = $expectedLicenses["GPL-3.0.txt"].Sha256
            if ($licActual -ne $licWant) {
                throw "解压后的 GPL LICENSE 校验失败！期望：$licWant，实际：$licActual"
            }
            foreach ($targetLicName in @("GPL-3.0.txt", "ffmpeg-LICENSE.txt")) {
                if ($needLicenses[$targetLicName]) {
                    Copy-Item -LiteralPath $licenseFile.FullName -Destination (Join-Path $ToolsDir $targetLicName) -Force
                    $needLicenses[$targetLicName] = $false
                    Write-Host "==> Verified & staged $targetLicName ($licActual)"
                }
            }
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

foreach ($licName in $expectedLicenses.Keys) {
    $licPath = Join-Path $ToolsDir $licName
    if (-not (Test-Path -LiteralPath $licPath)) {
        throw "最终复核失败：缺少第三方许可证文件 $licPath"
    }
    $actual = Get-Sha256Hex $licPath
    if ($actual -ne $expectedLicenses[$licName].Sha256) {
        throw "最终复核失败：$licPath SHA-256=$actual，期望=$($expectedLicenses[$licName].Sha256)"
    }
    Write-Host ("==> Ready license: {0} | sha256={1}" -f $licPath, $actual)
}
