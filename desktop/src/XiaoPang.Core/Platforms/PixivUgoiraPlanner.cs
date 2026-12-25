using System.Globalization;
using System.IO;
using System.Text;
using System.Text.Json;
using XiaoPang.Core.Network;

namespace XiaoPang.Core.Platforms;

public sealed record UgoiraFrame(string FileName, int DelayMs);

public sealed record UgoiraMetadata(string ZipUrl, IReadOnlyList<UgoiraFrame> Frames);

/// <summary>
/// Pure helper for parsing Pixiv ugoira_meta JSON and building FFmpeg ffconcat + MP4 encode arguments.
/// </summary>
public static class PixivUgoiraPlanner
{
    private static readonly HashSet<string> WindowsReservedNames = new(StringComparer.OrdinalIgnoreCase)
    {
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    };

    public static UgoiraMetadata ParseUgoiraMetaJson(string json)
    {
        if (string.IsNullOrWhiteSpace(json))
        {
            throw new InvalidDataException("Pixiv ugoira_meta JSON is empty.");
        }

        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        if (!root.TryGetProperty("body", out var body) || body.ValueKind != JsonValueKind.Object)
        {
            throw new InvalidDataException("Pixiv ugoira_meta is missing body.");
        }

        var zipUrl = (body.TryGetProperty("originalSrc", out var origEl) ? origEl.GetString()?.Trim() : null)
            ?? (body.TryGetProperty("src", out var srcEl) ? srcEl.GetString()?.Trim() : null);

        if (string.IsNullOrWhiteSpace(zipUrl) ||
            !Uri.TryCreate(zipUrl, UriKind.Absolute, out var uri) ||
            !NetworkSplitPolicy.IsAllowedPlatformHost(GalleryPlatform.Pixiv, uri, requireHttps: true))
        {
            throw new InvalidDataException("Pixiv ugoira_meta does not contain a valid trusted Pixiv ZIP URL.");
        }

        if (!body.TryGetProperty("frames", out var framesEl) || framesEl.ValueKind != JsonValueKind.Array)
        {
            throw new InvalidDataException("Pixiv ugoira_meta is missing frames array.");
        }

        var frames = new List<UgoiraFrame>();
        foreach (var item in framesEl.EnumerateArray())
        {
            if (item.ValueKind != JsonValueKind.Object) continue;
            var file = item.TryGetProperty("file", out var fEl) ? fEl.GetString()?.Trim() : null;
            if (!IsSafeSingleSegmentName(file))
            {
                throw new InvalidDataException($"Unsafe ugoira frame filename: '{file}'.");
            }

            int delayMs = 100;
            if (item.TryGetProperty("delay", out var dEl) && dEl.ValueKind == JsonValueKind.Number && dEl.TryGetInt32(out var d))
            {
                delayMs = Math.Clamp(d, 10, 60_000);
            }

            frames.Add(new UgoiraFrame(file!, delayMs));
        }

        if (frames.Count == 0)
        {
            throw new InvalidDataException("Pixiv ugoira_meta frames list is empty.");
        }

        return new UgoiraMetadata(zipUrl, frames);
    }

    public static bool IsSafeSingleSegmentName(string? name)
    {
        if (string.IsNullOrWhiteSpace(name)) return false;
        if (name != name.Trim() || name.EndsWith('.')) return false;
        if (name.Contains("..", StringComparison.Ordinal) ||
            name.Contains('/') ||
            name.Contains('\\') ||
            name.Contains(':') ||
            name.Contains('\0') ||
            name.Contains('\r') ||
            name.Contains('\n') ||
            Path.IsPathRooted(name))
        {
            return false;
        }

        var invalid = Path.GetInvalidFileNameChars();
        foreach (var ch in name)
        {
            if (char.IsControl(ch) || Array.IndexOf(invalid, ch) >= 0)
            {
                return false;
            }
        }

        var dotIdx = name.IndexOf('.');
        var stem = (dotIdx >= 0 ? name[..dotIdx] : name).TrimEnd(' ');
        if (string.IsNullOrEmpty(stem) || WindowsReservedNames.Contains(stem))
        {
            return false;
        }

        return true;
    }

    public static string BuildFfconcatManifest(IReadOnlyList<UgoiraFrame> frames)
    {
        if (frames is null || frames.Count == 0)
        {
            throw new ArgumentException("Ugoira frames cannot be empty.", nameof(frames));
        }

        var sb = new StringBuilder();
        sb.AppendLine("ffconcat version 1.0");
        foreach (var frame in frames)
        {
            if (!IsSafeSingleSegmentName(frame.FileName))
            {
                throw new InvalidDataException($"Unsafe ugoira frame filename: '{frame.FileName}'.");
            }

            var escaped = frame.FileName.Replace("'", @"'\''");
            var sec = Math.Clamp(frame.DelayMs, 10, 60_000) / 1000.0;
            sb.Append("file '").Append(escaped).AppendLine("'");
            sb.Append("duration ").AppendLine(sec.ToString("0.###", CultureInfo.InvariantCulture));
        }

        // Per FFmpeg concat demuxer docs, repeat the last file once so its duration is honored.
        var lastEscaped = frames[^1].FileName.Replace("'", @"'\''");
        sb.Append("file '").Append(lastEscaped).AppendLine("'");
        return sb.ToString();
    }

    public static IReadOnlyList<string> BuildMp4EncodeArguments(string concatFilePath, string outputMp4Path)
    {
        if (string.IsNullOrWhiteSpace(concatFilePath))
            throw new ArgumentException("Concat file path cannot be empty.", nameof(concatFilePath));
        if (string.IsNullOrWhiteSpace(outputMp4Path))
            throw new ArgumentException("Output MP4 path cannot be empty.", nameof(outputMp4Path));

        return
        [
            "-hide_banner",
            "-loglevel", "error",
            "-y",
            "-f", "concat",
            "-safe", "0",
            "-i", concatFilePath,
            "-fps_mode", "vfr",
            "-vf", "pad=ceil(iw/2)*2:ceil(ih/2)*2",
            "-c:v", "libx264",
            "-pix_fmt", "yuv420p",
            "-movflags", "+faststart",
            outputMp4Path
        ];
    }
}
