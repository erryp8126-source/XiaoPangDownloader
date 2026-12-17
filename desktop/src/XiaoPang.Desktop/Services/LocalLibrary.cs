using System.IO;
using System.Text.Json;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.Settings;

namespace XiaoPang.Desktop.Services;

internal static class LocalLibrary
{
    public static string Root =>
        Environment.GetEnvironmentVariable("XIAOPANG_DATA_DIR") is { Length: > 0 } custom && !string.IsNullOrWhiteSpace(custom)
            ? Path.GetFullPath(custom)
            : Path.Combine(Environment.GetFolderPath(
                Environment.SpecialFolder.LocalApplicationData), "XiaoPangDownloader", "data");

    // Only seed a fresh profile. Deleting a favorite or finishing a task must be permanent.
    public static void Initialize(string root, string legacy)
    {
        Directory.CreateDirectory(root);
        var marker = Path.Combine(root, ".initialized");
        if (File.Exists(marker)) return;
        foreach (var file in new[] { "settings.json", "favorites.v1", "history.json" })
            CopyMissing(Path.Combine(legacy, file), Path.Combine(root, file));

        var pending = Path.Combine(legacy, "pending");
        if (Directory.Exists(pending))
            foreach (var file in Directory.GetFiles(pending, "*.pending"))
                CopyMissing(file, Path.Combine(root, "pending", Path.GetFileName(file)));
        File.WriteAllText(marker, "1");
    }

    private static void CopyMissing(string source, string dest)
    {
        if (!File.Exists(source) || File.Exists(dest)) return;
        Directory.CreateDirectory(Path.GetDirectoryName(dest)!);
        var tmp = dest + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            File.Copy(source, tmp);
            File.Move(tmp, dest);
        }
        finally { File.Delete(tmp); }
    }

    public static AppSettings? Import(string source, string root, bool includeSettings)
    {
        if (Path.TrimEndingDirectorySeparator(Path.GetFullPath(source)).Equals(
            Path.TrimEndingDirectorySeparator(Path.GetFullPath(root)), StringComparison.OrdinalIgnoreCase))
            throw new InvalidOperationException("已在使用此目录。");
        var settingsFile = Path.Combine(source, "settings.json");
        var settings = includeSettings
            ? JsonSerializer.Deserialize<AppSettings>(File.ReadAllBytes(settingsFile)) ?? throw new InvalidDataException()
            : null;
        var favorites = new FavoriteStore(Path.Combine(source, "favorites.v1")).Read();
        var historyFile = Path.Combine(source, "history.json");
        var history = File.Exists(historyFile)
            ? JsonSerializer.Deserialize<List<DownloadHistoryEntry>>(File.ReadAllBytes(historyFile)) ?? throw new InvalidDataException()
            : new List<DownloadHistoryEntry>();
        var tasks = new PendingDownloadStore(Path.Combine(source, "pending"))
            .Load(e => throw new InvalidDataException("无法读取旧任务，请确认 Windows 帐户。", e)).ToList();
        if (settings is null && favorites.Count + history.Count + tasks.Count == 0)
            throw new InvalidOperationException("没有可导入的记录，请选择旧程序或其 data 文件夹。");

        if (favorites.Count > 0)
            new FavoriteStore(Path.Combine(root, "favorites.v1")).Update(current =>
                current.Concat(favorites).DistinctBy(x => x.Target).ToList());
        if (history.Count > 0)
        {
            var dest = Path.Combine(root, "history.json");
            var current = DownloadHistoryStore.Load(dest);
            // Preserve current metadata and combine separate pages of the same gallery.
            var merged = new List<DownloadHistoryEntry>();
            foreach (var entry in history.Take(DownloadHistoryStore.MaxEntries).Reverse().Concat(current.AsEnumerable().Reverse()))
                DownloadHistoryStore.Upsert(merged, entry);
            merged = merged.OrderByDescending(x => x.CompletedAtUtc).ToList();
            DownloadHistoryStore.Save(dest, merged);
        }
        foreach (var task in tasks)
        {
            var file = task.Id + ".pending";
            CopyMissing(Path.Combine(source, "pending", file), Path.Combine(root, "pending", file));
        }
        if (settings is not null) AppSettingsStore.Save(Path.Combine(root, "settings.json"), settings);
        return settings;
    }
}
