using System.IO;
using System.Net.NetworkInformation;
using Microsoft.Web.WebView2.Core;
using Microsoft.Win32;

namespace XiaoPang.Desktop.Services;

public sealed record EnvironmentStatus(
    bool HasWebView2,
    string WebView2VersionOrHint,
    string? YtDlpPath,
    string? FfmpegPath,
    bool SystemProxyEnabled,
    string SystemProxyServer,
    bool TunAdapterActive,
    string ActiveTunNames);

public static class ToolLocator
{
    public static EnvironmentStatus InspectEnvironment()
    {
        var (hasWv2, wv2Msg) = CheckWebView2();
        var ytdlp = FindExecutable("yt-dlp.exe");
        var ffmpeg = FindExecutable("ffmpeg.exe");
        var (sysProxyOn, sysProxyServer) = ReadWindowsSystemProxy();
        var (tunActive, tunNames) = InspectTunAdapters();

        return new EnvironmentStatus(
            HasWebView2: hasWv2,
            WebView2VersionOrHint: wv2Msg,
            YtDlpPath: ytdlp,
            FfmpegPath: ffmpeg,
            SystemProxyEnabled: sysProxyOn,
            SystemProxyServer: sysProxyServer,
            TunAdapterActive: tunActive,
            ActiveTunNames: tunNames);
    }

    public static (bool Ok, string Message) CheckWebView2()
    {
        try
        {
            var version = CoreWebView2Environment.GetAvailableBrowserVersionString();
            if (!string.IsNullOrWhiteSpace(version))
            {
                return (true, version);
            }
        }
        catch (WebView2RuntimeNotFoundException)
        {
            // handled below
        }
        catch (Exception ex)
        {
            return (false, $"检测失败：{ex.Message}");
        }

        return (false, "未检测到 Microsoft Edge WebView2 Runtime（Evergreen x64）。请安装微软官方 WebView2 Runtime 后重试。");
    }

    public static string? FindExecutable(string exeName)
    {
        var candidates = new List<string>
        {
            Path.Combine(AppContext.BaseDirectory, "tools", exeName),
            Path.Combine(AppContext.BaseDirectory, exeName)
        };

        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        for (int i = 0; i < 6 && dir is not null; i++, dir = dir.Parent)
        {
            candidates.Add(Path.Combine(dir.FullName, "tools", exeName));
        }

        foreach (var c in candidates.Distinct(StringComparer.OrdinalIgnoreCase))
        {
            if (File.Exists(c))
            {
                return Path.GetFullPath(c);
            }
        }

        var pathEnv = Environment.GetEnvironmentVariable("PATH") ?? string.Empty;
        foreach (var segment in pathEnv.Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries))
        {
            try
            {
                var p = Path.Combine(segment.Trim(), exeName);
                if (File.Exists(p))
                {
                    return Path.GetFullPath(p);
                }
            }
            catch
            {
                // skip malformed PATH segment
            }
        }

        return null;
    }

    public static (bool Enabled, string Server) ReadWindowsSystemProxy()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Internet Settings");
            if (key is null) return (false, string.Empty);
            var enabled = Convert.ToInt32(key.GetValue("ProxyEnable", 0)) != 0;
            var server = key.GetValue("ProxyServer") as string ?? string.Empty;
            return (enabled, server.Trim());
        }
        catch
        {
            return (false, string.Empty);
        }
    }

    public static (bool Active, string Names) InspectTunAdapters()
    {
        try
        {
            var hits = NetworkInterface.GetAllNetworkInterfaces()
                .Where(nic => nic.OperationalStatus == OperationalStatus.Up)
                .Where(nic =>
                    nic.Name.Contains("clash", StringComparison.OrdinalIgnoreCase) ||
                    nic.Name.Contains("mihomo", StringComparison.OrdinalIgnoreCase) ||
                    nic.Name.Contains("cfw-tap", StringComparison.OrdinalIgnoreCase) ||
                    nic.Description.Contains("Wintun", StringComparison.OrdinalIgnoreCase) ||
                    nic.Description.Contains("Clash", StringComparison.OrdinalIgnoreCase))
                .Select(nic => nic.Name)
                .ToList();
            return (hits.Count > 0, string.Join(", ", hits));
        }
        catch
        {
            return (false, string.Empty);
        }
    }
}
