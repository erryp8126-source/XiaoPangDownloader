using System.IO;
using System.Security.Cryptography;
using System.Text.Json;
using XiaoPang.Core.Downloads;

namespace XiaoPang.Desktop.Services;

internal sealed class FavoriteStore(string file)
{
    public List<FavoriteLink> Read()
    {
        byte[] encrypted;
        try { encrypted = File.ReadAllBytes(file); }
        catch (FileNotFoundException) { return []; }
        catch (DirectoryNotFoundException) { return []; }
        var json = ProtectedData.Unprotect(encrypted, null, DataProtectionScope.CurrentUser);
        return JsonSerializer.Deserialize<List<FavoriteLink>>(json) ?? throw new InvalidDataException();
    }

    public List<FavoriteLink> Update(Func<List<FavoriteLink>, List<FavoriteLink>> change)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(file)!);
        using var guard = File.Open(file + ".lock", FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None);
        var next = change(Read());
        var bytes = ProtectedData.Protect(JsonSerializer.SerializeToUtf8Bytes(next), null, DataProtectionScope.CurrentUser);
        var temp = file + ".tmp";
        try
        {
            File.WriteAllBytes(temp, bytes);
            File.Move(temp, file, overwrite: true);
        }
        finally { File.Delete(temp); }
        return next;
    }
}
