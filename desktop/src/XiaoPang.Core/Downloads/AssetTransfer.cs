using System.Security.Cryptography;

namespace XiaoPang.Core.Downloads;

public sealed record SavedAsset(string FileName, long Length, string Sha256)
{
    public async Task<bool> MatchesAsync(string path, CancellationToken ct)
    {
        if (Length <= 0 || !string.Equals(Path.GetFileName(path), FileName, StringComparison.OrdinalIgnoreCase))
            return false;
        try
        {
            await using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read,
                65536, FileOptions.Asynchronous | FileOptions.SequentialScan);
            if (stream.Length != Length) return false;
            var hash = await SHA256.HashDataAsync(stream, ct).ConfigureAwait(false);
            return Convert.ToHexString(hash) == Sha256;
        }
        catch (FileNotFoundException) { return false; }
        catch (DirectoryNotFoundException) { return false; }
    }
}

public static class AssetTransfer
{
    public static async Task<SavedAsset> SaveAsync(
        Stream source,
        string path,
        long? expectedSize,
        CancellationToken ct,
        bool overwriteExisting = false,
        Action<string>? validateTempFile = null,
        Func<string, string>? resolveFinalFileName = null)
    {
        var destDir = Path.GetDirectoryName(path)!;
        Directory.CreateDirectory(destDir);
        var temp = Path.Combine(destDir, $".{Guid.NewGuid():N}.tmp");
        try
        {
            using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
            long length = 0;
            await using (var output = new FileStream(temp, FileMode.CreateNew, FileAccess.Write,
                FileShare.None, 65536, FileOptions.Asynchronous | FileOptions.SequentialScan))
            {
                var buffer = new byte[65536];
                while (true)
                {
                    int read = await source.ReadAsync(buffer.AsMemory(), ct).ConfigureAwait(false);
                    if (read == 0) break;
                    await output.WriteAsync(buffer.AsMemory(0, read), ct).ConfigureAwait(false);
                    hash.AppendData(buffer, 0, read);
                    length += read;
                }
            }
            if (length == 0 || (expectedSize.HasValue && length != expectedSize.Value))
                throw new InvalidDataException("文件不完整，请重试。");
            ct.ThrowIfCancellationRequested();
            validateTempFile?.Invoke(temp);
            var targetFileName = resolveFinalFileName is not null
                ? resolveFinalFileName(temp)
                : Path.GetFileName(path);
            if (!IsSafeFinalFileName(targetFileName))
            {
                throw new InvalidDataException("目标文件名无效，已拒绝保存。");
            }
            ct.ThrowIfCancellationRequested();

            string finalPath;
            if (overwriteExisting)
            {
                var resolvedPath = Path.Combine(destDir, targetFileName);
                File.Move(temp, resolvedPath, overwrite: true);
                finalPath = resolvedPath;
            }
            else
            {
                finalPath = FileNameCollisionPolicy.MoveTempFileAtomically(temp, destDir, targetFileName);
            }
            return new SavedAsset(Path.GetFileName(finalPath), length, Convert.ToHexString(hash.GetHashAndReset()));
        }
        finally
        {
            try { if (File.Exists(temp)) File.Delete(temp); }
            catch { }
        }
    }

    internal static bool IsSafeFinalFileName(string? name)
    {
        if (string.IsNullOrWhiteSpace(name)) return false;
        if (name is "." or "..") return false;
        if (name.IndexOfAny([Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar, ':']) >= 0) return false;
        var invalid = Path.GetInvalidFileNameChars();
        foreach (var ch in name)
        {
            if (char.IsControl(ch) || Array.IndexOf(invalid, ch) >= 0) return false;
        }
        if (name.EndsWith(' ') || name.EndsWith('.')) return false;
        return true;
    }
}
