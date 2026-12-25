using System.Globalization;
using System.IO;
using System.Text;
using XiaoPang.Core.Douyin;
using XiaoPang.Core.Platforms;

namespace XiaoPang.Core.Downloads;

public enum SaveArchiveMode
{
    Flat,
    ByPlatform,
    ByPlatformAndAuthor,
    ByDateAndTitle
}

/// <summary>
/// Resolves save subdirectories according to user archive presets while defending against
/// path traversal and Windows reserved device filenames.
/// </summary>
public static class SaveArchivePolicy
{
    private static readonly HashSet<string> WindowsReservedNames = new(StringComparer.OrdinalIgnoreCase)
    {
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    };

    public static SaveArchiveMode ParseMode(string? raw)
    {
        if (!string.IsNullOrWhiteSpace(raw) &&
            Enum.TryParse<SaveArchiveMode>(raw.Trim(), ignoreCase: true, out var parsed) &&
            Enum.IsDefined(parsed))
        {
            return parsed;
        }

        return SaveArchiveMode.Flat;
    }

    public static string SanitizePathSegment(string? raw, string fallback, int maxLength = 48)
    {
        var input = raw?.Trim() ?? string.Empty;
        var invalid = Path.GetInvalidFileNameChars().ToHashSet();
        invalid.Add('/');
        invalid.Add('\\');

        var sb = new StringBuilder(input.Length);
        var lastWasReplaced = false;
        foreach (var ch in input)
        {
            if (char.IsControl(ch) || invalid.Contains(ch))
            {
                if (!lastWasReplaced && sb.Length > 0)
                {
                    sb.Append('_');
                    lastWasReplaced = true;
                }
            }
            else
            {
                sb.Append(ch);
                lastWasReplaced = false;
            }
        }

        var cleaned = sb.ToString().Trim().TrimEnd('.', ' ', '_').TrimStart('.');
        while (cleaned.Contains("..", StringComparison.Ordinal))
        {
            cleaned = cleaned.Replace("..", "_", StringComparison.Ordinal);
        }

        if (cleaned.Length > maxLength)
        {
            cleaned = cleaned[..maxLength].TrimEnd('.', ' ', '_');
        }

        if (string.IsNullOrWhiteSpace(cleaned) || cleaned == "." || cleaned == "..")
        {
            cleaned = fallback;
        }

        var firstDot = cleaned.IndexOf('.');
        var stem = (firstDot >= 0 ? cleaned[..firstDot] : cleaned).TrimEnd(' ');
        if (WindowsReservedNames.Contains(cleaned) || WindowsReservedNames.Contains(stem))
        {
            cleaned = firstDot >= 0
                ? $"{stem}_{cleaned[firstDot..]}"
                : cleaned + "_";
        }

        return cleaned;
    }

    public static string ResolveGalleryDirectory(
        string saveRoot,
        SaveArchiveMode mode,
        GalleryPlatform platform,
        string? author,
        string? title,
        string workId,
        DateTimeOffset? now = null)
    {
        var prefix = GalleryPlatformMeta.GetKey(platform);
        var safeWorkId = SanitizePathSegment(workId, "work", maxLength: 32);
        var safeTitle = DouyinLinkUtils.SanitizeFileName(title ?? string.Empty, $"{prefix}_{safeWorkId}");
        var leaf = $"{safeTitle}_{safeWorkId}";
        var platformFolder = SanitizePathSegment(GalleryPlatformMeta.GetDisplayName(platform), prefix, maxLength: 24);
        var authorFolder = SanitizePathSegment(author, "未知作者", maxLength: 40);
        var monthFolder = (now ?? DateTimeOffset.Now).ToString("yyyy-MM", CultureInfo.InvariantCulture);

        return mode switch
        {
            SaveArchiveMode.ByPlatform => Path.Combine(saveRoot, platformFolder, leaf),
            SaveArchiveMode.ByPlatformAndAuthor => Path.Combine(saveRoot, platformFolder, authorFolder, leaf),
            SaveArchiveMode.ByDateAndTitle => Path.Combine(saveRoot, monthFolder, leaf),
            _ => Path.Combine(saveRoot, leaf)
        };
    }

    public static string ResolveVideoDirectory(
        string saveRoot,
        SaveArchiveMode mode,
        string? author = null,
        string? siteOrPlatform = null,
        DateTimeOffset? now = null)
    {
        var platformFolder = SanitizePathSegment(siteOrPlatform, "视频", maxLength: 24);
        var authorFolder = SanitizePathSegment(author, "未知作者", maxLength: 40);
        var monthFolder = (now ?? DateTimeOffset.Now).ToString("yyyy-MM", CultureInfo.InvariantCulture);

        return mode switch
        {
            SaveArchiveMode.ByPlatform => Path.Combine(saveRoot, platformFolder),
            SaveArchiveMode.ByPlatformAndAuthor => Path.Combine(saveRoot, platformFolder, authorFolder),
            SaveArchiveMode.ByDateAndTitle => Path.Combine(saveRoot, monthFolder, "yt-dlp"),
            _ => Path.Combine(saveRoot, "yt-dlp")
        };
    }
}
