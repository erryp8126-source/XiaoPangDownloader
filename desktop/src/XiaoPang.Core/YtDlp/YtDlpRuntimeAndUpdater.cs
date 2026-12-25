using System.IO;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace XiaoPang.Core.YtDlp;

public enum JsRuntimeKind
{
    Deno,
    Node,
    QuickJs
}

public sealed record JsRuntimeInfo(JsRuntimeKind Kind, string ExecutablePath)
{
    public string DisplayName => Kind switch
    {
        JsRuntimeKind.Deno => "Deno",
        JsRuntimeKind.Node => "Node.js",
        JsRuntimeKind.QuickJs => "QuickJS",
        _ => Kind.ToString()
    };

    public string ToYtDlpArgument()
    {
        var id = Kind switch
        {
            JsRuntimeKind.Deno => "deno",
            JsRuntimeKind.Node => "node",
            JsRuntimeKind.QuickJs => "quickjs",
            _ => "deno"
        };
        return $"{id}:{ExecutablePath.Trim()}";
    }
}

public enum YtDlpUpdateChannel
{
    Stable,
    Nightly
}

public sealed record YtDlpReleaseAsset(
    string TagName,
    string DownloadUrl,
    string ChecksumsUrl,
    string AssetName = "yt-dlp.exe");

public sealed record PreferredToolSelection(string? Path, bool IsUserUpdated);

/// <summary>
/// Pure helper logic for safe yt-dlp self-update checks, SHA-256 verification, and tool priority.
/// </summary>
public static partial class YtDlpUpdaterLogic
{
    private static readonly HashSet<string> TrustedHosts = new(StringComparer.OrdinalIgnoreCase)
    {
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    };

    [GeneratedRegex(@"^([0-9a-fA-F]{64})\s+\*?(.+?)\s*$")]
    private static partial Regex ChecksumLineRegex();

    public static string BuildReleaseApiUrl(YtDlpUpdateChannel channel) => channel switch
    {
        YtDlpUpdateChannel.Nightly => "https://api.github.com/repos/yt-dlp/yt-dlp-nightly-builds/releases/latest",
        _ => "https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest"
    };

    public static YtDlpUpdateChannel ParseChannel(string? value)
    {
        if (!string.IsNullOrWhiteSpace(value) &&
            Enum.TryParse<YtDlpUpdateChannel>(value.Trim(), ignoreCase: true, out var parsed) &&
            Enum.IsDefined(parsed))
        {
            return parsed;
        }

        return YtDlpUpdateChannel.Stable;
    }

    public static bool IsTrustedReleaseUrl(string? url)
    {
        if (string.IsNullOrWhiteSpace(url))
        {
            return false;
        }

        if (!Uri.TryCreate(url.Trim(), UriKind.Absolute, out var uri))
        {
            return false;
        }

        if (!string.Equals(uri.Scheme, Uri.UriSchemeHttps, StringComparison.OrdinalIgnoreCase))
        {
            return false;
        }

        if (!string.IsNullOrEmpty(uri.UserInfo))
        {
            return false;
        }

        return TrustedHosts.Contains(uri.Host);
    }

    public static YtDlpReleaseAsset ParseReleaseJson(string json, string assetName = "yt-dlp.exe")
    {
        if (string.IsNullOrWhiteSpace(json))
        {
            throw new InvalidDataException("Release response JSON is empty.");
        }

        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        var tagName = root.TryGetProperty("tag_name", out var tagEl) ? tagEl.GetString()?.Trim() : null;
        if (string.IsNullOrWhiteSpace(tagName))
        {
            throw new InvalidDataException("Release JSON is missing tag_name.");
        }

        if (!root.TryGetProperty("assets", out var assetsEl) || assetsEl.ValueKind != JsonValueKind.Array)
        {
            throw new InvalidDataException("Release JSON is missing assets list.");
        }

        string? downloadUrl = null;
        string? checksumsUrl = null;

        foreach (var item in assetsEl.EnumerateArray())
        {
            var name = item.TryGetProperty("name", out var nameEl) ? nameEl.GetString()?.Trim() : null;
            var url = item.TryGetProperty("browser_download_url", out var urlEl) ? urlEl.GetString()?.Trim() : null;
            if (string.IsNullOrWhiteSpace(name) || string.IsNullOrWhiteSpace(url))
            {
                continue;
            }

            if (string.Equals(name, assetName, StringComparison.OrdinalIgnoreCase))
            {
                downloadUrl = url;
            }
            else if (string.Equals(name, "SHA2-256SUMS", StringComparison.OrdinalIgnoreCase))
            {
                checksumsUrl = url;
            }
        }

        if (string.IsNullOrWhiteSpace(downloadUrl))
        {
            throw new InvalidDataException($"Release {tagName} does not contain asset '{assetName}'.");
        }

        if (string.IsNullOrWhiteSpace(checksumsUrl))
        {
            throw new InvalidDataException($"Release {tagName} does not contain SHA2-256SUMS.");
        }

        if (!IsTrustedReleaseUrl(downloadUrl))
        {
            throw new InvalidDataException($"Untrusted download URL host for '{assetName}'.");
        }

        if (!IsTrustedReleaseUrl(checksumsUrl))
        {
            throw new InvalidDataException("Untrusted SHA2-256SUMS URL host.");
        }

        return new YtDlpReleaseAsset(tagName, downloadUrl, checksumsUrl, assetName);
    }

    public static string ParseSha256Sums(string checksumsText, string assetName = "yt-dlp.exe")
    {
        if (string.IsNullOrWhiteSpace(checksumsText))
        {
            throw new InvalidDataException("SHA2-256SUMS content is empty.");
        }

        var lines = checksumsText.Split(["\r\n", "\n", "\r"], StringSplitOptions.RemoveEmptyEntries);
        foreach (var raw in lines)
        {
            var match = ChecksumLineRegex().Match(raw.Trim());
            if (!match.Success)
            {
                continue;
            }

            var filePart = match.Groups[2].Value.Trim();
            if (string.Equals(filePart, assetName, StringComparison.OrdinalIgnoreCase))
            {
                return match.Groups[1].Value.ToLowerInvariant();
            }
        }

        throw new InvalidDataException($"SHA2-256SUMS does not contain a valid checksum for '{assetName}'.");
    }

    public static bool VerifySha256(ReadOnlySpan<byte> hashBytes, string expectedHex)
    {
        if (hashBytes.Length != 32 || string.IsNullOrWhiteSpace(expectedHex))
        {
            return false;
        }

        var trimmed = expectedHex.Trim();
        if (trimmed.Length != 64)
        {
            return false;
        }

        byte[] expectedBytes;
        try
        {
            expectedBytes = Convert.FromHexString(trimmed);
        }
        catch (FormatException)
        {
            return false;
        }

        return expectedBytes.Length == 32 && CryptographicOperations.FixedTimeEquals(hashBytes, expectedBytes);
    }

    public static bool IsNewerVersion(string? currentVersion, string latestTag)
    {
        if (!TryParseVersionSegments(latestTag, out var latest))
        {
            return false;
        }

        if (!TryParseVersionSegments(currentVersion, out var current))
        {
            return true;
        }

        var maxLen = Math.Max(current.Length, latest.Length);
        for (int i = 0; i < maxLen; i++)
        {
            var c = i < current.Length ? current[i] : 0;
            var l = i < latest.Length ? latest[i] : 0;
            if (l != c)
            {
                return l > c;
            }
        }

        return false;
    }

    public static PreferredToolSelection SelectPreferredToolPath(
        string? userDataToolPath,
        string? bundledToolPath,
        string? pathToolPath)
    {
        if (!string.IsNullOrWhiteSpace(userDataToolPath))
        {
            return new PreferredToolSelection(userDataToolPath.Trim(), IsUserUpdated: true);
        }

        if (!string.IsNullOrWhiteSpace(bundledToolPath))
        {
            return new PreferredToolSelection(bundledToolPath.Trim(), IsUserUpdated: false);
        }

        if (!string.IsNullOrWhiteSpace(pathToolPath))
        {
            return new PreferredToolSelection(pathToolPath.Trim(), IsUserUpdated: false);
        }

        return new PreferredToolSelection(null, IsUserUpdated: false);
    }

    private static bool TryParseVersionSegments(string? raw, out int[] segments)
    {
        segments = [];
        if (string.IsNullOrWhiteSpace(raw))
        {
            return false;
        }

        var trimmed = raw.Trim().TrimStart('v', 'V');
        var parts = trimmed.Split('.', StringSplitOptions.RemoveEmptyEntries);
        if (parts.Length == 0)
        {
            return false;
        }

        var parsed = new int[parts.Length];
        for (int i = 0; i < parts.Length; i++)
        {
            if (!int.TryParse(parts[i], out var value) || value < 0)
            {
                return false;
            }
            parsed[i] = value;
        }

        segments = parsed;
        return true;
    }
}
