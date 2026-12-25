using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using XiaoPang.Core.Network;
using XiaoPang.Core.YtDlp;

namespace XiaoPang.Desktop.Services;

public sealed record YtDlpUpdateResult(
    bool Updated,
    bool AlreadyLatest,
    string Version,
    string Message);

public sealed class YtDlpUpdaterService
{
    private readonly AppLogger _logger;

    public YtDlpUpdaterService(AppLogger logger)
    {
        _logger = logger;
    }

    public static async Task<string?> GetInstalledVersionAsync(string? ytDlpPath, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(ytDlpPath) || !File.Exists(ytDlpPath))
        {
            return null;
        }

        try
        {
            using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeoutCts.CancelAfter(TimeSpan.FromSeconds(5));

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
            psi.ArgumentList.Add("--version");

            using var proc = Process.Start(psi);
            if (proc is null) return null;

            using var stop = timeoutCts.Token.Register(() =>
            {
                try { if (!proc.HasExited) proc.Kill(entireProcessTree: true); } catch { }
            });

            var output = await proc.StandardOutput.ReadToEndAsync(timeoutCts.Token);
            await proc.WaitForExitAsync(timeoutCts.Token);
            if (proc.ExitCode != 0) return null;

            return output.Split(['\r', '\n'], StringSplitOptions.RemoveEmptyEntries)
                .FirstOrDefault()?.Trim();
        }
        catch
        {
            return null;
        }
    }

    public async Task<YtDlpUpdateResult> CheckAndUpdateAsync(
        YtDlpUpdateChannel channel,
        string? currentVersion,
        bool useProxy,
        string proxyInput,
        string userDataToolsDir,
        Action<string>? onStatus = null,
        CancellationToken ct = default)
    {
        using var handler = new HttpClientHandler
        {
            AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate,
            AllowAutoRedirect = true
        };

        if (useProxy)
        {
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
            handler.UseProxy = true;
            handler.Proxy = new WebProxy(cfg.ProxyUri);
        }
        else
        {
            handler.UseProxy = false;
            handler.Proxy = null;
        }

        using var client = new HttpClient(handler)
        {
            Timeout = TimeSpan.FromMinutes(3)
        };
        client.DefaultRequestHeaders.UserAgent.ParseAdd("XiaoPangDownloader/0.5.0");
        client.DefaultRequestHeaders.Accept.ParseAdd("application/vnd.github+json");

        var apiUrl = YtDlpUpdaterLogic.BuildReleaseApiUrl(channel);
        onStatus?.Invoke("正在检查 yt-dlp 最新版本…");
        _logger.Info("UPDATER", $"检查 yt-dlp 更新 channel={channel}");

        var releaseJson = await TransientHttpRetry.ExecuteIdempotentAsync(async token =>
        {
            using var metaResp = await client.GetAsync(apiUrl, token);
            EnsureTrustedFinalUri(metaResp);
            metaResp.EnsureSuccessStatusCode();
            return await metaResp.Content.ReadAsStringAsync(token);
        }, ct);

        var asset = YtDlpUpdaterLogic.ParseReleaseJson(releaseJson, "yt-dlp.exe");
        if (!YtDlpUpdaterLogic.IsNewerVersion(currentVersion, asset.TagName))
        {
            var msg = $"当前已是最新（{asset.TagName}）";
            _logger.Info("UPDATER", msg);
            return new YtDlpUpdateResult(Updated: false, AlreadyLatest: true, Version: asset.TagName, Message: msg);
        }

        onStatus?.Invoke($"发现新版本 {asset.TagName}，正在获取 SHA2-256SUMS…");
        var checksumsText = await TransientHttpRetry.ExecuteIdempotentAsync(async token =>
        {
            using var sumResp = await client.GetAsync(asset.ChecksumsUrl, token);
            EnsureTrustedFinalUri(sumResp);
            sumResp.EnsureSuccessStatusCode();
            return await sumResp.Content.ReadAsStringAsync(token);
        }, ct);

        var expectedHash = YtDlpUpdaterLogic.ParseSha256Sums(checksumsText, asset.AssetName);
        Directory.CreateDirectory(userDataToolsDir);

        var tempPath = Path.Combine(userDataToolsDir, $"yt-dlp.{Guid.NewGuid():N}.tmp");
        var targetPath = Path.Combine(userDataToolsDir, "yt-dlp.exe");
        try
        {
            onStatus?.Invoke($"正在下载 yt-dlp {asset.TagName}…");
            using (var binResp = await client.GetAsync(asset.DownloadUrl, HttpCompletionOption.ResponseHeadersRead, ct))
            {
                EnsureTrustedFinalUri(binResp);
                binResp.EnsureSuccessStatusCode();

                await using var netStream = await binResp.Content.ReadAsStreamAsync(ct);
                await using var fileStream = new FileStream(tempPath, FileMode.Create, FileAccess.Write, FileShare.None, 81920, useAsync: true);
                using var sha = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);

                var buffer = new byte[81920];
                int read;
                while ((read = await netStream.ReadAsync(buffer, ct)) > 0)
                {
                    await fileStream.WriteAsync(buffer.AsMemory(0, read), ct);
                    sha.AppendData(buffer, 0, read);
                }

                await fileStream.FlushAsync(ct);
                var actualHash = sha.GetHashAndReset();
                if (!YtDlpUpdaterLogic.VerifySha256(actualHash, expectedHash))
                {
                    throw new InvalidDataException("下载的 yt-dlp.exe SHA-256 校验未通过，已中止替换。");
                }
            }

            await MoveWithRetryAsync(tempPath, targetPath, ct);
            var okMsg = $"已更新至 yt-dlp {asset.TagName}（SHA-256 校验通过）";
            _logger.Info("UPDATER", okMsg);
            return new YtDlpUpdateResult(Updated: true, AlreadyLatest: false, Version: asset.TagName, Message: okMsg);
        }
        finally
        {
            try
            {
                if (File.Exists(tempPath)) File.Delete(tempPath);
            }
            catch
            {
                // best effort cleanup
            }
        }
    }

    public static bool RevertUserUpdatedBinary(string userDataToolsDir)
    {
        var targetPath = Path.Combine(userDataToolsDir, "yt-dlp.exe");
        if (!File.Exists(targetPath))
        {
            return false;
        }

        for (int attempt = 0; attempt < 5; attempt++)
        {
            try
            {
                File.Delete(targetPath);
                return true;
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException && attempt < 4)
            {
                Thread.Sleep(250);
            }
        }

        return false;
    }

    private static async Task MoveWithRetryAsync(string sourcePath, string targetPath, CancellationToken ct)
    {
        for (int attempt = 0; attempt < 6; attempt++)
        {
            try
            {
                File.Move(sourcePath, targetPath, overwrite: true);
                return;
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException && attempt < 5)
            {
                // Windows Defender or a just-exited yt-dlp child process can briefly lock the target .exe.
                await Task.Delay(300, ct);
            }
        }
    }

    private static void EnsureTrustedFinalUri(HttpResponseMessage response)
    {
        var finalUri = response.RequestMessage?.RequestUri?.ToString();
        if (!YtDlpUpdaterLogic.IsTrustedReleaseUrl(finalUri))
        {
            throw new InvalidDataException("更新请求跳转到非受信任域名，已中止。");
        }
    }
}
