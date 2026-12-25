using System.IO;
using XiaoPang.Core.Douyin;

namespace XiaoPang.Core.Settings;

/// <summary>
/// 桌面端持久化设置模型（JSON 序列化）。
/// </summary>
public sealed class AppSettings
{
    public string? SaveRootDir { get; set; }

    public bool YtDlpProxyEnabled { get; set; } = true;

    public string? YtDlpProxyAddress { get; set; }

    public bool YtDlpProxyCustomized { get; set; }

    public bool MotionMuted { get; set; }

    public string PreferredMotionViewMode { get; set; } = nameof(PreviewViewMode.SideBySide);

    public double? WindowWidth { get; set; }

    public double? WindowHeight { get; set; }

    public bool WindowMaximized { get; set; }

    public string? YtDlpCookiesFilePath { get; set; }

    public string YtDlpUpdateChannel { get; set; } = nameof(YtDlp.YtDlpUpdateChannel.Stable);

    public string SaveArchiveMode { get; set; } = nameof(Downloads.SaveArchiveMode.Flat);

    public bool LanReceiverEnabled { get; set; }

    public int LanReceiverPort { get; set; } = Integration.LanLinkReceiverLogic.DefaultPort;

    /// <summary>
    /// 解析有效保存目录：配置值为合法绝对路径时优先使用，否则回退到默认目录。
    /// </summary>
    public static string ResolveSaveRootDir(string? configuredDir, string defaultDir)
    {
        if (string.IsNullOrWhiteSpace(configuredDir))
        {
            return defaultDir;
        }

        var trimmed = configuredDir.Trim();
        if (trimmed.IndexOfAny(Path.GetInvalidPathChars()) >= 0 || !Path.IsPathRooted(trimmed))
        {
            return defaultDir;
        }

        return trimmed;
    }

    /// <summary>
    /// 解析 yt-dlp 代理地址：若用户主动修改过代理配置则保持用户设置，否则跟随系统 HTTP 代理或默认端口。
    /// </summary>
    public static string ResolveEffectiveProxyAddress(
        AppSettings settings,
        bool systemProxyEnabled,
        string? systemProxyHostPort)
    {
        if (settings.YtDlpProxyCustomized)
        {
            return (settings.YtDlpProxyAddress ?? string.Empty).Trim();
        }

        if (systemProxyEnabled && !string.IsNullOrWhiteSpace(systemProxyHostPort))
        {
            var trimmed = systemProxyHostPort.Trim();
            return trimmed.StartsWith("http", StringComparison.OrdinalIgnoreCase)
                ? trimmed
                : $"http://{trimmed}";
        }

        return "http://127.0.0.1:7897";
    }

    /// <summary>
    /// 校验持久化窗口宽高是否处于合理范围内，过滤 NaN / Infinity / 异常极值。
    /// </summary>
    public static (bool HasValid, double Width, double Height) TryGetValidWindowBounds(
        AppSettings settings,
        double minWidth,
        double minHeight,
        double maxWidth,
        double maxHeight)
    {
        if (settings.WindowWidth is double w &&
            settings.WindowHeight is double h &&
            double.IsFinite(w) &&
            double.IsFinite(h) &&
            w >= minWidth &&
            w <= maxWidth &&
            h >= minHeight &&
            h <= maxHeight)
        {
            return (true, w, h);
        }

        return (false, 0, 0);
    }

    /// <summary>
    /// 将持久化的预览模式文本安全还原为枚举，异常值回退到并排对比。
    /// </summary>
    public static PreviewViewMode ParsePreferredViewMode(string? mode)
    {
        if (!string.IsNullOrWhiteSpace(mode) &&
            Enum.TryParse<PreviewViewMode>(mode.Trim(), ignoreCase: true, out var parsed) &&
            Enum.IsDefined(parsed))
        {
            return parsed;
        }

        return PreviewViewMode.SideBySide;
    }
}
