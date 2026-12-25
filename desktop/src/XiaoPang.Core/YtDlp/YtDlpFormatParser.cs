using System.Text.Json;

namespace XiaoPang.Core.YtDlp;

/// <summary>
/// 解析 <c>yt-dlp --dump-single-json</c> 真实返回的清晰度列表。
/// </summary>
public static class YtDlpFormatParser
{
    private sealed record RawFormat(
        string FormatId,
        string Ext,
        string Vcodec,
        string Acodec,
        int Height,
        int Width,
        double? Fps,
        double Tbr,
        long? Filesize,
        string Note,
        string Resolution);

    public static YtDlpVideoInfo ParseDumpJson(string json) => ParseVideos(json).First();

    public static IReadOnlyList<YtDlpVideoInfo> ParseVideos(string json)
    {
        if (string.IsNullOrWhiteSpace(json))
        {
            throw new FormatException("yt-dlp 未返回有效 JSON 元数据。");
        }

        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        if (!root.TryGetProperty("entries", out var entries) || entries.ValueKind != JsonValueKind.Array)
            return [ReadVideo(root, null)];

        var items = new List<YtDlpVideoInfo>();
        int position = 0;
        foreach (var entry in entries.EnumerateArray())
        {
            position++;
            if (entry.ValueKind != JsonValueKind.Object || IsProtected(entry)) continue;
            var index = GetInt(entry, "playlist_index");
            var item = ReadVideo(entry, index is > 0 ? index : position);
            if (item.Formats.Count > 0) items.Add(item);
        }
        if (items.Count == 0) throw new FormatException("该链接中没有可用的视频。");
        return items;
    }

    private static YtDlpVideoInfo ReadVideo(JsonElement root, int? index)
    {
        var video = ReadFormats(root, index.HasValue);
        if (video.Formats.Count == 0) return video with { PlaylistIndex = index };
        var (preview, audio) = PickPreview(root);
        var isGif = DetectLoopingAnimation(root, video.WebpageUrl, preview?.Url);
        return video with { PlaylistIndex = index, Preview = preview, AudioTrack = audio, IsLoopingAnimation = isGif };
    }

    private static bool DetectLoopingAnimation(JsonElement root, string webpageUrl, Uri? previewUrl)
    {
        if (GetBool(root, "is_gif") == true || GetBool(root, "animated_gif") == true)
            return true;

        var ext = GetStr(root, "ext");
        if (string.Equals(ext, "gif", StringComparison.OrdinalIgnoreCase))
            return true;

        foreach (var field in new[] { "media_type", "format_note", "extractor", "extractor_key" })
        {
            if (IsGifMarker(GetStr(root, field)))
                return true;
        }

        if (IsGifUrl(GetStr(root, "url")) || IsGifUrl(webpageUrl) || (previewUrl != null && IsGifUrl(previewUrl.AbsoluteUri)))
            return true;

        if (root.TryGetProperty("formats", out var list) && list.ValueKind == JsonValueKind.Array)
        {
            foreach (var f in list.EnumerateArray())
            {
                if (f.ValueKind != JsonValueKind.Object) continue;
                if (string.Equals(GetStr(f, "ext"), "gif", StringComparison.OrdinalIgnoreCase))
                    return true;
                if (IsGifMarker(GetStr(f, "format_note")) || IsGifMarker(GetStr(f, "format_id")))
                    return true;
                if (IsGifUrl(GetStr(f, "url")))
                    return true;
            }
        }

        return false;
    }

    private static bool IsGifMarker(string? value)
    {
        if (string.IsNullOrWhiteSpace(value)) return false;
        var v = value.Trim();
        if (v.Equals("gif", StringComparison.OrdinalIgnoreCase)
            || v.Equals("animated_gif", StringComparison.OrdinalIgnoreCase)
            || v.Equals("animated-gif", StringComparison.OrdinalIgnoreCase)
            || v.Equals("giphy", StringComparison.OrdinalIgnoreCase)
            || v.Equals("tenor", StringComparison.OrdinalIgnoreCase)
            || v.Equals("redgifs", StringComparison.OrdinalIgnoreCase)
            || v.Equals("gfycat", StringComparison.OrdinalIgnoreCase))
            return true;

        return v.Contains("animated_gif", StringComparison.OrdinalIgnoreCase)
            || v.Contains("animated-gif", StringComparison.OrdinalIgnoreCase)
            || v.EndsWith("gif", StringComparison.OrdinalIgnoreCase)
            || v.Contains("giphy", StringComparison.OrdinalIgnoreCase)
            || v.Contains("tenor", StringComparison.OrdinalIgnoreCase);
    }

    private static bool IsGifUrl(string? raw)
    {
        if (string.IsNullOrWhiteSpace(raw) || !Uri.TryCreate(raw, UriKind.Absolute, out var uri))
            return false;
        if (uri.Scheme is not ("http" or "https")) return false;
        var path = uri.AbsolutePath;
        if (path.EndsWith(".gif", StringComparison.OrdinalIgnoreCase)
            || path.Contains("/tweet_video/", StringComparison.OrdinalIgnoreCase))
            return true;
        var host = uri.Host;
        return host.Equals("giphy.com", StringComparison.OrdinalIgnoreCase)
            || host.EndsWith(".giphy.com", StringComparison.OrdinalIgnoreCase)
            || host.Equals("tenor.com", StringComparison.OrdinalIgnoreCase)
            || host.EndsWith(".tenor.com", StringComparison.OrdinalIgnoreCase)
            || host.Equals("gfycat.com", StringComparison.OrdinalIgnoreCase)
            || host.EndsWith(".gfycat.com", StringComparison.OrdinalIgnoreCase)
            || host.Equals("redgifs.com", StringComparison.OrdinalIgnoreCase)
            || host.EndsWith(".redgifs.com", StringComparison.OrdinalIgnoreCase);
    }

    private static (PreviewSource? Video, PreviewSource? Audio) PickPreview(JsonElement root)
    {
        var files = root.TryGetProperty("formats", out var list) && list.ValueKind == JsonValueKind.Array
            ? list.EnumerateArray().ToList() : [];
        var standalone = files.Count < 2 && root.TryGetProperty("direct", out var direct)
            && direct.ValueKind == JsonValueKind.True;
        files.Add(root);
        var candidates = files.Where(f => f.ValueKind == JsonValueKind.Object && !IsProtected(f)
            && GetStr(f, "protocol") is null or "http" or "https"
            && Uri.TryCreate(GetStr(f, "url"), UriKind.Absolute, out var uri)
            && uri.Scheme is "http" or "https" && uri.UserInfo.Length == 0).ToList();
        var video = candidates.Where(f => GetStr(f, "ext") == "mp4"
                && (GetStr(f, "vcodec") is null or "h264" || GetStr(f, "vcodec")!.StartsWith("avc")))
            .OrderByDescending(f => GetStr(f, "vcodec")?.StartsWith("avc") == true)
            .ThenBy(f => Math.Abs((long)(GetInt(f, "height") ?? 0) - 720)).ToList();
        var muxed = video.FirstOrDefault(f => standalone || GetStr(f, "acodec") != "none");
        if (muxed.ValueKind == JsonValueKind.Object) return (Source(root, muxed), null);

        var track = candidates.Where(f => GetStr(f, "vcodec") == "none" && GetStr(f, "ext") == "m4a"
                && GetStr(f, "acodec") != "none")
            .OrderByDescending(f => GetDouble(f, "abr")).FirstOrDefault();
        var picture = video.Where(f => GetInt(f, "height") is > 0 and <= 720)
            .OrderBy(f => Math.Abs(GetInt(f, "height")!.Value - 480)).FirstOrDefault();
        if (picture.ValueKind == JsonValueKind.Object && track.ValueKind == JsonValueKind.Object)
            return (Source(root, picture), Source(root, track));

        // 无任何音轨的静音 H.264 MP4（如 GIF/动图视频）可直接原生直播放。
        bool hasAnyAudio = candidates.Any(f => GetStr(f, "acodec") is { Length: > 0 } a
            && !a.Equals("none", StringComparison.OrdinalIgnoreCase));
        if (!hasAnyAudio && video.Count > 0)
            return (Source(root, video[0]), null);

        return (null, null);
    }

    private static PreviewSource Source(JsonElement root, JsonElement file)
    {
        var headers = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        foreach (var node in new[] { root, file })
        {
            if (!node.TryGetProperty("http_headers", out var h) || h.ValueKind != JsonValueKind.Object) continue;
            foreach (var name in new[] { "User-Agent", "Referer", "Origin", "Accept-Language" })
                if (GetStr(h, name) is { } value && !value.Contains('\r') && !value.Contains('\n'))
                    headers[name] = value;
        }
        return new PreviewSource(new Uri(GetStr(file, "url")!), headers);
    }

    private static YtDlpVideoInfo ReadFormats(JsonElement root, bool isEntry)
    {

        var id = GetStr(root, "id") ?? "video";
        var title = GetStr(root, "title") ?? id;
        var uploader = GetStr(root, "uploader") ?? GetStr(root, "channel") ?? string.Empty;
        var duration = GetDouble(root, "duration");
        var thumb = GetStr(root, "thumbnail") ?? string.Empty;
        var webpage = GetStr(root, "webpage_url") ?? GetStr(root, "original_url") ?? string.Empty;

        var hasFormats = root.TryGetProperty("formats", out var formatsEl) && formatsEl.ValueKind == JsonValueKind.Array;
        var count = hasFormats ? formatsEl.GetArrayLength() : 0;
        // The generic extractor can return a single direct file without codec or
        // resolution metadata. Preserve its selector instead of inventing a merge.
        if (IsProtected(root)) return new YtDlpVideoInfo(id, title, uploader, duration, thumb, webpage, []);
        var isDirect = root.TryGetProperty("direct", out var direct) && direct.ValueKind == JsonValueKind.True;
        if (count <= 1)
        {
            var file = count == 1 ? formatsEl[0] : root;
            if (IsProtected(root) || IsProtected(file))
                return new YtDlpVideoInfo(id, title, uploader, duration, thumb, webpage, []);
            if (DirectFile(file, root, isEntry || isDirect) is { } original)
                return new YtDlpVideoInfo(id, title, uploader, duration, thumb, webpage, [original]);
        }

        var rawList = new List<RawFormat>();
        if (hasFormats)
        {
            foreach (var f in formatsEl.EnumerateArray())
            {
                if (f.ValueKind != JsonValueKind.Object || IsProtected(f)) continue;
                var formatId = GetStr(f, "format_id");
                if (string.IsNullOrWhiteSpace(formatId)) continue;

                var ext = GetStr(f, "ext") ?? "mp4";
                if (ext.Equals("mhtml", StringComparison.OrdinalIgnoreCase)) continue;

                var vcodec = GetStr(f, "vcodec") ?? "none";
                var acodec = GetStr(f, "acodec") ?? "none";
                if (vcodec == "none" && acodec == "none") continue;

                var height = GetInt(f, "height") ?? 0;
                var width = GetInt(f, "width") ?? 0;
                var fps = GetDouble(f, "fps");
                var tbr = GetDouble(f, "tbr") ?? 0;
                var filesize = GetLong(f, "filesize") ?? GetLong(f, "filesize_approx");
                var note = GetStr(f, "format_note") ?? string.Empty;
                var resolution = GetStr(f, "resolution") ?? (width > 0 && height > 0 ? $"{width}x{height}" : $"{height}p");

                rawList.Add(new RawFormat(formatId, ext, vcodec, acodec, height, width, fps, tbr, filesize, note, resolution));
            }
        }

        var options = new List<YtDlpFormatOption>();
        var bestAudio = rawList
            .Where(f => f.Vcodec == "none" && f.Acodec != "none")
            .OrderByDescending(f => f.Ext == "m4a" ? 1 : 0)
            .ThenByDescending(f => f.Tbr)
            .FirstOrDefault();

        // 1) Progressive (already has both video and audio) + top adaptive video+bestaudio pairs
        var muxed = rawList
            .Where(f => f.Vcodec != "none" && f.Acodec != "none")
            .OrderByDescending(f => f.Height)
            .ThenByDescending(f => f.Tbr);

        foreach (var m in muxed)
        {
            var codec = $"{ShortCodec(m.Vcodec)} + {ShortCodec(m.Acodec)}";
            var opt = new YtDlpFormatOption(
                FormatSelector: m.FormatId,
                DisplayLabel: string.Empty,
                Resolution: m.Resolution,
                Height: m.Height,
                Fps: m.Fps,
                Extension: m.Ext,
                CodecSummary: codec,
                ApproxSizeBytes: m.Filesize,
                IsAudioOnly: false,
                NeedsFfmpegMerge: false);
            options.Add(opt with { DisplayLabel = opt.ConciseLabel });
        }

        var videoOnlyGroups = rawList
            .Where(f => f.Vcodec != "none" && f.Acodec == "none" && f.Height > 0)
            .OrderByDescending(f => f.Height)
            .ThenByDescending(f => f.Ext == "mp4" ? 1 : 0)
            .ThenByDescending(f => f.Tbr)
            .GroupBy(f => (f.Height, Ext: f.Ext.ToLowerInvariant()))
            .Select(g => g.First());

        foreach (var v in videoOnlyGroups)
        {
            var selector = bestAudio is not null
                ? $"{v.FormatId}+{bestAudio.FormatId}"
                : $"{v.FormatId}+bestaudio";
            var mergedExt = v.Ext.Equals("mp4", StringComparison.OrdinalIgnoreCase) && (bestAudio?.Ext?.Equals("m4a", StringComparison.OrdinalIgnoreCase) ?? true)
                ? "mp4"
                : v.Ext;
            long? totalSize = (v.Filesize, bestAudio?.Filesize) switch
            {
                (long vs, long asz) => vs + asz,
                (long vs, null) => vs,
                _ => (long?)null
            };
            var codec = bestAudio is not null
                ? $"{ShortCodec(v.Vcodec)} + {ShortCodec(bestAudio.Acodec)}"
                : $"{ShortCodec(v.Vcodec)} + bestaudio";

            var opt = new YtDlpFormatOption(
                FormatSelector: selector,
                DisplayLabel: string.Empty,
                Resolution: v.Resolution,
                Height: v.Height,
                Fps: v.Fps,
                Extension: mergedExt,
                CodecSummary: codec,
                ApproxSizeBytes: totalSize,
                IsAudioOnly: false,
                NeedsFfmpegMerge: true);
            options.Add(opt with { DisplayLabel = opt.ConciseLabel });
        }

        if (bestAudio is not null)
        {
            var opt = new YtDlpFormatOption(
                FormatSelector: bestAudio.FormatId,
                DisplayLabel: string.Empty,
                Resolution: "audio only",
                Height: 0,
                Fps: null,
                Extension: bestAudio.Ext,
                CodecSummary: ShortCodec(bestAudio.Acodec),
                ApproxSizeBytes: bestAudio.Filesize,
                IsAudioOnly: true,
                NeedsFfmpegMerge: false);
            options.Add(opt with { DisplayLabel = opt.ConciseLabel });
        }

        var sorted = options
            .OrderBy(o => o.IsAudioOnly ? 1 : 0)
            .ThenByDescending(o => o.Height)
            .ThenBy(o => o.NeedsFfmpegMerge ? 1 : 0)
            .ToList();

        return new YtDlpVideoInfo(id, title, uploader, duration, thumb, webpage, sorted);
    }

    private static bool IsProtected(JsonElement item) =>
        item.ValueKind == JsonValueKind.Object && item.TryGetProperty("has_drm", out var drm)
        && drm.ValueKind == JsonValueKind.True;

    private static YtDlpFormatOption? DirectFile(JsonElement file, JsonElement root, bool isFile)
    {
        if (file.ValueKind != JsonValueKind.Object) return null;
        string? Field(string key) => GetStr(file, key) ?? GetStr(root, key);
        var selector = Field("format_id");
        var ext = Field("ext")?.ToLowerInvariant();
        if (string.IsNullOrWhiteSpace(selector) || ext is not ("mp4" or "webm" or "mov" or "mkv") ||
            Field("vcodec") == "none" || Field("video_ext") == "none" ||
            !Uri.TryCreate(Field("url"), UriKind.Absolute, out var uri) || uri.Scheme is not ("http" or "https"))
            return null;
        var hls = Field("protocol") is "m3u8" or "m3u8_native"
            && uri.AbsolutePath.EndsWith(".m3u8", StringComparison.OrdinalIgnoreCase);
        if (!hls && (!isFile || Field("protocol") is not (null or "http" or "https"))) return null;
        if (hls && Field("acodec") == "none" && Field("vcodec") != null) return null;

        var height = GetInt(file, "height") ?? GetInt(root, "height") ?? 0;
        var quality = height > 0 ? $"{height}p" : "原画质";
        var size = GetLong(file, "filesize") ?? GetLong(root, "filesize")
            ?? GetLong(file, "filesize_approx") ?? GetLong(root, "filesize_approx");
        var opt = new YtDlpFormatOption(selector, string.Empty, Field("resolution") ?? quality,
            height, GetDouble(file, "fps") ?? GetDouble(root, "fps"), ext, hls ? "HLS" : "原始文件", size,
            IsAudioOnly: false, NeedsFfmpegMerge: false);
        return opt with { DisplayLabel = opt.ConciseLabel };
    }

    private static string ShortCodec(string codec)
    {
        if (string.IsNullOrWhiteSpace(codec) || codec == "none") return string.Empty;
        var dot = codec.IndexOf('.');
        return dot > 0 ? codec[..dot] : codec;
    }

    private static string? GetStr(JsonElement el, string prop) =>
        el.TryGetProperty(prop, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() : null;

    private static int? GetInt(JsonElement el, string prop) =>
        el.TryGetProperty(prop, out var v) && v.ValueKind == JsonValueKind.Number && v.TryGetInt32(out var i) ? i : null;

    private static long? GetLong(JsonElement el, string prop)
    {
        if (!el.TryGetProperty(prop, out var v) || v.ValueKind != JsonValueKind.Number) return null;
        if (v.TryGetInt64(out var l)) return l;
        if (v.TryGetDouble(out var d)) return (long)d;
        return null;
    }

    private static double? GetDouble(JsonElement el, string prop) =>
        el.TryGetProperty(prop, out var v) && v.ValueKind == JsonValueKind.Number && v.TryGetDouble(out var d) ? d : null;

    private static bool? GetBool(JsonElement el, string prop) =>
        el.TryGetProperty(prop, out var v) && v.ValueKind is JsonValueKind.True or JsonValueKind.False ? v.GetBoolean() : null;
}
