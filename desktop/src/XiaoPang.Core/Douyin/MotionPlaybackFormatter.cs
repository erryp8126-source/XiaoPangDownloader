namespace XiaoPang.Core.Douyin;

public static class MotionPlaybackFormatter
{
    public static string FormatStatus(TimeSpan position, TimeSpan? duration, bool isPlaying)
    {
        var safePos = position < TimeSpan.Zero ? TimeSpan.Zero : position;
        if (duration is { } dur && dur > TimeSpan.Zero && safePos > dur)
        {
            safePos = dur;
        }

        var posText = FormatTime(safePos);
        var durText = duration is { } d && d > TimeSpan.Zero ? FormatTime(d) : "--:--";
        var stateText = isPlaying ? "播放中" : "已暂停";
        return $"{posText} / {durText} · {stateText}";
    }

    private static string FormatTime(TimeSpan ts)
    {
        var totalMinutes = (int)ts.TotalMinutes;
        return $"{totalMinutes:D2}:{ts.Seconds:D2}.{ts.Milliseconds / 100}";
    }
}
