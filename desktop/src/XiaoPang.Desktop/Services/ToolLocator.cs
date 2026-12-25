using System.IO;
using System.Net.NetworkInformation;
using Microsoft.Web.WebView2.Core;
using Microsoft.Win32;
using XiaoPang.Core.YtDlp;

namespace XiaoPang.Desktop.Services;

public sealed record EnvironmentStatus(
    bool HasWebView2,
    string WebView2VersionOrHint,
    string? YtDlpPath,
    string? FfmpegPath,
    bool SystemProxyEnabled,
    string SystemProxyServer,
    bool TunAdapterActive,
    string ActiveTunNames,
    JsRuntimeInfo? JsRuntime = null,
    bool YtDlpIsUserUpdated = false,
    string? BundledYtDlpPath = null);

public static class ToolLocator
{
    public static EnvironmentStatus InspectEnvironment(string? userDataToolsDir = null)
    {
        var (hasWv2, wv2Msg) = CheckWebView2();

        var userYtDlp = FindInDirectory(userDataToolsDir, "yt-dlp.exe");
        var bundledYtDlp = FindBundledExecutable("yt-dlp.exe");
        var pathYtDlp = FindOnPath("yt-dlp.exe");
        var ytSelection = YtDlpUpdaterLogic.SelectPreferredToolPath(userYtDlp, bundledYtDlp, pathYtDlp);

        var ffmpeg = FindExecutable("ffmpeg.exe", userDataToolsDir);
        var jsRuntime = FindJsRuntime(userDataToolsDir);
        var (sysProxyOn, sysProxyServer) = ReadWindowsSystemProxy();
        var (tunActive, tunNames) = InspectTunAdapters();

        return new EnvironmentStatus(
            HasWebView2: hasWv2,
            WebView2VersionOrHint: wv2Msg,
            YtDlpPath: ytSelection.Path,
            FfmpegPath: ffmpeg,
            SystemProxyEnabled: sysProxyOn,
            SystemProxyServer: sysProxyServer,
            TunAdapterActive: tunActive,
            ActiveTunNames: tunNames,
            JsRuntime: jsRuntime,
            YtDlpIsUserUpdated: ytSelection.IsUserUpdated,
            BundledYtDlpPath: bundledYtDlp ?? pathYtDlp);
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

    public static string? FindExecutable(string exeName) =>
        FindExecutable(exeName, userDataToolsDir: null);

    public static string? FindExecutable(string exeName, string? userDataToolsDir)
    {
        return FindInDirectory(userDataToolsDir, exeName)
            ?? FindBundledExecutable(exeName)
            ?? FindOnPath(exeName);
    }

    public static JsRuntimeInfo? FindJsRuntime(string? userDataToolsDir = null)
    {
        var userProfile = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        var denoUserBin = !string.IsNullOrWhiteSpace(userProfile)
            ? Path.Combine(userProfile, ".deno", "bin", "deno.exe")
            : null;

        var deno = FindExecutable("deno.exe", userDataToolsDir)
            ?? (denoUserBin is not null && File.Exists(denoUserBin) ? Path.GetFullPath(denoUserBin) : null);
        if (deno is not null)
        {
            return new JsRuntimeInfo(JsRuntimeKind.Deno, deno);
        }

        var node = FindExecutable("node.exe", userDataToolsDir);
        if (node is not null)
        {
            return new JsRuntimeInfo(JsRuntimeKind.Node, node);
        }

        var qjs = FindExecutable("qjs.exe", userDataToolsDir) ?? FindExecutable("quickjs.exe", userDataToolsDir);
        if (qjs is not null)
        {
            return new JsRuntimeInfo(JsRuntimeKind.QuickJs, qjs);
        }

        return null;
    }

    private static string? FindInDirectory(string? dir, string exeName)
    {
        if (string.IsNullOrWhiteSpace(dir))
        {
            return null;
        }

        try
        {
            var candidate = Path.Combine(dir, exeName);
            return File.Exists(candidate) ? Path.GetFullPath(candidate) : null;
        }
        catch
        {
            return null;
        }
    }

    private static string? FindBundledExecutable(string exeName)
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

        return null;
    }

    private static string? FindOnPath(string exeName)
    {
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
