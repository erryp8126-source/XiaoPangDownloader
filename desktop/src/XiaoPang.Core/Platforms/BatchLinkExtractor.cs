using System.Text.RegularExpressions;

namespace XiaoPang.Core.Platforms;

public sealed record ExtractedLink(
    string Url,
    GalleryPlatform? Platform,
    string DisplayCategory);

/// <summary>
/// Extracts deduplicated HTTP(S) URLs from pasted multi-line text or dropped .txt files.
/// </summary>
public static partial class BatchLinkExtractor
{
    private static readonly char[] TrailingTrimChars =
        ['】', '）', '》', '」', '』', ')', ']', '>', ',', '，', '。', ';', '；', '"', '\'', '、', '！', '？', '…'];

    [GeneratedRegex(@"https?://[^\s<>“”「」『』，。；、]+", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex UrlPattern();

    public static IReadOnlyList<ExtractedLink> ExtractUniqueLinks(string? rawText, int maxCount = 50)
    {
        if (string.IsNullOrWhiteSpace(rawText) || maxCount <= 0)
        {
            return [];
        }

        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var results = new List<ExtractedLink>();

        foreach (Match match in UrlPattern().Matches(rawText))
        {
            if (results.Count >= maxCount)
            {
                break;
            }

            var cleaned = TrimTrailingPunctuation(match.Value);
            if (!Uri.TryCreate(cleaned, UriKind.Absolute, out var uri) ||
                string.IsNullOrWhiteSpace(uri.Host) ||
                (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps))
            {
                continue;
            }

            if (!seen.Add(cleaned))
            {
                continue;
            }

            var detected = PlatformLinkDetector.TryDetect(cleaned);
            var category = detected is not null
                ? GalleryPlatformMeta.GetDisplayName(detected.Platform)
                : "视频";

            results.Add(new ExtractedLink(cleaned, detected?.Platform, category));
        }

        return results;
    }

    private static string TrimTrailingPunctuation(string raw)
    {
        var value = raw.Trim().TrimEnd(TrailingTrimChars);
        while (value.EndsWith('.'))
        {
            value = value[..^1];
        }
        return value;
    }
}
