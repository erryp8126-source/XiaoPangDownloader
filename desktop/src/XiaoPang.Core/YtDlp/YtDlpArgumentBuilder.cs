namespace XiaoPang.Core.YtDlp;

public static class YtDlpArgumentBuilder
{
    private static void AddProxy(List<string> args, string? proxyArg)
    {
        // ArgumentList preserves the empty argument yt-dlp uses to disable system proxies.
        args.Add("--proxy");
        args.Add(string.IsNullOrWhiteSpace(proxyArg) ? string.Empty : proxyArg);
    }

    public static IReadOnlyList<string> BuildQueryArguments(
        string videoUrl,
        string? proxyArg,
        string? jsRuntimeArg = null,
        string? cookiesFilePath = null)
    {
        var args = new List<string>
        {
            "--dump-single-json",
            "--no-playlist",
            "--no-warnings",
            "--encoding",
            "utf-8",
        };

        if (!string.IsNullOrWhiteSpace(jsRuntimeArg))
        {
            args.Add("--js-runtimes");
            args.Add(jsRuntimeArg.Trim());
        }

        if (!string.IsNullOrWhiteSpace(cookiesFilePath))
        {
            args.Add("--cookies");
            args.Add(cookiesFilePath.Trim());
        }

        AddProxy(args, proxyArg);
        args.Add("--");
        args.Add(videoUrl);
        return args;
    }

    public static IReadOnlyList<string> BuildDownloadArguments(
        string videoUrl,
        YtDlpFormatOption format,
        string outputTemplate,
        string? proxyArg,
        string? ffmpegDir,
        int? playlistIndex = null,
        string? jsRuntimeArg = null,
        string? cookiesFilePath = null,
        string? downloadSectionArg = null)
    {
        var args = new List<string>
        {
            "--no-playlist",
            "--newline",
            "--no-warnings",
            "--encoding",
            "utf-8",
            "-f",
            format.FormatSelector
        };

        var needsFfmpegLocation = (format.NeedsFfmpegMerge || !string.IsNullOrWhiteSpace(downloadSectionArg))
            && !string.IsNullOrWhiteSpace(ffmpegDir);
        if (needsFfmpegLocation)
        {
            args.Add("--ffmpeg-location");
            args.Add(ffmpegDir!);
        }

        if (format.NeedsFfmpegMerge && !string.IsNullOrWhiteSpace(ffmpegDir))
        {
            args.Add("--merge-output-format");
            args.Add(format.Extension.Equals("webm", StringComparison.OrdinalIgnoreCase) ? "webm" : "mp4");
        }

        if (!string.IsNullOrWhiteSpace(downloadSectionArg))
        {
            args.Add("--download-sections");
            args.Add(downloadSectionArg.Trim());
        }

        if (!string.IsNullOrWhiteSpace(jsRuntimeArg))
        {
            args.Add("--js-runtimes");
            args.Add(jsRuntimeArg.Trim());
        }

        if (!string.IsNullOrWhiteSpace(cookiesFilePath))
        {
            args.Add("--cookies");
            args.Add(cookiesFilePath.Trim());
        }

        if (playlistIndex is int index)
        {
            if (index < 1) throw new ArgumentOutOfRangeException(nameof(playlistIndex));
            args.Add("--playlist-items");
            args.Add(index.ToString(System.Globalization.CultureInfo.InvariantCulture));
            args.Add("--print");
            args.Add("after_move:XIAOPANG_ID:%(id)s");
        }
        AddProxy(args, proxyArg);

        args.Add("-o");
        args.Add(outputTemplate);
        args.Add("--print");
        args.Add("after_move:XIAOPANG_FILE:%(filepath)s");
        args.Add("--");
        args.Add(videoUrl);
        return args;
    }
}
