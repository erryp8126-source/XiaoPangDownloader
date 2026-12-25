using System.IO;
using System.Security.Cryptography;
using System.Text.Json;
using XiaoPang.Core.Downloads;

namespace XiaoPang.Desktop.Services;

// Only source links and the user's choices survive restart. Signed media URLs
// and request headers are fetched anew. DPAPI binds links to the Windows user.
internal sealed class PendingDownloadStore(string directory)
{
    private string FileFor(PendingDownload item) => Path.Combine(directory, $"{Guid.ParseExact(item.Id, "N"):N}.pending");

    public IEnumerable<PendingDownload> Load(Action<Exception> onError)
    {
        if (!Directory.Exists(directory)) yield break;
        foreach (var path in Directory.GetFiles(directory, "*.pending").OrderBy(File.GetCreationTimeUtc))
        {
            PendingDownload item;
            try
            {
                var bytes = ProtectedData.Unprotect(File.ReadAllBytes(path), null, DataProtectionScope.CurrentUser);
                item = JsonSerializer.Deserialize<PendingDownload>(bytes) ?? throw new InvalidDataException();
                if (!string.Equals(FileFor(item), path, StringComparison.OrdinalIgnoreCase))
                    throw new InvalidDataException();
            }
            catch (Exception error)
            {
                onError(error);
                continue;
            }
            yield return item;
        }
    }

    public void Save(PendingDownload item)
    {
        Directory.CreateDirectory(directory);
        var path = FileFor(item);
        var temp = path + ".tmp";
        try
        {
            var bytes = ProtectedData.Protect(JsonSerializer.SerializeToUtf8Bytes(item), null, DataProtectionScope.CurrentUser);
            File.WriteAllBytes(temp, bytes);
            File.Move(temp, path, overwrite: true);
        }
        finally { File.Delete(temp); }
    }

    public void Forget(PendingDownload item)
    {
        File.Delete(FileFor(item));
        if (item.Gallery is null && !string.IsNullOrWhiteSpace(item.SaveRoot))
        {
            var roots = new HashSet<string>(StringComparer.OrdinalIgnoreCase)
            {
                Path.Combine(item.SaveRoot, "yt-dlp")
            };
            if (!string.IsNullOrWhiteSpace(item.VideoOutputDir))
            {
                roots.Add(item.VideoOutputDir);
            }

            foreach (var root in roots)
            {
                try
                {
                    var stagingDir = VideoIdentity.StagingDirectory(root, item.Id);
                    if (Directory.Exists(stagingDir))
                    {
                        Directory.Delete(stagingDir, recursive: true);
                    }
                }
                catch
                {
                    // Best-effort cleanup of abandoned staging files.
                }
            }
        }
    }
}
