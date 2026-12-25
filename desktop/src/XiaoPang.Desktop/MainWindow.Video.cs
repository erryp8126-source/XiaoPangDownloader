using System.ComponentModel;
using System.IO;
using System.Runtime.CompilerServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.YtDlp;

namespace XiaoPang.Desktop;

public partial class MainWindow
{
    private sealed class VideoClip : INotifyPropertyChanged
    {
        private readonly Action _stateChanged;
        private bool _marked;
        private bool _isActive;
        private YtDlpFormatOption? _choice;
        private ImageSource? _thumbnail;

        public VideoClip(
            YtDlpVideoInfo info,
            YtDlpFormatOption? choice,
            YtDlpFormatOption? recommended,
            int displayPosition,
            Action stateChanged)
        {
            Info = info;
            _choice = choice;
            Recommended = recommended;
            DisplayPosition = displayPosition;
            _stateChanged = stateChanged;
        }

        public YtDlpVideoInfo Info { get; }
        public YtDlpFormatOption? Recommended { get; }
        public int DisplayPosition { get; }
        public int EffectiveNumber => Info.PlaylistIndex ?? DisplayPosition;
        public string Caption => $"{EffectiveNumber:00}  {(string.IsNullOrWhiteSpace(Info.Title) ? Info.Id : Info.Title)}";
        public string DurationText => VideoTimeFormatter.FormatDuration(Info.DurationSeconds);
        public bool HasDuration => !string.IsNullOrEmpty(DurationText);
        public string FormatSummary => Choice is not null ? Choice.ConciseLabel : "暂无可用格式";
        public string FormatTooltip => Choice is not null ? Choice.TechnicalDetails : "暂无可用下载格式";
        public bool ThumbnailRequested { get; set; }

        public bool Marked
        {
            get => _marked;
            set
            {
                if (_marked == value) return;
                _marked = value;
                OnPropertyChanged();
                _stateChanged();
            }
        }

        public bool IsActive
        {
            get => _isActive;
            set
            {
                if (_isActive == value) return;
                _isActive = value;
                OnPropertyChanged();
            }
        }

        public YtDlpFormatOption? Choice
        {
            get => _choice;
            set
            {
                if (Equals(_choice, value)) return;
                _choice = value;
                OnPropertyChanged();
                OnPropertyChanged(nameof(FormatSummary));
                OnPropertyChanged(nameof(FormatTooltip));
                _stateChanged();
            }
        }

        public ImageSource? Thumbnail
        {
            get => _thumbnail;
            set
            {
                if (ReferenceEquals(_thumbnail, value)) return;
                _thumbnail = value;
                OnPropertyChanged();
            }
        }

        public VideoClipDescriptor ToDescriptor() =>
            new(Info.Id, Info.Title, Info.PlaylistIndex, Marked, IsActive, Choice, Recommended);

        public event PropertyChangedEventHandler? PropertyChanged;

        private void OnPropertyChanged([CallerMemberName] string? name = null) =>
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
    }

    private List<VideoClip> _clips = [];
    private VideoClip? _activeClip;
    private VideoDownloadButtonPlan? _currentVideoButtonPlan;
    private VideoThumbnailLoader? _thumbnailLoader;
    private long _clipSessionGeneration;
    private long _previewGeneration;

    private CancellationTokenSource? _previewLifetime;
    private CancellationTokenSource? _segmentSeekCts;
    private CancellationTokenSource? _gifExportCts;
    private PreviewStream? _stream;
    private SegmentedPreviewSession? _segmentedSession;
    private PreparedPreviewSegment? _currentSegment;
    private double? _pendingLocalSeekSeconds;
    private double _timelineDurationSeconds;
    private bool _isTransitioningSegment;

    private readonly DispatcherTimer _videoTimer = new() { Interval = TimeSpan.FromMilliseconds(250) };
    private string? _previewFolder;
    private bool _playing, _opening, _updatingSeek, _fullscreen, _ended, _loopEnabled;
    private bool _markingAll;
    private WindowState _previousState;
    private WindowStyle _previousStyle;
    private ResizeMode _previousResize;
    private double _lastVolume = 0.65;
    private string? PreviewProxy => YtProxyEnabledBox.IsChecked == true ? YtProxyAddressBox.Text.Trim() : null;

    private void LoadVideoClips(IReadOnlyList<YtDlpVideoInfo> videos)
    {
        DisposeClipThumbnailLoader();
        var gen = Interlocked.Increment(ref _clipSessionGeneration);
        _clips = videos.Select((v, i) =>
        {
            var rec = YtDlpRecommendationPicker.SelectRecommendedFormat(v.Formats, _envStatus.FfmpegPath != null);
            return new VideoClip(v, rec, rec, i + 1, UpdateVideoDownloadActions);
        }).ToList();

        Clips.ItemsSource = _clips;
        ClipsBox.Visibility = _clips.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
        ClipCount.Text = $"视频 · {_clips.Count}";

        if (_clips.Count > 1)
        {
            try
            {
                _thumbnailLoader = new VideoThumbnailLoader(PreviewProxy, gen);
            }
            catch (Exception ex)
            {
                _logger.Warn("VIDEO/THUMB", $"缩略图加载器初始化失败：{ex.Message}");
                _thumbnailLoader = null;
            }
        }

        UpdateVideoDownloadActions();
        Clips.SelectedIndex = 0;
        if (_clips.Count > 1) RequestClipThumbnails(0);
    }

    private void DisposeClipThumbnailLoader()
    {
        try { _thumbnailLoader?.Dispose(); } catch { }
        _thumbnailLoader = null;
    }

    private void RequestClipThumbnails(int centerIndex)
    {
        var loader = _thumbnailLoader;
        if (loader is null || _clips.Count <= 1) return;
        var gen = loader.Generation;
        if (gen != _clipSessionGeneration) return;

        // 按需加载：优先当前选中项及前后相邻项，避免一次性并发拉满全部缩略图。
        int start = Math.Max(0, centerIndex - 2);
        int end = Math.Min(_clips.Count - 1, centerIndex + 5);
        for (int i = start; i <= end; i++)
        {
            var clip = _clips[i];
            if (clip.ThumbnailRequested || clip.Thumbnail != null) continue;
            clip.ThumbnailRequested = true;
            if (!VideoThumbnailLoader.TryValidateUrl(clip.Info.ThumbnailUrl, out _)) continue;
            _ = LoadSingleClipThumbnailAsync(loader, gen, clip);
        }
    }

    private async Task LoadSingleClipThumbnailAsync(VideoThumbnailLoader loader, long gen, VideoClip clip)
    {
        try
        {
            var bytes = await loader.LoadBytesAsync(clip.Info.ThumbnailUrl);
            if (bytes is null || gen != _clipSessionGeneration) return;

            var frame = await Task.Run(() =>
            {
                using var ms = new MemoryStream(bytes);
                var img = new BitmapImage();
                img.BeginInit();
                img.StreamSource = ms;
                img.DecodePixelWidth = 160;
                img.CacheOption = BitmapCacheOption.OnLoad;
                img.EndInit();
                img.Freeze();
                return img;
            });

            if (gen != _clipSessionGeneration) return;
            await Dispatcher.InvokeAsync(() =>
            {
                if (gen == _clipSessionGeneration && _clips.Contains(clip))
                    clip.Thumbnail = frame;
            });
        }
        catch (Exception)
        {
            // 保留柔和占位图标，绝不破坏列表或触发串图。
        }
    }

    private void OnClipSelected(object sender, SelectionChangedEventArgs e)
    {
        if (Clips.SelectedItem is not VideoClip clip) return;
        foreach (var item in _clips) item.IsActive = ReferenceEquals(item, clip);
        _activeClip = clip;
        ShowYtFormats(clip.Info, YtProxyEnabledBox.IsChecked == true);
        UpdateVideoDownloadActions();
        if (_clips.Count > 1) RequestClipThumbnails(Clips.SelectedIndex);
    }

    private void ClearVideoResults()
    {
        Interlocked.Increment(ref _clipSessionGeneration);
        DisposeClipThumbnailLoader();
        StopVideoPreview();
        if (_fullscreen) ToggleFullscreen();
        Clips.ItemsSource = null;
        _clips.Clear();
        _currentYtInfo = null;
        _activeClip = null;
        _currentVideoButtonPlan = null;
    }

    private void OnAllClips(object sender, RoutedEventArgs e)
    {
        _markingAll = true;
        foreach (var c in _clips) c.Marked = true;
        _markingAll = false;
        UpdateVideoDownloadActions();
    }

    private void OnClearClips(object sender, RoutedEventArgs e)
    {
        _markingAll = true;
        foreach (var c in _clips) c.Marked = false;
        _markingAll = false;
        UpdateVideoDownloadActions();
    }

    private void UpdateVideoDownloadActions()
    {
        if (_markingAll) return;
        var descriptors = _clips.Select(c => c.ToDescriptor()).ToList();
        var plan = VideoDownloadActionPlanner.Resolve(descriptors, _isBusy);
        _currentVideoButtonPlan = plan;

        YtDownloadButton.Content = plan.PrimaryLabel;
        YtDownloadButton.IsEnabled = plan.PrimaryEnabled;

        SecondaryVideoDownloadButton.Visibility = plan.ShowSecondary ? Visibility.Visible : Visibility.Collapsed;
        SecondaryVideoDownloadButton.Content = plan.SecondaryLabel;
        SecondaryVideoDownloadButton.IsEnabled = plan.SecondaryEnabled;

        AllClips.IsEnabled = plan.CanSelectAll;
        ClearClips.IsEnabled = plan.CanClearSelection;
        if (plan.TotalCount > 1)
        {
            ClipCount.Text = plan.MarkedCount > 0
                ? $"视频 · {plan.TotalCount}（已选 {plan.MarkedCount}）"
                : $"视频 · {plan.TotalCount}";
        }
    }

    private void OnPrimaryVideoDownloadClick(object sender, RoutedEventArgs e)
    {
        if (_isBusy) return;
        var plan = _currentVideoButtonPlan ?? VideoDownloadActionPlanner.Resolve(
            _clips.Select(c => c.ToDescriptor()).ToList(), _isBusy);
        if (plan.PrimaryKind == VideoPrimaryActionKind.DownloadSelected)
            ExecuteBatchVideoDownload();
        else
            ExecuteCurrentVideoDownload();
    }

    private void OnSecondaryVideoDownloadClick(object sender, RoutedEventArgs e)
    {
        if (_isBusy) return;
        ExecuteCurrentVideoDownload();
    }

    private void ExecuteCurrentVideoDownload()
    {
        if (_isBusy || _currentYtInfo is null || string.IsNullOrWhiteSpace(_currentYtUrl)) return;
        var selected = _activeClip?.Choice ?? (YtFormatsList.SelectedItem as YtDlpFormatOption) ?? _recommendedYtFormat;
        if (selected is null)
        {
            ShowToast("warn", "当前视频暂无可用画质。", null);
            return;
        }

        if (!ClipRangeParser.TryParseRange(ClipStartBox.Text, ClipEndBox.Text, out var sectionArg, out _, out _, out var rangeError))
        {
            ShowToast("warn", rangeError ?? "片段时间范围无效。", null);
            return;
        }

        if ((selected.NeedsFfmpegMerge || !string.IsNullOrWhiteSpace(sectionArg)) && _envStatus.FfmpegPath is null)
        {
            ShowToast("warn", "所选画质混流或片段截取需要 FFmpeg，请放入 tools\\ffmpeg.exe（或配置 PATH）。", null,
                "检查工具", () => SettingsOverlay.Visibility = Visibility.Visible);
            return;
        }

        PersistSettings();
        EnqueueYtDlpDownload(_currentYtUrl, _currentYtInfo, selected, forceOverwrite: false, downloadSection: sectionArg);
    }

    private void OnMarkClipStartClick(object sender, RoutedEventArgs e)
    {
        var sec = _currentSegment is not null
            ? _currentSegment.StartSeconds + VideoPlayer.Position.TotalSeconds
            : VideoPlayer.Position.TotalSeconds;
        ClipStartBox.Text = ClipRangeParser.FormatSectionTime(sec);
    }

    private void OnMarkClipEndClick(object sender, RoutedEventArgs e)
    {
        var sec = _currentSegment is not null
            ? _currentSegment.StartSeconds + VideoPlayer.Position.TotalSeconds
            : VideoPlayer.Position.TotalSeconds;
        ClipEndBox.Text = ClipRangeParser.FormatSectionTime(sec);
    }

    private void OnClearClipRangeClick(object sender, RoutedEventArgs e)
    {
        ClipStartBox.Text = string.Empty;
        ClipEndBox.Text = string.Empty;
    }

    private void OnClipRangeTextChanged(object sender, System.Windows.Controls.TextChangedEventArgs e)
    {
        if (ClipRangeHintText is null) return;
        if (!ClipRangeParser.TryParseRange(ClipStartBox.Text, ClipEndBox.Text, out var section, out _, out _, out var err))
        {
            ClipRangeHintText.Text = err ?? "时间格式无效";
            ClipRangeHintText.Foreground = new System.Windows.Media.SolidColorBrush(System.Windows.Media.Color.FromRgb(0xDC, 0x26, 0x26));
        }
        else if (!string.IsNullOrWhiteSpace(section))
        {
            ClipRangeHintText.Text = $"将截取时段：{section.TrimStart('*')}";
            ClipRangeHintText.Foreground = new System.Windows.Media.SolidColorBrush(System.Windows.Media.Color.FromRgb(0x15, 0x80, 0x3D));
        }
        else
        {
            ClipRangeHintText.Text = "留空下载完整视频；填入后按时段截取（支持 SS / MM:SS）";
            ClipRangeHintText.Foreground = new System.Windows.Media.SolidColorBrush(System.Windows.Media.Color.FromRgb(0x64, 0x74, 0x8B));
        }
        UpdateClipRangeVisuals();
    }

    private void OnClipRangeBarTrackSizeChanged(object sender, SizeChangedEventArgs e) => UpdateClipRangeVisuals();

    private void UpdateClipRangeVisuals()
    {
        if (ExportVideoGifButton is not null && ExportVideoGifButton.IsEnabled)
        {
            ExportVideoGifButton.Content = ClipRangeParser.FormatExportGifButtonLabel(ClipStartBox?.Text, ClipEndBox?.Text);
        }

        if (ClipRangeBarTrack is null || ClipRangeHighlightBar is null) return;
        double totalDur = _timelineDurationSeconds > 0
            ? _timelineDurationSeconds
            : (VideoSeek?.Maximum is > 1.0 ? VideoSeek.Maximum : (_currentYtInfo?.DurationSeconds ?? 0.0));
        var band = ClipRangeParser.TryComputeNormalizedBand(ClipStartBox?.Text, ClipEndBox?.Text, totalDur);
        if (band is null)
        {
            ClipRangeBarTrack.Visibility = Visibility.Collapsed;
            return;
        }

        ClipRangeBarTrack.Visibility = Visibility.Visible;
        double trackWidth = ClipRangeBarTrack.ActualWidth;
        if (trackWidth > 4)
        {
            ClipRangeHighlightBar.Margin = new Thickness(band.StartFraction * trackWidth, 0, 0, 0);
            ClipRangeHighlightBar.Width = Math.Max(6, band.WidthFraction * trackWidth);
        }
    }

    private void CancelActiveGifExport()
    {
        try { _gifExportCts?.Cancel(); } catch { }
        try { _gifExportCts?.Dispose(); } catch { }
        _gifExportCts = null;
    }

    private async void OnExportVideoGifClick(object sender, RoutedEventArgs e)
    {
        if (_envStatus.FfmpegPath is null)
        {
            ShowToast("warn", "导出 GIF 需要 FFmpeg，请在设置中检查下载工具。", null,
                "检查工具", () => SettingsOverlay.Visibility = Visibility.Visible);
            return;
        }

        if (!ClipRangeParser.TryParseRange(ClipStartBox.Text, ClipEndBox.Text, out var sectionArg, out var startSec, out var endSec, out var err))
        {
            ShowToast("warn", err ?? "片段时间范围无效。", null);
            return;
        }

        CancelActiveGifExport();
        var gifCts = new CancellationTokenSource();
        _gifExportCts = gifCts;
        var ct = gifCts.Token;

        ExportVideoGifButton.IsEnabled = false;
        ExportVideoGifButton.Content = "正在生成 GIF…";
        string? tempDir = null;
        try
        {
            var outDir = Path.Combine(_saveRootDir, "gif");
            var desiredName = GifExportPlanner.SuggestGifFileName(_currentYtInfo?.Title ?? _currentYtInfo?.Id);
            var localSource = VideoPlayer.Source is { IsFile: true } fileUri && File.Exists(fileUri.LocalPath)
                ? fileUri.LocalPath
                : null;

            string inputVideoPath;
            GifExportOptions gifOptions;
            if (localSource is not null && _currentSegment is null)
            {
                inputVideoPath = localSource;
                gifOptions = new GifExportOptions(
                    StartSeconds: startSec,
                    EndSeconds: endSec ?? (startSec is double s ? s + 10.0 : 10.0));
            }
            else
            {
                if (_currentYtInfo is null || string.IsNullOrWhiteSpace(_currentYtUrl))
                {
                    ShowToast("warn", "请先解析视频或等待预览加载。", null);
                    return;
                }
                var format = _activeClip?.Choice ?? (YtFormatsList.SelectedItem as YtDlpFormatOption) ?? _recommendedYtFormat;
                if (format is null)
                {
                    ShowToast("warn", "当前视频暂无可用画质。", null);
                    return;
                }

                var effectiveSection = sectionArg ?? "*00:00:00-00:00:10";
                tempDir = Path.Combine(Path.GetTempPath(), "XiaoPangGif", Guid.NewGuid().ToString("N"));
                var (jsArg, cookiesFile) = GetActiveYtDlpExtras();
                inputVideoPath = await _ytDlpService.DownloadFormatAsync(
                    _currentYtUrl,
                    format,
                    tempDir,
                    YtProxyEnabledBox.IsChecked == true,
                    YtProxyAddressBox.Text,
                    _envStatus.YtDlpPath,
                    _envStatus.FfmpegPath,
                    ct: ct,
                    playlistIndex: _currentYtInfo.PlaylistIndex,
                    expectedId: _currentYtInfo.Id,
                    jsRuntimeArg: jsArg,
                    cookiesFilePath: cookiesFile,
                    downloadSectionArg: effectiveSection);
                gifOptions = new GifExportOptions();
            }

            var saved = await _gifExportService.ExportToGifAsync(
                inputVideoPath, outDir, desiredName, _envStatus.FfmpegPath, gifOptions, ct);
            ShowToast("success", $"已导出 GIF：{Path.GetFileName(saved)}", outDir);
        }
        catch (OperationCanceledException)
        {
            // Window closed or export superseded
        }
        catch (Exception ex)
        {
            ShowFailure(ex, new DownloadFeedbackContext(UsesProxy: YtProxyEnabledBox.IsChecked == true, CanRetry: false, CanReparse: false));
        }
        finally
        {
            if (ReferenceEquals(_gifExportCts, gifCts))
            {
                _gifExportCts = null;
            }
            gifCts.Dispose();
            if (tempDir is not null)
            {
                try { if (Directory.Exists(tempDir)) Directory.Delete(tempDir, recursive: true); } catch { }
            }
            ExportVideoGifButton.IsEnabled = true;
            UpdateClipRangeVisuals();
        }
    }

    private void ExecuteBatchVideoDownload(bool suppressConfirmDialog = false)
    {
        if (_isBusy) return;
        var descriptors = _clips.Select(c => c.ToDescriptor()).ToList();
        var validation = VideoDownloadActionPlanner.ValidateBatch(descriptors, _envStatus.FfmpegPath != null);
        if (!validation.IsValid)
        {
            if (validation.MissingFfmpegClips.Count > 0)
            {
                ShowToast("warn", validation.ErrorMessage!, null, "检查工具", () => SettingsOverlay.Visibility = Visibility.Visible);
            }
            else
            {
                ShowToast("warn", validation.ErrorMessage ?? "所选视频无法加入下载。", null);
            }
            return;
        }

        var selectedClips = _clips.Where(c => c.Marked).ToArray();
        var url = _currentYtUrl;
        var duplicates = selectedClips.Count(c => DownloadDuplicateChecker.CheckYtDlpVideo(
            VideoIdentity.Source(url, c.Info.PlaylistIndex), c.Choice!.FormatSelector, _historyEntries, File.Exists).Item1);
        if (!suppressConfirmDialog && duplicates > 0 && MessageBox.Show(this, $"已下载过其中 {duplicates} 条，继续将保留两份文件。", "再次下载",
                MessageBoxButton.OKCancel, MessageBoxImage.Question) != MessageBoxResult.OK) return;

        PersistSettings();
        int enqueued = 0;
        foreach (var clip in selectedClips)
        {
            if (EnqueueYtDlpDownload(url, clip.Info, clip.Choice!, forceOverwrite: true, showToast: false))
                enqueued++;
        }

        if (enqueued > 0)
        {
            ShowToast("success", $"已加入 {enqueued} 条已选视频到下载队列", null);
        }
    }

    private static string Clock(double seconds) => VideoTimeFormatter.FormatClock(seconds);

    private void UpdateLoopButtonChrome()
    {
        VideoLoopToggle.Content = _loopEnabled ? "循环 开" : "循环 关";
        VideoLoopToggle.Background = new SolidColorBrush((Color)ColorConverter.ConvertFromString(_loopEnabled ? "#E34D34" : "#2AFFFFFF"));
        VideoLoopToggle.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString(_loopEnabled ? "#FFFFFF" : "#D8E5DF"));
    }

    private void OnToggleVideoLoop(object sender, RoutedEventArgs e)
    {
        _loopEnabled = !_loopEnabled;
        UpdateLoopButtonChrome();
    }

    private void SetPreviewOverlayStatus(string? text)
    {
        if (string.IsNullOrWhiteSpace(text))
        {
            PreviewStatusPill.Visibility = Visibility.Collapsed;
            PreviewStatusText.Text = string.Empty;
        }
        else
        {
            PreviewStatusText.Text = text;
            PreviewStatusPill.Visibility = Visibility.Visible;
        }
    }

    private async void PreparePreview(YtDlpVideoInfo info)
    {
        var generation = _previewGeneration;
        _previewLifetime = new CancellationTokenSource();
        var ct = _previewLifetime.Token;
        _loopEnabled = PreviewLoopPolicy.DefaultLoopEnabled(info);
        UpdateLoopButtonChrome();
        SetPreviewOverlayStatus(null);

        VideoPlayer.Volume = VideoVolume.Value;
        VideoClock.Text = "00:00 / " + (info.DurationSeconds is > 0 ? Clock(info.DurationSeconds.Value) : "--:--");
        UpdateClipRangeVisuals();
        bool playable = info.Formats.Any(f => !f.IsAudioOnly);
        StartPreview.IsEnabled = VideoPlay.IsEnabled = playable;
        PreviewHint.Text = !playable ? "该内容没有可预览的视频" :
            PreviewSegmentPlanner.ShouldUseSegmentedSplitPreview(info, _envStatus.FfmpegPath != null)
                ? "点击分段预览（支持完整时间轴跳转）"
            : info.AudioTrack != null && info.DurationSeconds is not (> 0 and <= 120)
                ? "未知总时长，仅预览前 60 秒"
            : info.IsLoopingAnimation
                ? "点击播放动图预览（默认自动循环）"
            : info.Preview == null || info.AudioTrack != null
                ? "点击缓冲预览"
            : "播放预览";

        if (!VideoThumbnailLoader.TryValidateUrl(info.ThumbnailUrl, out var poster) || poster is null) return;
        try
        {
            using var client = PreviewStream.CreateClient(PreviewProxy);
            client.MaxResponseContentBufferSize = 6 * 1024 * 1024;
            var data = await client.GetByteArrayAsync(poster, ct);
            var frame = await Task.Run(() =>
            {
                using var input = new MemoryStream(data);
                var image = new BitmapImage();
                image.BeginInit();
                image.StreamSource = input;
                image.DecodePixelWidth = 960;
                image.CacheOption = BitmapCacheOption.OnLoad;
                image.EndInit();
                image.Freeze();
                return image;
            }, ct);
            if (!ct.IsCancellationRequested && generation == _previewGeneration) VideoCover.Source = frame;
        }
        catch (Exception) { /* The video remains playable without cover art. */ }
    }

    private void StopVideoPreview()
    {
        Interlocked.Increment(ref _previewGeneration);
        try { _segmentSeekCts?.Cancel(); } catch { }
        try { _segmentSeekCts?.Dispose(); } catch { }
        _segmentSeekCts = null;

        try { _previewLifetime?.Cancel(); } catch { }
        try { _previewLifetime?.Dispose(); } catch { }
        _previewLifetime = null;

        _videoTimer.Stop();
        _videoTimer.Tick -= OnVideoTick;
        _opening = _playing = _ended = _isTransitioningSegment = false;
        _pendingLocalSeekSeconds = null;
        _currentSegment = null;
        _timelineDurationSeconds = 0;

        VideoPlayer.Close();
        VideoPlayer.Source = null;

        _stream?.Dispose();
        _stream = null;

        _segmentedSession?.Dispose();
        _segmentedSession = null;

        if (_previewFolder is { } folder) _ = RemoveReleasedPreviewAsync(folder);
        _previewFolder = null;

        VideoCover.Source = null;
        SetPreviewOverlayStatus(null);
        VideoSplash.Visibility = VideoCover.Visibility = StartPreview.Visibility = Visibility.Visible;
        VideoLoading.Visibility = CancelPreview.Visibility = Visibility.Collapsed;
        VideoPlay.Content = "\uE768";
        VideoSeek.IsEnabled = false;
        VideoSeek.Value = 0;
    }

    private static async Task RemoveReleasedPreviewAsync(string folder)
    {
        await SegmentedPreviewSession.CleanupFolderAsync(folder).ConfigureAwait(false);
    }

    private void OnCancelPreview(object sender, RoutedEventArgs e)
    {
        StopVideoPreview();
        if (_currentYtInfo is { } info) PreparePreview(info);
    }

    private void OnVideoPlay(object sender, RoutedEventArgs e) => TogglePlayback();

    private void OnStageClick(object sender, MouseButtonEventArgs e)
    {
        if (e.OriginalSource is not Button && e.ClickCount == 1) TogglePlayback();
    }

    private void TogglePlayback()
    {
        if (_opening || _isTransitioningSegment || !VideoPlay.IsEnabled || _previewLifetime == null || _currentYtInfo == null) return;
        if (VideoPlayer.Source == null)
        {
            OpenPreviewAsync(_currentYtInfo, _previewLifetime.Token, _previewGeneration);
            return;
        }
        if (_ended)
        {
            _ended = false;
            if (_segmentedSession != null && _currentSegment?.Index > 0)
            {
                _ = SeekSegmentedTimelineAsync(0, _previewGeneration);
                return;
            }
            VideoPlayer.Stop();
            VideoPlayer.Position = TimeSpan.Zero;
            SetPlaying(true);
            return;
        }
        SetPlaying(!_playing);
    }

    private void SetPlaying(bool play)
    {
        _playing = play;
        VideoPlay.Content = play ? "\uE769" : "\uE768";
        if (play) VideoPlayer.Play(); else VideoPlayer.Pause();
    }

    private async void OpenPreviewAsync(YtDlpVideoInfo info, CancellationToken ct, long generation)
    {
        if (generation != _previewGeneration) return;
        _opening = true;
        StartPreview.Visibility = Visibility.Collapsed;
        VideoLoading.Visibility = CancelPreview.Visibility = Visibility.Visible;
        PreviewHint.Text = "正在加载预览…";
        try
        {
            if (info.Preview is { } media && info.AudioTrack == null)
            {
                // 保留原生直连/代理单流直播放
                _stream = new PreviewStream(media, PreviewProxy);
                VideoPlayer.Source = _stream.Address;
                VideoPlayer.Play();
                var source = VideoPlayer.Source;
                await Task.Delay(TimeSpan.FromSeconds(28), ct);
                if (generation == _previewGeneration && _opening && VideoPlayer.Source == source)
                    PreviewFailed(new TimeoutException("预览连接超时"), info, generation);
                return;
            }

            if (PreviewSegmentPlanner.ShouldUseSegmentedSplitPreview(info, _envStatus.FfmpegPath != null))
            {
                var session = new SegmentedPreviewSession(
                    info.Preview!,
                    info.AudioTrack!,
                    PreviewProxy,
                    info.DurationSeconds!.Value,
                    _envStatus.FfmpegPath!);
                if (ct.IsCancellationRequested || generation != _previewGeneration)
                {
                    session.Dispose();
                    return;
                }
                _segmentedSession = session;
                _timelineDurationSeconds = session.TotalDurationSeconds;
                await LoadAndPlaySegmentAsync(0, 0, generation, ct, isInitialOpen: true);
                return;
            }

            await BufferPreviewAsync(info, ct);
            if (ct.IsCancellationRequested || generation != _previewGeneration) return;
            VideoPlayer.Play();
            var bufferedSource = VideoPlayer.Source;
            await Task.Delay(TimeSpan.FromSeconds(28), ct);
            if (generation == _previewGeneration && _opening && VideoPlayer.Source == bufferedSource)
                PreviewFailed(new TimeoutException("预览连接超时"), info, generation);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested || generation != _previewGeneration) { }
        catch (Exception ex)
        {
            if (!ct.IsCancellationRequested && generation == _previewGeneration)
                PreviewFailed(ex, info, generation);
        }
    }

    private async Task LoadAndPlaySegmentAsync(
        int segmentIndex,
        double localOffsetSeconds,
        long generation,
        CancellationToken ct,
        bool isInitialOpen = false)
    {
        var session = _segmentedSession;
        if (session is null || generation != _previewGeneration || ct.IsCancellationRequested) return;

        _isTransitioningSegment = !isInitialOpen;
        try
        {
            var prepared = await session.PrepareSegmentAsync(
                segmentIndex,
                status => Dispatcher.BeginInvoke(() =>
                {
                    if (generation != _previewGeneration) return;
                    if (isInitialOpen) PreviewHint.Text = status;
                    else SetPreviewOverlayStatus(status);
                }),
                ct);

            if (ct.IsCancellationRequested || generation != _previewGeneration || !ReferenceEquals(_segmentedSession, session))
                return;

            session.SetActiveSegment(prepared.Index);
            _currentSegment = prepared;
            _pendingLocalSeekSeconds = Math.Clamp(localOffsetSeconds, 0, Math.Max(0, prepared.DurationSeconds - 0.1));
            _ended = false;
            _opening = true;

            VideoPlayer.Stop();
            VideoPlayer.Source = new Uri(prepared.FilePath, UriKind.Absolute);
            VideoPlayer.Play();

            // 预取下一段以尽量连续衔接，不阻塞当前段播放
            if (prepared.Index + 1 < session.SegmentCount)
            {
                _ = PrefetchNextSegmentWithStatusAsync(session, prepared.Index + 1, generation);
            }
            else
            {
                SetPreviewOverlayStatus(null);
            }
        }
        finally
        {
            if (generation == _previewGeneration)
                _isTransitioningSegment = false;
        }
    }

    private async Task PrefetchNextSegmentWithStatusAsync(SegmentedPreviewSession session, int nextIndex, long generation)
    {
        if (generation != _previewGeneration || !ReferenceEquals(_segmentedSession, session)) return;
        if (session.TryGetCachedSegment(nextIndex, out _) || session.IsSegmentInFlight(nextIndex)) return;
        await session.PrefetchSegmentAsync(nextIndex);
    }

    private async Task SeekSegmentedTimelineAsync(double targetTimelineSeconds, long generation)
    {
        var session = _segmentedSession;
        if (session is null || generation != _previewGeneration || _previewLifetime is null) return;

        var (targetIdx, localOffset) = PreviewSegmentPlanner.MapTimestamp(
            targetTimelineSeconds, session.TotalDurationSeconds, session.SegmentSeconds);

        if (_currentSegment?.Index == targetIdx && !_isTransitioningSegment && !_opening && VideoPlayer.Source != null)
        {
            _ended = false;
            VideoPlayer.Position = TimeSpan.FromSeconds(localOffset);
            return;
        }

        try { _segmentSeekCts?.Cancel(); } catch { }
        try { _segmentSeekCts?.Dispose(); } catch { }
        _segmentSeekCts = CancellationTokenSource.CreateLinkedTokenSource(_previewLifetime.Token);
        var seekCt = _segmentSeekCts.Token;

        SetPreviewOverlayStatus($"正在跳转到 {Clock(targetTimelineSeconds)}（第 {targetIdx + 1}/{session.SegmentCount} 段）…");
        try
        {
            await LoadAndPlaySegmentAsync(targetIdx, localOffset, generation, seekCt, isInitialOpen: false);
        }
        catch (OperationCanceledException) when (seekCt.IsCancellationRequested || generation != _previewGeneration) { }
        catch (Exception ex)
        {
            if (generation == _previewGeneration && !seekCt.IsCancellationRequested)
            {
                SetPreviewOverlayStatus(null);
                if (_currentYtInfo is { } info) PreviewFailed(ex, info, generation);
            }
        }
    }

    // Legacy compatibility mode: short/unknown-duration split-track or non-native formats (HLS/WebM).
    private async Task BufferPreviewAsync(YtDlpVideoInfo info, CancellationToken ct)
    {
        const long limit = PreviewSegmentPlanner.MaxTotalCacheBytes;
        var format = info.Formats.Where(f => !f.IsAudioOnly && (f.Extension == "mp4" || _envStatus.FfmpegPath != null)
                && f.ApproxSizeBytes is not > limit && (!f.NeedsFfmpegMerge || _envStatus.FfmpegPath != null))
            .OrderByDescending(f => f.CodecSummary.Contains("avc", StringComparison.OrdinalIgnoreCase))
            .ThenBy(f => Math.Abs(f.Height - 480)).FirstOrDefault();
        var pair = info.Preview != null && info.AudioTrack != null && _envStatus.FfmpegPath != null;
        if (!pair && (format == null || info.DurationSeconds is > 1800))
            throw new InvalidDataException("暂无适合预览的流，仍可选择画质下载。");
        PreviewHint.Text = "正在临时缓冲，切换视频会停止…";
        var folder = Path.Combine(Path.GetTempPath(), "XiaoPangPreview", Guid.NewGuid().ToString("N"));
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeout.CancelAfter(TimeSpan.FromSeconds(90));
        try
        {
            if (pair)
            {
                Directory.CreateDirectory(folder);
                var muxed = Path.Combine(folder, "preview.mp4");
                using var video = new PreviewStream(info.Preview!, PreviewProxy);
                using var audio = new PreviewStream(info.AudioTrack!, PreviewProxy);
                var seconds = info.DurationSeconds is > 0 and <= 120 ? (int)Math.Ceiling(info.DurationSeconds.Value) : 60;
                PreviewHint.Text = info.DurationSeconds is null or <= 0
                    ? "未知总时长，正在准备前 60 秒预览…"
                    : "正在准备完整短片预览…";
                await RunPreviewToolAsync(["-protocol_whitelist", "http,tcp", "-f", "mov", "-i", video.Address.AbsoluteUri,
                    "-protocol_whitelist", "http,tcp", "-f", "mov", "-i", audio.Address.AbsoluteUri,
                    "-map", "0:v:0", "-map", "1:a:0", "-c", "copy", "-t", seconds.ToString(),
                    "-movflags", "+faststart", "-fs", limit.ToString(), muxed], timeout.Token);
                ct.ThrowIfCancellationRequested();
                _previewFolder = folder;
                VideoPlayer.Source = new Uri(muxed);
                return;
            }

            var (jsArg, cookiesFile) = GetActiveYtDlpExtras();
            var file = await _ytDlpService.DownloadFormatAsync(_currentYtUrl, format!, folder, PreviewProxy != null,
                YtProxyAddressBox.Text, _envStatus.YtDlpPath, _envStatus.FfmpegPath,
                ct: timeout.Token, playlistIndex: info.PlaylistIndex, expectedId: info.Id, previewLimit: limit,
                jsRuntimeArg: jsArg, cookiesFilePath: cookiesFile);
            ct.ThrowIfCancellationRequested();
            if (new FileInfo(file).Length > limit)
                throw new InvalidDataException("临时视频过大，请直接下载。");
            if (format!.Extension != "mp4" || format.CodecSummary.Contains("vp9", StringComparison.OrdinalIgnoreCase)
                || format.CodecSummary.Contains("av01", StringComparison.OrdinalIgnoreCase)
                || format.CodecSummary.Contains("hev", StringComparison.OrdinalIgnoreCase))
            {
                PreviewHint.Text = "正在准备兼容播放…";
                file = await ConvertPreviewAsync(file, timeout.Token);
                ct.ThrowIfCancellationRequested();
            }
            _previewFolder = folder;
            VideoPlayer.Source = new Uri(file);
        }
        catch
        {
            await RemoveReleasedPreviewAsync(folder);
            throw;
        }
    }

    private async Task<string> ConvertPreviewAsync(string input, CancellationToken ct)
    {
        var output = Path.ChangeExtension(input, ".preview.mp4");
        await RunPreviewToolAsync(["-protocol_whitelist", "file", "-i", input,
            "-map", "0:v:0", "-map", "0:a:0?", "-vf", "scale=-2:trunc(min(ih\\,720)/2)*2",
            "-c:v", "libx264", "-threads", "3", "-preset", "veryfast", "-pix_fmt", "yuv420p",
            "-c:a", "aac", "-movflags", "+faststart", "-fs", "167772160", output], ct);
        return output;
    }

    private async Task RunPreviewToolAsync(string[] args, CancellationToken ct)
    {
        var start = new System.Diagnostics.ProcessStartInfo
        {
            FileName = _envStatus.FfmpegPath ?? throw new FileNotFoundException("ffmpeg"),
            UseShellExecute = false,
            CreateNoWindow = true
        };
        foreach (var arg in new[] { "-nostdin", "-loglevel", "error" }.Concat(args))
            start.ArgumentList.Add(arg);
        using var process = System.Diagnostics.Process.Start(start) ?? throw new IOException();
        try { await process.WaitForExitAsync(ct); }
        catch (OperationCanceledException)
        {
            if (!process.HasExited) process.Kill(entireProcessTree: true);
            await process.WaitForExitAsync();
            throw;
        }
        if (process.ExitCode != 0) throw new InvalidDataException("该视频无法预览，仍可下载原文件。");
    }

    private void OnVideoOpened(object sender, RoutedEventArgs e)
    {
        if (!_opening || VideoPlayer.Source == null) return;
        _opening = false;
        VideoSplash.Visibility = VideoCover.Visibility = Visibility.Collapsed;
        SetPreviewOverlayStatus(null);

        if (_segmentedSession != null && _timelineDurationSeconds > 0)
        {
            VideoSeek.IsEnabled = true;
            _updatingSeek = true;
            VideoSeek.Maximum = _timelineDurationSeconds;
            _updatingSeek = false;
            if (_pendingLocalSeekSeconds is > 0.05 and double localSeek)
            {
                VideoPlayer.Position = TimeSpan.FromSeconds(localSeek);
            }
            _pendingLocalSeekSeconds = null;
        }
        else
        {
            VideoSeek.IsEnabled = VideoPlayer.NaturalDuration.HasTimeSpan && VideoPlayer.NaturalDuration.TimeSpan.TotalSeconds > 0;
            if (VideoSeek.IsEnabled)
            {
                _updatingSeek = true;
                VideoSeek.Maximum = VideoPlayer.NaturalDuration.TimeSpan.TotalSeconds;
                _updatingSeek = false;
            }
        }

        _videoTimer.Tick -= OnVideoTick;
        _videoTimer.Tick += OnVideoTick;
        _videoTimer.Start();
        SetPlaying(true);
        UpdateClipRangeVisuals();
        OnVideoTick(null, EventArgs.Empty);
    }

    private void OnVideoTick(object? sender, EventArgs e)
    {
        if (VideoPlayer.Source == null) return;

        double position;
        double total;
        if (_segmentedSession != null && _currentSegment != null)
        {
            position = Math.Clamp(_currentSegment.StartSeconds + VideoPlayer.Position.TotalSeconds, 0, _segmentedSession.TotalDurationSeconds);
            total = _segmentedSession.TotalDurationSeconds;
            if (_currentSegment.Index + 1 < _segmentedSession.SegmentCount
                && _currentSegment.DurationSeconds - VideoPlayer.Position.TotalSeconds <= 12
                && !_segmentedSession.TryGetCachedSegment(_currentSegment.Index + 1, out _)
                && !_segmentedSession.IsSegmentInFlight(_currentSegment.Index + 1))
            {
                _ = PrefetchNextSegmentWithStatusAsync(_segmentedSession, _currentSegment.Index + 1, _previewGeneration);
            }
        }
        else
        {
            position = VideoPlayer.Position.TotalSeconds;
            total = VideoSeek.IsEnabled ? VideoSeek.Maximum : 0;
        }

        _updatingSeek = true;
        if (!VideoSeek.IsMouseCaptureWithin && VideoSeek.IsEnabled)
            VideoSeek.Value = Math.Clamp(position, 0, Math.Max(VideoSeek.Maximum, 0.1));
        _updatingSeek = false;
        VideoClock.Text = $"{Clock(position)} / {(total > 0 ? Clock(total) : "--:--")}";
    }

    private void OnVideoSeek(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (_updatingSeek || VideoPlayer?.Source == null || !VideoSeek.IsEnabled) return;
        _ended = false;
        if (_segmentedSession != null)
        {
            _ = SeekSegmentedTimelineAsync(e.NewValue, _previewGeneration);
            return;
        }
        VideoPlayer.Position = TimeSpan.FromSeconds(e.NewValue);
    }

    private void OnVideoEnded(object sender, RoutedEventArgs e)
    {
        if (VideoPlayer.Source == null || _previewLifetime == null) return;

        var generation = _previewGeneration;
        if (_segmentedSession != null && _currentSegment != null)
        {
            int nextIndex = _currentSegment.Index + 1;
            if (nextIndex < _segmentedSession.SegmentCount)
            {
                SetPreviewOverlayStatus($"正在衔接第 {nextIndex + 1}/{_segmentedSession.SegmentCount} 段…");
                _ = LoadAndPlaySegmentAsync(nextIndex, 0, generation, _previewLifetime.Token, isInitialOpen: false);
                return;
            }

            if (_loopEnabled)
            {
                _ = SeekSegmentedTimelineAsync(0, generation);
                return;
            }

            _ended = true;
            SetPlaying(false);
            VideoPlay.Content = "\uE72C";
            return;
        }

        if (_loopEnabled)
        {
            _ended = false;
            VideoPlayer.Stop();
            VideoPlayer.Position = TimeSpan.Zero;
            VideoPlayer.Play();
            _playing = true;
            VideoPlay.Content = "\uE769";
            return;
        }

        _ended = true;
        SetPlaying(false);
        VideoPlay.Content = "\uE72C";
    }

    private void OnVideoFailed(object sender, ExceptionRoutedEventArgs e)
    {
        if (VideoPlayer.Source != null && _previewLifetime != null && _currentYtInfo is { } info)
        {
            var err = e.ErrorException ?? new InvalidDataException("预览未能播放，请重试或重新解析。仍可下载。");
            PreviewFailed(err, info, _previewGeneration);
        }
    }

    private void PreviewFailed(Exception error, YtDlpVideoInfo info, long generation)
    {
        if (generation != _previewGeneration) return;
        var failedClipId = info.Id;
        var failedUrl = _currentYtUrl;
        var usesProxy = PreviewProxy != null;

        StopVideoPreview();
        if (_currentYtInfo is { } current && current.Id == failedClipId)
            PreparePreview(current);

        var advice = DownloadFeedback.Advise(error, new DownloadFeedbackContext(
            UsesProxy: usesProxy,
            CanRetry: true,
            CanReparse: !string.IsNullOrWhiteSpace(failedUrl),
            CanChangeSaveDirectory: false));
        PreviewHint.Text = error is InvalidDataException ? error.Message : advice.Message;

        ShowFailure(
            error,
            new DownloadFeedbackContext(
                UsesProxy: usesProxy,
                CanRetry: true,
                CanReparse: !string.IsNullOrWhiteSpace(failedUrl),
                CanChangeSaveDirectory: false),
            onRetry: () =>
            {
                if (_pageState == AppPageState.VideoResult
                    && _currentYtInfo?.Id == failedClipId
                    && _previewLifetime != null
                    && !_opening)
                {
                    OpenPreviewAsync(_currentYtInfo, _previewLifetime.Token, _previewGeneration);
                }
            },
            onReparse: () =>
            {
                if (!_isBusy && !string.IsNullOrWhiteSpace(failedUrl))
                    _ = StartParseInputAsync(failedUrl);
            });
    }

    private void OnVolume(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (VideoPlayer == null) return;
        VideoPlayer.Volume = e.NewValue;
        if (VideoMute != null) VideoMute.Content = e.NewValue > 0 ? "\uE995" : "\uE74F";
    }

    private void OnMute(object sender, RoutedEventArgs e)
    {
        if (VideoVolume.Value > 0) { _lastVolume = VideoVolume.Value; VideoVolume.Value = 0; }
        else VideoVolume.Value = _lastVolume;
    }

    private void OnVideoFull(object sender, RoutedEventArgs e) => ToggleFullscreen();

    private void ToggleFullscreen()
    {
        if (!_fullscreen)
        {
            _previousState = WindowState;
            _previousStyle = WindowStyle;
            _previousResize = ResizeMode;
            WindowState = WindowState.Normal;
            WindowStyle = WindowStyle.None;
            ResizeMode = ResizeMode.NoResize;
            WindowState = WindowState.Maximized;
        }
        else
        {
            WindowState = WindowState.Normal;
            WindowStyle = _previousStyle;
            ResizeMode = _previousResize;
            WindowState = _previousState;
        }
        _fullscreen = !_fullscreen;
        StudioTopBar.Visibility = VideoChoices.Visibility = VideoHeading.Visibility = _fullscreen ? Visibility.Collapsed : Visibility.Visible;
        if (_fullscreen) ResultToastBar.Visibility = Visibility.Collapsed;
        VideoResultView.Margin = _fullscreen ? new Thickness(0) : new Thickness(24, 12, 24, 24);
        VideoStage.CornerRadius = new CornerRadius(_fullscreen ? 0 : 18);
        VideoFull.Content = _fullscreen ? "\uE73F" : "\uE740";
        VideoFull.ToolTip = _fullscreen ? "退出全屏 (Esc)" : "全屏 (F)";
    }

    private bool HandlePreviewKey(KeyEventArgs e)
    {
        if (_pageState != AppPageState.VideoResult || QueueOverlay.IsVisible || SettingsOverlay.IsVisible) return false;
        if (e.Key == Key.Escape && _opening) { OnCancelPreview(this, e); return true; }
        if (e.Key == Key.Escape && _fullscreen) { ToggleFullscreen(); return true; }
        if (Keyboard.FocusedElement is TextBox || Keyboard.Modifiers != ModifierKeys.None) return false;
        switch (e.Key)
        {
            case Key.F: ToggleFullscreen(); return true;
            case Key.M: OnMute(this, e); return true;
            case Key.Space when Keyboard.FocusedElement is not CheckBox && (Keyboard.FocusedElement is not Button || VideoStage.IsKeyboardFocusWithin): TogglePlayback(); return true;
            case Key.Left or Key.Right when VideoSeek.IsEnabled:
                VideoSeek.Value = Math.Clamp(VideoSeek.Value + (e.Key == Key.Left ? -5 : 5), 0, VideoSeek.Maximum);
                return true;
            default: return false;
        }
    }
}
