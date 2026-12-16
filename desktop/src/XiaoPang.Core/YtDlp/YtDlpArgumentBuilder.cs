namespace XiaoPang.Core.YtDlp;

public static class YtDlpArgumentBuilder
{
    private static void AddProxy(List<string> args, string? proxyArg)
    {
        // ArgumentList preserves the empty argument yt-dlp uses to disable system proxies.
        args.Add("--proxy");
        args.Add(string.IsNullOrWhiteSpace(proxyArg) ? string.Empty : proxyArg);
    }

    public static IReadOnlyList<string> BuildQueryArguments(string videoUrl, string? proxyArg)
    {
        var args = new List<string>
        {
            "--dump-single-json",
            "--no-playlist",
            "--no-warnings",
            "--encoding",
            "utf-8",
        };

        AddProxy(args, proxyArg);
        args.Add(videoUrl);
        return args;
    }

    public static IReadOnlyList<string> BuildDownloadArguments(
        string videoUrl,
        YtDlpFormatOption format,
        string outputTemplate,
        string? proxyArg,
        string? ffmpegDir)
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

        if (format.NeedsFfmpegMerge && !string.IsNullOrWhiteSpace(ffmpegDir))
        {
            args.Add("--ffmpeg-location");
            args.Add(ffmpegDir);
            args.Add("--merge-output-format");
            args.Add(format.Extension.Equals("webm", StringComparison.OrdinalIgnoreCase) ? "webm" : "mp4");
        }

        AddProxy(args, proxyArg);

        args.Add("-o");
        args.Add(outputTemplate);
        args.Add("--print");
        args.Add("after_move:XIAOPANG_FILE:%(filepath)s");
        args.Add(videoUrl);
        return args;
    }
}
