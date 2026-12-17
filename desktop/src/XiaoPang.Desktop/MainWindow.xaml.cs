using System.Collections.ObjectModel;
using System.Collections.Specialized;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Text.Json;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;
using Microsoft.Win32;
using XiaoPang.Core.Douyin;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.Network;
using XiaoPang.Core.Platforms;
using XiaoPang.Core.Settings;
using XiaoPang.Core.YtDlp;
using XiaoPang.Desktop.Services;

namespace XiaoPang.Desktop;

public partial class MainWindow : Window
{
    private enum AppPageState
    {
        Home,
        DouyinResult,
        VideoResult
    }

    private readonly AppLogger _logger;
    private readonly DouyinDesktopService _douyinService;
    private readonly MultiPlatformGalleryService _multiPlatformService;
    private readonly YtDlpDesktopService _ytDlpService;
    private readonly string _settingsPath;
    private AppSettings _settings;
    private readonly string _historyPath;
    private readonly ObservableCollection<DownloadQueueJob> _queueJobs = new();
    private readonly ObservableCollection<DownloadHistoryEntry> _historyEntries = new();
    private readonly string _dataRoot;
    private readonly PendingDownloadStore _pendingStore;
    private readonly Queue<DownloadQueueJob> _pendingQueue = new();
    private readonly ObservableCollection<DouyinPageItem> _douyinPages = new();
    private readonly ObservableCollection<YtDlpFormatOption> _ytFormats = new();
    private readonly List<int> _stagePreviewLru = new();
    private readonly HashSet<int> _loadingFullPreviewPages = new();
    private readonly DispatcherTimer _motionTimer;

    private EnvironmentStatus _envStatus = default!;
    private string _saveRootDir;
    private string _lastSavedDir = string.Empty;
    private Action? _pendingToastAction;
    private string? _lastHandledClipboardUrl;
    private ClipboardSuggestion? _pendingClipboardSuggestion;
    private DouyinParseResult? _currentDouyinResult;
    private string _currentDouyinInputUrl = string.Empty;
    private CancellationTokenSource? _previewCts;
    private YtDlpVideoInfo? _currentYtInfo;
    private YtDlpFormatOption? _recommendedYtFormat;
    private string _currentYtUrl = string.Empty;
    private bool _isInitializing = true;
    private bool _isBusy;
    private bool _isProcessingQueue;
    private bool _exitAfterStop;
    private CancellationTokenSource? _activeDownload;
    private CancellationToken QueueToken => _activeDownload?.Token ?? CancellationToken.None;
    private bool _isMotionPlaying;
    private bool _isSeekingMotion;
    private TimeSpan? _motionDuration;
    private int _motionLoopCount;
    private AppPageState _pageState = AppPageState.Home;
    private PreviewViewMode _requestedViewMode = PreviewViewMode.SideBySide;

    public MainWindow() : this(LocalLibrary.Root) { }

    internal MainWindow(string dataRoot)
    {
        InitializeComponent();
        _dataRoot = dataRoot;
        _pendingStore = new PendingDownloadStore(Path.Combine(dataRoot, "pending"));
        _logger = new AppLogger();
        try { LocalLibrary.Initialize(dataRoot, Path.Combine(AppContext.BaseDirectory, "data")); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            _logger.Warn("MIGRATION", e.Message);
            Loaded += (_, _) => ShowToast("warn", "旧版数据未完整迁移，请在设置中重新导入。", null);
        }
        _logger.LineLogged += OnLineLogged;

        _douyinService = new DouyinDesktopService(_logger);
        _multiPlatformService = new MultiPlatformGalleryService(_logger);
        _ytDlpService = new YtDlpDesktopService(_logger);

        _settingsPath = Path.Combine(dataRoot, "settings.json");
        _settings = AppSettingsStore.Load(_settingsPath);

        _historyPath = Path.Combine(dataRoot, "history.json");
        foreach (var entry in DownloadHistoryStore.Load(_historyPath))
        {
            _historyEntries.Add(entry);
        }

        var defaultSaveDir = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.MyVideos),
            "XiaoPangDownloads");
        _saveRootDir = AppSettings.ResolveSaveRootDir(_settings.SaveRootDir, defaultSaveDir);
        try
        {
            Directory.CreateDirectory(_saveRootDir);
        }
        catch
        {
            _saveRootDir = defaultSaveDir;
            Directory.CreateDirectory(_saveRootDir);
        }

        MotionMuteBox.IsChecked = _settings.MotionMuted;
        _requestedViewMode = AppSettings.ParsePreferredViewMode(_settings.PreferredMotionViewMode);

        var savedBounds = AppSettings.TryGetValidWindowBounds(_settings, MinWidth, MinHeight, 7680, 4320);
        if (savedBounds.HasValid)
        {
            Width = savedBounds.Width;
            Height = savedBounds.Height;
        }
        if (_settings.WindowMaximized)
        {
            WindowState = WindowState.Maximized;
        }

        DouyinPagesList.ItemsSource = _douyinPages;
        YtFormatsList.ItemsSource = _ytFormats;
        QueueJobsList.ItemsSource = _queueJobs;
        HistoryList.ItemsSource = _historyEntries;

        _douyinPages.CollectionChanged += OnDouyinPagesCollectionChanged;
        LinkInputBox.TextChanged += (_, _) => UpdateInputChrome();

        _motionTimer = new DispatcherTimer(DispatcherPriority.Render)
        {
            Interval = TimeSpan.FromMilliseconds(100)
        };
        _motionTimer.Tick += (_, _) => UpdateMotionTimeDisplay();

        Loaded += OnWindowLoaded;
        Activated += (_, _) => CheckClipboardForSuggestion();
        Closing += OnWindowClosing;
        Closed += OnWindowClosed;
        AllowDrop = true;
        PreviewDragOver += (_, e) =>
        {
            e.Effects = CanAcceptLink(e) ? DragDropEffects.Copy : DragDropEffects.None;
            e.Handled = true;
        };
        PreviewDrop += OnLinkDrop;
    }

    private async void OnWindowLoaded(object sender, RoutedEventArgs e)
    {
        RefreshEnvironmentStatus();
        RefreshQueueAndHistoryChrome();
        _isInitializing = false;
        UpdateInputChrome();
        SwitchPageState(AppPageState.Home);
        CheckClipboardForSuggestion();

        var args = Environment.GetCommandLineArgs();
        if (args.Contains("--verify-e2e", StringComparer.OrdinalIgnoreCase))
        {
            await RunAutomatedEndToEndVerificationAsync(args);
            return;
        }
        LoadPendingJobs();
    }

    private void LoadPendingJobs()
    {
        try
        {
            foreach (var request in _pendingStore.Load(e => _logger.Warn("QUEUE", e.Message)))
            {
                if (_queueJobs.Any(job => job.Request.Id == request.Id)) continue;
                _queueJobs.Insert(0, new DownloadQueueJob
                {
                    Request = request,
                    State = DownloadTaskState.Suspended,
                    StatusText = request.Summary + " · 上次未完成",
                    ExecuteAsync = report => ResumeDownloadAsync(request, report)
                });
            }
            RefreshQueueAndHistoryChrome();
            var count = _queueJobs.Count(job => job.State == DownloadTaskState.Suspended);
            if (count > 0)
                ShowToast("warn", $"有 {count} 个任务待恢复", null, "查看任务",
                    () => QueueOverlay.Visibility = Visibility.Visible);
        }
        catch (IOException error)
        {
            _logger.Warn("QUEUE", error.Message);
        }
    }

    private void RefreshEnvironmentStatus()
    {
        _envStatus = ToolLocator.InspectEnvironment();

        Wv2StatusText.Text = _envStatus.HasWebView2
            ? $"WebView2：{_envStatus.WebView2VersionOrHint}"
            : "WebView2：缺失（请安装 WebView2 Runtime）";
        YtDlpStatusText.Text = _envStatus.YtDlpPath is not null
            ? "yt-dlp：已就绪"
            : "yt-dlp：缺失（请放到 tools\\ 目录或配置 PATH）";
        FfmpegStatusText.Text = _envStatus.FfmpegPath is not null
            ? "FFmpeg：已就绪"
            : "FFmpeg：缺失（混流受限）";

        var sysProxyDesc = _envStatus.SystemProxyEnabled
            ? $"系统代理开（{_envStatus.SystemProxyServer}）"
            : "系统代理关";
        var tunDesc = _envStatus.TunAdapterActive
            ? $"TUN 开（{_envStatus.ActiveTunNames}）"
            : "TUN 关";
        NetModeStatusText.Text = $"网络：{sysProxyDesc} · {tunDesc}";

        var allReady = _envStatus.HasWebView2 && _envStatus.YtDlpPath is not null && _envStatus.FfmpegPath is not null;
        SettingsAlertDot.Visibility = allReady ? Visibility.Collapsed : Visibility.Visible;

        string? hostPort = null;
        if (_envStatus.SystemProxyEnabled && !string.IsNullOrWhiteSpace(_envStatus.SystemProxyServer))
        {
            hostPort = ExtractHttpProxyHostPort(_envStatus.SystemProxyServer);
        }

        var wasInitializing = _isInitializing;
        _isInitializing = true;
        try
        {
            YtProxyEnabledBox.IsChecked = _settings.YtDlpProxyEnabled;
            YtProxyAddressBox.Text = AppSettings.ResolveEffectiveProxyAddress(_settings, _envStatus.SystemProxyEnabled, hostPort);

            UpdateSaveDirLabels();
        }
        finally
        {
            _isInitializing = wasInitializing;
        }
        _logger.Info(
            "ENV",
            $"WebView2={_envStatus.WebView2VersionOrHint} | yt-dlp={_envStatus.YtDlpPath ?? "<missing>"} | " +
            $"ffmpeg={_envStatus.FfmpegPath ?? "<missing>"} | sysProxy={(_envStatus.SystemProxyEnabled ? _envStatus.SystemProxyServer : "off")} | " +
            $"tun={(_envStatus.TunAdapterActive ? _envStatus.ActiveTunNames : "off")}");
    }

    private void UpdateSaveDirLabels()
    {
        SaveDirText.Text = _saveRootDir;
        SaveDirText.ToolTip = _saveRootDir;
        var leaf = Path.GetFileName(_saveRootDir.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar));
        if (string.IsNullOrWhiteSpace(leaf))
        {
            leaf = _saveRootDir;
        }
        TopSaveDirText.Text = $"📁 {leaf}";
        TopSaveDirButton.ToolTip = $"保存至：{_saveRootDir}（点击更改）";
    }

    private void SwitchPageState(AppPageState state)
    {
        _pageState = state;
        HomeView.Visibility = state == AppPageState.Home ? Visibility.Visible : Visibility.Collapsed;
        DouyinResultView.Visibility = state == AppPageState.DouyinResult ? Visibility.Visible : Visibility.Collapsed;
        VideoResultView.Visibility = state == AppPageState.VideoResult ? Visibility.Visible : Visibility.Collapsed;

        bool isResult = state != AppPageState.Home;
        BackHomeButton.Visibility = isResult ? Visibility.Visible : Visibility.Collapsed;
        ResultUrlBar.Visibility = isResult ? Visibility.Visible : Visibility.Collapsed;
        TopBrandTitle.Visibility = isResult ? Visibility.Collapsed : Visibility.Visible;
    }

    private void OnBackHomeClick(object sender, RoutedEventArgs e)
    {
        CancelGalleryPreviewTasks();
        _motionTimer.Stop();
        _isMotionPlaying = false;
        MotionMediaPlayer.Stop();
        ResultToastBar.Visibility = Visibility.Collapsed;
        SwitchPageState(AppPageState.Home);
        CheckClipboardForSuggestion();
    }

    private static string ExtractHttpProxyHostPort(string proxyServerSetting)
    {
        if (!proxyServerSetting.Contains('=', StringComparison.Ordinal))
        {
            return proxyServerSetting;
        }

        foreach (var part in proxyServerSetting.Split(';', StringSplitOptions.RemoveEmptyEntries))
        {
            var kv = part.Split('=', 2);
            if (kv.Length == 2 && kv[0].Trim().Equals("http", StringComparison.OrdinalIgnoreCase))
            {
                return kv[1].Trim();
            }
        }

        return string.Empty;
    }

    private void UpdateInputChrome()
    {
        var hasText = !string.IsNullOrEmpty(LinkInputBox.Text);
        LinkPlaceholderText.Visibility = hasText ? Visibility.Collapsed : Visibility.Visible;
        ClearInputButton.Visibility = hasText ? Visibility.Visible : Visibility.Collapsed;
        PasteAndParseButton.Content = hasText ? "立即解析" : "粘贴并解析";
    }

    /// <summary>
    /// 仅读取系统剪贴板文本做纯字符串匹配并展示轻提示胶囊，绝不自动发起网络请求。
    /// </summary>
    private void CheckClipboardForSuggestion()
    {
        if (_isBusy || _pageState != AppPageState.Home)
        {
            return;
        }

        try
        {
            if (!Clipboard.ContainsText())
            {
                return;
            }

            var clip = Clipboard.GetText();
            var suggestion = ClipboardLinkDetector.TryDetectNewLink(clip, LinkInputBox.Text, _lastHandledClipboardUrl);
            if (suggestion is null)
            {
                ClipboardBanner.Visibility = Visibility.Collapsed;
                _pendingClipboardSuggestion = null;
                return;
            }

            _pendingClipboardSuggestion = suggestion;
            ClipboardHintText.Text = $"剪贴板里有新链接：{suggestion.DisplayUrl}（{suggestion.RouteHint}）";
            ClipboardBanner.Visibility = Visibility.Visible;
        }
        catch
        {
            // 剪贴板占用时静默忽略
        }
    }

    private async void OnPasteAndParseClick(object sender, RoutedEventArgs e)
    {
        if (_isBusy) return;

        var existing = LinkInputBox.Text.Trim();
        if (!string.IsNullOrEmpty(existing))
        {
            await StartParseInputAsync(existing);
            return;
        }

        try
        {
            if (!Clipboard.ContainsText())
            {
                ShowToast("warn", "剪贴板里还没有链接，请在输入框直接粘贴。", null);
                return;
            }

            var text = Clipboard.GetText().Trim();
            if (string.IsNullOrWhiteSpace(text))
            {
                ShowToast("warn", "剪贴板为空，请复制一条分享链接后再试。", null);
                return;
            }

            LinkInputBox.Text = text;
            await StartParseInputAsync(text);
        }
        catch (Exception ex)
        {
            ShowFailure(ex);
        }
    }

    private async void OnReParseClick(object sender, RoutedEventArgs e)
    {
        if (_isBusy) return;
        var text = ResultLinkBox.Text.Trim();
        if (string.IsNullOrEmpty(text))
        {
            OnBackHomeClick(sender, e);
            return;
        }

        LinkInputBox.Text = text;
        await StartParseInputAsync(text);
    }

    private async void OnClipboardParseClick(object sender, RoutedEventArgs e)
    {
        if (_isBusy || _pendingClipboardSuggestion is null) return;
        var suggestion = _pendingClipboardSuggestion;
        _lastHandledClipboardUrl = suggestion.ExtractedUrl;
        ClipboardBanner.Visibility = Visibility.Collapsed;
        _pendingClipboardSuggestion = null;
        LinkInputBox.Text = suggestion.RawText;
        await StartParseInputAsync(suggestion.RawText);
    }

    private void OnClipboardDismissClick(object sender, RoutedEventArgs e)
    {
        if (_pendingClipboardSuggestion is not null)
        {
            _lastHandledClipboardUrl = _pendingClipboardSuggestion.ExtractedUrl;
        }
        _pendingClipboardSuggestion = null;
        ClipboardBanner.Visibility = Visibility.Collapsed;
    }

    private bool CanAcceptLink(DragEventArgs e) =>
        !_isBusy && SettingsOverlay.Visibility != Visibility.Visible && QueueOverlay.Visibility != Visibility.Visible
        && e.Data.GetData(DataFormats.UnicodeText) is string text && DouyinLinkUtils.ExtractFirstUrl(text) != null;

    private async void OnLinkDrop(object sender, DragEventArgs e)
    {
        e.Handled = true;
        if (!CanAcceptLink(e)) return;
        LinkInputBox.Text = (string)e.Data.GetData(DataFormats.UnicodeText);
        await StartParseInputAsync(LinkInputBox.Text);
    }

    private async Task StartParseInputAsync(string input)
    {
        if (string.IsNullOrEmpty(input))
        {
            ShowToast("warn", "请先粘贴抖音或公开视频链接。", null);
            return;
        }

        var url = DouyinLinkUtils.ExtractFirstUrl(input);
        if (url is not null)
        {
            _lastHandledClipboardUrl = url;
        }

        ClipboardBanner.Visibility = Visibility.Collapsed;
        _pendingClipboardSuggestion = null;
        ResultToastBar.Visibility = Visibility.Collapsed;
        ResultLinkBox.Text = url ?? input;

        var detectedPlatform = PlatformLinkDetector.TryDetect(input);
        if (detectedPlatform?.Platform == GalleryPlatform.Douyin)
        {
            await ExecuteDouyinParseAsync(input);
        }
        else if (detectedPlatform is not null)
        {
            await ExecuteMultiPlatformGalleryParseAsync(detectedPlatform, input);
        }
        else
        {
            if (url is null)
            {
                ShowToast("warn", "未能从输入内容里找到有效的 http(s) 链接。", null);
                return;
            }

            await ExecuteYtDlpQueryAsync(url);
        }
    }

    private async Task<DouyinParseResult?> ExecuteDouyinParseAsync(string input)
    {
        if (!_envStatus.HasWebView2)
        {
            ShowToast("error", _envStatus.WebView2VersionOrHint, null);
            return null;
        }

        SetBusy(true, "正在直连解析作品…");
        ShowParseProgress("正在直连读取作品内容…");
        try
        {
            ResetGalleryStageState();
            var result = await _douyinService.ParseAsync(HiddenWebView, input);
            await PopulateGalleryResultAsync(result, DouyinLinkUtils.ExtractFirstUrl(input) ?? input);
            return result;
        }
        catch (Exception ex)
        {
            _logger.Error("DIRECT/WV2", $"抖音解析失败：{ex.Message}");
            ShowFailure(ex);
            return null;
        }
        finally
        {
            HideParseProgress();
            SetBusy(false);
        }
    }

    private async Task<DouyinParseResult?> ExecuteMultiPlatformGalleryParseAsync(DetectedPlatformLink detected, string input)
    {
        var platformName = GalleryPlatformMeta.GetDisplayName(detected.Platform);
        SetBusy(true, $"正在解析{platformName}作品…");
        ShowParseProgress($"正在解析{platformName}图文 / 实况…");
        try
        {
            ResetGalleryStageState();
            var useProxy = GalleryPlatformMeta.UsesConfiguredProxy(detected.Platform) && YtProxyEnabledBox.IsChecked == true;
            var proxyAddr = YtProxyAddressBox.Text.Trim();
            var result = await _multiPlatformService.ParseAsync(detected, useProxy, proxyAddr);
            await PopulateGalleryResultAsync(result, DouyinLinkUtils.ExtractFirstUrl(input) ?? detected.Url);
            return result;
        }
        catch (Exception ex)
        {
            _logger.Error("GALLERY/PARSE", $"{platformName}解析失败：{ex.Message}");
            ShowFailure(ex);
            return null;
        }
        finally
        {
            HideParseProgress();
            SetBusy(false);
        }
    }

    private void ResetGalleryStageState()
    {
        CancelGalleryPreviewTasks();
        _douyinPages.Clear();
        _currentDouyinResult = null;
        DouyinNoticeBanner.Visibility = Visibility.Collapsed;
        ClearPreviewPane();
        UpdateSelectionAndSaveButtons();
    }

    private void CancelGalleryPreviewTasks()
    {
        try
        {
            _previewCts?.Cancel();
            _previewCts?.Dispose();
        }
        catch
        {
            // ignore disposal race
        }
        _previewCts = null;
        _stagePreviewLru.Clear();
        _loadingFullPreviewPages.Clear();
    }

    private async Task PopulateGalleryResultAsync(DouyinParseResult result, string inputUrl)
    {
        _currentDouyinResult = result;
        SaveBoth.IsChecked = true;
        _currentDouyinInputUrl = inputUrl;
        _previewCts = new CancellationTokenSource();
        var ct = _previewCts.Token;

        var platformKey = GalleryPlatformMeta.GetKey(result.Platform);
        var platformName = GalleryPlatformMeta.GetDisplayName(result.Platform);
        DouyinPlatformBadge.Text = platformName;

        var existingDup = DownloadDuplicateChecker.CheckMediaPages(
            platformKey,
            result.WorkId,
            result.Pages.Select(p => p.PageIndex).ToList(),
            _historyEntries,
            File.Exists);
        var existingPageSet = existingDup.DuplicatePages.ToHashSet();

        DouyinTitleText.Text = string.IsNullOrWhiteSpace(result.Title) ? $"作品 {result.WorkId}" : result.Title;
        var authorText = string.IsNullOrWhiteSpace(result.Author) ? "未知作者" : result.Author;
        DouyinMetaText.Text = $"{authorText} · 共 {result.Pages.Count} 页";

        if (!string.IsNullOrWhiteSpace(result.Notice))
        {
            DouyinNoticeText.Text = result.Notice;
            DouyinNoticeBanner.Visibility = Visibility.Visible;
        }

        foreach (var p in result.Pages)
        {
            if (existingPageSet.Contains(p.PageIndex))
            {
                p.SaveStatus = "有保存记录";
            }
            _douyinPages.Add(p);
        }

        UpdateSelectionAndSaveButtons();
        SwitchPageState(AppPageState.DouyinResult);

        if (_douyinPages.Count > 0)
        {
            DouyinPagesList.SelectedIndex = 0;
            var firstPage = _douyinPages[0];
            ShowParseProgress(result.Pages.Count > LargeGalleryPolicy.LargeGalleryThreshold
                ? $"已识别 {result.Pages.Count} 页大图集，正在加载第 1 页…"
                : "正在加载首屏预览…");
            await LoadStagePreviewForSelectionAsync(result, firstPage, 0, ct);
            if (firstPage.HasMotion)
            {
                await EnsureAndBindMotionAsync(result, firstPage, ct);
            }
        }

        _ = LoadGalleryThumbnailsAndMotionBackgroundAsync(result, YtProxyAddressBox.Text.Trim(), ct);
    }

    private async Task LoadStagePreviewForSelectionAsync(
        DouyinParseResult result,
        DouyinPageItem page,
        int selectedIndex,
        CancellationToken ct)
    {
        var proxyAddr = YtProxyAddressBox.Text.Trim();
        var evicted = LargeGalleryPolicy.TrackLruSelection(_stagePreviewLru, selectedIndex, LargeGalleryPolicy.MaxFullPreviewCache);
        foreach (var evIdx in evicted)
        {
            if (evIdx >= 0 && evIdx < _douyinPages.Count && evIdx != selectedIndex)
            {
                _douyinPages[evIdx].PreviewBitmap = null;
            }
        }

        if (!page.HasImage || page.PreviewBitmap is not null || !_loadingFullPreviewPages.Add(page.PageIndex))
        {
            return;
        }

        try
        {
            var bmp = await _douyinService.LoadPreviewBitmapAsync(
                page,
                result.MediaHeaders,
                result.UseProxyForMedia,
                proxyAddr,
                _envStatus.FfmpegPath,
                ct);
            if (!ct.IsCancellationRequested && ReferenceEquals(_currentDouyinResult, result))
            {
                page.PreviewBitmap = bmp;
                if (DouyinPagesList.SelectedItem == page)
                {
                    RefreshSelectedPreviewHeaderAndStage(page);
                }
            }
        }
        catch (OperationCanceledException)
        {
            // switched away or closed
        }
        catch (Exception ex)
        {
            _logger.Warn("GALLERY/PREVIEW", $"第 {page.PageIndex} 页高清预览加载失败：{ex.Message}");
        }
        finally
        {
            _loadingFullPreviewPages.Remove(page.PageIndex);
        }
    }

    private async Task EnsureAndBindMotionAsync(DouyinParseResult result, DouyinPageItem page, CancellationToken ct)
    {
        if (!page.HasMotion) return;
        try
        {
            await _douyinService.EnsureMotionPreviewFileAsync(
                result.WorkId,
                page,
                result.MediaHeaders,
                result.UseProxyForMedia,
                YtProxyAddressBox.Text.Trim(),
                ct);
            if (!ct.IsCancellationRequested && DouyinPagesList.SelectedItem == page)
            {
                BindMotionPlayer(page);
            }
        }
        catch (OperationCanceledException)
        {
            // ignore cancellation
        }
        catch (Exception ex)
        {
            _logger.Warn("GALLERY/PREVIEW", $"第 {page.PageIndex} 页动图预览预取失败：{ex.Message}");
        }
    }

    private async Task LoadGalleryThumbnailsAndMotionBackgroundAsync(
        DouyinParseResult result,
        string proxyAddr,
        CancellationToken ct)
    {
        var pages = result.Pages;
        if (pages.Count == 0) return;

        using var limiter = new SemaphoreSlim(LargeGalleryPolicy.MaxConcurrentPreviewLoads);
        var orderIndices = LargeGalleryPolicy.ComputePrefetchIndices(
            DouyinPagesList.SelectedIndex,
            pages.Count,
            radius: pages.Count);

        var tasks = orderIndices.Select(async idx =>
        {
            await limiter.WaitAsync(ct);
            try
            {
                if (ct.IsCancellationRequested || !ReferenceEquals(_currentDouyinResult, result))
                {
                    return;
                }

                var page = pages[idx];
                if (page.HasImage && page.ThumbnailBitmap is null)
                {
                    try
                    {
                        var thumb = await _douyinService.LoadThumbnailBitmapAsync(
                            page,
                            LargeGalleryPolicy.ThumbnailDecodePixelWidth,
                            result.MediaHeaders,
                            result.UseProxyForMedia,
                            proxyAddr,
                            _envStatus.FfmpegPath,
                            ct);
                        if (!ct.IsCancellationRequested && ReferenceEquals(_currentDouyinResult, result))
                        {
                            page.ThumbnailBitmap = thumb;
                        }
                    }
                    catch (OperationCanceledException)
                    {
                        throw;
                    }
                    catch (Exception ex)
                    {
                        _logger.Warn("GALLERY/THUMB", $"第 {page.PageIndex} 页缩略图加载失败：{ex.Message}");
                    }
                }

                if (page.HasMotion && !page.HasLocalMotion)
                {
                    await EnsureAndBindMotionAsync(result, page, ct);
                }
            }
            finally
            {
                limiter.Release();
            }
        });

        try
        {
            await Task.WhenAll(tasks);
        }
        catch (OperationCanceledException)
        {
            // expected when switching works
        }
    }

    private void ShowYtFormats(YtDlpVideoInfo info, bool useProxy)
    {
        _currentYtInfo = info;

        YtTitleText.Text = info.Title;
        var durText = info.DurationSeconds is { } sec ? $"{TimeSpan.FromSeconds(sec):mm\\:ss}" : "未知时长";
        var uploader = string.IsNullOrWhiteSpace(info.Uploader) ? "未知作者" : info.Uploader;
        YtMetaText.Text = $"{uploader} · {durText} · 共 {info.Formats.Count} 档可用画质";
        YtProxyBadgeText.Text = useProxy ? $"· 走代理 {YtProxyAddressBox.Text.Trim()}" : "· 直连";

        foreach (var f in info.Formats)
        {
            _ytFormats.Add(f);
        }

        _recommendedYtFormat = YtDlpRecommendationPicker.SelectRecommendedFormat(
            info.Formats,
            _envStatus.FfmpegPath is not null);

        var available = _recommendedYtFormat is not null;
        ToggleMoreFormatsButton.Visibility = available ? Visibility.Visible : Visibility.Collapsed;
        YtRecommendedBadge.Visibility = ToggleMoreFormatsButton.Visibility;
        YtDownloadButton.IsEnabled = available;
        if (_recommendedYtFormat is not null)
        {
            YtFormatsList.SelectedItem = _recommendedYtFormat;
            YtRecommendedLabel.Text = YtDlpRecommendationPicker.FormatRecommendedTitle(_recommendedYtFormat);
            YtRecommendedDetail.Text = $"{_recommendedYtFormat.MergeDisplay} · {_recommendedYtFormat.CodecSummary}";
            YtDownloadButton.Content = YtDlpRecommendationPicker.FormatDownloadButtonLabel(_recommendedYtFormat, isRecommended: true);
            YtProgressText.Text = "已自动选定推荐画质，点击右侧即可保存，或展开切换其它清晰度。";
        }
        else
        {
            YtRecommendedLabel.Text = "未找到可下载格式";
            YtRecommendedDetail.Text = string.Empty;
            YtDownloadButton.Content = "暂无可用画质";
            YtProgressText.Text = "请检查链接或登录状态后重试。";
        }

        SwitchPageState(AppPageState.VideoResult);
    }

    private async Task<YtDlpVideoInfo?> ExecuteYtDlpQueryAsync(string url)
    {
        if (_envStatus.YtDlpPath is null)
        {
            ShowToast("error", "未检测到 yt-dlp.exe，请放入 tools\\ 目录或配置系统 PATH 后重试。", null);
            return null;
        }

        SetBusy(true, "正在读取视频画质…");
        ShowParseProgress("正在读取公开视频推荐画质…");
        try
        {
            _ytFormats.Clear();
            _currentYtInfo = null;
            _recommendedYtFormat = null;
            _currentYtUrl = url;
            YtDownloadButton.IsEnabled = false;
            YtFormatsList.Visibility = Visibility.Collapsed;
            ToggleMoreFormatsButton.Content = "切换其它画质 ▾";
            YtProgressText.Text = "正在选择推荐画质…";

            var useProxy = YtProxyEnabledBox.IsChecked == true;
            var info = await _ytDlpService.QueryFormatsAsync(url, useProxy, YtProxyAddressBox.Text, _envStatus.YtDlpPath);
            ShowYtFormats(info, useProxy);
            return info;
        }
        catch (Exception ex)
        {
            _logger.Error("PROXY/YTDLP", ex.Message);
            ShowFailure(ex);
            return null;
        }
        finally
        {
            HideParseProgress();
            SetBusy(false);
        }
    }

    private void OnToggleMoreFormatsClick(object sender, RoutedEventArgs e)
    {
        var open = YtFormatsList.Visibility != Visibility.Visible;
        YtFormatsList.Visibility = open ? Visibility.Visible : Visibility.Collapsed;
        ToggleMoreFormatsButton.Content = open ? "收起其它画质 ▴" : "切换其它画质 ▾";
    }

    private void OnYtFormatSelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (YtFormatsList.SelectedItem is not YtDlpFormatOption selected)
        {
            return;
        }

        var isRec = ReferenceEquals(selected, _recommendedYtFormat);
        YtRecommendedLabel.Text = YtDlpRecommendationPicker.FormatRecommendedTitle(selected);
        YtRecommendedDetail.Text = $"{selected.MergeDisplay} · {selected.CodecSummary}";
        YtDownloadButton.Content = YtDlpRecommendationPicker.FormatDownloadButtonLabel(selected, isRec);
    }

    private void OnYtDownloadClick(object sender, RoutedEventArgs e)
    {
        if (_isBusy || _currentYtInfo is null || string.IsNullOrWhiteSpace(_currentYtUrl)) return;
        var selected = (YtFormatsList.SelectedItem as YtDlpFormatOption) ?? _recommendedYtFormat;
        if (selected is null)
        {
            ShowToast("warn", "请先选择一档清晰度。", null);
            return;
        }

        if (selected.NeedsFfmpegMerge && _envStatus.FfmpegPath is null)
        {
            ShowToast("warn", "所选画质需要 FFmpeg 混流，请放入 tools\\ffmpeg.exe（或配置 PATH）或改选直出单流。", null);
            return;
        }

        PersistSettings();
        EnqueueYtDlpDownload(_currentYtUrl, _currentYtInfo, selected, forceOverwrite: false);
    }

    private void EnqueueYtDlpDownload(
        string url,
        YtDlpVideoInfo info,
        YtDlpFormatOption selected,
        bool forceOverwrite)
    {
        if (!forceOverwrite)
        {
            var (isDup, existingFile, existingDir) = DownloadDuplicateChecker.CheckYtDlpVideo(
                VideoIdentity.Source(url),
                selected.FormatSelector,
                _historyEntries,
                File.Exists);

            if (isDup && existingFile is not null)
            {
                ShowToast(
                    "warn",
                    $"该画质已下载过：{Path.GetFileName(existingFile)}",
                    existingDir,
                    "仍重新下载",
                    () => EnqueueYtDlpDownload(url, info, selected, forceOverwrite: true));
                return;
            }
        }

        var request = new PendingDownload(
            string.IsNullOrWhiteSpace(info.Title) ? info.Id : info.Title, selected.DisplayLabel,
            url, info.Id, _saveRootDir, null, [], selected);
        var job = new DownloadQueueJob
        {
            Request = request,
            StatusText = "排队等待下载…",
            ExecuteAsync = report => DownloadVideoAsync(request, report)
        };

        if (!EnqueueDownloadJob(job)) return;
        ShowToast("success", $"已加入下载队列：{job.Title}（{selected.DisplayLabel}）", null);
    }

    private async Task<string?> ExecuteYtDlpDownloadAsync(string url, YtDlpFormatOption selected)
    {
        if (selected.NeedsFfmpegMerge && _envStatus.FfmpegPath is null)
        {
            ShowToast("warn", "所选画质需要 FFmpeg 混流，请放入 tools\\ffmpeg.exe（或配置 PATH）或改选直出单流。", null);
            return null;
        }

        SetBusy(true, $"正在下载：{selected.DisplayLabel}");
        YtDownloadButton.Content = "正在下载…";
        try
        {
            var ytOutDir = Path.Combine(_saveRootDir, "yt-dlp");
            var useProxy = YtProxyEnabledBox.IsChecked == true;
            var file = await _ytDlpService.DownloadFormatAsync(
                url,
                selected,
                ytOutDir,
                useProxy,
                YtProxyAddressBox.Text,
                _envStatus.YtDlpPath,
                _envStatus.FfmpegPath,
                line => Dispatcher.Invoke(() => YtProgressText.Text = line));

            YtProgressText.Text = $"已保存：{file}";
            var outFolder = Path.GetDirectoryName(file) ?? ytOutDir;
            ShowToast("success", $"已下载 {Path.GetFileName(file)}", outFolder);
            return file;
        }
        catch (Exception ex)
        {
            _logger.Error("PROXY/YTDLP", ex.Message);
            YtProgressText.Text = DownloadFeedback.Describe(ex);
            ShowFailure(ex);
            return null;
        }
        finally
        {
            var isRec = ReferenceEquals(selected, _recommendedYtFormat);
            YtDownloadButton.Content = YtDlpRecommendationPicker.FormatDownloadButtonLabel(selected, isRec);
            SetBusy(false);
        }
    }

    private void OnDouyinSaveSelectedClick(object sender, RoutedEventArgs e)
    {
        if (_isBusy || _currentDouyinResult is null) return;
        var selected = _douyinPages.Where(p => p.IsSelected).Select(SelectedAssets)
            .Where(p => p.HasImage || p.HasMotion).ToList();
        if (selected.Count == 0)
        {
            ShowToast("warn", "请先勾选至少一页再保存。", null);
            return;
        }

        EnqueueDouyinSave(selected, forceOverwrite: false);
    }

    private void EnqueueDouyinSave(IReadOnlyList<DouyinPageItem> selected, bool forceOverwrite)
    {
        if (_currentDouyinResult is null || selected.Count == 0)
        {
            return;
        }

        var result = _currentDouyinResult;
        var platformKey = GalleryPlatformMeta.GetKey(result.Platform);
        var platformName = GalleryPlatformMeta.GetDisplayName(result.Platform);
        var sourceUrl = _currentDouyinInputUrl;
        var saveRoot = _saveRootDir;
        var pagesToSave = new List<DouyinPageItem>();
        string? existingDir = null;
        int skipped = 0;
        foreach (var page in selected)
        {
            var key = DownloadHistoryEntry.BuildMediaItemKey(platformKey, result.WorkId, page.PageIndex);
            string Filter(string url, bool motion)
            {
                if (forceOverwrite || string.IsNullOrWhiteSpace(url) ||
                    !DownloadDuplicateChecker.HasAsset(_historyEntries, key, page.PageIndex, motion, File.Exists, out var folder))
                    return url;
                existingDir ??= folder;
                skipped++;
                return "";
            }
            var fresh = new DouyinPageItem(page.PageIndex, Filter(page.ImageUrl, false), Filter(page.MotionUrl, true));
            if (fresh.HasImage || fresh.HasMotion) pagesToSave.Add(fresh);
        }
        void Redownload()
        {
            if (ReferenceEquals(result, _currentDouyinResult)) EnqueueDouyinSave(selected, true);
            else ShowToast("warn", "作品已切换，请重新选择要保存的文件。", null);
        }
        if (pagesToSave.Count == 0)
        {
            ShowToast("warn", "所选文件已保存过", existingDir, "仍重新保存", Redownload);
            return;
        }
        var counts = DouyinSelectionSummary.Compute(pagesToSave.Select(p => (true, p.HasImage, p.HasMotion)));
        var postTitle = string.IsNullOrWhiteSpace(result.Title) ? $"作品 {result.WorkId}" : result.Title;
        var summaryText = DouyinSelectionSummary.FormatSelectedBreakdown(counts);

        var request = new PendingDownload(postTitle, summaryText, sourceUrl, result.WorkId, saveRoot,
            result.Platform, pagesToSave.Select(p => new PageChoice(p.PageIndex, p.HasImage, p.HasMotion)).ToArray(), null);
        var job = new DownloadQueueJob
        {
            Request = request,
            StatusText = $"排队保存 {pagesToSave.Count} 页…",
            ExecuteAsync = report => SaveGalleryAsync(request, result, pagesToSave, report)
        };

        if (!EnqueueDownloadJob(job)) return;

        if (skipped > 0)
        {
            ShowToast("warn", $"跳过 {skipped} 个已有文件，已加入 {counts.TotalSelectedFileCount} 个文件",
                existingDir, "全部重下", Redownload);
        }
        else
        {
            ShowToast("success", $"已加入下载队列：{postTitle}（{counts.TotalSelectedFileCount} 个文件）", null);
        }
    }

    private async Task<DownloadHistoryEntry> DownloadVideoAsync(PendingDownload request, Action<string> reportStatus)
    {
        var selected = request.Format!;
        var url = request.Url;
        var ytOutDir = Path.Combine(request.SaveRoot, "yt-dlp");
        var useProxy = YtProxyEnabledBox.IsChecked == true;
        var proxyAddr = YtProxyAddressBox.Text.Trim();
        var ytDlpPath = _envStatus.YtDlpPath;
        var ffmpegPath = _envStatus.FfmpegPath;
        reportStatus($"正在下载：{selected.DisplayLabel}");
        var file = await _ytDlpService.DownloadFormatAsync(
            url,
            selected,
            ytOutDir,
            useProxy,
            proxyAddr,
            ytDlpPath,
            ffmpegPath,
            line => Dispatcher.BeginInvoke(() =>
            {
                reportStatus(line);
                if (_currentYtUrl == url)
                {
                    YtProgressText.Text = line;
                }
            }), QueueToken, request.Id);

        var outFolder = Path.GetDirectoryName(file) ?? ytOutDir;
        if (_currentYtUrl == url)
        {
            YtProgressText.Text = $"已保存：{file}";
        }

        var itemKey = DownloadHistoryEntry.BuildYtDlpItemKey(request.SourceKey, selected.FormatSelector);
        return new DownloadHistoryEntry
        {
            Key = itemKey,
            Platform = "视频",
            Title = request.Title,
            SourceUrl = url,
            Summary = selected.DisplayLabel,
            OutputDirectory = outFolder,
            OutputFiles = new List<string> { file },
            ItemKeys = new List<string> { itemKey },
            CompletedAtUtc = DateTimeOffset.UtcNow
        };
    }

    private async Task<DownloadHistoryEntry> SaveGalleryAsync(PendingDownload request, DouyinParseResult result,
        IReadOnlyList<DouyinPageItem> pagesToSave, Action<string> reportStatus)
    {
        var platformKey = GalleryPlatformMeta.GetKey(result.Platform);
        var report = await _douyinService.SavePagesAsync(
            result,
            pagesToSave,
            request.SaveRoot,
            QueueToken,
            (idx, total, _) => Dispatcher.BeginInvoke(() => reportStatus($"正在保存第 {idx}/{total} 页…")),
            YtProxyAddressBox.Text.Trim(), request, _pendingStore.Save);

        if (ReferenceEquals(result, _currentDouyinResult))
        {
            var saved = pagesToSave.ToDictionary(page => page.PageIndex);
            foreach (var page in _douyinPages)
                if (saved.TryGetValue(page.PageIndex, out var copy)) page.SaveStatus = copy.SaveStatus;
        }
        var savedSummary = request.Summary;
        var files = new List<string>(report.SavedImageFiles.Count + report.SavedVideoFiles.Count);
        files.AddRange(report.SavedImageFiles);
        files.AddRange(report.SavedVideoFiles);

        return new DownloadHistoryEntry
        {
            Key = $"{platformKey}:{result.WorkId}",
            Platform = request.Platform,
            Title = request.Title,
            SourceUrl = request.Url,
            Summary = savedSummary,
            OutputDirectory = report.OutputDirectory,
            OutputFiles = files,
            ItemKeys = pagesToSave.Select(p => DownloadHistoryEntry.BuildMediaItemKey(platformKey, result.WorkId, p.PageIndex)).ToList(),
            CompletedAtUtc = DateTimeOffset.UtcNow
        };
    }

    private async Task<DownloadHistoryEntry> ResumeDownloadAsync(PendingDownload request, Action<string> report)
    {
        if (request.Format != null) return await DownloadVideoAsync(request, report);

        report("正在刷新作品链接…");
        var detected = PlatformLinkDetector.TryDetect(request.Url);
        if (detected == null || detected.Platform != request.Gallery) throw new InvalidDataException("请重新解析原链接。");
        var proxy = GalleryPlatformMeta.UsesConfiguredProxy(detected.Platform) && YtProxyEnabledBox.IsChecked == true;
        var result = detected.Platform == GalleryPlatform.Douyin
            ? await _douyinService.ParseAsync(HiddenWebView, request.Url, QueueToken)
            : await _multiPlatformService.ParseAsync(detected, proxy, YtProxyAddressBox.Text.Trim(), QueueToken);
        if (result.WorkId != request.WorkId || result.Platform != request.Gallery)
            throw new InvalidDataException("作品已变更，请重新解析。");

        var pages = new List<DouyinPageItem>();
        foreach (var choice in request.Pages)
        {
            var page = result.Pages.FirstOrDefault(p => p.PageIndex == choice.Index);
            if (page == null || (choice.Image && !page.HasImage) || (choice.Motion && !page.HasMotion))
                throw new InvalidDataException("作品页已变更，请重新解析。");
            pages.Add(new DouyinPageItem(page.PageIndex, choice.Image ? page.ImageUrl : "", choice.Motion ? page.MotionUrl : ""));
        }
        return await SaveGalleryAsync(request, result, pages, report);
    }

    private void OnWindowClosing(object? sender, CancelEventArgs e)
    {
        if (!_isProcessingQueue) return;
        e.Cancel = true;
        if (_exitAfterStop) return;
        var answer = MessageBox.Show(this,
            "有任务还没完成。选择“是”暂停并退出，下次可在记录里继续。选择“否”最小化并继续下载。",
            "小庞下载器", MessageBoxButton.YesNoCancel, MessageBoxImage.Question);
        if (!_isProcessingQueue)
        {
            e.Cancel = answer != MessageBoxResult.Yes;
            return;
        }
        if (answer == MessageBoxResult.No) WindowState = WindowState.Minimized;
        if (answer != MessageBoxResult.Yes) return;
        _exitAfterStop = true;
        IsEnabled = false;
        _activeDownload?.Cancel();
    }

    private bool EnqueueDownloadJob(DownloadQueueJob job)
    {
        if (_queueJobs.Any(other => other != job &&
            other.State is DownloadTaskState.Running or DownloadTaskState.Queued &&
            other.Request.Gallery == job.Request.Gallery && other.Request.SourceKey == job.Request.SourceKey &&
            other.Request.SaveRoot == job.Request.SaveRoot &&
            other.Request.Format?.FormatSelector == job.Request.Format?.FormatSelector &&
            other.Request.Pages.SequenceEqual(job.Request.Pages)))
        {
            ShowToast("warn", "这个任务已在队列中。", null);
            return false;
        }
        try { _pendingStore.Save(job.Request); }
        catch (Exception error)
        {
            _logger.Warn("QUEUE", error.Message);
            ShowToast("error", "无法保存任务，请检查用户数据目录的写入权限。", null);
            return false;
        }
        job.StatusText = "正在排队…";
        job.State = DownloadTaskState.Queued;
        if (!_queueJobs.Contains(job))
        {
            _queueJobs.Insert(0, job);
        }

        _pendingQueue.Enqueue(job);
        RefreshQueueAndHistoryChrome();
        if (!_isProcessingQueue)
        {
            _ = ProcessDownloadQueueAsync();
        }
        return true;
    }

    private async Task ProcessDownloadQueueAsync()
    {
        if (_isProcessingQueue)
        {
            return;
        }

        _isProcessingQueue = true;
        RefreshQueueAndHistoryChrome();
        try
        {
            while (!_exitAfterStop && _pendingQueue.Count > 0)
            {
                var job = _pendingQueue.Dequeue();
                if (job.State != DownloadTaskState.Queued || !_queueJobs.Contains(job)) continue;
                using var active = new CancellationTokenSource();
                _activeDownload = active;
                job.State = DownloadTaskState.Running;
                job.ErrorMessage = string.Empty;
                RefreshQueueAndHistoryChrome();

                try
                {
                    Func<Action<string>, Task<DownloadHistoryEntry>> execute = job.HasStarted
                        ? report => ResumeDownloadAsync(job.Request, report)
                        : job.ExecuteAsync;
                    job.HasStarted = true;
                    var entry = await execute(status =>
                    {
                        if (job.State != DownloadTaskState.Running) return;
                        if (Dispatcher.CheckAccess())
                        {
                            job.StatusText = status;
                        }
                        else
                        {
                            Dispatcher.BeginInvoke(() => job.StatusText = status);
                        }
                    });

                    job.State = DownloadTaskState.Succeeded;
                    job.OutputDirectory = entry.OutputDirectory;
                    job.StatusText = $"已完成 · {entry.Summary}";

                    RecordHistoryEntry(entry);
                    try { _pendingStore.Forget(job.Request); }
                    catch (Exception error) { _logger.Warn("QUEUE", error.Message); }
                    ShowToast("success", $"已完成：{entry.Title}（{entry.Summary}）", entry.OutputDirectory);
                }
                catch (OperationCanceledException) when (active.IsCancellationRequested)
                {
                    job.State = DownloadTaskState.Suspended;
                    job.StatusText = "已暂停 · " + job.Summary;
                }
                catch (Exception ex)
                {
                    job.State = DownloadTaskState.Failed;
                    job.ErrorMessage = XiaoPang.Core.Logging.LogSanitizer.SanitizeLine(ex.Message);
                    job.StatusText = DownloadFeedback.Describe(ex);
                    _logger.Error("QUEUE", $"任务「{job.Title}」失败：{ex.Message}");
                    ShowFailure(ex);
                }
                finally
                {
                    _activeDownload = null;
                    RefreshQueueAndHistoryChrome();
                }
            }
        }
        finally
        {
            _isProcessingQueue = false;
            RefreshQueueAndHistoryChrome();
            if (_exitAfterStop) _ = Dispatcher.BeginInvoke(Close);
        }
    }

    private void RecordHistoryEntry(DownloadHistoryEntry entry)
    {
        var list = _historyEntries.ToList();
        DownloadHistoryStore.Upsert(list, entry);
        _historyEntries.Clear();
        foreach (var item in list)
        {
            _historyEntries.Add(item);
        }

        try
        {
            DownloadHistoryStore.Save(_historyPath, list);
        }
        catch (Exception ex)
        {
            _logger.Warn("HISTORY", $"保存历史失败：{ex.Message}");
        }

        RefreshQueueAndHistoryChrome();
    }

    private void RefreshQueueAndHistoryChrome()
    {
        int activeCount = _queueJobs.Count(j => j.State is DownloadTaskState.Queued or DownloadTaskState.Running);
        int failedCount = _queueJobs.Count(j => j.State == DownloadTaskState.Failed);
        int finishedCount = _queueJobs.Count(j => j.State == DownloadTaskState.Succeeded);

        QueueHistoryButtonText.Text = DownloadQueueLogic.FormatTopPillLabel(activeCount, _historyEntries.Count, failedCount);
        var waiting = _queueJobs.Count(j => j.State == DownloadTaskState.Suspended);
        if (waiting > 0 && activeCount == 0) QueueHistoryButtonText.Text = $"↓ 待恢复 {waiting}";
        ActiveQueueSection.Visibility = _queueJobs.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        ClearFinishedQueueButton.Visibility = finishedCount > 0 ? Visibility.Visible : Visibility.Collapsed;
        HistoryEmptyText.Visibility = _historyEntries.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        ClearHistoryButton.IsEnabled = _historyEntries.Count > 0;
    }

    private async Task<DouyinSaveReport?> SaveDouyinPagesInternalAsync(IReadOnlyList<DouyinPageItem> pages)
    {
        if (_isBusy || _currentDouyinResult is null || pages.Count == 0) return null;

        SetBusy(true, $"正在保存 {pages.Count} 页…");
        try
        {
            var report = await _douyinService.SavePagesAsync(
                _currentDouyinResult,
                pages,
                _saveRootDir,
                CancellationToken.None,
                (idx, total, _) => Dispatcher.Invoke(() =>
                {
                    SaveSelectedButton.Content = $"正在保存 {idx}/{total}…";
                }));

            var videoPart = report.SavedVideoFiles.Count > 0 ? $" + {report.SavedVideoFiles.Count} 个动图 MP4" : string.Empty;
            ShowToast("success", $"已保存 {report.SavedImageFiles.Count} 张原图{videoPart}", report.OutputDirectory);
            return report;
        }
        catch (Exception ex)
        {
            _logger.Error("DIRECT/SAVE", $"保存失败：{ex.Message}");
            ShowFailure(ex);
            return null;
        }
        finally
        {
            SetBusy(false);
            UpdateSelectionAndSaveButtons();
        }
    }

    private void OnDouyinPagesCollectionChanged(object? sender, NotifyCollectionChangedEventArgs e)
    {
        if (e.OldItems is not null)
        {
            foreach (DouyinPageItem item in e.OldItems)
            {
                item.PropertyChanged -= OnDouyinPageItemPropertyChanged;
            }
        }

        if (e.NewItems is not null)
        {
            foreach (DouyinPageItem item in e.NewItems)
            {
                item.PropertyChanged += OnDouyinPageItemPropertyChanged;
            }
        }

        UpdateSelectionAndSaveButtons();
    }

    private void OnDouyinPageItemPropertyChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName == nameof(DouyinPageItem.IsSelected))
        {
            UpdateSelectionAndSaveButtons();
        }
        else if (sender is DouyinPageItem page && DouyinPagesList.SelectedItem == page &&
                 (e.PropertyName == nameof(DouyinPageItem.PreviewBitmap) || e.PropertyName == nameof(DouyinPageItem.LocalMotionFile)))
        {
            RefreshSelectedPreviewHeaderAndStage(page);
        }
    }

    private void UpdateSelectionAndSaveButtons()
    {
        var counts = DouyinSelectionSummary.Compute(_douyinPages.Select(p =>
            (p.IsSelected, p.HasImage && SaveMotions.IsChecked != true, p.HasMotion && SaveImages.IsChecked != true)));
        SelectionCountText.Text = $"已勾选 {_douyinPages.Count(p => p.IsSelected)} / {_douyinPages.Count} 页";
        AssetChoices.Visibility = _douyinPages.Any(p => p.HasMotion) && _douyinPages.Any(p => p.HasImage)
            ? Visibility.Visible : Visibility.Collapsed;

        SaveSelectedButton.Content = DouyinSelectionSummary.FormatSaveSelectedLabel(counts);
        SaveSelectedButton.IsEnabled = !_isBusy && counts.TotalSelectedFileCount > 0;
        SaveBreakdownText.Text = counts.TotalSelectedFileCount == 0 && _douyinPages.Any(p => p.IsSelected)
            ? "所选页没有这类文件，请换一页或切换保存类型"
            : DouyinSelectionSummary.FormatSelectedBreakdown(counts);

        UpdatePageNavButtons();
    }

    private void UpdatePageNavButtons()
    {
        int total = _douyinPages.Count;
        int idx = DouyinPagesList.SelectedIndex;
        if (total == 0 || idx < 0)
        {
            PageCounterText.Text = "- / -";
            PrevPageButton.IsEnabled = false;
            NextPageButton.IsEnabled = false;
            return;
        }

        PageCounterText.Text = $"{idx + 1} / {total}";
        PrevPageButton.IsEnabled = idx > 0;
        NextPageButton.IsEnabled = idx < total - 1;
    }

    private void OnDouyinPageSelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (DouyinPagesList.SelectedItem is not DouyinPageItem page)
        {
            ClearPreviewPane();
            UpdatePageNavButtons();
            return;
        }

        RefreshSelectedPreviewHeaderAndStage(page);
        BindMotionPlayer(page);
        UpdatePageNavButtons();

        if (_currentDouyinResult is { } res && _previewCts is { IsCancellationRequested: false })
        {
            int idx = DouyinPagesList.SelectedIndex;
            _ = LoadStagePreviewForSelectionAsync(res, page, idx, _previewCts.Token);
            if (page.HasMotion && !page.HasLocalMotion)
            {
                _ = EnsureAndBindMotionAsync(res, page, _previewCts.Token);
            }
        }
    }

    private void RefreshSelectedPreviewHeaderAndStage(DouyinPageItem page)
    {
        PreviewHeaderText.Text = $"第 {page.PageIndex} 页";
        PreviewKindBadgeText.Text = page.MediaKindLabel;
        var resText = page.ResolutionLabel.Split('·')[0].Trim();
        PreviewResolutionText.Text = resText.Contains('×', StringComparison.Ordinal) ? resText : string.Empty;
        ImageStageBadge.Text = page.HasImage ? $"静图 {page.ImageFormatLabel}" : "视频封面";
        LargeImagePreview.Source = page.PreviewBitmap ?? page.ThumbnailBitmap;
        ApplyPreviewLayout(page);
    }

    private void ApplyPreviewLayout(DouyinPageItem? page)
    {
        bool hasMotion = page?.HasMotion == true;
        PreviewModeBar.Visibility = hasMotion ? Visibility.Visible : Visibility.Collapsed;

        var layout = PreviewLayoutResolver.Resolve(hasMotion, _requestedViewMode);
        if (layout.ShowImage && layout.ShowMotion)
        {
            ImagePreviewCol.Width = new GridLength(1, GridUnitType.Star);
            PreviewSplitterCol.Width = new GridLength(12);
            MotionPreviewCol.Width = new GridLength(1, GridUnitType.Star);
            ImagePlayerCard.Visibility = Visibility.Visible;
            MotionPlayerCard.Visibility = Visibility.Visible;
        }
        else if (layout.ShowMotion)
        {
            ImagePreviewCol.Width = new GridLength(0);
            PreviewSplitterCol.Width = new GridLength(0);
            MotionPreviewCol.Width = new GridLength(1, GridUnitType.Star);
            ImagePlayerCard.Visibility = Visibility.Collapsed;
            MotionPlayerCard.Visibility = Visibility.Visible;
        }
        else
        {
            ImagePreviewCol.Width = new GridLength(1, GridUnitType.Star);
            PreviewSplitterCol.Width = new GridLength(0);
            MotionPreviewCol.Width = new GridLength(0);
            ImagePlayerCard.Visibility = Visibility.Visible;
            MotionPlayerCard.Visibility = Visibility.Collapsed;
        }

        var activeStyle = (Style)FindResource("ActiveSegChipButton");
        var normalStyle = (Style)FindResource("SegChipButton");
        ViewSideBySideButton.Style = layout.EffectiveMode == PreviewViewMode.SideBySide ? activeStyle : normalStyle;
        ViewMotionOnlyButton.Style = layout.EffectiveMode == PreviewViewMode.MotionOnly ? activeStyle : normalStyle;
        ViewImageOnlyButton.Style = layout.EffectiveMode == PreviewViewMode.ImageOnly ? activeStyle : normalStyle;
    }

    private void OnViewSideBySideClick(object sender, RoutedEventArgs e)
    {
        _requestedViewMode = PreviewViewMode.SideBySide;
        ApplyPreviewLayout(DouyinPagesList.SelectedItem as DouyinPageItem);
        PersistSettings();
    }

    private void OnViewMotionOnlyClick(object sender, RoutedEventArgs e)
    {
        _requestedViewMode = PreviewViewMode.MotionOnly;
        ApplyPreviewLayout(DouyinPagesList.SelectedItem as DouyinPageItem);
        PersistSettings();
    }

    private void OnViewImageOnlyClick(object sender, RoutedEventArgs e)
    {
        _requestedViewMode = PreviewViewMode.ImageOnly;
        ApplyPreviewLayout(DouyinPagesList.SelectedItem as DouyinPageItem);
        PersistSettings();
    }

    private void OnPrevPageClick(object sender, RoutedEventArgs e)
    {
        if (DouyinPagesList.SelectedIndex > 0)
        {
            DouyinPagesList.SelectedIndex--;
            DouyinPagesList.ScrollIntoView(DouyinPagesList.SelectedItem);
        }
    }

    private void OnNextPageClick(object sender, RoutedEventArgs e)
    {
        if (DouyinPagesList.SelectedIndex >= 0 && DouyinPagesList.SelectedIndex < _douyinPages.Count - 1)
        {
            DouyinPagesList.SelectedIndex++;
            DouyinPagesList.ScrollIntoView(DouyinPagesList.SelectedItem);
        }
    }

    private void BindMotionPlayer(DouyinPageItem page)
    {
        _motionTimer.Stop();
        _isMotionPlaying = false;
        _isSeekingMotion = false;
        _motionDuration = null;
        _motionLoopCount = 0;

        MotionMediaPlayer.Stop();
        MotionMediaPlayer.Source = null;
        MotionSeekSlider.Value = 0;
        MotionSeekSlider.Maximum = 10;

        if (page.HasMotion && page.HasLocalMotion)
        {
            MotionPlaceholderText.Visibility = Visibility.Collapsed;
            MotionControlBar.Visibility = Visibility.Visible;
            MotionMediaPlayer.Source = new Uri(page.LocalMotionFile!, UriKind.Absolute);
            MotionMediaPlayer.IsMuted = MotionMuteBox.IsChecked == true;
            MotionMediaPlayer.Position = TimeSpan.Zero;
            MotionMediaPlayer.Play();
            _isMotionPlaying = true;
            _motionTimer.Start();
            UpdateMotionTimeDisplay();
        }
        else if (page.HasMotion)
        {
            MotionPlaceholderText.Text = $"正在加载第 {page.PageIndex} 页动图…";
            MotionPlaceholderText.Visibility = Visibility.Visible;
            MotionControlBar.Visibility = Visibility.Collapsed;
        }
        else
        {
            MotionPlaceholderText.Visibility = Visibility.Collapsed;
            MotionControlBar.Visibility = Visibility.Collapsed;
        }
    }

    private void ClearPreviewPane()
    {
        _motionTimer.Stop();
        _isMotionPlaying = false;
        _isSeekingMotion = false;
        _motionDuration = null;
        _motionLoopCount = 0;

        PreviewHeaderText.Text = "第 1 页";
        PreviewResolutionText.Text = string.Empty;
        LargeImagePreview.Source = null;
        MotionMediaPlayer.Stop();
        MotionMediaPlayer.Source = null;
        MotionSeekSlider.Value = 0;
        MotionTimeText.Text = "00:00.0 / --:-- · 已暂停";
        MotionControlBar.Visibility = Visibility.Collapsed;
        ApplyPreviewLayout(null);
    }

    private void UpdateMotionTimeDisplay()
    {
        var dur = MotionMediaPlayer.NaturalDuration.HasTimeSpan
            ? MotionMediaPlayer.NaturalDuration.TimeSpan
            : _motionDuration;
        var pos = MotionMediaPlayer.Position;
        MotionTimeText.Text = MotionPlaybackFormatter.FormatStatus(pos, dur, _isMotionPlaying);

        if (!_isSeekingMotion && dur is { } d && d.TotalSeconds > 0)
        {
            MotionSeekSlider.Maximum = d.TotalSeconds;
            MotionSeekSlider.Value = Math.Clamp(pos.TotalSeconds, 0, d.TotalSeconds);
        }
    }

    private void OnMotionMediaOpened(object sender, RoutedEventArgs e)
    {
        if (MotionMediaPlayer.NaturalDuration.HasTimeSpan)
        {
            _motionDuration = MotionMediaPlayer.NaturalDuration.TimeSpan;
            if (_motionDuration.Value.TotalSeconds > 0)
            {
                MotionSeekSlider.Maximum = _motionDuration.Value.TotalSeconds;
            }
        }
        UpdateMotionTimeDisplay();
    }

    private void OnMotionPlayClick(object sender, RoutedEventArgs e)
    {
        MotionMediaPlayer.Play();
        _isMotionPlaying = true;
        _motionTimer.Start();
        UpdateMotionTimeDisplay();
    }

    private void OnMotionPauseClick(object sender, RoutedEventArgs e)
    {
        MotionMediaPlayer.Pause();
        _isMotionPlaying = false;
        _motionTimer.Stop();
        UpdateMotionTimeDisplay();
    }

    private void OnMotionReplayClick(object sender, RoutedEventArgs e)
    {
        _motionLoopCount = 0;
        MotionMediaPlayer.Stop();
        MotionMediaPlayer.Position = TimeSpan.Zero;
        MotionMediaPlayer.Play();
        _isMotionPlaying = true;
        _motionTimer.Start();
        UpdateMotionTimeDisplay();
    }

    private void OnMotionSliderDragStarted(object sender, MouseButtonEventArgs e) => _isSeekingMotion = true;

    private void OnMotionSliderDragCompleted(object sender, MouseButtonEventArgs e)
    {
        _isSeekingMotion = false;
        MotionMediaPlayer.Position = TimeSpan.FromSeconds(Math.Max(0, MotionSeekSlider.Value));
        UpdateMotionTimeDisplay();
    }

    private void OnMotionMuteChanged(object sender, RoutedEventArgs e)
    {
        MotionMediaPlayer.IsMuted = MotionMuteBox.IsChecked == true;
        if (!_isInitializing)
        {
            PersistSettings();
        }
    }

    private void OnMotionMediaEnded(object sender, RoutedEventArgs e)
    {
        // WPF MediaElement 在 Ended 后必须先 Stop() 解除状态，再 Seek(Zero)+Play() 才能稳定自动循环
        MotionMediaPlayer.Stop();
        MotionMediaPlayer.Position = TimeSpan.Zero;
        MotionMediaPlayer.Play();
        _isMotionPlaying = true;
        _motionTimer.Start();
        _motionLoopCount++;
        UpdateMotionTimeDisplay();
        _logger.Info("DIRECT/PREVIEW", $"动图自动循环续播 第 {_motionLoopCount} 轮");
    }

    private void OnMotionMediaFailed(object? sender, ExceptionRoutedEventArgs e)
    {
        _motionTimer.Stop();
        _isMotionPlaying = false;
        UpdateMotionTimeDisplay();
        _logger.Warn("DIRECT/PREVIEW", $"MediaElement 播放失败：{e.ErrorException?.Message ?? "unknown"}");
    }

    private void OnWindowClosed(object? sender, EventArgs e)
    {
        CancelGalleryPreviewTasks();
        _motionTimer.Stop();
        MotionMediaPlayer.Stop();
        SaveSettingsFromCurrentUi(includeWindowBounds: true);
    }

    private async void OnWindowPreviewKeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Escape)
        {
            if (QueueOverlay.Visibility == Visibility.Visible)
            {
                QueueOverlay.Visibility = Visibility.Collapsed;
                e.Handled = true;
                return;
            }

            if (SettingsOverlay.Visibility == Visibility.Visible)
            {
                OnCloseSettingsClick(sender, e);
                e.Handled = true;
                return;
            }
        }

        if (e.Key == Key.Enter)
        {
            if (LinkInputBox.IsKeyboardFocusWithin && !_isBusy)
            {
                e.Handled = true;
                await StartParseInputAsync(LinkInputBox.Text.Trim());
                return;
            }

            if (ResultLinkBox.IsKeyboardFocusWithin && !_isBusy)
            {
                e.Handled = true;
                OnReParseClick(sender, new RoutedEventArgs());
                return;
            }
        }

        if (Keyboard.FocusedElement is TextBox || _pageState != AppPageState.DouyinResult || _douyinPages.Count == 0)
        {
            return;
        }

        switch (e.Key)
        {
            case Key.Left:
            case Key.Up:
                OnPrevPageClick(sender, new RoutedEventArgs());
                e.Handled = true;
                break;

            case Key.Right:
            case Key.Down:
                OnNextPageClick(sender, new RoutedEventArgs());
                e.Handled = true;
                break;

            case Key.X:
                if (DouyinPagesList.SelectedItem is DouyinPageItem cur)
                {
                    cur.IsSelected = !cur.IsSelected;
                    e.Handled = true;
                }
                break;

            case Key.Space:
                if (Keyboard.FocusedElement is not Button && Keyboard.FocusedElement is not CheckBox &&
                    DouyinPagesList.SelectedItem is DouyinPageItem { HasLocalMotion: true })
                {
                    if (_isMotionPlaying)
                    {
                        OnMotionPauseClick(sender, new RoutedEventArgs());
                    }
                    else
                    {
                        OnMotionPlayClick(sender, new RoutedEventArgs());
                    }
                    e.Handled = true;
                }
                break;
        }
    }

    private void PersistSettings(bool markProxyCustomized = false)
    {
        if (markProxyCustomized)
        {
            _settings.YtDlpProxyCustomized = true;
        }
        SaveSettingsFromCurrentUi(includeWindowBounds: false);
    }

    private void SaveSettingsFromCurrentUi(bool includeWindowBounds)
    {
        if (_isInitializing)
        {
            return;
        }

        _settings.SaveRootDir = _saveRootDir;
        _settings.YtDlpProxyEnabled = YtProxyEnabledBox.IsChecked == true;
        _settings.YtDlpProxyAddress = YtProxyAddressBox.Text.Trim();
        _settings.MotionMuted = MotionMuteBox.IsChecked == true;
        _settings.PreferredMotionViewMode = _requestedViewMode.ToString();

        if (includeWindowBounds)
        {
            _settings.WindowMaximized = WindowState == WindowState.Maximized;
            var w = WindowState == WindowState.Normal ? ActualWidth : RestoreBounds.Width;
            var h = WindowState == WindowState.Normal ? ActualHeight : RestoreBounds.Height;
            if (double.IsFinite(w) && double.IsFinite(h) && w >= MinWidth && h >= MinHeight)
            {
                _settings.WindowWidth = Math.Round(w);
                _settings.WindowHeight = Math.Round(h);
            }
        }

        try
        {
            AppSettingsStore.Save(_settingsPath, _settings);
        }
        catch (Exception ex)
        {
            _logger.Warn("SETTINGS", $"保存设置失败：{ex.Message}");
        }
    }

    private void OnOpenSettingsClick(object sender, RoutedEventArgs e)
    {
        ShortcutStatusText.Text = string.Empty;
        SettingsOverlay.Visibility = Visibility.Visible;
    }

    private void OnCloseSettingsClick(object sender, RoutedEventArgs e)
    {
        var currentProxy = YtProxyAddressBox.Text.Trim();
        var currentEnabled = YtProxyEnabledBox.IsChecked == true;
        var markProxy = _settings.YtDlpProxyCustomized ||
                        !string.Equals(currentProxy, _settings.YtDlpProxyAddress ?? string.Empty, StringComparison.Ordinal) ||
                        currentEnabled != _settings.YtDlpProxyEnabled;
        PersistSettings(markProxyCustomized: markProxy);
        SettingsOverlay.Visibility = Visibility.Collapsed;
    }

    private void OnSettingsBackdropMouseDown(object sender, MouseButtonEventArgs e) =>
        OnCloseSettingsClick(sender, e);

    private void OnSettingsCardMouseDown(object sender, MouseButtonEventArgs e) =>
        e.Handled = true;

    private void OnProxyBoxChanged(object sender, RoutedEventArgs e)
    {
        if (!_isInitializing)
        {
            PersistSettings(markProxyCustomized: true);
        }
    }

    private void OnProxyAddressLostFocus(object sender, RoutedEventArgs e)
    {
        if (!_isInitializing)
        {
            PersistSettings(markProxyCustomized: true);
        }
    }

    private void OnImportLibraryClick(object sender, RoutedEventArgs e)
    {
        if (_isProcessingQueue || _isBusy)
        {
            ShowToast("warn", "请等当前任务完成或暂停后再导入。", null);
            return;
        }
        var dialog = new OpenFolderDialog { Title = "选择旧版小庞下载器目录或其中的 data 文件夹" };
        if (dialog.ShowDialog(this) != true) return;
        var nested = Path.Combine(dialog.FolderName, "data");
        var source = Directory.Exists(nested) ? nested : dialog.FolderName;
        var hasSettings = File.Exists(Path.Combine(source, "settings.json"));
        var answer = MessageBox.Show(this,
            "合并收藏、下载记录（最多 200 条）和未完成任务，保留当前同名记录。" +
            (hasSettings ? "\n是否同时用旧版设置替换当前设置（含代理和保存目录）？" : "\n确认导入？"),
            "导入旧版数据", hasSettings ? MessageBoxButton.YesNoCancel : MessageBoxButton.OKCancel,
            MessageBoxImage.Question, hasSettings ? MessageBoxResult.No : MessageBoxResult.Cancel);
        if (answer == MessageBoxResult.Cancel) return;
        try
        {
            var imported = LocalLibrary.Import(source, _dataRoot, answer == MessageBoxResult.Yes);
            if (imported is not null)
            {
                var wasInitializing = _isInitializing;
                _isInitializing = true;
                try
                {
                    _settings = imported;
                    _saveRootDir = AppSettings.ResolveSaveRootDir(_settings.SaveRootDir, _saveRootDir);
                    MotionMuteBox.IsChecked = _settings.MotionMuted;
                    _requestedViewMode = AppSettings.ParsePreferredViewMode(_settings.PreferredMotionViewMode);
                    RefreshEnvironmentStatus();
                }
                finally
                {
                    _isInitializing = wasInitializing;
                }
            }
            _historyEntries.Clear();
            foreach (var entry in DownloadHistoryStore.Load(_historyPath)) _historyEntries.Add(entry);
            LoadPendingJobs();
            ShowToast("success", "旧版数据已导入", null);
        }
        catch (Exception ex)
        {
            _logger.Warn("IMPORT", ex.Message);
            ShowToast("warn", "导入未完成，请确认目录和 Windows 帐户。", null,
                "查看详情", () => MessageBox.Show(this, ex.Message, "导入旧版数据"));
        }
    }

    private void OnCreateDesktopShortcutClick(object sender, RoutedEventArgs e)
    {
        var (ok, message) = DesktopShortcutHelper.CreateDesktopShortcutForCurrentApp();
        ShortcutStatusText.Text = ok ? "已创建桌面快捷方式（小庞下载器）" : message;
        ShortcutStatusText.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString(ok ? "#15803D" : "#DC2626"));
        if (ok)
        {
            _logger.Info("APP/SHORTCUT", message);
        }
        else
        {
            _logger.Warn("APP/SHORTCUT", message);
        }
    }

    private async void OnTestProxyClick(object sender, RoutedEventArgs e)
    {
        PersistSettings(markProxyCustomized: true);
        if (YtProxyEnabledBox.IsChecked != true)
        {
            YtProxyProbeText.Text = "当前已关闭 yt-dlp 代理（将直连）。";
            return;
        }

        var (ok, cfg, err) = NetworkSplitPolicy.ValidateProxyAddress(YtProxyAddressBox.Text);
        if (!ok || cfg is null)
        {
            YtProxyProbeText.Text = err;
            return;
        }

        var (reachable, probeErr) = await NetworkSplitPolicy.ProbeProxyPortAsync(cfg.Host, cfg.Port, 2000);
        YtProxyProbeText.Text = reachable
            ? $"代理端口可达：{cfg.Host}:{cfg.Port}（{cfg.ProxyUri.Scheme}）"
            : probeErr;

        if (!reachable)
        {
            _logger.Warn("PROXY/PROBE", probeErr);
        }
        else
        {
            _logger.Info("PROXY/PROBE", $"代理端口连通性正常：{cfg.Host}:{cfg.Port}");
        }
    }

    private void OnPickSaveDirClick(object sender, RoutedEventArgs e)
    {
        var dialog = new OpenFolderDialog
        {
            Title = "选择小庞下载器保存目录",
            InitialDirectory = _saveRootDir
        };
        if (dialog.ShowDialog(this) == true && !string.IsNullOrWhiteSpace(dialog.FolderName))
        {
            _saveRootDir = dialog.FolderName;
            Directory.CreateDirectory(_saveRootDir);
            UpdateSaveDirLabels();
            PersistSettings();
        }
    }

    private void OnOpenSaveDirClick(object sender, RoutedEventArgs e)
    {
        Directory.CreateDirectory(_saveRootDir);
        Process.Start(new ProcessStartInfo("explorer.exe", _saveRootDir) { UseShellExecute = true });
    }

    private void OnOpenLastOutputClick(object sender, RoutedEventArgs e)
    {
        var target = !string.IsNullOrWhiteSpace(_lastSavedDir) && Directory.Exists(_lastSavedDir)
            ? _lastSavedDir
            : _saveRootDir;
        Directory.CreateDirectory(target);
        Process.Start(new ProcessStartInfo("explorer.exe", target) { UseShellExecute = true });
    }

    private void OnClearInputClick(object sender, RoutedEventArgs e) => LinkInputBox.Clear();
    private void OnDouyinSelectAllClick(object sender, RoutedEventArgs e) { foreach (var p in _douyinPages) p.IsSelected = true; }
    private void OnDouyinUnselectAllClick(object sender, RoutedEventArgs e) { foreach (var p in _douyinPages) p.IsSelected = false; }
    private void OnSaveKindClick(object sender, RoutedEventArgs e) => UpdateSelectionAndSaveButtons();

    private DouyinPageItem SelectedAssets(DouyinPageItem page) => new(
        page.PageIndex,
        SaveMotions.IsChecked == true ? "" : page.ImageUrl,
        SaveImages.IsChecked == true ? "" : page.MotionUrl);

    private void OnClearLogsClick(object sender, RoutedEventArgs e) => LogTextBox.Clear();

    private void OnOpenLogsClick(object sender, RoutedEventArgs e)
    {
        var dir = Path.GetDirectoryName(_logger.LogFilePath)!;
        Directory.CreateDirectory(dir);
        Process.Start(new ProcessStartInfo("explorer.exe", dir) { UseShellExecute = true });
    }

    private void OnLineLogged(string line)
    {
        Dispatcher.BeginInvoke(() =>
        {
            LogTextBox.AppendText(line + Environment.NewLine);
            LogTextBox.ScrollToEnd();
        });
    }

    private async void OnFavoritesClick(object sender, RoutedEventArgs e)
    {
        if (_isBusy) return;
        var current = _pageState switch
        {
            AppPageState.DouyinResult => FavoriteLink.FromInput(_currentDouyinInputUrl, _currentDouyinResult?.Title),
            AppPageState.VideoResult => FavoriteLink.FromInput(_currentYtUrl, _currentYtInfo?.Title),
            _ => FavoriteLink.FromInput(LinkInputBox.Text)
        };
        string? target;
        try
        {
            var favorites = new FavoritesWindow(current, _dataRoot) { Owner = this };
            if (favorites.ShowDialog() != true) return;
            target = favorites.SelectedTarget;
        }
        catch (Exception error)
        {
            _logger.Warn("FAVORITES", error.GetType().Name);
            ShowToast("error", "无法打开收藏，请使用保存时的 Windows 账户重试。", null);
            return;
        }
        if (target == null || _isBusy) return;
        if (_pageState != AppPageState.Home) OnBackHomeClick(sender, e);
        LinkInputBox.Text = target;
        await StartParseInputAsync(target);
    }

    private void OnOpenQueueOverlayClick(object sender, RoutedEventArgs e)
    {
        RefreshQueueAndHistoryChrome();
        QueueOverlay.Visibility = Visibility.Visible;
    }

    private void OnCloseQueueOverlayClick(object sender, RoutedEventArgs e) =>
        QueueOverlay.Visibility = Visibility.Collapsed;

    private void OnQueueBackdropMouseDown(object sender, MouseButtonEventArgs e) =>
        QueueOverlay.Visibility = Visibility.Collapsed;

    private void OnQueueCardMouseDown(object sender, MouseButtonEventArgs e) =>
        e.Handled = true;

    private void OnPauseOrRemoveClick(object sender, RoutedEventArgs e)
    {
        if (sender is not FrameworkElement { Tag: DownloadQueueJob job }) return;
        if (job.State == DownloadTaskState.Running)
        {
            _activeDownload?.Cancel();
            return;
        }
        if (job.State == DownloadTaskState.Succeeded) return;
        try { _pendingStore.Forget(job.Request); }
        catch (Exception error) { ShowFailure(error); return; }
        _queueJobs.Remove(job);
        RefreshQueueAndHistoryChrome();
    }

    private void OnRetryQueueJobClick(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement { Tag: DownloadQueueJob job } && job.CanRetry)
        {
            EnqueueDownloadJob(job);
        }
    }

    private void OnClearFinishedQueueClick(object sender, RoutedEventArgs e)
    {
        for (int i = _queueJobs.Count - 1; i >= 0; i--)
        {
            if (_queueJobs[i].State == DownloadTaskState.Succeeded)
            {
                _queueJobs.RemoveAt(i);
            }
        }

        RefreshQueueAndHistoryChrome();
    }

    private void OnClearHistoryClick(object sender, RoutedEventArgs e)
    {
        _historyEntries.Clear();
        try
        {
            DownloadHistoryStore.Save(_historyPath, Array.Empty<DownloadHistoryEntry>());
        }
        catch (Exception ex)
        {
            _logger.Warn("HISTORY", $"清空历史失败：{ex.Message}");
        }

        RefreshQueueAndHistoryChrome();
    }

    private void OnOpenEntryDirClick(object sender, RoutedEventArgs e)
    {
        if (sender is not FrameworkElement { Tag: string dir } || string.IsNullOrWhiteSpace(dir))
        {
            return;
        }

        var target = Directory.Exists(dir) ? dir : _saveRootDir;
        Directory.CreateDirectory(target);
        Process.Start(new ProcessStartInfo("explorer.exe", target) { UseShellExecute = true });
    }

    private void OnToastActionClick(object sender, RoutedEventArgs e)
    {
        var act = _pendingToastAction;
        _pendingToastAction = null;
        ToastActionButton.Visibility = Visibility.Collapsed;
        act?.Invoke();
    }

    private void OnDismissToastClick(object sender, RoutedEventArgs e)
    {
        _pendingToastAction = null;
        ToastActionButton.Visibility = Visibility.Collapsed;
        ResultToastBar.Visibility = Visibility.Collapsed;
    }

    private void ShowFailure(Exception error)
    {
        var detail = XiaoPang.Core.Logging.LogSanitizer.SanitizeLine(error.Message);
        ShowToast("error", DownloadFeedback.Describe(error), null, "查看详情",
            () => MessageBox.Show(this, detail, "错误详情", MessageBoxButton.OK, MessageBoxImage.Information));
    }

    private void ShowToast(
        string level,
        string message,
        string? outputDir,
        string? actionLabel = null,
        Action? actionCallback = null)
    {
        BottomStatusText.Text = message;

        _pendingToastAction = actionCallback;
        if (!string.IsNullOrWhiteSpace(actionLabel) && actionCallback is not null)
        {
            ToastActionButton.Content = actionLabel;
            ToastActionButton.Visibility = Visibility.Visible;
        }
        else
        {
            ToastActionButton.Visibility = Visibility.Collapsed;
        }

        if (!string.IsNullOrWhiteSpace(outputDir))
        {
            _lastSavedDir = outputDir;
            OpenLastOutputButton.Visibility = Visibility.Visible;
        }
        else
        {
            OpenLastOutputButton.Visibility = Visibility.Collapsed;
        }

        switch (level)
        {
            case "success":
                ResultToastBar.Background = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#F0FDF4"));
                ResultToastBar.BorderBrush = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#86EFAC"));
                BottomStatusDot.Fill = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#16A34A"));
                BottomStatusText.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#166534"));
                break;

            case "warn":
                ResultToastBar.Background = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#FFFBEB"));
                ResultToastBar.BorderBrush = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#FCD34D"));
                BottomStatusDot.Fill = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#D97706"));
                BottomStatusText.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#92400E"));
                break;

            default:
                ResultToastBar.Background = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#FEF2F2"));
                ResultToastBar.BorderBrush = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#FCA5A5"));
                BottomStatusDot.Fill = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#DC2626"));
                BottomStatusText.Foreground = new SolidColorBrush((Color)ColorConverter.ConvertFromString("#991B1B"));
                break;
        }

        ResultToastBar.Visibility = Visibility.Visible;
    }

    private void ShowParseProgress(string text)
    {
        ParseProgressText.Text = text;
        ParseProgressBanner.Visibility = Visibility.Visible;
    }

    private void HideParseProgress() =>
        ParseProgressBanner.Visibility = Visibility.Collapsed;

    private void SetBusy(bool busy, string? statusTitle = null)
    {
        _isBusy = busy;
        FavoritesButton.IsEnabled = !busy;
        PasteAndParseButton.IsEnabled = !busy;
        ReParseButton.IsEnabled = !busy;
        ClipboardParseButton.IsEnabled = !busy;
        UpdateSelectionAndSaveButtons();
        Title = !string.IsNullOrEmpty(statusTitle)
            ? $"小庞下载器 — {statusTitle}"
            : "小庞下载器";
    }

    /// <summary>
    /// 保留自动化内部自检链路兼容性。
    /// </summary>
    private async Task RunAutomatedEndToEndVerificationAsync(string[] args)
    {
        string GetArg(string name, string fallback = "")
        {
            var idx = Array.FindIndex(args, a => a.Equals(name, StringComparison.OrdinalIgnoreCase));
            return (idx >= 0 && idx + 1 < args.Length) ? args[idx + 1] : fallback;
        }

        var douyinUrl = GetArg("--verify-douyin");
        var ytdlpUrl = GetArg("--verify-ytdlp");
        var proxy = GetArg("--proxy");
        var outDir = GetArg("--out");
        var reportPath = GetArg("--report", Path.Combine(AppContext.BaseDirectory, "e2e-report.json"));

        if (!string.IsNullOrWhiteSpace(outDir))
        {
            _saveRootDir = outDir;
            Directory.CreateDirectory(_saveRootDir);
            UpdateSaveDirLabels();
        }

        if (!string.IsNullOrWhiteSpace(proxy))
        {
            YtProxyEnabledBox.IsChecked = true;
            YtProxyAddressBox.Text = proxy;
        }

        object? douyinReport = null;
        object? ytdlpReport = null;
        string? badProxyHint = null;

        try
        {
            if (!string.IsNullOrWhiteSpace(douyinUrl))
            {
                LinkInputBox.Text = douyinUrl;
                await _douyinService.EnsureWebViewInitializedAsync(HiddenWebView);
                var res = await ExecuteDouyinParseAsync(douyinUrl);
                if (res is not null)
                {
                    for (int i = 0; i < _douyinPages.Count; i++)
                    {
                        DouyinPagesList.SelectedIndex = i;
                        await Task.Delay(350);
                    }

                    var saveRep = await _douyinService.SavePagesAsync(res, res.Pages, _saveRootDir);
                    douyinReport = new
                    {
                        workId = res.WorkId,
                        author = res.Author,
                        title = res.Title,
                        source = res.Source.ToLogName(),
                        ssrStatus = res.SsrStatus,
                        outputDirectory = saveRep.OutputDirectory,
                        savedImageFiles = saveRep.SavedImageFiles.Select(f => new { path = f, bytes = new FileInfo(f).Length }).ToList(),
                        savedVideoFiles = saveRep.SavedVideoFiles.Select(f => new { path = f, bytes = new FileInfo(f).Length }).ToList()
                    };
                }
            }

            if (!string.IsNullOrWhiteSpace(ytdlpUrl))
            {
                LinkInputBox.Text = ytdlpUrl;
                var (_, err) = await NetworkSplitPolicy.ProbeProxyPortAsync("127.0.0.1", 19999, 600);
                badProxyHint = err;

                var info = await ExecuteYtDlpQueryAsync(ytdlpUrl);
                if (info is not null && info.Formats.Count > 0)
                {
                    var chosen = _recommendedYtFormat ?? info.Formats[0];
                    var downloaded = await _ytDlpService.DownloadFormatAsync(
                        ytdlpUrl,
                        chosen,
                        Path.Combine(_saveRootDir, "yt-dlp"),
                        YtProxyEnabledBox.IsChecked == true,
                        YtProxyAddressBox.Text,
                        _envStatus.YtDlpPath,
                        _envStatus.FfmpegPath,
                        line => Dispatcher.Invoke(() => YtProgressText.Text = line));

                    ytdlpReport = new
                    {
                        id = info.Id,
                        title = info.Title,
                        downloadedFile = downloaded,
                        downloadedBytes = new FileInfo(downloaded).Length
                    };
                }
            }
        }
        catch (Exception ex)
        {
            _logger.Error("E2E", $"自检异常：{ex}");
            await File.WriteAllTextAsync(reportPath, JsonSerializer.Serialize(new { error = ex.ToString(), logFile = _logger.LogFilePath }, new JsonSerializerOptions { WriteIndented = true }));
            Application.Current.Shutdown(1);
            return;
        }

        var payload = new
        {
            env = _envStatus,
            badProxyPortHint = badProxyHint,
            douyin = douyinReport,
            ytdlp = ytdlpReport,
            logFile = _logger.LogFilePath
        };
        await File.WriteAllTextAsync(reportPath, JsonSerializer.Serialize(payload, new JsonSerializerOptions { WriteIndented = true }));
        Application.Current.Shutdown(0);
    }
}
