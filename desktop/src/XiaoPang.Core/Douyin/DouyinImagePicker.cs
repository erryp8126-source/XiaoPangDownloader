/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
 * Ported to C# (.NET 8 Windows Desktop Prototype) from YunX DouyinImagePicker.kt (1.9.1.29).
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

using System.Net;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace XiaoPang.Core.Douyin;

/// <summary>抖音 WebView 图片抓取来源。</summary>
public enum DouyinImageSource
{
    Ssr,
    Hook,
    Dom,
    None
}

public static class DouyinImageSourceExtensions
{
    public static string ToLogName(this DouyinImageSource source) => source switch
    {
        DouyinImageSource.Ssr => "ssr",
        DouyinImageSource.Hook => "hook",
        DouyinImageSource.Dom => "dom",
        _ => "none"
    };
}

/// <summary>一条候选图片及其对齐的动图（Live Photo）直链。</summary>
public sealed record DouyinImageItem(string Url, string MotionUrl = "");

/// <summary>作品附带的背景音乐（例如抖音 <c>music.playUrl</c>）。</summary>
public sealed record DouyinBackgroundMusic(
    string PlayUrl,
    string Title = "",
    string Author = "",
    int DurationSeconds = 0,
    string MimeType = "");

/// <summary>离线 SSR 详情提取结果（供单测夹具验证图片、顶层 video 与背景音乐）。</summary>
public sealed record DouyinSsrWorkDetail(
    string AwemeId,
    string Title,
    string Author,
    IReadOnlyList<DouyinImageItem> Images,
    string TopLevelVideoUrl,
    DouyinBackgroundMusic? Music);

/// <summary>
/// <see cref="DouyinImagePicker.PickImages"/> 的最终决策结果。
/// </summary>
public sealed record DouyinImagePickResult(
    DouyinImageSource Source,
    IReadOnlyList<DouyinImageItem> Items,
    bool IsIncomplete,
    bool SourceCountMismatch = false,
    int SsrCount = 0,
    int HookCount = 0,
    int DomCount = 0);

/// <summary>
/// 抖音多来源图片择优决策器与路径路由（移植自 YunX DouyinImagePicker.kt 1.9.1.29）。
/// </summary>
public static class DouyinImagePicker
{
    /// <summary>退回 DOM 兜底前至少等待的毫秒数（避免首屏轮播懒加载竞态截断）。</summary>
    public const int DomFallbackMinWaitMs = 15_000;

    private static readonly Regex PathTypeRegex =
        new(@"/(?:share/)?(video|note|slides)/", RegexOptions.IgnoreCase | RegexOptions.Compiled);

    private static readonly Regex IsSlidesQueryRegex =
        new(@"[?&]is_slides=1(?:&|$)", RegexOptions.IgnoreCase | RegexOptions.Compiled);

    /// <summary>
    /// 决定隐藏 WebView 打开 <c>www.douyin.com/{note|video}/{id}</c> 的路径类型：
    /// 图文与实况图集（note / slides / is_slides=1）统一走 <c>note</c> 以命中首屏 Pace SSR。
    /// </summary>
    public static string WebPathType(string url, string kind = "")
    {
        var normalizedKind = (kind ?? string.Empty).Trim().ToLowerInvariant();
        if (normalizedKind is "note" or "slides")
        {
            return "note";
        }

        var pathKind = PathTypeRegex.Match(url ?? string.Empty).Groups[1].Value.ToLowerInvariant();
        if (pathKind is "note" or "slides")
        {
            return "note";
        }

        if (IsSlidesQueryRegex.IsMatch(url ?? string.Empty))
        {
            return "note";
        }

        return "video";
    }

    public static DouyinImagePickResult PickImages(
        IEnumerable<DouyinImageItem>? ssr,
        IEnumerable<DouyinImageItem>? hook,
        IEnumerable<DouyinImageItem>? dom)
    {
        var cleanSsr = (ssr ?? Array.Empty<DouyinImageItem>())
            .Where(x => !string.IsNullOrWhiteSpace(x.Url))
            .ToList();
        var cleanHook = (hook ?? Array.Empty<DouyinImageItem>())
            .Where(x => !string.IsNullOrWhiteSpace(x.Url))
            .ToList();
        var cleanDom = (dom ?? Array.Empty<DouyinImageItem>())
            .Where(x => !string.IsNullOrWhiteSpace(x.Url))
            .ToList();

        if (cleanSsr.Count > 0 && cleanHook.Count > 0)
        {
            var mismatch = cleanSsr.Count != cleanHook.Count;
            if (cleanHook.Count > cleanSsr.Count)
            {
                return new DouyinImagePickResult(
                    DouyinImageSource.Hook,
                    cleanHook,
                    IsIncomplete: false,
                    SourceCountMismatch: mismatch,
                    SsrCount: cleanSsr.Count,
                    HookCount: cleanHook.Count,
                    DomCount: cleanDom.Count);
            }

            return new DouyinImagePickResult(
                DouyinImageSource.Ssr,
                cleanSsr,
                IsIncomplete: false,
                SourceCountMismatch: mismatch,
                SsrCount: cleanSsr.Count,
                HookCount: cleanHook.Count,
                DomCount: cleanDom.Count);
        }

        if (cleanSsr.Count > 0)
        {
            return new DouyinImagePickResult(
                DouyinImageSource.Ssr,
                cleanSsr,
                IsIncomplete: false,
                SourceCountMismatch: false,
                SsrCount: cleanSsr.Count,
                HookCount: cleanHook.Count,
                DomCount: cleanDom.Count);
        }

        if (cleanHook.Count > 0)
        {
            return new DouyinImagePickResult(
                DouyinImageSource.Hook,
                cleanHook,
                IsIncomplete: false,
                SourceCountMismatch: false,
                SsrCount: cleanSsr.Count,
                HookCount: cleanHook.Count,
                DomCount: cleanDom.Count);
        }

        if (cleanDom.Count > 0)
        {
            return new DouyinImagePickResult(
                DouyinImageSource.Dom,
                cleanDom,
                IsIncomplete: true,
                SourceCountMismatch: false,
                SsrCount: cleanSsr.Count,
                HookCount: cleanHook.Count,
                DomCount: cleanDom.Count);
        }

        return new DouyinImagePickResult(
            DouyinImageSource.None,
            Array.Empty<DouyinImageItem>(),
            IsIncomplete: false,
            SourceCountMismatch: false,
            SsrCount: cleanSsr.Count,
            HookCount: cleanHook.Count,
            DomCount: cleanDom.Count);
    }
}

/// <summary>
/// 离线 SSR 页面片段解析器（支持 #RENDER_DATA 与 self.__pace_f Pace RSC），用于单测与脱敏夹具验证。
/// </summary>
public static class DouyinSsrHtmlExtractor
{
    private static readonly Regex RenderDataRegex = new(
        @"<script\b[^>]*\bid=[""']RENDER_DATA[""'][^>]*>([\s\S]*?)</script>",
        RegexOptions.IgnoreCase | RegexOptions.Compiled);

    private static readonly Regex ScriptTagRegex = new(
        @"<script\b[^>]*>([\s\S]*?)</script>",
        RegexOptions.IgnoreCase | RegexOptions.Compiled);

    public static IReadOnlyList<DouyinImageItem> ExtractImages(string html, string expectedAwemeId = "")
    {
        return ExtractWorkDetail(html, expectedAwemeId)?.Images ?? Array.Empty<DouyinImageItem>();
    }

    public static DouyinSsrWorkDetail? ExtractWorkDetail(string html, string expectedAwemeId = "")
    {
        var fromRd = ExtractWorkDetailFromRenderData(html, expectedAwemeId);
        if (fromRd is not null)
        {
            return fromRd;
        }

        return ExtractWorkDetailFromPaceScripts(html, expectedAwemeId);
    }

    private static DouyinSsrWorkDetail? ExtractWorkDetailFromRenderData(string html, string expectedAwemeId)
    {
        var match = RenderDataRegex.Match(html ?? string.Empty);
        if (!match.Success)
        {
            return null;
        }

        var raw = match.Groups[1].Value.Trim();
        if (string.IsNullOrEmpty(raw))
        {
            return null;
        }

        string decoded;
        try
        {
            decoded = WebUtility.UrlDecode(raw.Replace("+", "%2B"));
        }
        catch
        {
            return null;
        }

        try
        {
            using var doc = JsonDocument.Parse(decoded);
            if (doc.RootElement.ValueKind != JsonValueKind.Object)
            {
                return null;
            }

            if (!TryGetProperty(doc.RootElement, "app", out var app) ||
                !TryGetProperty(app, "videoDetail", out var detail) ||
                detail.ValueKind != JsonValueKind.Object)
            {
                return null;
            }

            if (!MatchesAwemeId(expectedAwemeId, detail, wrapperAwemeId: null))
            {
                return null;
            }

            var built = BuildWorkDetail(detail, expectedAwemeId);
            if (built.Images.Count == 0 &&
                string.IsNullOrWhiteSpace(built.TopLevelVideoUrl) &&
                built.Music is null)
            {
                return null;
            }
            return built;
        }
        catch
        {
            return null;
        }
    }

    private static DouyinSsrWorkDetail? ExtractWorkDetailFromPaceScripts(string html, string expectedAwemeId)
    {
        foreach (Match match in ScriptTagRegex.Matches(html ?? string.Empty))
        {
            var body = match.Groups[1].Value.Trim();
            if (!body.StartsWith("self.__pace_f.push(", StringComparison.Ordinal))
            {
                continue;
            }

            var inner = body["self.__pace_f.push(".Length..].Trim();
            if (inner.EndsWith(");", StringComparison.Ordinal))
            {
                inner = inner[..^2];
            }
            else if (inner.EndsWith(")", StringComparison.Ordinal))
            {
                inner = inner[..^1];
            }

            try
            {
                using var outerDoc = JsonDocument.Parse(inner);
                if (outerDoc.RootElement.ValueKind != JsonValueKind.Array || outerDoc.RootElement.GetArrayLength() < 2)
                {
                    continue;
                }

                var flight = outerDoc.RootElement[1].GetString();
                if (string.IsNullOrEmpty(flight))
                {
                    continue;
                }

                foreach (var line in flight.Split('\n'))
                {
                    if (string.IsNullOrWhiteSpace(line))
                    {
                        continue;
                    }

                    var colon = line.IndexOf(':');
                    if (colon < 0)
                    {
                        continue;
                    }

                    try
                    {
                        using var rowDoc = JsonDocument.Parse(line[(colon + 1)..]);
                        if (TryFindDetailInNode(rowDoc.RootElement, expectedAwemeId, depth: 0, out var detail))
                        {
                            var work = BuildWorkDetail(detail, expectedAwemeId);
                            if (work.Images.Count > 0 || !string.IsNullOrWhiteSpace(work.TopLevelVideoUrl) || work.Music is not null)
                            {
                                return work;
                            }
                        }
                    }
                    catch
                    {
                        // ignore non-JSON flight chunks
                    }
                }
            }
            catch
            {
                // ignore malformed script push
            }
        }

        return null;
    }

    private static DouyinSsrWorkDetail BuildWorkDetail(JsonElement detail, string expectedAwemeId)
    {
        var awemeId = GetStringProperty(detail, "awemeId");
        if (string.IsNullOrWhiteSpace(awemeId)) awemeId = GetStringProperty(detail, "aweme_id");
        if (string.IsNullOrWhiteSpace(awemeId)) awemeId = expectedAwemeId ?? string.Empty;

        var title = GetStringProperty(detail, "desc");
        var author = string.Empty;
        if (TryGetProperty(detail, "author", out var authorEl) && authorEl.ValueKind == JsonValueKind.Object)
        {
            author = GetStringProperty(authorEl, "nickname");
            if (string.IsNullOrWhiteSpace(author)) author = GetStringProperty(authorEl, "unique_id");
        }
        if (string.IsNullOrWhiteSpace(author) &&
            TryGetProperty(detail, "authorInfo", out var authorInfoEl) &&
            authorInfoEl.ValueKind == JsonValueKind.Object)
        {
            author = GetStringProperty(authorInfoEl, "nickname");
            if (string.IsNullOrWhiteSpace(author)) author = GetStringProperty(authorInfoEl, "nickName");
        }

        return new DouyinSsrWorkDetail(
            AwemeId: awemeId,
            Title: title,
            Author: author,
            Images: ExtractImagesFromDetail(detail),
            TopLevelVideoUrl: ExtractTopLevelVideoUrl(detail),
            Music: ExtractMusicFromDetail(detail));
    }

    private static string ExtractTopLevelVideoUrl(JsonElement detail)
    {
        if (!TryGetProperty(detail, "video", out var v) || v.ValueKind != JsonValueKind.Object)
        {
            return string.Empty;
        }

        string raw = string.Empty;
        if (TryGetProperty(v, "play_addr", out var p1)) raw = FirstUrl(p1);
        if (string.IsNullOrWhiteSpace(raw) && TryGetProperty(v, "playAddr", out var p2)) raw = FirstUrl(p2);
        if (string.IsNullOrWhiteSpace(raw) && TryGetProperty(v, "play_addr_h264", out var p3)) raw = FirstUrl(p3);
        if (string.IsNullOrWhiteSpace(raw) && TryGetProperty(v, "playAddr", out var pArr) && pArr.ValueKind == JsonValueKind.Array)
        {
            raw = FirstSrcOrUrl(pArr);
        }
        if (string.IsNullOrWhiteSpace(raw) && TryGetProperty(v, "play_addr", out var pArr2) && pArr2.ValueKind == JsonValueKind.Array)
        {
            raw = FirstSrcOrUrl(pArr2);
        }
        if (string.IsNullOrWhiteSpace(raw) && TryGetProperty(v, "bit_rate", out var br) && br.ValueKind == JsonValueKind.Array)
        {
            foreach (var entry in br.EnumerateArray())
            {
                if (TryGetProperty(entry, "play_addr", out var bp1)) raw = FirstUrl(bp1);
                if (string.IsNullOrWhiteSpace(raw) && TryGetProperty(entry, "playAddr", out var bp2)) raw = FirstUrl(bp2);
                if (!string.IsNullOrWhiteSpace(raw)) break;
            }
        }

        return string.IsNullOrWhiteSpace(raw) ? string.Empty : raw.Replace("/playwm/", "/play/", StringComparison.Ordinal);
    }

    private static DouyinBackgroundMusic? ExtractMusicFromDetail(JsonElement detail)
    {
        if (!TryGetProperty(detail, "music", out var m) || m.ValueKind != JsonValueKind.Object)
        {
            return null;
        }

        var playUrl = string.Empty;
        if (TryGetProperty(m, "playUrl", out var pu1)) playUrl = ExtractAudioUrlNode(pu1);
        if (string.IsNullOrWhiteSpace(playUrl) && TryGetProperty(m, "play_url", out var pu2)) playUrl = ExtractAudioUrlNode(pu2);
        playUrl = playUrl.Trim();
        if (string.IsNullOrWhiteSpace(playUrl))
        {
            return null;
        }

        var title = GetStringProperty(m, "title").Trim();
        var author = GetStringProperty(m, "author").Trim();
        if (string.IsNullOrWhiteSpace(author)) author = GetStringProperty(m, "ownerNickname").Trim();
        if (string.IsNullOrWhiteSpace(author)) author = GetStringProperty(m, "owner_nickname").Trim();

        long rawDuration = 0;
        if (TryGetProperty(m, "duration", out var durEl))
        {
            if (durEl.ValueKind == JsonValueKind.Number && durEl.TryGetDouble(out var dVal))
            {
                rawDuration = (long)Math.Round(dVal);
            }
            else if (durEl.ValueKind == JsonValueKind.String && long.TryParse(durEl.GetString(), out var sVal))
            {
                rawDuration = sVal;
            }
        }

        return new DouyinBackgroundMusic(
            PlayUrl: playUrl,
            Title: title,
            Author: author,
            DurationSeconds: AudioMediaGuard.NormalizeDurationSeconds(rawDuration));
    }

    public static string NormalizeMediaUrl(string? raw)
    {
        var s = (raw ?? string.Empty).Trim();
        if (string.IsNullOrEmpty(s)) return string.Empty;
        if (s.StartsWith("//", StringComparison.Ordinal))
        {
            s = "https:" + s;
        }
        return s.StartsWith("http://", StringComparison.OrdinalIgnoreCase) ||
               s.StartsWith("https://", StringComparison.OrdinalIgnoreCase)
            ? s
            : string.Empty;
    }

    private static string ExtractAudioUrlNode(JsonElement node)
    {
        if (node.ValueKind == JsonValueKind.String)
        {
            return NormalizeMediaUrl(node.GetString());
        }

        if (node.ValueKind == JsonValueKind.Object)
        {
            var u = NormalizeMediaUrl(FirstUrl(node));
            if (!string.IsNullOrWhiteSpace(u)) return u;
            return NormalizeMediaUrl(GetStringProperty(node, "uri"));
        }

        if (node.ValueKind == JsonValueKind.Array)
        {
            return FirstSrcOrUrl(node);
        }

        return string.Empty;
    }

    private static string FirstSrcOrUrl(JsonElement arr)
    {
        foreach (var item in arr.EnumerateArray())
        {
            if (item.ValueKind == JsonValueKind.String)
            {
                var norm = NormalizeMediaUrl(item.GetString());
                if (!string.IsNullOrWhiteSpace(norm)) return norm;
            }
            else if (item.ValueKind == JsonValueKind.Object)
            {
                var s = GetStringProperty(item, "src");
                if (string.IsNullOrWhiteSpace(s)) s = GetStringProperty(item, "url");
                var norm = NormalizeMediaUrl(s);
                if (!string.IsNullOrWhiteSpace(norm)) return norm;
            }
        }

        return string.Empty;
    }

    private static string GetStringProperty(JsonElement obj, string name) =>
        TryGetProperty(obj, name, out var el) && el.ValueKind == JsonValueKind.String
            ? el.GetString() ?? string.Empty
            : string.Empty;

    private static bool TryFindDetailInNode(
        JsonElement node,
        string expectedAwemeId,
        int depth,
        out JsonElement detail)
    {
        detail = default;
        if (depth > 10)
        {
            return false;
        }

        if (node.ValueKind == JsonValueKind.Object)
        {
            if (TryGetProperty(node, "aweme", out var aweme) &&
                aweme.ValueKind == JsonValueKind.Object &&
                TryGetProperty(aweme, "detail", out var candidateDetail) &&
                candidateDetail.ValueKind == JsonValueKind.Object)
            {
                string? wrapperId = TryGetString(node, "awemeId");
                if (MatchesAwemeId(expectedAwemeId, candidateDetail, wrapperId))
                {
                    detail = candidateDetail;
                    return true;
                }
            }

            foreach (var prop in node.EnumerateObject())
            {
                if (TryFindDetailInNode(prop.Value, expectedAwemeId, depth + 1, out detail))
                {
                    return true;
                }
            }
        }
        else if (node.ValueKind == JsonValueKind.Array)
        {
            foreach (var item in node.EnumerateArray())
            {
                if (TryFindDetailInNode(item, expectedAwemeId, depth + 1, out detail))
                {
                    return true;
                }
            }
        }

        return false;
    }

    private static bool MatchesAwemeId(string expectedId, JsonElement detail, string? wrapperAwemeId)
    {
        if (string.IsNullOrWhiteSpace(expectedId))
        {
            return true;
        }

        var candidate = !string.IsNullOrWhiteSpace(wrapperAwemeId)
            ? wrapperAwemeId
            : TryGetString(detail, "awemeId") ?? TryGetString(detail, "aweme_id") ?? string.Empty;

        return string.IsNullOrWhiteSpace(candidate) || string.Equals(candidate.Trim(), expectedId.Trim(), StringComparison.Ordinal);
    }

    private static IReadOnlyList<DouyinImageItem> ExtractImagesFromDetail(JsonElement detail)
    {
        JsonElement rawImages = default;
        if (!TryGetProperty(detail, "images", out rawImages) ||
            rawImages.ValueKind != JsonValueKind.Array ||
            rawImages.GetArrayLength() == 0)
        {
            if (!TryGetProperty(detail, "image_post_info", out var ipi) ||
                !TryGetProperty(ipi, "images", out rawImages) ||
                rawImages.ValueKind != JsonValueKind.Array ||
                rawImages.GetArrayLength() == 0)
            {
                return Array.Empty<DouyinImageItem>();
            }
        }

        var result = new List<DouyinImageItem>();
        foreach (var item in rawImages.EnumerateArray())
        {
            if (item.ValueKind != JsonValueKind.Object)
            {
                continue;
            }

            var url = FirstUrl(item);
            if (string.IsNullOrWhiteSpace(url) && TryGetProperty(item, "display_image", out var disp))
            {
                url = FirstUrl(disp);
            }
            if (string.IsNullOrWhiteSpace(url) && TryGetProperty(item, "owner_watermark_image", out var wm))
            {
                url = FirstUrl(wm);
            }

            if (string.IsNullOrWhiteSpace(url))
            {
                continue;
            }

            result.Add(new DouyinImageItem(url, ExtractMotionUrl(item)));
        }

        return result;
    }

    private static string FirstUrl(JsonElement node)
    {
        if (node.ValueKind != JsonValueKind.Object)
        {
            return string.Empty;
        }

        if ((!TryGetProperty(node, "url_list", out var list) || list.ValueKind != JsonValueKind.Array) &&
            (!TryGetProperty(node, "urlList", out list) || list.ValueKind != JsonValueKind.Array))
        {
            return string.Empty;
        }

        foreach (var entry in list.EnumerateArray())
        {
            if (entry.ValueKind == JsonValueKind.String)
            {
                var s = entry.GetString();
                if (!string.IsNullOrWhiteSpace(s))
                {
                    return s;
                }
            }
        }

        return string.Empty;
    }

    private static string ExtractMotionUrl(JsonElement item)
    {
        if (!TryGetProperty(item, "video", out var v) || v.ValueKind != JsonValueKind.Object)
        {
            return string.Empty;
        }

        string[] keys = { "playAddr", "play_addr", "playApi", "play_addr_h264", "downloadAddr", "download_addr" };
        foreach (var k in keys)
        {
            if (TryGetProperty(v, k, out var child))
            {
                var u = FirstUrl(child);
                if (!string.IsNullOrWhiteSpace(u))
                {
                    return u;
                }
            }
        }

        if ((TryGetProperty(v, "playAddr", out var arr) || TryGetProperty(v, "play_addr", out arr)) &&
            arr.ValueKind == JsonValueKind.Array &&
            arr.GetArrayLength() > 0)
        {
            var first = arr[0];
            if (first.ValueKind == JsonValueKind.Object)
            {
                var src = TryGetString(first, "src") ?? TryGetString(first, "url");
                if (!string.IsNullOrWhiteSpace(src))
                {
                    return src;
                }
            }
        }

        return string.Empty;
    }

    private static bool TryGetProperty(JsonElement obj, string name, out JsonElement value)
    {
        if (obj.ValueKind == JsonValueKind.Object && obj.TryGetProperty(name, out value))
        {
            return value.ValueKind != JsonValueKind.Null && value.ValueKind != JsonValueKind.Undefined;
        }

        value = default;
        return false;
    }

    private static string? TryGetString(JsonElement obj, string name)
    {
        if (TryGetProperty(obj, name, out var val) && val.ValueKind == JsonValueKind.String)
        {
            return val.GetString();
        }

        if (val.ValueKind == JsonValueKind.Number)
        {
            return val.GetRawText();
        }

        return null;
    }
}
