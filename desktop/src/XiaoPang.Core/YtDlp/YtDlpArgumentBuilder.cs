namespace XiaoPang.Core.YtDlp;

public static class YtDlpArgumentBuilder
{
    public static IReadOnlyList<string> BuildQueryArguments(string videoUrl, string? proxyArg)
    {
        var args = new List<string>
        {
            "--dump-single-json",
            "--no-playlist",
            "--no-warnings",
            "--encoding",
            "utf-8",
            string.IsNullOrWhiteSpace(proxyArg) ? "--no-proxy" : "--proxy",
        };

        if (!string.IsNullOrWhiteSpace(proxyArg))
        {
            args.Add(proxyArg);
        }
        else
        {
            // "--no-proxy" 占位已加在前面，不需要参数值
        }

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

        if (!string.IsNullOrWhiteSpace(proxyArg))
        {
            args.Add("--proxy");
            args.Add(proxyArg);
        }
        else
        {
            args.Add("--no-proxy");
        }

        args.Add("-o");
        args.Add(outputTemplate);
        args.Add("--print");
        args.Add("after_move:XIAOPANG_FILE:%(filepath)s");
        args.Add(videoUrl);
        return args;
    }
}
