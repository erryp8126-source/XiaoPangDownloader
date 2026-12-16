using System.IO;
using System.Text;
using System.Text.RegularExpressions;

namespace XiaoPang.Core.Downloads;

/// <summary>
/// 纯核心层重名序号与并发原子落盘策略，与 Android 端 <c>DownloadPathPolicy</c> 保持一致：
/// <c>文件.ext</c> → <c>文件 (1).ext</c> → <c>文件 (2).ext</c>，不覆盖既有文件。
/// </summary>
public static partial class FileNameCollisionPolicy
{
    private static readonly string[] CompoundExtensions =
    [
        ".tar.gz",
        ".tar.bz2",
        ".tar.xz",
        ".tar.zst",
        ".tar.lz",
        ".tar.lz4",
        ".tar.lzma",
        ".tar.br",
        ".user.js"
    ];

    private const int MaxSegmentChars = 255;
    private const int MaxNumberedCandidates = 999;

    [GeneratedRegex(@"^(.+?)\s*\((\d{1,3})\)$", RegexOptions.CultureInvariant)]
    private static partial Regex TrailingCounterRegex();

    /// <summary>
    /// 拆分文件名为 <c>(Stem, Extension)</c>：
    /// 保留扩展名原始大小写，完整识别复合扩展名（如 <c>.tar.gz</c>）、前导点隐藏文件、
    /// 多点文件名及无扩展名/点后含空格标题。
    /// </summary>
    public static (string Stem, string Extension) SplitStemAndExtension(string fileName)
    {
        if (string.IsNullOrEmpty(fileName))
        {
            return (string.Empty, string.Empty);
        }

        var lower = fileName.ToLowerInvariant();
        foreach (var compound in CompoundExtensions)
        {
            if (lower.EndsWith(compound, StringComparison.Ordinal) && fileName.Length > compound.Length)
            {
                int splitAt = fileName.Length - compound.Length;
                if (splitAt > 0)
                {
                    return (fileName[..splitAt], fileName[splitAt..]);
                }
            }
        }

        int dot = fileName.LastIndexOf('.');
        if (dot <= 0 || dot == fileName.Length - 1)
        {
            return (fileName, string.Empty);
        }

        var extToken = fileName[(dot + 1)..];
        if (extToken.Length > 20 || extToken.Any(ch => char.IsWhiteSpace(ch) || ch is '/' or '\\'))
        {
            return (fileName, string.Empty);
        }

        return (fileName[..dot], fileName[dot..]);
    }

    /// <summary>
    /// 仅剥离主干末尾合法的 1~3 位冲突编号（如 <c> (1)</c>），保留 <c>(2026)</c> 等 4 位数年份。
    /// </summary>
    public static string StripTrailingCounter(string stem)
    {
        if (string.IsNullOrEmpty(stem))
        {
            return string.Empty;
        }

        var match = TrailingCounterRegex().Match(stem);
        if (match.Success && !string.IsNullOrWhiteSpace(match.Groups[1].Value))
        {
            return match.Groups[1].Value.TrimEnd();
        }

        return stem;
    }

    public static IEnumerable<string> CandidateSequence(
        string fileName,
        int maxIndex = MaxNumberedCandidates,
        long? fallbackNowMs = null)
    {
        if (string.IsNullOrWhiteSpace(fileName))
        {
            throw new ArgumentException("Filename cannot be empty.", nameof(fileName));
        }

        var (origStem, ext) = SplitStemAndExtension(fileName);
        yield return FormatWithSuffix(origStem, string.Empty, ext);

        var counterMatch = TrailingCounterRegex().Match(origStem);
        string baseStem;
        int startIndex;
        if (counterMatch.Success && !string.IsNullOrWhiteSpace(counterMatch.Groups[1].Value))
        {
            baseStem = counterMatch.Groups[1].Value.TrimEnd();
            startIndex = int.TryParse(counterMatch.Groups[2].Value, out int n) ? n + 1 : 1;
        }
        else
        {
            baseStem = origStem;
            startIndex = 1;
        }

        int limit = Math.Max(maxIndex, 1);
        for (int i = 0; i < limit; i++)
        {
            int number = startIndex + i;
            yield return FormatWithSuffix(baseStem, $" ({number})", ext);
        }

        long ts = fallbackNowMs ?? DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        yield return FormatWithSuffix(baseStem, $"_{ts}", ext);
        yield return FormatWithSuffix(baseStem, $"_{ts}_{Guid.NewGuid().ToString("N")[..8]}", ext);
    }

    public static string ResolveAvailableName(
        string desiredName,
        IEnumerable<string> existingNames,
        long? fallbackNowMs = null)
    {
        var existingSet = new HashSet<string>(existingNames, StringComparer.OrdinalIgnoreCase);
        foreach (var candidate in CandidateSequence(desiredName, fallbackNowMs: fallbackNowMs))
        {
            if (!existingSet.Contains(candidate))
            {
                return candidate;
            }
        }

        var (stem, ext) = SplitStemAndExtension(desiredName);
        long ts = fallbackNowMs ?? DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        return FormatWithSuffix(stem, $"_{ts}_{Guid.NewGuid().ToString("N")[..8]}", ext);
    }

    /// <summary>
    /// 使用 <c>File.Move(..., overwrite: false)</c> 将同卷临时文件原子移动至目标目录并按需追加 <c> (n)</c> 序号；
    /// 多线程并发命中同一候选名时由操作系统拒绝覆盖并自动顺延下一序号。
    /// </summary>
    public static string MoveTempFileAtomically(string tempFilePath, string destDir, string desiredFileName)
    {
        Directory.CreateDirectory(destDir);
        var leafName = Path.GetFileName(desiredFileName);
        if (string.IsNullOrWhiteSpace(leafName))
        {
            leafName = $"download_{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()}";
        }

        foreach (var candidate in CandidateSequence(leafName))
        {
            var candidatePath = Path.Combine(destDir, candidate);
            if (File.Exists(candidatePath) || Directory.Exists(candidatePath))
            {
                continue;
            }

            try
            {
                File.Move(tempFilePath, candidatePath, overwrite: false);
                return candidatePath;
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                // 若临时文件仍在且目标已被并发线程抢先创建，安全顺延下一序号；其他 IO 错误立即上抛
                if (File.Exists(tempFilePath) && (File.Exists(candidatePath) || Directory.Exists(candidatePath)))
                {
                    continue;
                }

                throw;
            }
        }

        throw new IOException($"无法在目录中为文件分配不冲突名称：{desiredFileName}");
    }

    private static string FormatWithSuffix(string stem, string suffix, string ext)
    {
        var tail = string.Concat(suffix, ext);
        int maxStemChars = Math.Max(MaxSegmentChars - tail.Length, 1);
        var trimmedStem = TrimToCharLimit(stem, maxStemChars);
        return string.Concat(trimmedStem, tail);
    }

    private static string TrimToCharLimit(string value, int maxChars)
    {
        if (value.Length <= maxChars)
        {
            return value;
        }

        var sb = new StringBuilder(maxChars);
        foreach (var rune in value.EnumerateRunes())
        {
            if (sb.Length + rune.Utf16SequenceLength > maxChars)
            {
                break;
            }
            sb.Append(rune.ToString());
        }

        return sb.Length > 0 ? sb.ToString() : value[..1];
    }
}
