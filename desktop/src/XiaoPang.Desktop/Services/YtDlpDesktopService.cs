using System.Diagnostics;
using System.IO;
using System.Text;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.Logging;
using XiaoPang.Core.Network;
using XiaoPang.Core.YtDlp;

namespace XiaoPang.Desktop.Services;

public sealed class YtDlpDesktopService
{
    private readonly AppLogger _logger;

    public YtDlpDesktopService(AppLogger logger)
    {
        _logger = logger;
    }

    public async Task<YtDlpVideoInfo> QueryFormatsAsync(
        string videoUrl,
        bool useProxy,
        string proxyInput,
        string? ytDlpPath,
        CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(ytDlpPath) || !File.Exists(ytDlpPath))
        {
            throw new FileNotFoundException("未找到 yt-dlp.exe（请放到 tools\\yt-dlp.exe 或配置系统 PATH）。");
        }

        var proxyArg = await PrepareProxyArgumentAsync(useProxy, proxyInput, ct);
        var modeTag = useProxy ? "PROXY/YTDLP" : "DIRECT/YTDLP";
        _logger.Info(modeTag, $"开始查询清晰度 url={videoUrl} {(useProxy ? $"proxy={proxyInput.Trim()}" : "proxy=disabled")}");

        var psi = new ProcessStartInfo
        {
            FileName = ytDlpPath,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            UseShellExecute = false,
            CreateNoWindow = true,
            StandardOutputEncoding = Encoding.UTF8,
            StandardErrorEncoding = Encoding.UTF8
        };

        foreach (var arg in YtDlpArgumentBuilder.BuildQueryArguments(videoUrl, proxyArg))
        {
            psi.ArgumentList.Add(arg);
        }

        using var proc = Process.Start(psi) ?? throw new InvalidOperationException("无法启动 yt-dlp 进程。");
        using var stop = ct.Register(() =>
        {
            try
            {
                if (!proc.HasExited) proc.Kill(entireProcessTree: true);
            }
            catch (Exception)
            {
                // Process or child process already exited or handle closed during cancellation.
            }
        });
        var stdoutTask = proc.StandardOutput.ReadToEndAsync(ct);
        var stderrTask = proc.StandardError.ReadToEndAsync(ct);

        await proc.WaitForExitAsync(ct);
        var stdout = await stdoutTask;
        var stderr = await stderrTask;

        if (proc.ExitCode != 0)
        {
            var errSummary = string.IsNullOrWhiteSpace(stderr) ? $"退出码 {proc.ExitCode}" : stderr.Trim();
            _logger.Error(modeTag, $"查询清晰度失败：{errSummary}");
            throw new InvalidOperationException($"yt-dlp 查询失败：{errSummary}");
        }

        var info = YtDlpFormatParser.ParseDumpJson(stdout);
        _logger.Info(modeTag, $"清晰度查询成功 id={info.Id} 标题={info.Title} 可选档位={info.Formats.Count}");
        return info;
    }

    public async Task<string> DownloadFormatAsync(
        string videoUrl,
        YtDlpFormatOption format,
        string outputDir,
        bool useProxy,
        string proxyInput,
        string? ytDlpPath,
        string? ffmpegPath,
        Action<string>? onOutputLine = null,
        CancellationToken ct = default,
        string? resumeToken = null)
    {
        if (string.IsNullOrWhiteSpace(ytDlpPath) || !File.Exists(ytDlpPath))
        {
            throw new FileNotFoundException("未找到 yt-dlp.exe（请放到 tools\\yt-dlp.exe 或配置系统 PATH）。");
        }

        if (format.NeedsFfmpegMerge && (string.IsNullOrWhiteSpace(ffmpegPath) || !File.Exists(ffmpegPath)))
        {
            throw new FileNotFoundException(
                $"所选档位 {format.DisplayLabel} 需要 FFmpeg 混流，但未找到 ffmpeg.exe（请放到 tools\\ffmpeg.exe，或改选“直出单流”格式）。");
        }

        var proxyArg = await PrepareProxyArgumentAsync(useProxy, proxyInput, ct);
        Directory.CreateDirectory(outputDir);
        var stagingDir = VideoIdentity.StagingDirectory(outputDir, resumeToken);
        Directory.CreateDirectory(stagingDir);
        var preserveStagingForResume = false;

        var modeTag = useProxy ? "PROXY/YTDLP" : "DIRECT/YTDLP";
        _logger.Info(modeTag, $"开始下载 selector={format.FormatSelector} url={videoUrl} {(useProxy ? $"proxy={proxyInput.Trim()}" : "proxy=disabled")}");

        try
        {
            var psi = new ProcessStartInfo
            {
                FileName = ytDlpPath,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true,
                StandardOutputEncoding = Encoding.UTF8,
                StandardErrorEncoding = Encoding.UTF8
            };

            var template = Path.Combine(stagingDir, VideoIdentity.OutputTemplate(videoUrl, format.FormatSelector));
            var ffmpegDir = !string.IsNullOrWhiteSpace(ffmpegPath) ? Path.GetDirectoryName(ffmpegPath) : null;
            foreach (var arg in YtDlpArgumentBuilder.BuildDownloadArguments(videoUrl, format, template, proxyArg, ffmpegDir))
            {
                psi.ArgumentList.Add(arg);
            }

            using var proc = Process.Start(psi) ?? throw new InvalidOperationException("无法启动 yt-dlp 下载进程。");

            using var stop = ct.Register(() =>
            {
                try
                {
                    if (!proc.HasExited) proc.Kill(entireProcessTree: true);
                }
                catch (Exception)
                {
                    // Process or child process (e.g. ffmpeg) already exited or handle closed during cancellation.
                }
            });
            string? movedPath = null;
            var stderrLines = new List<string>();

            var readOut = Task.Run(async () =>
            {
                while (await proc.StandardOutput.ReadLineAsync(ct) is { } line)
                {
                    if (line.StartsWith("XIAOPANG_FILE:", StringComparison.Ordinal))
                    {
                        movedPath = line["XIAOPANG_FILE:".Length..].Trim();
                    }
                    else if (!string.IsNullOrWhiteSpace(line))
                    {
                        onOutputLine?.Invoke(LogSanitizer.SanitizeLine(line));
                    }
                }
            }, ct);

            var readErr = Task.Run(async () =>
            {
                while (await proc.StandardError.ReadLineAsync(ct) is { } line)
                {
                    if (!string.IsNullOrWhiteSpace(line))
                    {
                        stderrLines.Add(LogSanitizer.SanitizeLine(line));
                    }
                }
            }, ct);

            try { await Task.WhenAll(proc.WaitForExitAsync(ct), readOut, readErr); }
            finally
            {
                if (ct.IsCancellationRequested)
                {
                    preserveStagingForResume = !string.IsNullOrWhiteSpace(resumeToken);
                    await proc.WaitForExitAsync();
                }
            }
            ct.ThrowIfCancellationRequested();

            if (proc.ExitCode != 0)
            {
                var errText = string.Join(" | ", stderrLines.TakeLast(4));
                _logger.Error(modeTag, $"下载失败（退出码 {proc.ExitCode}）：{errText}");
                throw new InvalidOperationException($"yt-dlp 下载失败：{errText}");
            }

            if (string.IsNullOrWhiteSpace(movedPath) || !File.Exists(movedPath))
            {
                throw new FileNotFoundException("yt-dlp 已退出但未定位到最终输出文件。");
            }

            var finalPath = FileNameCollisionPolicy.MoveTempFileAtomically(movedPath, outputDir, Path.GetFileName(movedPath));
            var sizeMb = new FileInfo(finalPath).Length / (1024.0 * 1024.0);
            _logger.Info(modeTag, $"下载完成 文件={finalPath} 大小={sizeMb:F2} MB");
            return finalPath;
        }
        finally
        {
            if (!preserveStagingForResume)
            {
                try
                {
                    if (Directory.Exists(stagingDir)) Directory.Delete(stagingDir, recursive: true);
                }
                catch
                {
                    // best effort cleanup of per-attempt staging dir
                }
            }
        }
    }

    private async Task<string?> PrepareProxyArgumentAsync(bool useProxy, string proxyInput, CancellationToken ct)
    {
        if (!useProxy)
        {
            return null;
        }

        var (ok, cfg, err) = NetworkSplitPolicy.ValidateProxyAddress(proxyInput);
        if (!ok || cfg is null)
        {
            throw new InvalidOperationException(err);
        }

        var (reachable, probeErr) = await NetworkSplitPolicy.ProbeProxyPortAsync(cfg.Host, cfg.Port, 2000, ct);
        if (!reachable)
        {
            throw new InvalidOperationException(probeErr);
        }

        return cfg.ProxyUri.ToString().TrimEnd('/');
    }
}
