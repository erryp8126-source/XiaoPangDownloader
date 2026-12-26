/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
 * Ported to C# (.NET 8 Windows Desktop) from YunX XhsParser.kt, WeiboParser.kt, KuaishouParser.kt, PixivParser.kt.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using XiaoPang.Core.Douyin;
using XiaoPang.Core.Network;

namespace XiaoPang.Core.Platforms;

public sealed record ParsedGalleryMedia(string ImageUrl, string MotionUrl = "");

public sealed record ParsedGalleryWork(
    GalleryPlatform Platform,
    string WorkId,
    string Title,
    string Author,
    string Notice,
    IReadOnlyList<ParsedGalleryMedia> Pages,
    string? SingleVideoUrl,
    string CoverUrl,
    IReadOnlyDictionary<string, string> MediaHeaders);

/// <summary>
/// 多平台 HTML / JSON 载荷纯解析器（与网络 I/O 解耦，方便夹具单测）。
/// </summary>
public static class MultiPlatformPayloadParser
{
    private const string XhsImageCdn = "https://sns-img-bd.xhscdn.com";
    private static readonly string[] XhsStreamOrder = { "h265", "h264", "av1", "h266" };

    public static string? ExtractInlineJson(string html, string marker)
    {
        if (string.IsNullOrEmpty(html) || string.IsNullOrEmpty(marker))
        {
            return null;
        }

        var idx = html.IndexOf(marker, StringComparison.Ordinal);
        if (idx < 0)
        {
            return null;
        }

        var braceIdx = html.IndexOf('{', idx + marker.Length);
        if (braceIdx < 0)
        {
            return null;
        }

        int depth = 0;
        bool inString = false;
        bool escaped = false;

        for (int i = braceIdx; i < html.Length; i++)
        {
            char ch = html[i];
            if (inString)
            {
                if (escaped)
                {
                    escaped = false;
                }
                else if (ch == '\\')
                {
                    escaped = true;
                }
                else if (ch == '"')
                {
                    inString = false;
                }
                continue;
            }

            if (ch == '"')
            {
                inString = true;
            }
            else if (ch == '{')
            {
                depth++;
            }
            else if (ch == '}')
            {
                depth--;
                if (depth == 0)
                {
                    return html[braceIdx..(i + 1)];
                }
            }
        }

        return null;
    }

    public static string ReplaceBareUndefinedWithNull(string rawJson)
    {
        if (string.IsNullOrEmpty(rawJson) || !rawJson.Contains("undefined", StringComparison.Ordinal))
        {
            return rawJson;
        }

        var sb = new StringBuilder(rawJson.Length);
        bool inString = false;
        bool escaped = false;

        for (int i = 0; i < rawJson.Length; i++)
        {
            char ch = rawJson[i];
            if (inString)
            {
                sb.Append(ch);
                if (escaped)
                {
                    escaped = false;
                }
                else if (ch == '\\')
                {
                    escaped = true;
                }
                else if (ch == '"')
                {
                    inString = false;
                }
                continue;
            }

            if (ch == '"')
            {
                inString = true;
                sb.Append(ch);
                continue;
            }

            const string kw = "undefined";
            if (ch == 'u' && i + kw.Length <= rawJson.Length &&
                string.CompareOrdinal(rawJson, i, kw, 0, kw.Length) == 0)
            {
                bool leftBoundary = i == 0 || (!char.IsLetterOrDigit(rawJson[i - 1]) && rawJson[i - 1] != '_');
                int after = i + kw.Length;
                bool rightBoundary = after >= rawJson.Length || (!char.IsLetterOrDigit(rawJson[after]) && rawJson[after] != '_');
                if (leftBoundary && rightBoundary)
                {
                    sb.Append("null");
                    i += kw.Length - 1;
                    continue;
                }
            }

            sb.Append(ch);
        }

        return sb.ToString();
    }

    public static string XhsWatermarkFreeOrRaw(string rawUrl)
    {
        if (string.IsNullOrWhiteSpace(rawUrl))
        {
            return rawUrl;
        }

        var schemeSep = rawUrl.IndexOf("://", StringComparison.Ordinal);
        if (schemeSep < 0)
        {
            return rawUrl;
        }

        var pathStart = rawUrl.IndexOf('/', schemeSep + 3);
        if (pathStart < 0 || pathStart + 1 >= rawUrl.Length)
        {
            return rawUrl;
        }

        var segments = rawUrl[(pathStart + 1)..].Split('/');
        if (segments.Length <= 2)
        {
            return rawUrl;
        }

        var joined = string.Join('/', segments.Skip(2));
        var bangIdx = joined.IndexOf('!');
        var imageId = bangIdx >= 0 ? joined[..bangIdx] : joined;
        return string.IsNullOrWhiteSpace(imageId) ? rawUrl : $"{XhsImageCdn}/{imageId}";
    }

    public static ParsedGalleryWork ParseXhsInitialStateHtml(string workId, string html)
    {
        var rawJson = ExtractInlineJson(html, "window.__INITIAL_STATE__")
            ?? throw new InvalidOperationException("小红书页面未包含笔记数据（可能需要先登录或触发验证）。");

        var cleanJson = ReplaceBareUndefinedWithNull(rawJson);
        using var doc = JsonDocument.Parse(cleanJson);
        var root = doc.RootElement;

        var headers = new Dictionary<string, string>
        {
            ["User-Agent"] = DouyinScripts.UaChrome,
            ["Referer"] = "https://www.xiaohongshu.com/"
        };

        // 形态 1：explore 路径
        if (TryGetObj(root, "note", out var noteWrap) &&
            TryGetObj(noteWrap, "noteDetailMap", out var detailMap) &&
            TryGetObj(detailMap, workId, out var detailEntry) &&
            TryGetObj(detailEntry, "note", out var exploreNote))
        {
            return BuildXhsWork(workId, exploreNote, default, isDiscovery: false, headers);
        }

        // 形态 2：discovery 路径
        if (TryGetObj(root, "noteData", out var noteRoot) &&
            TryGetObj(noteRoot, "data", out var dataWrap) &&
            TryGetObj(dataWrap, "noteData", out var discoveryNote))
        {
            TryGetObj(noteRoot, "normalNotePreloadData", out var preloadObj);
            return BuildXhsWork(workId, discoveryNote, preloadObj, isDiscovery: true, headers);
        }

        throw new InvalidOperationException("未能在小红书页面中定位笔记内容（作品可能已删除或暂不支持）。");
    }

    private static ParsedGalleryWork BuildXhsWork(
        string workId,
        JsonElement note,
        JsonElement preloadObj,
        bool isDiscovery,
        IReadOnlyDictionary<string, string> headers)
    {
        var title = GetStr(note, "title");
        var desc = GetStr(note, "desc");
        var author = TryGetObj(note, "user", out var userObj)
            ? GetStr(userObj, isDiscovery ? "nickName" : "nickname")
            : string.Empty;

        var rawImages = new List<string>();
        if (note.TryGetProperty("imageList", out var imgArr) && imgArr.ValueKind == JsonValueKind.Array)
        {
            foreach (var img in imgArr.EnumerateArray())
            {
                var u = GetStr(img, "urlDefault");
                if (string.IsNullOrWhiteSpace(u))
                {
                    u = GetStr(img, "url");
                }
                if (NetworkSplitPolicy.IsSafeHttpUrl(u))
                {
                    rawImages.Add(u);
                }
            }
        }

        var videoUrl = PickXhsVideo(note);
        if (videoUrl is null && note.TryGetProperty("video", out var vidEl) && vidEl.ValueKind == JsonValueKind.Object)
        {
            throw new InvalidOperationException("该小红书视频笔记未返回可播放直链。");
        }

        var cover = XhsWatermarkFreeOrRaw(rawImages.FirstOrDefault() ?? string.Empty);
        if (isDiscovery && preloadObj.ValueKind == JsonValueKind.Object &&
            preloadObj.TryGetProperty("imagesList", out var preArr) && preArr.ValueKind == JsonValueKind.Array)
        {
            foreach (var item in preArr.EnumerateArray())
            {
                var u = GetStr(item, "urlSizeLarge");
                if (string.IsNullOrWhiteSpace(u)) u = GetStr(item, "url");
                if (NetworkSplitPolicy.IsSafeHttpUrl(u))
                {
                    cover = XhsWatermarkFreeOrRaw(u);
                    break;
                }
            }
        }

        var pages = videoUrl is null
            ? rawImages.Select(u => new ParsedGalleryMedia(u)).ToList()
            : new List<ParsedGalleryMedia>();

        return new ParsedGalleryWork(
            Platform: GalleryPlatform.Xiaohongshu,
            WorkId: workId,
            Title: string.IsNullOrWhiteSpace(title) ? desc : title,
            Author: author,
            Notice: string.Empty,
            Pages: pages,
            SingleVideoUrl: videoUrl,
            CoverUrl: cover,
            MediaHeaders: headers);
    }

    private static string? PickXhsVideo(JsonElement note)
    {
        if (!TryGetObj(note, "video", out var vid) ||
            !TryGetObj(vid, "media", out var media) ||
            !TryGetObj(media, "stream", out var stream))
        {
            return null;
        }

        foreach (var codec in XhsStreamOrder)
        {
            if (stream.TryGetProperty(codec, out var arr) && arr.ValueKind == JsonValueKind.Array && arr.GetArrayLength() > 0)
            {
                var first = arr[0];
                var url = GetStr(first, "masterUrl");
                if (string.IsNullOrWhiteSpace(url)) url = GetStr(first, "master_url");
                if (NetworkSplitPolicy.IsSafeHttpUrl(url) && !AudioMediaGuard.IsAudioExtension(url))
                {
                    return url;
                }
            }
        }

        return null;
    }

    public static string MidToId(string mid)
    {
        if (string.IsNullOrWhiteSpace(mid))
        {
            return string.Empty;
        }

        var reversed = new string(mid.Trim().Reverse().ToArray());
        int count = (reversed.Length + 6) / 7;
        var chunks = new List<string>(count);

        for (int i = 0; i < count; i++)
        {
            int len = Math.Min(7, reversed.Length - i * 7);
            var piece = new string(reversed.Substring(i * 7, len).Reverse().ToArray());
            var encoded = Base62Encode(long.Parse(piece));
            if (i < count - 1 && encoded.Length < 4)
            {
                encoded = encoded.PadLeft(4, '0');
            }
            chunks.Add(encoded);
        }

        chunks.Reverse();
        return string.Concat(chunks);
    }

    private static string Base62Encode(long number)
    {
        const string alphabet = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
        if (number == 0) return "0";
        var sb = new StringBuilder();
        var value = number;
        while (value > 0)
        {
            sb.Insert(0, alphabet[(int)(value % 62)]);
            value /= 62;
        }
        return sb.ToString();
    }

    public static ParsedGalleryWork ParseWeiboStatusJson(string fallbackWorkId, string json)
    {
        using var doc = JsonDocument.Parse(json);
        if (!TryGetObj(doc.RootElement, "data", out var data))
        {
            throw new InvalidOperationException("微博接口未返回有效作品数据（作品可能已删除或触发访问限制）。");
        }

        return BuildWeiboFromData(fallbackWorkId, data, allowRetweet: true);
    }

    private static ParsedGalleryWork BuildWeiboFromData(string fallbackWorkId, JsonElement data, bool allowRetweet)
    {
        var headers = new Dictionary<string, string>
        {
            ["User-Agent"] = DouyinScripts.UaChrome,
            ["Referer"] = "https://weibo.com/"
        };

        TryGetObj(data, "page_info", out var pageInfo);
        var title = pageInfo.ValueKind == JsonValueKind.Object ? GetStr(pageInfo, "title") : string.Empty;
        var text = CleanWeiboText(GetStr(data, "text"));
        var bid = GetStr(data, "bid");
        var workId = string.IsNullOrWhiteSpace(bid) ? fallbackWorkId : bid;
        var author = TryGetObj(data, "user", out var userObj) ? GetStr(userObj, "screen_name") : string.Empty;
        var cover = pageInfo.ValueKind == JsonValueKind.Object && TryGetObj(pageInfo, "page_pic", out var picObj)
            ? EnsureHttps(GetStr(picObj, "url"))
            : string.Empty;

        var pages = new List<ParsedGalleryMedia>();
        if (data.TryGetProperty("pics", out var pics) && pics.ValueKind == JsonValueKind.Array)
        {
            foreach (var pic in pics.EnumerateArray())
            {
                var largeUrl = EnsureHttps(TryGetObj(pic, "large", out var large) ? GetStr(large, "url") : string.Empty);
                if (!NetworkSplitPolicy.IsSafeHttpUrl(largeUrl))
                {
                    continue;
                }
                var rawMotion = EnsureHttps(GetStr(pic, "videoSrc"));
                var motion = AudioMediaGuard.IsAudioExtension(rawMotion) ? string.Empty : rawMotion;
                pages.Add(new ParsedGalleryMedia(largeUrl, motion));
            }
        }

        string? videoUrl = null;
        if (pageInfo.ValueKind == JsonValueKind.Object && TryGetObj(pageInfo, "urls", out var urlsObj))
        {
            var rawVid = GetStr(urlsObj, "mp4_720p_mp4");
            if (string.IsNullOrWhiteSpace(rawVid)) rawVid = GetStr(urlsObj, "mp4_hd_mp4");
            if (string.IsNullOrWhiteSpace(rawVid)) rawVid = GetStr(urlsObj, "mp4_ld_mp4");
            var normalizedVid = EnsureHttps(rawVid);
            if (NetworkSplitPolicy.IsSafeHttpUrl(normalizedVid) && !AudioMediaGuard.IsAudioExtension(normalizedVid))
            {
                videoUrl = normalizedVid;
            }
        }

        if (pages.Count == 0 && string.IsNullOrWhiteSpace(videoUrl) && allowRetweet &&
            TryGetObj(data, "retweeted_status", out var retweeted))
        {
            return BuildWeiboFromData(fallbackWorkId, retweeted, allowRetweet: false);
        }

        return new ParsedGalleryWork(
            Platform: GalleryPlatform.Weibo,
            WorkId: workId,
            Title: string.IsNullOrWhiteSpace(title) ? text : title,
            Author: author,
            Notice: string.Empty,
            Pages: pages,
            SingleVideoUrl: videoUrl,
            CoverUrl: cover,
            MediaHeaders: headers);
    }

    public static ParsedGalleryWork ParseKuaishouInitStateHtml(string fallbackWorkId, string html)
    {
        var initJson = ExtractInlineJson(html, "window.INIT_STATE")
            ?? throw new InvalidOperationException("快手页面未返回 window.INIT_STATE 数据（可能遇到验证页或链接已失效）。");

        using var doc = JsonDocument.Parse(initJson);
        JsonElement photo = default;
        foreach (var prop in doc.RootElement.EnumerateObject())
        {
            if (prop.Value.ValueKind == JsonValueKind.Object &&
                TryGetObj(prop.Value, "photo", out var candidate))
            {
                photo = candidate;
                break;
            }
        }

        if (photo.ValueKind != JsonValueKind.Object)
        {
            throw new InvalidOperationException("快手页面数据中未找到作品对象。");
        }

        var headers = new Dictionary<string, string>
        {
            ["User-Agent"] = DouyinScripts.UaIphone,
            ["Referer"] = "https://v.kuaishou.com/"
        };

        var title = GetStr(photo, "caption");
        var author = GetStr(photo, "userName").Replace("\u3164", string.Empty).Trim();
        var cover = FirstArrayItemUrl(photo, "coverUrls") ?? string.Empty;
        var rawVideoUrl = FirstArrayItemUrl(photo, "mainMvUrls");
        var videoUrl = AudioMediaGuard.IsAudioExtension(rawVideoUrl) ? null : rawVideoUrl;

        var pages = new List<ParsedGalleryMedia>();
        if (TryGetObj(photo, "ext_params", out var ext) && TryGetObj(ext, "atlas", out var atlas))
        {
            var cdn = string.Empty;
            if (atlas.TryGetProperty("cdnList", out var cdns) && cdns.ValueKind == JsonValueKind.Array && cdns.GetArrayLength() > 0)
            {
                cdn = GetStr(cdns[0], "cdn");
            }

            if (!string.IsNullOrWhiteSpace(cdn) &&
                !cdn.Contains('/') && !cdn.Contains('\\') && !cdn.Contains('@') &&
                atlas.TryGetProperty("list", out var routes) &&
                routes.ValueKind == JsonValueKind.Array)
            {
                foreach (var r in routes.EnumerateArray())
                {
                    if (r.ValueKind == JsonValueKind.String)
                    {
                        var route = r.GetString();
                        if (!string.IsNullOrWhiteSpace(route))
                        {
                            var normalized = route.StartsWith('/') ? route[1..] : route;
                            var candidateUrl = $"https://{cdn.Trim()}/{normalized}";
                            if (NetworkSplitPolicy.IsSafeHttpUrl(candidateUrl))
                            {
                                pages.Add(new ParsedGalleryMedia(candidateUrl));
                            }
                        }
                    }
                }
            }
        }

        return new ParsedGalleryWork(
            Platform: GalleryPlatform.Kuaishou,
            WorkId: fallbackWorkId,
            Title: title,
            Author: author,
            Notice: string.Empty,
            Pages: pages,
            SingleVideoUrl: videoUrl,
            CoverUrl: cover,
            MediaHeaders: headers);
    }

    public static int DetectPixivIllustType(string illustJson)
    {
        try
        {
            using var infoDoc = JsonDocument.Parse(illustJson);
            if (TryGetObj(infoDoc.RootElement, "body", out var body) &&
                body.TryGetProperty("illustType", out var typeEl) &&
                typeEl.ValueKind == JsonValueKind.Number)
            {
                return typeEl.GetInt32();
            }
        }
        catch
        {
            // ignore malformed JSON
        }
        return -1;
    }

    public static ParsedGalleryWork ParsePixivAjaxJson(string workId, string illustJson, string pagesJson, bool allowUgoira = false)
    {
        using var infoDoc = JsonDocument.Parse(illustJson);
        var infoRoot = infoDoc.RootElement;
        if (infoRoot.TryGetProperty("error", out var errEl) && errEl.ValueKind == JsonValueKind.True)
        {
            var msg = GetStr(infoRoot, "message");
            if (msg.Contains("not found", StringComparison.OrdinalIgnoreCase))
            {
                throw new InvalidOperationException("Pixiv 作品不存在或已被删除。");
            }
            if (msg.Contains("login", StringComparison.OrdinalIgnoreCase) ||
                msg.Contains("session", StringComparison.OrdinalIgnoreCase))
            {
                throw new InvalidOperationException("该 Pixiv 作品需要登录后才可访问（桌面端当前仅支持公开免登录作品）。");
            }

            throw new InvalidOperationException(string.IsNullOrWhiteSpace(msg)
                ? "Pixiv 返回错误。"
                : $"Pixiv 返回错误：{msg}");
        }

        if (!TryGetObj(infoRoot, "body", out var body))
        {
            throw new InvalidOperationException("Pixiv 接口响应缺少作品 body 数据。");
        }

        if (!allowUgoira && body.TryGetProperty("illustType", out var typeEl) && typeEl.ValueKind == JsonValueKind.Number && typeEl.GetInt32() == 2)
        {
            throw new InvalidOperationException("Pixiv 动图（ugoira）暂不支持直接下载，请改为插画或漫画作品链接。");
        }

        var pages = new List<ParsedGalleryMedia>();
        if (!string.IsNullOrWhiteSpace(pagesJson))
        {
            using var pagesDoc = JsonDocument.Parse(pagesJson);
            if (pagesDoc.RootElement.TryGetProperty("body", out var arr) && arr.ValueKind == JsonValueKind.Array)
            {
                foreach (var pageObj in arr.EnumerateArray())
                {
                    if (TryGetObj(pageObj, "urls", out var urls))
                    {
                        var orig = GetStr(urls, "original");
                        if (NetworkSplitPolicy.IsSafeHttpUrl(orig))
                        {
                            pages.Add(new ParsedGalleryMedia(orig));
                        }
                    }
                }
            }
        }

        if (pages.Count == 0 && TryGetObj(body, "urls", out var fallbackUrls))
        {
            var orig = GetStr(fallbackUrls, "original");
            if (NetworkSplitPolicy.IsSafeHttpUrl(orig))
            {
                pages.Add(new ParsedGalleryMedia(orig));
            }
        }

        if (pages.Count == 0)
        {
            throw new InvalidOperationException("未能从 Pixiv 提取到原图列表（受限作品需要登录）。");
        }

        var headers = new Dictionary<string, string>
        {
            ["User-Agent"] = DouyinScripts.UaChrome,
            ["Referer"] = "https://www.pixiv.net/"
        };

        return new ParsedGalleryWork(
            Platform: GalleryPlatform.Pixiv,
            WorkId: workId,
            Title: GetStr(body, "title"),
            Author: GetStr(body, "userName"),
            Notice: string.Empty,
            Pages: pages,
            SingleVideoUrl: null,
            CoverUrl: pages[0].ImageUrl,
            MediaHeaders: headers);
    }

    private static string CleanWeiboText(string raw)
    {
        if (string.IsNullOrWhiteSpace(raw)) return string.Empty;
        return Regex.Replace(raw.Replace("<br />", "\n"), "<[^>]*>", string.Empty).Trim();
    }

    private static string EnsureHttps(string url)
    {
        if (string.IsNullOrWhiteSpace(url)) return string.Empty;
        var trimmed = url.Trim();
        string candidate;
        if (trimmed.StartsWith("http://", StringComparison.OrdinalIgnoreCase) ||
            trimmed.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
        {
            candidate = trimmed;
        }
        else if (trimmed.StartsWith("//", StringComparison.Ordinal))
        {
            candidate = $"https:{trimmed}";
        }
        else if (!trimmed.Contains("://", StringComparison.Ordinal) &&
                 !trimmed.StartsWith('\\') &&
                 !(trimmed.Length >= 2 && trimmed[1] == ':'))
        {
            candidate = $"https://{trimmed}";
        }
        else
        {
            return string.Empty;
        }

        return NetworkSplitPolicy.IsSafeHttpUrl(candidate) ? candidate : string.Empty;
    }

    private static string? FirstArrayItemUrl(JsonElement obj, string prop)
    {
        if (!obj.TryGetProperty(prop, out var arr) || arr.ValueKind != JsonValueKind.Array)
        {
            return null;
        }
        foreach (var item in arr.EnumerateArray())
        {
            var url = GetStr(item, "url");
            if (NetworkSplitPolicy.IsSafeHttpUrl(url)) return url;
        }
        return null;
    }

    private static bool TryGetObj(JsonElement el, string prop, out JsonElement child)
    {
        if (el.ValueKind == JsonValueKind.Object &&
            el.TryGetProperty(prop, out child) &&
            child.ValueKind == JsonValueKind.Object)
        {
            return true;
        }
        child = default;
        return false;
    }

    private static string GetStr(JsonElement el, string prop)
    {
        if (el.ValueKind != JsonValueKind.Object || !el.TryGetProperty(prop, out var val))
        {
            return string.Empty;
        }

        if (val.ValueKind == JsonValueKind.String)
        {
            var s = val.GetString();
            return string.IsNullOrWhiteSpace(s) || string.Equals(s, "null", StringComparison.Ordinal) ? string.Empty : s;
        }

        return string.Empty;
    }
}
