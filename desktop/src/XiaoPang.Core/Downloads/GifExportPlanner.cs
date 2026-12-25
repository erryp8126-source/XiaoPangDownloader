using System.Globalization;
using System.IO;
using System.Text;

namespace XiaoPang.Core.Downloads;

public sealed record GifExportOptions(
    int Fps = 15,
    int MaxWidth = 640,
    double? StartSeconds = null,
    double? EndSeconds = null);

/// <summary>
/// Builds FFmpeg palettegen/paletteuse two-pass filter arguments for high-quality animated GIF export.
/// </summary>
public static class GifExportPlanner
{
    private const int MinFps = 5;
    private const int MaxFps = 30;
    private const int MinWidth = 160;
    private const int MaxWidthLimit = 1280;
    private const int MaxStemLength = 80;

    public static IReadOnlyList<string> BuildFfmpegArguments(
        string inputVideoPath,
        string outputGifPath,
        GifExportOptions? options = null)
    {
        if (string.IsNullOrWhiteSpace(inputVideoPath))
        {
            throw new ArgumentException("Input video path cannot be empty.", nameof(inputVideoPath));
        }

        if (string.IsNullOrWhiteSpace(outputGifPath))
        {
            throw new ArgumentException("Output GIF path cannot be empty.", nameof(outputGifPath));
        }

        var opt = options ?? new GifExportOptions();
        if (opt.StartSeconds is double sVal && (sVal < 0 || !double.IsFinite(sVal)))
        {
            throw new ArgumentOutOfRangeException(nameof(options), "StartSeconds must be non-negative and finite.");
        }

        if (opt.EndSeconds is double eVal && (eVal <= 0 || !double.IsFinite(eVal)))
        {
            throw new ArgumentOutOfRangeException(nameof(options), "EndSeconds must be positive and finite.");
        }

        if (opt.StartSeconds is double s && opt.EndSeconds is double e && e <= s)
        {
            throw new ArgumentOutOfRangeException(nameof(options), "EndSeconds must be greater than StartSeconds.");
        }

        var fps = Math.Clamp(opt.Fps, MinFps, MaxFps);
        var maxWidth = Math.Clamp(opt.MaxWidth, MinWidth, MaxWidthLimit);

        var args = new List<string>
        {
            "-hide_banner",
            "-loglevel",
            "error",
            "-y"
        };

        if (opt.StartSeconds is double startSec && startSec > 0)
        {
            args.Add("-ss");
            args.Add(startSec.ToString("0.###", CultureInfo.InvariantCulture));
        }

        if (opt.EndSeconds is double endSec)
        {
            var duration = opt.StartSeconds is double start ? endSec - start : endSec;
            args.Add("-t");
            args.Add(duration.ToString("0.###", CultureInfo.InvariantCulture));
        }

        args.Add("-i");
        args.Add(inputVideoPath);
        args.Add("-vf");
        args.Add($"fps={fps},scale='min({maxWidth},iw)':-1:flags=lanczos,split[s0][s1];[s0]palettegen=stats_mode=diff[p];[s1][p]paletteuse=dither=bayer:bayer_scale=3");
        args.Add("-loop");
        args.Add("0");
        args.Add(outputGifPath);
        return args;
    }

    public static string SuggestGifFileName(string? titleOrStem, int? pageIndex = null)
    {
        var raw = titleOrStem?.Trim() ?? string.Empty;
        if (raw.EndsWith(".gif", StringComparison.OrdinalIgnoreCase))
        {
            raw = raw[..^4];
        }
        else if (raw.EndsWith(".mp4", StringComparison.OrdinalIgnoreCase) ||
                 raw.EndsWith(".webm", StringComparison.OrdinalIgnoreCase))
        {
            raw = Path.GetFileNameWithoutExtension(raw);
        }

        var invalid = Path.GetInvalidFileNameChars().ToHashSet();
        var sb = new StringBuilder(raw.Length);
        var lastWasReplaced = false;
        foreach (var ch in raw)
        {
            if (invalid.Contains(ch))
            {
                if (!lastWasReplaced && sb.Length > 0)
                {
                    sb.Append('_');
                    lastWasReplaced = true;
                }
            }
            else
            {
                sb.Append(ch);
                lastWasReplaced = false;
            }
        }

        var cleaned = sb.ToString().Trim().TrimEnd('.', ' ', '_');
        if (cleaned.Length == 0)
        {
            cleaned = "animation";
        }

        if (cleaned.Length > MaxStemLength)
        {
            cleaned = cleaned[..MaxStemLength].TrimEnd('.', ' ');
        }

        if (pageIndex is int idx && idx > 0)
        {
            cleaned = $"{cleaned}_p{idx:00}";
        }

        return $"{cleaned}.gif";
    }

    public static bool HasValidGifHeader(ReadOnlySpan<byte> headerBytes)
    {
        if (headerBytes.Length < 6)
        {
            return false;
        }

        return headerBytes[0] == (byte)'G' &&
               headerBytes[1] == (byte)'I' &&
               headerBytes[2] == (byte)'F' &&
               headerBytes[3] == (byte)'8' &&
               (headerBytes[4] == (byte)'9' || headerBytes[4] == (byte)'7') &&
               headerBytes[5] == (byte)'a';
    }
}
