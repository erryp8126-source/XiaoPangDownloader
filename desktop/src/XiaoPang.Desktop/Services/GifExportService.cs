using System.Diagnostics;
using System.IO;
using System.Text;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.Logging;

namespace XiaoPang.Desktop.Services;

public sealed class GifExportService
{
    private readonly AppLogger _logger;

    public GifExportService(AppLogger logger)
    {
        _logger = logger;
    }

    public async Task<string> ExportToGifAsync(
        string inputVideoPath,
        string outputDir,
        string desiredFileName,
        string? ffmpegPath,
        GifExportOptions? options = null,
        CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(ffmpegPath) || !File.Exists(ffmpegPath))
        {
            throw new FileNotFoundException("导出 GIF 需要 FFmpeg（未找到 ffmpeg.exe，请放入 tools\\ffmpeg.exe 或配置 PATH）。");
        }

        if (string.IsNullOrWhiteSpace(inputVideoPath) || !File.Exists(inputVideoPath))
        {
            throw new FileNotFoundException("待导出的本地视频文件不存在或已被清理。");
        }

        Directory.CreateDirectory(outputDir);
        var stagingDir = Path.Combine(outputDir, $".xiaopang_gif_{Guid.NewGuid():N}");
        Directory.CreateDirectory(stagingDir);

        var fileName = desiredFileName.EndsWith(".gif", StringComparison.OrdinalIgnoreCase)
            ? desiredFileName
            : desiredFileName + ".gif";
        var stagingGif = Path.Combine(stagingDir, "export.gif");

        Process? proc = null;
        try
        {
            var psi = new ProcessStartInfo
            {
                FileName = ffmpegPath,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true,
                StandardErrorEncoding = Encoding.UTF8
            };

            foreach (var arg in GifExportPlanner.BuildFfmpegArguments(inputVideoPath, stagingGif, options))
            {
                psi.ArgumentList.Add(arg);
            }

            _logger.Info("GIF", $"开始导出 GIF target={fileName}");
            proc = Process.Start(psi) ?? throw new InvalidOperationException("无法启动 ffmpeg 进程。");
            using var stop = ct.Register(() =>
            {
                try { if (!proc.HasExited) proc.Kill(entireProcessTree: true); } catch { }
            });

            var stderrTask = proc.StandardError.ReadToEndAsync(ct);
            await proc.WaitForExitAsync(ct);
            var stderr = await stderrTask;

            if (proc.ExitCode != 0)
            {
                var safeErr = LogSanitizer.SanitizeLine(string.IsNullOrWhiteSpace(stderr) ? $"退出码 {proc.ExitCode}" : stderr.Trim());
                _logger.Error("GIF", $"导出失败：{safeErr}");
                throw new InvalidOperationException($"GIF 导出失败：{safeErr}");
            }

            var info = new FileInfo(stagingGif);
            if (!info.Exists || info.Length < 6)
            {
                throw new InvalidDataException("FFmpeg 未生成有效的 GIF 文件。");
            }

            var header = new byte[6];
            await using (var fs = new FileStream(stagingGif, FileMode.Open, FileAccess.Read, FileShare.Read))
            {
                var read = await fs.ReadAsync(header.AsMemory(0, 6), ct);
                if (read < 6 || !GifExportPlanner.HasValidGifHeader(header))
                {
                    throw new InvalidDataException("导出的文件头不是有效的 GIF87a/GIF89a。");
                }
            }

            var finalPath = FileNameCollisionPolicy.MoveTempFileAtomically(stagingGif, outputDir, fileName);
            _logger.Info("GIF", $"导出完成 文件={Path.GetFileName(finalPath)} 大小={new FileInfo(finalPath).Length / 1024.0:F1} KB");
            return finalPath;
        }
        finally
        {
            if (proc is not null)
            {
                try
                {
                    if (!proc.HasExited)
                    {
                        proc.Kill(entireProcessTree: true);
                        proc.WaitForExit(3000);
                    }
                }
                catch { }
                proc.Dispose();
            }
            try
            {
                if (Directory.Exists(stagingDir)) Directory.Delete(stagingDir, recursive: true);
            }
            catch
            {
                // best effort cleanup
            }
        }
    }
}
