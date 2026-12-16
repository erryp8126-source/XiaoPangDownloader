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

    public static YtDlpVideoInfo ParseDumpJson(string json)
    {
        if (string.IsNullOrWhiteSpace(json))
        {
            throw new FormatException("yt-dlp 未返回有效 JSON 元数据。");
        }

        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;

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
        if (count <= 1 && root.TryGetProperty("direct", out var direct) && direct.ValueKind == JsonValueKind.True)
        {
            var file = count == 1 ? formatsEl[0] : root;
            if (IsProtected(root) || IsProtected(file))
                return new YtDlpVideoInfo(id, title, uploader, duration, thumb, webpage, []);
            if (DirectMp4(file, root) is { } original)
                return new YtDlpVideoInfo(id, title, uploader, duration, thumb, webpage, [original]);
        }

        var rawList = new List<RawFormat>();
        if (hasFormats)
        {
            foreach (var f in formatsEl.EnumerateArray())
            {
                if (f.ValueKind != JsonValueKind.Object) continue;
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
            var resLabel = m.Height > 0 ? $"{m.Height}p" : m.Resolution;
            var fpsLabel = m.Fps is >= 50 ? $"{m.Fps:0}fps " : string.Empty;
            var codec = $"{ShortCodec(m.Vcodec)} + {ShortCodec(m.Acodec)}";
            options.Add(new YtDlpFormatOption(
                FormatSelector: m.FormatId,
                DisplayLabel: $"{resLabel} ({m.Ext.ToUpperInvariant()} 直出) {fpsLabel}[#{m.FormatId}]".Trim(),
                Resolution: m.Resolution,
                Height: m.Height,
                Fps: m.Fps,
                Extension: m.Ext,
                CodecSummary: codec,
                ApproxSizeBytes: m.Filesize,
                IsAudioOnly: false,
                NeedsFfmpegMerge: false));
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
            var fpsLabel = v.Fps is >= 50 ? $" {v.Fps:0}fps" : string.Empty;
            var codec = bestAudio is not null
                ? $"{ShortCodec(v.Vcodec)} + {ShortCodec(bestAudio.Acodec)}"
                : $"{ShortCodec(v.Vcodec)} + bestaudio";

            options.Add(new YtDlpFormatOption(
                FormatSelector: selector,
                DisplayLabel: $"{v.Height}p{fpsLabel} ({mergedExt.ToUpperInvariant()} 混流) [#{v.FormatId}]",
                Resolution: v.Resolution,
                Height: v.Height,
                Fps: v.Fps,
                Extension: mergedExt,
                CodecSummary: codec,
                ApproxSizeBytes: totalSize,
                IsAudioOnly: false,
                NeedsFfmpegMerge: true));
        }

        if (bestAudio is not null)
        {
            options.Add(new YtDlpFormatOption(
                FormatSelector: bestAudio.FormatId,
                DisplayLabel: $"仅音频 ({bestAudio.Ext.ToUpperInvariant()} {bestAudio.Tbr:0}kbps) [#{bestAudio.FormatId}]",
                Resolution: "audio only",
                Height: 0,
                Fps: null,
                Extension: bestAudio.Ext,
                CodecSummary: ShortCodec(bestAudio.Acodec),
                ApproxSizeBytes: bestAudio.Filesize,
                IsAudioOnly: true,
                NeedsFfmpegMerge: false));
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

    private static YtDlpFormatOption? DirectMp4(JsonElement file, JsonElement root)
    {
        if (file.ValueKind != JsonValueKind.Object) return null;
        string? Field(string key) => GetStr(file, key) ?? GetStr(root, key);
        var selector = Field("format_id");
        if (string.IsNullOrWhiteSpace(selector) ||
            !string.Equals(Field("ext"), "mp4", StringComparison.OrdinalIgnoreCase) ||
            Field("vcodec") == "none" || Field("video_ext") == "none" ||
            Field("protocol") is not (null or "http" or "https") ||
            !Uri.TryCreate(Field("url"), UriKind.Absolute, out var uri) || uri.Scheme is not ("http" or "https"))
            return null;

        var height = GetInt(file, "height") ?? GetInt(root, "height") ?? 0;
        var quality = height > 0 ? $"{height}p" : "原画质";
        var size = GetLong(file, "filesize") ?? GetLong(root, "filesize")
            ?? GetLong(file, "filesize_approx") ?? GetLong(root, "filesize_approx");
        return new YtDlpFormatOption(selector, $"{quality} · MP4", Field("resolution") ?? quality,
            height, GetDouble(file, "fps") ?? GetDouble(root, "fps"), "mp4", "原始文件", size,
            IsAudioOnly: false, NeedsFfmpegMerge: false);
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
}
