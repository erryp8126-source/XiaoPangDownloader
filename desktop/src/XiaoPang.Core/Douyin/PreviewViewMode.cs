namespace XiaoPang.Core.Douyin;

public enum PreviewViewMode
{
    SideBySide,
    MotionOnly,
    ImageOnly
}

public sealed record PreviewLayoutState(
    bool ShowImage,
    bool ShowMotion,
    PreviewViewMode EffectiveMode);

/// <summary>
/// 右侧预览区视图模式计算：纯静图页强制单图铺满以消除无用黑框；含动图页支持并排对比或单画面大图。
/// </summary>
public static class PreviewLayoutResolver
{
    public static PreviewLayoutState Resolve(bool hasMotion, PreviewViewMode requested)
    {
        if (!hasMotion)
        {
            return new PreviewLayoutState(ShowImage: true, ShowMotion: false, EffectiveMode: PreviewViewMode.ImageOnly);
        }

        return requested switch
        {
            PreviewViewMode.MotionOnly => new PreviewLayoutState(ShowImage: false, ShowMotion: true, EffectiveMode: PreviewViewMode.MotionOnly),
            PreviewViewMode.ImageOnly => new PreviewLayoutState(ShowImage: true, ShowMotion: false, EffectiveMode: PreviewViewMode.ImageOnly),
            _ => new PreviewLayoutState(ShowImage: true, ShowMotion: true, EffectiveMode: PreviewViewMode.SideBySide)
        };
    }
}
