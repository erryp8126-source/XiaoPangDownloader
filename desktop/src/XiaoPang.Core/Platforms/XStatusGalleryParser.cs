using System.Globalization;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using XiaoPang.Core.Douyin;
using XiaoPang.Core.Network;

namespace XiaoPang.Core.Platforms;

/// <summary>
/// Pure X / Twitter status parser for pure-photo and mixed photo+video tweets via Twitter's public
/// syndication JSON payload, upgrading pbs.twimg.com images to original resolution (?name=orig).
/// </summary>
public static partial class XStatusGalleryParser
{
    private static readonly HashSet<string> AllowedHosts = new(StringComparer.OrdinalIgnoreCase)
    {
        "x.com",
        "www.x.com",
        "mobile.x.com",
        "twitter.com",
        "www.twitter.com",
        "mobile.twitter.com",
        "fxtwitter.com",
        "vxtwitter.com"
    };

    [GeneratedRegex(@"^/(?:[^/]+/)?status(?:es)?/(\d{5,25})(?:/|$)", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex StatusPathRegex();

    public static bool TryExtractStatusId(string? urlOrText, out string statusId)
    {
        statusId = string.Empty;
        var url = DouyinLinkUtils.ExtractFirstUrl(urlOrText);
        if (string.IsNullOrWhiteSpace(url) || !Uri.TryCreate(url, UriKind.Absolute, out var uri))
        {
            return false;
        }

        if (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps)
        {
            return false;
        }

        if (!AllowedHosts.Contains(uri.Host))
        {
            return false;
        }

        var match = StatusPathRegex().Match(uri.AbsolutePath);
        if (!match.Success)
        {
            return false;
        }

        statusId = match.Groups[1].Value;
        return true;
    }

    public static string ComputeSyndicationToken(string statusId)
    {
        if (!double.TryParse(statusId, NumberStyles.None, CultureInfo.InvariantCulture, out var numericId) || numericId <= 0)
        {
            throw new ArgumentException("Invalid X status id.", nameof(statusId));
        }

        // Standard Twitter syndication token: ((Number(id) / 1e15) * Math.PI).toString(36).replace(/(0+|\.)/g, '')
        var value = (numericId / 1e15) * Math.PI;
        var base36 = DoubleToBase36(value, precision: 12);
        var sb = new StringBuilder(base36.Length);
        foreach (var ch in base36)
        {
            if (ch != '.' && ch != '0')
            {
                sb.Append(ch);
            }
        }
        return sb.Length > 0 ? sb.ToString() : "1";
    }

    public static string BuildSyndicationUrl(string statusId)
    {
        var token = ComputeSyndicationToken(statusId);
        return $"https://cdn.syndication.twimg.com/tweet-result?id={Uri.EscapeDataString(statusId)}&lang=en&token={Uri.EscapeDataString(token)}";
    }

    public static string BuildFxTwitterUrl(string statusId) =>
        $"https://api.fxtwitter.com/status/{Uri.EscapeDataString(statusId)}";

    public static string BuildVxTwitterUrl(string statusId) =>
        $"https://api.vxtwitter.com/Twitter/status/{Uri.EscapeDataString(statusId)}";

    public static ParsedGalleryWork ParseFxTwitterJson(string statusId, string json)
    {
        if (string.IsNullOrWhiteSpace(json))
        {
            throw new InvalidDataException("FxTwitter 返回内容为空。");
        }

        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        if (!root.TryGetProperty("tweet", out var tweet) || tweet.ValueKind != JsonValueKind.Object)
        {
            throw new InvalidDataException("FxTwitter 响应缺少 tweet 数据。");
        }

        var text = tweet.TryGetProperty("text", out var tEl) && tEl.ValueKind == JsonValueKind.String
            ? tEl.GetString()?.Trim() ?? string.Empty
            : string.Empty;

        var author = string.Empty;
        if (tweet.TryGetProperty("author", out var aEl) && aEl.ValueKind == JsonValueKind.Object)
        {
            var name = aEl.TryGetProperty("name", out var nEl) ? nEl.GetString()?.Trim() : null;
            var screen = aEl.TryGetProperty("screen_name", out var sEl) ? sEl.GetString()?.Trim() : null;
            author = !string.IsNullOrWhiteSpace(name) ? name : (screen ?? string.Empty);
        }

        var pages = new List<ParsedGalleryMedia>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        if (tweet.TryGetProperty("media", out var mediaEl) && mediaEl.ValueKind == JsonValueKind.Object)
        {
            if (mediaEl.TryGetProperty("all", out var allEl) && allEl.ValueKind == JsonValueKind.Array)
            {
                foreach (var item in allEl.EnumerateArray())
                {
                    if (item.ValueKind != JsonValueKind.Object) continue;
                    var type = item.TryGetProperty("type", out var ty) ? ty.GetString() : null;
                    var url = item.TryGetProperty("url", out var u) ? u.GetString()?.Trim() : null;
                    var thumb = item.TryGetProperty("thumbnail_url", out var th) ? th.GetString()?.Trim() : null;
                    if (string.Equals(type, "photo", StringComparison.OrdinalIgnoreCase))
                    {
                        var orig = UpgradePhotoToOrigUrl(url ?? string.Empty);
                        if (!string.IsNullOrWhiteSpace(orig) && seen.Add(orig))
                            pages.Add(new ParsedGalleryMedia(orig, string.Empty));
                    }
                    else if (NetworkSplitPolicy.IsSafeHttpUrl(url) && seen.Add(url!))
                    {
                        var origThumb = !string.IsNullOrWhiteSpace(thumb) ? UpgradePhotoToOrigUrl(thumb) : string.Empty;
                        pages.Add(new ParsedGalleryMedia(origThumb, url!));
                    }
                }
            }
            else
            {
                if (mediaEl.TryGetProperty("photos", out var photosEl) && photosEl.ValueKind == JsonValueKind.Array)
                {
                    foreach (var p in photosEl.EnumerateArray())
                    {
                        var url = p.TryGetProperty("url", out var u) ? u.GetString()?.Trim() : null;
                        var orig = UpgradePhotoToOrigUrl(url ?? string.Empty);
                        if (!string.IsNullOrWhiteSpace(orig) && seen.Add(orig))
                            pages.Add(new ParsedGalleryMedia(orig, string.Empty));
                    }
                }
                if (mediaEl.TryGetProperty("videos", out var videosEl) && videosEl.ValueKind == JsonValueKind.Array)
                {
                    foreach (var v in videosEl.EnumerateArray())
                    {
                        var url = v.TryGetProperty("url", out var u) ? u.GetString()?.Trim() : null;
                        var thumb = v.TryGetProperty("thumbnail_url", out var th) ? th.GetString()?.Trim() : null;
                        if (NetworkSplitPolicy.IsSafeHttpUrl(url) && seen.Add(url!))
                            pages.Add(new ParsedGalleryMedia(UpgradePhotoToOrigUrl(thumb ?? string.Empty), url!));
                    }
                }
            }
        }

        if (pages.Count == 0)
        {
            throw new InvalidOperationException("该 X 帖子未包含可提取的图片或媒体。");
        }

        return BuildParsedWork(statusId, author, text, pages);
    }

    public static ParsedGalleryWork ParseVxTwitterJson(string statusId, string json)
    {
        if (string.IsNullOrWhiteSpace(json))
        {
            throw new InvalidDataException("VxTwitter 返回内容为空。");
        }

        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        if (root.ValueKind != JsonValueKind.Object)
        {
            throw new InvalidDataException("VxTwitter 响应格式异常。");
        }

        var text = root.TryGetProperty("text", out var tEl) && tEl.ValueKind == JsonValueKind.String
            ? tEl.GetString()?.Trim() ?? string.Empty
            : string.Empty;
        var author = (root.TryGetProperty("user_name", out var nEl) ? nEl.GetString()?.Trim() : null)
            ?? (root.TryGetProperty("user_screen_name", out var sEl) ? sEl.GetString()?.Trim() : null)
            ?? string.Empty;

        var pages = new List<ParsedGalleryMedia>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        if (root.TryGetProperty("media_extended", out var extEl) && extEl.ValueKind == JsonValueKind.Array)
        {
            foreach (var item in extEl.EnumerateArray())
            {
                if (item.ValueKind != JsonValueKind.Object) continue;
                var type = item.TryGetProperty("type", out var ty) ? ty.GetString() : null;
                var url = item.TryGetProperty("url", out var u) ? u.GetString()?.Trim() : null;
                var thumb = item.TryGetProperty("thumbnail_url", out var th) ? th.GetString()?.Trim() : null;
                if (string.Equals(type, "image", StringComparison.OrdinalIgnoreCase))
                {
                    var orig = UpgradePhotoToOrigUrl(url ?? string.Empty);
                    if (!string.IsNullOrWhiteSpace(orig) && seen.Add(orig))
                        pages.Add(new ParsedGalleryMedia(orig, string.Empty));
                }
                else if (NetworkSplitPolicy.IsSafeHttpUrl(url) && seen.Add(url!))
                {
                    var origThumb = !string.IsNullOrWhiteSpace(thumb) ? UpgradePhotoToOrigUrl(thumb) : string.Empty;
                    pages.Add(new ParsedGalleryMedia(origThumb, url!));
                }
            }
        }

        if (pages.Count == 0)
        {
            throw new InvalidOperationException("该 X 帖子未包含可提取的图片或媒体。");
        }

        return BuildParsedWork(statusId, author, text, pages);
    }

    private static ParsedGalleryWork BuildParsedWork(string statusId, string author, string text, IReadOnlyList<ParsedGalleryMedia> pages)
    {
        var headers = new Dictionary<string, string>
        {
            ["User-Agent"] = DouyinScripts.UaChrome,
            ["Referer"] = "https://x.com/"
        };

        var title = string.IsNullOrWhiteSpace(text) ? $"x_{statusId}" : text.Replace('\r', ' ').Replace('\n', ' ').Trim();
        if (title.Length > 120) title = title[..120].Trim();

        return new ParsedGalleryWork(
            Platform: GalleryPlatform.X,
            WorkId: statusId,
            Title: title,
            Author: author,
            Notice: string.Empty,
            Pages: pages,
            SingleVideoUrl: null,
            CoverUrl: pages[0].ImageUrl,
            MediaHeaders: headers);
    }

    public static string UpgradePhotoToOrigUrl(string rawUrl)
    {
        if (!NetworkSplitPolicy.IsSafeHttpUrl(rawUrl))
        {
            return string.Empty;
        }

        var trimmed = rawUrl.Trim();
        var uri = new Uri(trimmed, UriKind.Absolute);

        if (!uri.Host.Equals("pbs.twimg.com", StringComparison.OrdinalIgnoreCase))
        {
            return trimmed;
        }

        var path = uri.AbsolutePath;
        var format = "jpg";
        var dotIdx = path.LastIndexOf('.');
        if (dotIdx > path.LastIndexOf('/') && dotIdx < path.Length - 1)
        {
            var ext = path[(dotIdx + 1)..].ToLowerInvariant();
            if (ext is "jpg" or "jpeg" or "png" or "webp")
            {
                format = ext == "jpeg" ? "jpg" : ext;
                path = path[..dotIdx];
            }
        }
        else if (!string.IsNullOrEmpty(uri.Query))
        {
            foreach (var part in uri.Query.TrimStart('?').Split('&', StringSplitOptions.RemoveEmptyEntries))
            {
                var kv = part.Split('=', 2);
                if (kv.Length == 2 && kv[0].Equals("format", StringComparison.OrdinalIgnoreCase) && !string.IsNullOrWhiteSpace(kv[1]))
                {
                    format = kv[1].ToLowerInvariant();
                    break;
                }
            }
        }

        return $"https://pbs.twimg.com{path}?format={format}&name=orig";
    }

    public static bool IsNoVideoInTweetError(string? errorMessage)
    {
        if (string.IsNullOrWhiteSpace(errorMessage))
        {
            return false;
        }

        return errorMessage.Contains("No video could be found in this tweet", StringComparison.OrdinalIgnoreCase) ||
               errorMessage.Contains("There's no video in this tweet", StringComparison.OrdinalIgnoreCase) ||
               errorMessage.Contains("No media found in tweet", StringComparison.OrdinalIgnoreCase) ||
               errorMessage.Contains("Unsupported URL:", StringComparison.OrdinalIgnoreCase);
    }

    public static ParsedGalleryWork ParseSyndicationJson(string statusId, string json)
    {
        if (string.IsNullOrWhiteSpace(json))
        {
            throw new InvalidDataException("X 帖子返回内容为空。");
        }

        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        if (root.ValueKind != JsonValueKind.Object)
        {
            throw new InvalidDataException("X 帖子返回格式异常。");
        }

        var text = root.TryGetProperty("text", out var textEl) && textEl.ValueKind == JsonValueKind.String
            ? textEl.GetString()?.Trim() ?? string.Empty
            : string.Empty;

        var author = string.Empty;
        if (root.TryGetProperty("user", out var userEl) && userEl.ValueKind == JsonValueKind.Object)
        {
            var name = userEl.TryGetProperty("name", out var nEl) ? nEl.GetString()?.Trim() : null;
            var screen = userEl.TryGetProperty("screen_name", out var sEl) ? sEl.GetString()?.Trim() : null;
            author = !string.IsNullOrWhiteSpace(name) ? name : (screen ?? string.Empty);
        }

        var pages = new List<ParsedGalleryMedia>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        if (root.TryGetProperty("mediaDetails", out var detailsEl) && detailsEl.ValueKind == JsonValueKind.Array)
        {
            foreach (var item in detailsEl.EnumerateArray())
            {
                if (item.ValueKind != JsonValueKind.Object) continue;
                var type = item.TryGetProperty("type", out var tEl) ? tEl.GetString() : null;
                var mediaUrl = item.TryGetProperty("media_url_https", out var mEl) ? mEl.GetString() : null;
                var origImage = !string.IsNullOrWhiteSpace(mediaUrl) ? UpgradePhotoToOrigUrl(mediaUrl) : string.Empty;

                if (string.Equals(type, "video", StringComparison.OrdinalIgnoreCase) ||
                    string.Equals(type, "animated_gif", StringComparison.OrdinalIgnoreCase))
                {
                    var bestMp4 = PickBestMp4Variant(item);
                    var key = !string.IsNullOrWhiteSpace(bestMp4) ? bestMp4 : origImage;
                    if (!string.IsNullOrWhiteSpace(key) && seen.Add(key))
                    {
                        pages.Add(new ParsedGalleryMedia(origImage, bestMp4));
                    }
                }
                else if (!string.IsNullOrWhiteSpace(origImage) && seen.Add(origImage))
                {
                    pages.Add(new ParsedGalleryMedia(origImage, string.Empty));
                }
            }
        }

        if (root.TryGetProperty("photos", out var photosEl) && photosEl.ValueKind == JsonValueKind.Array)
        {
            foreach (var photo in photosEl.EnumerateArray())
            {
                if (photo.ValueKind != JsonValueKind.Object) continue;
                var url = photo.TryGetProperty("url", out var uEl) ? uEl.GetString() : null;
                var origImage = !string.IsNullOrWhiteSpace(url) ? UpgradePhotoToOrigUrl(url) : string.Empty;
                if (!string.IsNullOrWhiteSpace(origImage) && seen.Add(origImage))
                {
                    pages.Add(new ParsedGalleryMedia(origImage, string.Empty));
                }
            }
        }

        if (pages.Count == 0)
        {
            throw new InvalidOperationException("该 X 帖子未包含可提取的图片或媒体（可能需要登录或已删除）。");
        }

        var headers = new Dictionary<string, string>
        {
            ["User-Agent"] = DouyinScripts.UaChrome,
            ["Referer"] = "https://x.com/"
        };

        var title = string.IsNullOrWhiteSpace(text) ? $"x_{statusId}" : text.Replace('\r', ' ').Replace('\n', ' ').Trim();
        if (title.Length > 120) title = title[..120].Trim();

        return new ParsedGalleryWork(
            Platform: GalleryPlatform.X,
            WorkId: statusId,
            Title: title,
            Author: author,
            Notice: string.Empty,
            Pages: pages,
            SingleVideoUrl: null,
            CoverUrl: pages[0].ImageUrl,
            MediaHeaders: headers);
    }

    private static string PickBestMp4Variant(JsonElement mediaItem)
    {
        if (!mediaItem.TryGetProperty("video_info", out var vi) || vi.ValueKind != JsonValueKind.Object)
        {
            return string.Empty;
        }

        if (!vi.TryGetProperty("variants", out var variants) || variants.ValueKind != JsonValueKind.Array)
        {
            return string.Empty;
        }

        string bestUrl = string.Empty;
        long bestBitrate = -1;

        foreach (var v in variants.EnumerateArray())
        {
            if (v.ValueKind != JsonValueKind.Object) continue;
            var contentType = v.TryGetProperty("content_type", out var ctEl) ? ctEl.GetString() : null;
            if (!string.Equals(contentType, "video/mp4", StringComparison.OrdinalIgnoreCase)) continue;
            var url = v.TryGetProperty("url", out var uEl) ? uEl.GetString()?.Trim() : null;
            if (!NetworkSplitPolicy.IsSafeHttpUrl(url)) continue;

            long bitrate = 0;
            if (v.TryGetProperty("bitrate", out var bEl) && bEl.ValueKind == JsonValueKind.Number)
            {
                bEl.TryGetInt64(out bitrate);
            }

            if (bitrate >= bestBitrate)
            {
                bestBitrate = bitrate;
                bestUrl = url!;
            }
        }

        return bestUrl;
    }

    private static string DoubleToBase36(double value, int precision)
    {
        const string alphabet = "0123456789abcdefghijklmnopqrstuvwxyz";
        var intPart = (long)Math.Floor(value);
        var frac = value - intPart;

        var intBuf = new Stack<char>();
        if (intPart == 0)
        {
            intBuf.Push('0');
        }
        else
        {
            while (intPart > 0)
            {
                intBuf.Push(alphabet[(int)(intPart % 36)]);
                intPart /= 36;
            }
        }

        var sb = new StringBuilder();
        while (intBuf.Count > 0) sb.Append(intBuf.Pop());
        sb.Append('.');
        for (int i = 0; i < precision && frac > 0; i++)
        {
            frac *= 36.0;
            int digit = (int)Math.Floor(frac);
            sb.Append(alphabet[Math.Clamp(digit, 0, 35)]);
            frac -= digit;
        }
        return sb.ToString();
    }
}
