using System.Security.Cryptography;
using System.Text;

namespace XiaoPang.Core.Downloads;

public static class VideoIdentity
{
    // Keep the exact path and query, including case. Do not expose signed URLs in filenames.
    private static string Fingerprint(string text) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(text))).ToLowerInvariant();

    public static string Source(string url, int? playlistIndex = null) =>
        Fingerprint(playlistIndex is null ? url.Trim() : $"{url.Trim()}\nitem:{playlistIndex}");

    public static string OutputTemplate(string url, string selector) =>
        $"%(title).80s [%(id).40s-{Fingerprint(url.Trim() + "\n" + selector)[..16]}].%(ext)s";

    public static string StagingDirectory(string outputDir, string? resumeToken) =>
        !string.IsNullOrWhiteSpace(resumeToken) && Guid.TryParseExact(resumeToken.Trim(), "N", out var guid)
            ? Path.Combine(outputDir, $".staging-{guid:N}")
            : Path.Combine(outputDir, $".staging-{Guid.NewGuid():N}");
}
