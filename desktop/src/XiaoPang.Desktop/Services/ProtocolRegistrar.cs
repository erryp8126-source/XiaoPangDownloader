using System.IO;
using Microsoft.Win32;
using XiaoPang.Core.Integration;

namespace XiaoPang.Desktop.Services;

/// <summary>
/// Registers or unregisters the per-user xiaopang:// custom URL protocol in HKCU\Software\Classes
/// without requiring administrator privileges.
/// </summary>
public static class ProtocolRegistrar
{
    private const string RootKeyPath = @"Software\Classes\" + XiaoPangUriProtocol.Scheme;

    public static bool IsRegistered()
    {
        try
        {
            using var cmdKey = Registry.CurrentUser.OpenSubKey(RootKeyPath + @"\shell\open\command");
            var value = cmdKey?.GetValue(null) as string;
            if (string.IsNullOrWhiteSpace(value)) return false;

            var exePath = Environment.ProcessPath;
            if (!string.IsNullOrWhiteSpace(exePath))
            {
                return value.Contains(exePath, StringComparison.OrdinalIgnoreCase);
            }
            return value.Contains("XiaoPang.Desktop", StringComparison.OrdinalIgnoreCase);
        }
        catch
        {
            return false;
        }
    }

    public static void RegisterCurrentExecutable()
    {
        var exePath = Environment.ProcessPath;
        if (string.IsNullOrWhiteSpace(exePath) || !File.Exists(exePath))
        {
            throw new InvalidOperationException("无法定位当前程序路径。");
        }

        using var root = Registry.CurrentUser.CreateSubKey(RootKeyPath);
        root.SetValue(null, "URL:XiaoPang Downloader Protocol");
        root.SetValue("URL Protocol", string.Empty);

        using var iconKey = root.CreateSubKey("DefaultIcon");
        iconKey.SetValue(null, $"\"{exePath}\",0");

        using var cmdKey = root.CreateSubKey(@"shell\open\command");
        cmdKey.SetValue(null, $"\"{exePath}\" \"%1\"");
    }

    public static void Unregister()
    {
        try
        {
            Registry.CurrentUser.DeleteSubKeyTree(RootKeyPath, throwOnMissingSubKey: false);
        }
        catch
        {
            // ignore missing key
        }
    }
}
