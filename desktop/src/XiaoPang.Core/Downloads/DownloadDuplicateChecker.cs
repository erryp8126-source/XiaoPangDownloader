using System.IO;

namespace XiaoPang.Core.Downloads;

public sealed record MediaDuplicateCheckResult(
    IReadOnlyList<int> DuplicatePages,
    IReadOnlyList<int> NewPages,
    string? ExistingOutputDirectory)
{
    public bool HasDuplicates => DuplicatePages.Count > 0;
    public bool AllDuplicates => DuplicatePages.Count > 0 && NewPages.Count == 0;

    public string FormatDuplicatePagesText() =>
        DuplicatePages.Count switch
        {
            0 => string.Empty,
            1 => $"第 {DuplicatePages[0]} 页",
            _ => $"第 {string.Join("、", DuplicatePages)} 页"
        };
}

/// <summary>
/// 基于历史记录 + 本地文件仍存在的防重校验器。
/// </summary>
public static class DownloadDuplicateChecker
{
    // Older history stores one key per page. Check file names as well so a saved
    // photo never hides a missing video (or vice versa).
    public static bool HasAsset(IEnumerable<DownloadHistoryEntry> history, string key, int page,
        bool motion, Func<string, bool> exists, out string? directory)
    {
        var suffix = motion ? $"_{page:D2}_motion" : $"_{page:D2}";
        foreach (var entry in history)
        {
            if (!entry.ItemKeys.Contains(key, StringComparer.Ordinal)) continue;
            foreach (var path in entry.OutputFiles)
            {
                var rawStem = FileNameCollisionPolicy.SplitStemAndExtension(Path.GetFileName(path)).Stem;
                var stem = FileNameCollisionPolicy.StripTrailingCounter(rawStem);
                if (!stem.EndsWith(suffix, StringComparison.OrdinalIgnoreCase)
                    || !exists(path)) continue;
                directory = Path.GetDirectoryName(path);
                return true;
            }
        }
        directory = null;
        return false;
    }

    public static MediaDuplicateCheckResult CheckMediaPages(
        string platformKey,
        string workId,
        IReadOnlyList<int> selectedPageIndices,
        IReadOnlyList<DownloadHistoryEntry> history,
        Func<string, bool> fileExists)
    {
        var duplicates = new List<int>();
        var fresh = new List<int>();
        string? existingDir = null;

        foreach (var pageIdx in selectedPageIndices.Distinct().OrderBy(p => p))
        {
            var targetKey = DownloadHistoryEntry.BuildMediaItemKey(platformKey, workId, pageIdx);
            var matched = false;

            foreach (var entry in history)
            {
                if (!entry.ItemKeys.Contains(targetKey, StringComparer.Ordinal))
                {
                    continue;
                }

                if (HasExistingFileForPage(entry, pageIdx, fileExists))
                {
                    matched = true;
                    existingDir ??= entry.OutputDirectory;
                    break;
                }
            }

            if (matched)
            {
                duplicates.Add(pageIdx);
            }
            else
            {
                fresh.Add(pageIdx);
            }
        }

        return new MediaDuplicateCheckResult(duplicates, fresh, existingDir);
    }

    public static (bool IsDuplicate, string? ExistingFilePath, string? ExistingOutputDir) CheckYtDlpVideo(
        string videoId,
        string formatSelector,
        IReadOnlyList<DownloadHistoryEntry> history,
        Func<string, bool> fileExists)
    {
        if (string.IsNullOrWhiteSpace(videoId) || string.IsNullOrWhiteSpace(formatSelector))
        {
            return (false, null, null);
        }

        var targetKey = DownloadHistoryEntry.BuildYtDlpItemKey(videoId, formatSelector);
        foreach (var entry in history)
        {
            if (!entry.ItemKeys.Contains(targetKey, StringComparer.Ordinal))
            {
                continue;
            }

            var existingFile = entry.OutputFiles.FirstOrDefault(f => !string.IsNullOrWhiteSpace(f) && fileExists(f));
            if (existingFile is not null)
            {
                return (true, existingFile, entry.OutputDirectory);
            }
        }

        return (false, null, null);
    }

    private static bool HasExistingFileForPage(
        DownloadHistoryEntry entry,
        int pageIndex,
        Func<string, bool> fileExists)
    {
        if (entry.OutputFiles.Count == 0)
        {
            return false;
        }

        var suffix = $"_{pageIndex:D2}";
        var motionSuffix = $"_{pageIndex:D2}_motion";
        var matchedNamedFiles = entry.OutputFiles
            .Where(f =>
            {
                var rawStem = FileNameCollisionPolicy.SplitStemAndExtension(Path.GetFileName(f)).Stem;
                var stem = FileNameCollisionPolicy.StripTrailingCounter(rawStem);
                return stem.EndsWith(suffix, StringComparison.OrdinalIgnoreCase) ||
                       stem.EndsWith(motionSuffix, StringComparison.OrdinalIgnoreCase);
            })
            .ToList();

        if (matchedNamedFiles.Count > 0)
        {
            return matchedNamedFiles.Any(fileExists);
        }

        return entry.ItemKeys.Count == 1 && entry.OutputFiles.Any(fileExists);
    }
}
