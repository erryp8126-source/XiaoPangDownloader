using System.Globalization;
using System.IO;

namespace XiaoPang.Core.YtDlp;

/// <summary>
/// Parses clip trim ranges for yt-dlp --download-sections and validates Netscape cookies.txt files
/// without leaking file contents into error messages.
/// </summary>
public static class ClipRangeParser
{
    public const long MaxCookiesFileBytes = 10L * 1024 * 1024;

    public static bool TryParseRange(
        string? startText,
        string? endText,
        out string? ytDlpSection,
        out double? startSeconds,
        out double? endSeconds,
        out string? error)
    {
        ytDlpSection = null;
        startSeconds = null;
        endSeconds = null;
        error = null;

        var startRaw = startText?.Trim() ?? string.Empty;
        var endRaw = endText?.Trim() ?? string.Empty;
        if (startRaw.Length == 0 && endRaw.Length == 0)
        {
            return true;
        }

        if (startRaw.Length > 0)
        {
            if (!TryParseTime(startRaw, out var parsedStart))
            {
                error = "起点时间格式无效（支持 秒、MM:SS 或 HH:MM:SS）。";
                return false;
            }
            startSeconds = parsedStart;
        }

        if (endRaw.Length > 0)
        {
            if (!TryParseTime(endRaw, out var parsedEnd))
            {
                error = "终点时间格式无效（支持 秒、MM:SS 或 HH:MM:SS）。";
                return false;
            }
            endSeconds = parsedEnd;
        }

        if (startSeconds is double s && endSeconds is double e && e <= s)
        {
            error = "终点时间必须大于起点时间。";
            return false;
        }

        if (startSeconds is null && endSeconds is double endOnly && endOnly <= 0)
        {
            error = "终点时间必须大于 0。";
            return false;
        }

        var startExpr = startSeconds is double sv ? FormatSectionTime(sv) : "0";
        var endExpr = endSeconds is double ev ? FormatSectionTime(ev) : "inf";
        ytDlpSection = $"*{startExpr}-{endExpr}";
        return true;
    }

    public static bool ValidateCookiesFile(string? path, out string? error)
    {
        error = null;
        if (string.IsNullOrWhiteSpace(path))
        {
            return true;
        }

        var trimmed = path.Trim();
        if (trimmed.IndexOfAny(Path.GetInvalidPathChars()) >= 0 || !Path.IsPathRooted(trimmed))
        {
            error = "Cookies 文件路径无效。";
            return false;
        }

        FileInfo info;
        try
        {
            info = new FileInfo(trimmed);
        }
        catch
        {
            error = "无法访问指定的 Cookies 文件。";
            return false;
        }

        if (!info.Exists)
        {
            error = "指定的 Cookies 文件不存在。";
            return false;
        }

        if (info.Length == 0)
        {
            error = "Cookies 文件为空。";
            return false;
        }

        if (info.Length > MaxCookiesFileBytes)
        {
            error = "Cookies 文件过大（超过 10 MB），请确认选择的是 Netscape 格式 cookies.txt。";
            return false;
        }

        try
        {
            using var reader = new StreamReader(trimmed);
            bool hasHeader = false;
            bool hasCookieRow = false;
            int linesRead = 0;

            while (linesRead < 500 && reader.ReadLine() is { } line)
            {
                linesRead++;
                var t = line.Trim();
                if (t.Length == 0) continue;

                if (t.StartsWith("# Netscape", StringComparison.OrdinalIgnoreCase) ||
                    t.StartsWith("# HTTP Cookie File", StringComparison.OrdinalIgnoreCase))
                {
                    hasHeader = true;
                    continue;
                }

                if (t.StartsWith('#') && !t.StartsWith("#HttpOnly_", StringComparison.OrdinalIgnoreCase))
                {
                    continue;
                }

                if (line.Split('\t').Length >= 6)
                {
                    hasCookieRow = true;
                    break;
                }
            }

            if (!hasHeader && !hasCookieRow)
            {
                error = "文件格式不是有效的 Netscape cookies.txt。";
                return false;
            }
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            error = "无法读取指定的 Cookies 文件。";
            return false;
        }

        return true;
    }

    public static string FormatSectionTime(double totalSeconds)
    {
        if (totalSeconds <= 0)
        {
            return "00:00:00";
        }

        var roundedMs = (long)Math.Round(totalSeconds * 1000.0);
        var ts = TimeSpan.FromMilliseconds(roundedMs);
        var totalHours = (int)Math.Floor(ts.TotalHours);
        if (ts.Milliseconds == 0)
        {
            return string.Create(CultureInfo.InvariantCulture, $"{totalHours:00}:{ts.Minutes:00}:{ts.Seconds:00}");
        }

        var frac = (ts.Milliseconds / 1000.0).ToString(".###", CultureInfo.InvariantCulture);
        return string.Create(CultureInfo.InvariantCulture, $"{totalHours:00}:{ts.Minutes:00}:{ts.Seconds:00}{frac}");
    }

    public sealed record NormalizedClipBand(double StartFraction, double WidthFraction, string Label);

    public static NormalizedClipBand? TryComputeNormalizedBand(
        string? startText,
        string? endText,
        double totalDurationSeconds)
    {
        if (!double.IsFinite(totalDurationSeconds) || totalDurationSeconds <= 0)
        {
            return null;
        }

        if (!TryParseRange(startText, endText, out var section, out var startSec, out var endSec, out _) ||
            string.IsNullOrWhiteSpace(section))
        {
            return null;
        }

        double s = Math.Clamp(startSec ?? 0.0, 0.0, totalDurationSeconds);
        double e = Math.Clamp(endSec ?? totalDurationSeconds, 0.0, totalDurationSeconds);
        if (e <= s)
        {
            return null;
        }

        double startFrac = s / totalDurationSeconds;
        double widthFrac = Math.Max(0.01, (e - s) / totalDurationSeconds);
        widthFrac = Math.Min(widthFrac, 1.0 - startFrac);
        return new NormalizedClipBand(startFrac, widthFrac, $"{FormatShortTime(s)}–{FormatShortTime(e)}");
    }

    public static string FormatExportGifButtonLabel(string? startText, string? endText)
    {
        if (!TryParseRange(startText, endText, out var section, out var startSec, out var endSec, out _) ||
            string.IsNullOrWhiteSpace(section))
        {
            return "另存为 GIF（当前片段）";
        }

        var sLabel = FormatShortTime(startSec ?? 0.0);
        var eLabel = endSec is double ev ? FormatShortTime(ev) : "末尾";
        return $"导出片段 GIF（{sLabel}–{eLabel}）";
    }

    private static string FormatShortTime(double seconds)
    {
        var ts = TimeSpan.FromSeconds(Math.Max(0, seconds));
        return ts.TotalHours >= 1
            ? string.Create(CultureInfo.InvariantCulture, $"{(int)ts.TotalHours}:{ts.Minutes:00}:{ts.Seconds:00}")
            : string.Create(CultureInfo.InvariantCulture, $"{ts.Minutes:00}:{ts.Seconds:00}");
    }

    private static bool TryParseTime(string text, out double seconds)
    {
        seconds = 0;
        if (text.StartsWith('-'))
        {
            return false;
        }

        var parts = text.Split(':');
        if (parts.Length == 1)
        {
            if (double.TryParse(parts[0], NumberStyles.AllowDecimalPoint, CultureInfo.InvariantCulture, out var s) &&
                double.IsFinite(s) && s >= 0)
            {
                seconds = s;
                return true;
            }
            return false;
        }

        if (parts.Length == 2)
        {
            if (int.TryParse(parts[0], NumberStyles.None, CultureInfo.InvariantCulture, out var m) &&
                double.TryParse(parts[1], NumberStyles.AllowDecimalPoint, CultureInfo.InvariantCulture, out var s) &&
                m >= 0 && double.IsFinite(s) && s >= 0 && s < 60)
            {
                seconds = m * 60.0 + s;
                return true;
            }
            return false;
        }

        if (parts.Length == 3)
        {
            if (int.TryParse(parts[0], NumberStyles.None, CultureInfo.InvariantCulture, out var h) &&
                int.TryParse(parts[1], NumberStyles.None, CultureInfo.InvariantCulture, out var m) &&
                double.TryParse(parts[2], NumberStyles.AllowDecimalPoint, CultureInfo.InvariantCulture, out var s) &&
                h >= 0 && m >= 0 && m < 60 && double.IsFinite(s) && s >= 0 && s < 60)
            {
                seconds = h * 3600.0 + m * 60.0 + s;
                return true;
            }
            return false;
        }

        return false;
    }
}
