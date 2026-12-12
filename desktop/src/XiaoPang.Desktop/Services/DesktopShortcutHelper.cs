using System.IO;
using System.Runtime.InteropServices;

namespace XiaoPang.Desktop.Services;

/// <summary>
/// 通过 Windows WScript.Shell 创建桌面快捷方式（不引入额外依赖）。
/// </summary>
public static class DesktopShortcutHelper
{
    public const string DefaultDescription = "小庞下载器 Windows 桌面版";
    public const string ShortcutFileName = "小庞下载器.lnk";

    public static (bool Ok, string Message) CreateDesktopShortcutForCurrentApp()
    {
        var exePath = Environment.ProcessPath;
        if (string.IsNullOrWhiteSpace(exePath) || !File.Exists(exePath))
        {
            return (false, "未能定位当前程序可执行文件路径。");
        }

        var desktopDir = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);
        if (string.IsNullOrWhiteSpace(desktopDir))
        {
            return (false, "未能获取当前用户桌面目录。");
        }

        var shortcutPath = Path.Combine(desktopDir, ShortcutFileName);
        return CreateShortcut(exePath, shortcutPath, DefaultDescription);
    }

    public static (bool Ok, string Message) CreateShortcut(
        string targetExePath,
        string shortcutPath,
        string description = DefaultDescription)
    {
        if (string.IsNullOrWhiteSpace(targetExePath) || !File.Exists(targetExePath))
        {
            return (false, $"目标程序不存在：{targetExePath}");
        }

        object? shellObj = null;
        object? shortcutObj = null;
        try
        {
            var fullTarget = Path.GetFullPath(targetExePath);
            var fullShortcut = Path.GetFullPath(shortcutPath);
            var parent = Path.GetDirectoryName(fullShortcut);
            if (!string.IsNullOrWhiteSpace(parent))
            {
                Directory.CreateDirectory(parent);
            }

            var shellType = Type.GetTypeFromProgID("WScript.Shell");
            if (shellType is null)
            {
                return (false, "当前系统不支持 WScript.Shell 组件，无法自动创建快捷方式。");
            }

            shellObj = Activator.CreateInstance(shellType);
            if (shellObj is null)
            {
                return (false, "无法初始化 WScript.Shell。");
            }

            dynamic shell = shellObj;
            shortcutObj = shell.CreateShortcut(fullShortcut);
            dynamic shortcut = shortcutObj;
            shortcut.TargetPath = fullTarget;
            shortcut.WorkingDirectory = Path.GetDirectoryName(fullTarget) ?? string.Empty;
            shortcut.IconLocation = $"{fullTarget},0";
            shortcut.Description = description;
            shortcut.Save();

            return (true, $"已创建桌面快捷方式：{fullShortcut}");
        }
        catch (Exception ex)
        {
            return (false, $"创建快捷方式失败：{ex.Message}");
        }
        finally
        {
            if (shortcutObj is not null && Marshal.IsComObject(shortcutObj))
            {
                Marshal.FinalReleaseComObject(shortcutObj);
            }

            if (shellObj is not null && Marshal.IsComObject(shellObj))
            {
                Marshal.FinalReleaseComObject(shellObj);
            }
        }
    }
}
