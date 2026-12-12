using System.IO;
using System.Text;
using System.Text.Json;

namespace XiaoPang.Core.Downloads;

/// <summary>
/// 本地下载历史 JSON 读写器（最多保留 200 条、URL 自动脱敏、临时文件原子替换）。
/// </summary>
public static class DownloadHistoryStore
{
    public const int MaxEntries = 200;

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        WriteIndented = true
    };

    private static readonly UTF8Encoding Utf8NoBom = new(encoderShouldEmitUTF8Identifier: false);

    public static List<DownloadHistoryEntry> Load(string filePath)
    {
        if (string.IsNullOrWhiteSpace(filePath) || !File.Exists(filePath))
        {
            return new List<DownloadHistoryEntry>();
        }

        try
        {
            var json = File.ReadAllText(filePath, Utf8NoBom);
            if (string.IsNullOrWhiteSpace(json))
            {
                return new List<DownloadHistoryEntry>();
            }

            var items = JsonSerializer.Deserialize<List<DownloadHistoryEntry>>(json, JsonOptions);
            if (items is null)
            {
                return new List<DownloadHistoryEntry>();
            }

            return items
                .Take(MaxEntries)
                .Select(DownloadHistoryEntry.SanitizeEntry)
                .ToList();
        }
        catch
        {
            return new List<DownloadHistoryEntry>();
        }
    }

    public static void Save(string filePath, IReadOnlyList<DownloadHistoryEntry> entries)
    {
        var fullPath = Path.GetFullPath(filePath);
        var dir = Path.GetDirectoryName(fullPath);
        if (!string.IsNullOrWhiteSpace(dir))
        {
            Directory.CreateDirectory(dir);
        }

        var trimmed = entries
            .Take(MaxEntries)
            .Select(DownloadHistoryEntry.SanitizeEntry)
            .ToList();

        var tmpPath = $"{fullPath}.{Guid.NewGuid():N}.tmp";
        try
        {
            var json = JsonSerializer.Serialize(trimmed, JsonOptions);
            File.WriteAllText(tmpPath, json, Utf8NoBom);
            File.Move(tmpPath, fullPath, overwrite: true);
        }
        finally
        {
            if (File.Exists(tmpPath))
            {
                try { File.Delete(tmpPath); } catch { /* ignore cleanup error */ }
            }
        }
    }

    /// <summary>
    /// 按 Key 插入或更新最新一条记录（同一作品增量补存页时合并已保存页键与文件路径）。
    /// </summary>
    public static DownloadHistoryEntry Upsert(List<DownloadHistoryEntry> list, DownloadHistoryEntry incoming)
    {
        var clean = DownloadHistoryEntry.SanitizeEntry(incoming);
        if (!string.IsNullOrWhiteSpace(clean.Key))
        {
            var existingIdx = list.FindIndex(x => string.Equals(x.Key, clean.Key, StringComparison.Ordinal));
            if (existingIdx >= 0)
            {
                var prev = list[existingIdx];
                foreach (var key in prev.ItemKeys)
                {
                    if (!clean.ItemKeys.Contains(key, StringComparer.Ordinal))
                    {
                        clean.ItemKeys.Add(key);
                    }
                }

                foreach (var file in prev.OutputFiles)
                {
                    if (!clean.OutputFiles.Contains(file, StringComparer.OrdinalIgnoreCase))
                    {
                        clean.OutputFiles.Add(file);
                    }
                }

                list.RemoveAt(existingIdx);
            }
        }

        list.Insert(0, clean);
        if (list.Count > MaxEntries)
        {
            list.RemoveRange(MaxEntries, list.Count - MaxEntries);
        }

        return clean;
    }
}
