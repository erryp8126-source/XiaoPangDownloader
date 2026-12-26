/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
 * Ported to C# (.NET 8 Windows Desktop Prototype) from YunX DouyinParser.kt & HeadlessWebView.kt (1.9.1.29).
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Net.Http;
using System.Runtime.CompilerServices;
using System.Text.Json;
using System.Windows.Media.Imaging;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.Wpf;
using XiaoPang.Core.Douyin;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.Logging;
using XiaoPang.Core.Network;
using XiaoPang.Core.Platforms;

namespace XiaoPang.Desktop.Services;

public sealed class DouyinPageItem : INotifyPropertyChanged
{
    private bool _isSelected = true;
    private BitmapSource? _thumbnailBitmap;
    private BitmapSource? _previewBitmap;
    private int _originalPixelWidth;
    private int _originalPixelHeight;
    private string? _localMotionFile;
    private string _saveStatus = string.Empty;

    public DouyinPageItem(int pageIndex, string imageUrl, string motionUrl, bool isStandaloneVideo = false)
    {
        PageIndex = pageIndex;
        ImageUrl = imageUrl;
        MotionUrl = motionUrl;
        IsStandaloneVideo = isStandaloneVideo || (string.IsNullOrWhiteSpace(imageUrl) && !string.IsNullOrWhiteSpace(motionUrl));
    }

    public int PageIndex { get; }
    public string ImageUrl { get; }
    public string MotionUrl { get; }
    public bool IsStandaloneVideo { get; }
    public bool HasImage => !string.IsNullOrWhiteSpace(ImageUrl);
    public bool HasMotion => !string.IsNullOrWhiteSpace(MotionUrl) || HasLocalMotion;
    public bool HasLivePhoto => HasImage && HasMotion && !IsStandaloneVideo;
    public string MediaKindLabel => IsStandaloneVideo || (!HasImage && HasMotion) ? "纯视频" : (HasMotion ? "静图 + 动图" : "静图");
    public string HeaderLabel => $"第 {PageIndex} 页 · {MediaKindLabel}";
    public string ImageFormatLabel => HasImage
        ? DouyinLinkUtils.GuessImageExtension(ImageUrl).TrimStart('.').ToUpperInvariant()
        : "MP4";
    public string ResolutionLabel => _originalPixelWidth > 0 && _originalPixelHeight > 0
        ? $"{_originalPixelWidth}×{_originalPixelHeight} · {ImageFormatLabel}"
        : (HasImage ? $"预览加载中… · {ImageFormatLabel}" : "视频流 · MP4");
    public string MotionSizeLabel
    {
        get
        {
            if (!HasMotion) return string.Empty;
            var localPath = LocalMotionFile;
            if (string.IsNullOrWhiteSpace(localPath)) return "动图缓冲中…";
            try
            {
                var fi = new FileInfo(localPath);
                return fi.Exists ? $"动图 {FormatBytes(fi.Length)}" : "动图缓冲中…";
            }
            catch
            {
                return "动图缓冲中…";
            }
        }
    }
    public string SanitizedImageUrl => HasImage ? LogSanitizer.SanitizeUrl(ImageUrl) : SanitizedMotionUrl;
    public string SanitizedMotionUrl => HasMotion ? LogSanitizer.SanitizeUrl(MotionUrl) : string.Empty;

    public bool IsSelected
    {
        get => _isSelected;
        set { if (_isSelected != value) { _isSelected = value; OnPropertyChanged(); } }
    }

    public BitmapSource? ThumbnailBitmap
    {
        get => _thumbnailBitmap ?? _previewBitmap;
        set { _thumbnailBitmap = value; OnPropertyChanged(); }
    }

    public BitmapSource? PreviewBitmap
    {
        get => _previewBitmap;
        set
        {
            _previewBitmap = value;
            if (value is not null && value.PixelWidth > 0 && value.PixelHeight > 0)
            {
                _originalPixelWidth = value.PixelWidth;
                _originalPixelHeight = value.PixelHeight;
                OnPropertyChanged(nameof(ResolutionLabel));
            }
            OnPropertyChanged();
            OnPropertyChanged(nameof(ThumbnailBitmap));
        }
    }

    public void RecordDimensions(int pixelWidth, int pixelHeight)
    {
        if (pixelWidth > 0 && pixelHeight > 0)
        {
            _originalPixelWidth = pixelWidth;
            _originalPixelHeight = pixelHeight;
            OnPropertyChanged(nameof(ResolutionLabel));
        }
    }

    public string? LocalMotionFile
    {
        get => _localMotionFile;
        set
        {
            _localMotionFile = value;
            OnPropertyChanged();
            OnPropertyChanged(nameof(HasLocalMotion));
            OnPropertyChanged(nameof(HasMotion));
            OnPropertyChanged(nameof(MediaKindLabel));
            OnPropertyChanged(nameof(HeaderLabel));
            OnPropertyChanged(nameof(MotionSizeLabel));
        }
    }

    public bool HasLocalMotion => !string.IsNullOrWhiteSpace(LocalMotionFile) && File.Exists(LocalMotionFile);

    public string SaveStatus
    {
        get => _saveStatus;
        set
        {
            _saveStatus = value;
            OnPropertyChanged();
            OnPropertyChanged(nameof(IsSaved));
        }
    }

    public bool IsSaved => !string.IsNullOrWhiteSpace(SaveStatus);

    internal static string FormatBytes(long bytes) => bytes switch
    {
        < 1024 => $"{bytes} B",
        < 1024 * 1024 => $"{bytes / 1024.0:F1} KB",
        _ => $"{bytes / (1024.0 * 1024.0):F2} MB"
    };

    public event PropertyChangedEventHandler? PropertyChanged;
    private void OnPropertyChanged([CallerMemberName] string? name = null) =>
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
}

public sealed record DouyinParseResult(
    string WorkId,
    string OriginalInputUrl,
    string TargetPageUrl,
    string Title,
    string Desc,
    string Author,
    DouyinImageSource Source,
    string SsrStatus,
    bool IsIncomplete,
    string Notice,
    IReadOnlyList<DouyinPageItem> Pages,
    GalleryPlatform Platform = GalleryPlatform.Douyin,
    IReadOnlyDictionary<string, string>? MediaHeaders = null,
    bool UseProxyForMedia = false,
    DouyinBackgroundMusic? Music = null);

public sealed record DouyinSaveReport(
    string OutputDirectory,
    IReadOnlyList<string> SavedImageFiles,
    IReadOnlyList<string> SavedVideoFiles);

/// <summary>
/// 桌面端抖音解析、预览与下载服务（所有请求强制直连，WebView2 启动参数带 --no-proxy-server，HTTP 禁用系统代理）。
/// </summary>
public sealed class DouyinDesktopService
{
    private const long MaxPreviewImageBytes = 32L * 1024 * 1024;

    private readonly AppLogger _logger;
    private readonly SemaphoreSlim _webViewLock = new(1, 1);
    private readonly SemaphoreSlim _envInitLock = new(1, 1);
    private readonly string _userDataFolder;
    private readonly string _previewCacheDir;
    private CoreWebView2Environment? _sharedEnv;
    private bool _webViewInitialized;

    public DouyinDesktopService(AppLogger logger)
    {
        _logger = logger;
        _userDataFolder = Path.Combine(AppContext.BaseDirectory, "data", "webview2-profile");
        _previewCacheDir = Path.Combine(AppContext.BaseDirectory, "data", "preview-cache");
        Directory.CreateDirectory(_userDataFolder);
        Directory.CreateDirectory(_previewCacheDir);
    }

    public string UserDataFolder => _userDataFolder;
    public string PreviewCacheDir => _previewCacheDir;

    public async Task<CoreWebView2Environment> GetOrCreateSharedEnvironmentAsync()
    {
        if (_sharedEnv is not null)
        {
            return _sharedEnv;
        }

        await _envInitLock.WaitAsync();
        try
        {
            if (_sharedEnv is not null)
            {
                return _sharedEnv;
            }

            // 强制禁用代理与后台联网组件 + 独立 userDataFolder + 对齐桌面 Chrome UA，避免直连业务或 Browser 后台流量泄露到系统代理
            var options = new CoreWebView2EnvironmentOptions(
                "--no-proxy-server --proxy-bypass-list=* --disable-background-networking --disable-component-update " +
                "--disable-domain-reliability --disable-sync --no-pings --disable-breakpad " +
                "--disable-client-side-phishing-detection " +
                "--disable-features=msSmartScreenProtection,msEdgeOnRamp,EdgeServices,OptimizationHints,MediaRouter,AutofillServerCommunication " +
                "--autoplay-policy=no-user-gesture-required")
            {
                AllowSingleSignOnUsingOSPrimaryAccount = false
            };
            _sharedEnv = await CoreWebView2Environment.CreateAsync(
                browserExecutableFolder: null,
                userDataFolder: _userDataFolder,
                options: options);
            return _sharedEnv;
        }
        finally
        {
            _envInitLock.Release();
        }
    }

    public async Task EnsureWebViewInitializedAsync(WebView2 webView)
    {
        if (_webViewInitialized)
        {
            return;
        }

        var env = await GetOrCreateSharedEnvironmentAsync();

        await webView.EnsureCoreWebView2Async(env);
        webView.CoreWebView2.Settings.UserAgent = DouyinScripts.UaChrome;
        webView.CoreWebView2.Settings.AreDevToolsEnabled = true;
        webView.CoreWebView2.Settings.IsStatusBarEnabled = false;
        await webView.CoreWebView2.AddScriptToExecuteOnDocumentCreatedAsync(DouyinScripts.XhrDetailHookJs);

        _webViewInitialized = true;
        _logger.Info("DIRECT/WV2", $"WebView2 初始化完成，独立目录={_userDataFolder}，参数=--no-proxy-server");
    }

    /// <summary>
    /// Reads cookies strictly for <paramref name="url"/> from the isolated WebView2 CookieManager in memory.
    /// Never writes cookies to disk or logs.
    /// </summary>
    public async Task<string?> GetCookieHeaderForUrlAsync(WebView2 webView, string url, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(url)) return null;
        await _webViewLock.WaitAsync(ct);
        try
        {
            await EnsureWebViewInitializedAsync(webView);
            var cookies = await webView.CoreWebView2.CookieManager.GetCookiesAsync(url);
            if (cookies is null || cookies.Count == 0) return null;
            var pairs = cookies
                .Where(c => !string.IsNullOrWhiteSpace(c.Name) && !c.Name.Contains(';') && !c.Value.Contains('\r') && !c.Value.Contains('\n'))
                .Select(c => $"{c.Name}={c.Value}")
                .ToList();
            return pairs.Count > 0 ? string.Join("; ", pairs) : null;
        }
        catch
        {
            return null;
        }
        finally
        {
            _webViewLock.Release();
        }
    }

    public async Task<DouyinParseResult> ParseAsync(WebView2 webView, string rawInput, CancellationToken ct = default)
    {
        var detected = DouyinLinkUtils.TryParseDouyinLink(rawInput)
            ?? throw new InvalidOperationException("未识别出有效的抖音链接（请粘贴包含 douyin.com / v.douyin.com / iesdouyin.com 的链接或分享文案）。");

        var resolved = detected.IsShortLink
            ? await ExpandShortLinkDirectAsync(detected, ct)
            : detected;

        var pathType = DouyinImagePicker.WebPathType(resolved.Url, resolved.Kind);
        var targetUrl = $"https://www.douyin.com/{pathType}/{resolved.Id}";
        _logger.Info("DIRECT/WV2", $"开始解析 作品ID={resolved.Id} pathType={pathType} url={targetUrl}");

        await _webViewLock.WaitAsync(ct);
        try
        {
            await EnsureWebViewInitializedAsync(webView);

            var started = Stopwatch.StartNew();
            webView.CoreWebView2.Navigate(targetUrl);

            var primaryCheckJs = DouyinScripts.BuildPrimaryReadyCheckJs(resolved.Id);
            var fallbackCheckJs = DouyinScripts.BuildDomFallbackReadyCheckJs(resolved.Id);
            var extractJs = DouyinScripts.BuildExtractJs(resolved.Id);

            const int timeoutMs = 40_000;
            const int pollIntervalMs = 350;
            string? trigger = null;

            while (started.ElapsedMilliseconds < timeoutMs)
            {
                ct.ThrowIfCancellationRequested();
                await Task.Delay(pollIntervalMs, ct);

                var primaryRaw = await EvaluateWithTimeoutAsync(webView, primaryCheckJs, 3000);
                if (string.Equals(primaryRaw, "true", StringComparison.OrdinalIgnoreCase))
                {
                    trigger = "primary";
                    break;
                }

                if (started.ElapsedMilliseconds >= DouyinImagePicker.DomFallbackMinWaitMs)
                {
                    var fallbackRaw = await EvaluateWithTimeoutAsync(webView, fallbackCheckJs, 3000);
                    if (string.Equals(fallbackRaw, "true", StringComparison.OrdinalIgnoreCase))
                    {
                        trigger = "fallback";
                        break;
                    }
                }
            }

            if (trigger is null)
            {
                _logger.Warn("DIRECT/WV2", $"headless_timeout costMs={started.ElapsedMilliseconds} url={targetUrl}");
                throw new TimeoutException("抖音页面解析超时（40 秒），请检查直连网络或重试。");
            }

            var extractedJson = await EvaluateWithTimeoutAsync(webView, extractJs, 5000);
            _logger.Info("DIRECT/WV2", $"headless_done costMs={started.ElapsedMilliseconds} trigger={trigger} len={extractedJson?.Length ?? 0}");

            if (string.IsNullOrWhiteSpace(extractedJson) || extractedJson == "null")
            {
                throw new InvalidOperationException("页面未返回可解析的 JSON 数据。");
            }

            using var doc = JsonDocument.Parse(extractedJson);
            var root = doc.RootElement;
            if (root.TryGetProperty("error", out var errEl) && errEl.ValueKind == JsonValueKind.String)
            {
                var err = errEl.GetString();
                if (!string.IsNullOrWhiteSpace(err) && err != "null")
                {
                    throw new InvalidOperationException($"页面提取脚本报错：{err}");
                }
            }

            var ssrItems = ParsePairedItems(root, "ssrImages", "ssrMotions");
            var hookItems = ParsePairedItems(root, "hookImages", "hookMotions");
            var domItems = ParsePairedItems(root, "domImages", null);
            var picked = DouyinImagePicker.PickImages(ssrItems, hookItems, domItems);

            var ssrNote = GetStr(root, "ssr");
            var ssrRawCount = GetInt(root, "ssrRawCount");
            var hookRawCount = GetInt(root, "hookRawCount");
            var imgKeys = picked.Source switch
            {
                DouyinImageSource.Ssr => GetStr(root, "ssrImgKeys"),
                DouyinImageSource.Hook => GetStr(root, "hookImgKeys"),
                _ => string.Empty
            };
            var videoKeys = picked.Source switch
            {
                DouyinImageSource.Ssr => GetStr(root, "ssrVideoKeys"),
                DouyinImageSource.Hook => GetStr(root, "hookVideoKeys"),
                _ => string.Empty
            };

            var motionCount = picked.Items.Count(x => !string.IsNullOrWhiteSpace(x.MotionUrl));
            _logger.Warn(
                "DIRECT/WV2",
                $"douyin_webview_media | src={picked.Source.ToLogName()} images={picked.Items.Count} motions={motionCount} " +
                $"ssr={ssrNote} ssrLen={picked.SsrCount} ssrRaw={ssrRawCount} hookLen={picked.HookCount} hookRaw={hookRawCount} " +
                $"domLen={picked.DomCount} incomplete={picked.IsIncomplete} imgKeys={imgKeys} videoKeys={videoKeys}");

            if (picked.SourceCountMismatch)
            {
                _logger.Warn(
                    "DIRECT/WV2",
                    $"douyin_webview_source_mismatch | picked={picked.Source.ToLogName()} ssrLen={picked.SsrCount} hookLen={picked.HookCount} ssr={ssrNote}");
            }

            var actualWorkId = GetStr(root, "awemeId");
            if (string.IsNullOrWhiteSpace(actualWorkId))
            {
                actualWorkId = resolved.Id;
            }

            var rawVideoUrl = GetStr(root, "video");
            var videoUrl = AudioMediaGuard.IsAudioExtension(rawVideoUrl) ? string.Empty : rawVideoUrl;
            if (picked.Items.Count == 0 && !string.IsNullOrWhiteSpace(videoUrl))
            {
                var probedVideoCt = await ProbeContentTypeDirectAsync(videoUrl, customHeaders: null, useProxy: false, proxyAddress: null, ct);
                if (AudioMediaGuard.IsAudioResource(videoUrl, probedVideoCt))
                {
                    _logger.Warn("DIRECT/HTTP", $"audio/ 防护：顶层 video 实际为音频（ct={probedVideoCt}），不生成视频项");
                    videoUrl = string.Empty;
                }
            }

            if (picked.Items.Count == 0 && !string.IsNullOrWhiteSpace(videoUrl))
            {
                throw new InvalidOperationException("该链接解析为纯视频作品而非图文/实况帖。本原型抖音标签页专注图文与实况多图。");
            }

            if (picked.Items.Count == 0)
            {
                throw new InvalidOperationException("未解析出任何作品图片（可能触发验证码或作品已不可见）。");
            }

            var musicUrl = GetStr(root, "musicUrl");
            DouyinBackgroundMusic? music = null;
            if (NetworkSplitPolicy.IsSafeHttpUrl(musicUrl))
            {
                music = new DouyinBackgroundMusic(
                    PlayUrl: musicUrl,
                    Title: GetStr(root, "musicTitle"),
                    Author: GetStr(root, "musicAuthor"),
                    DurationSeconds: AudioMediaGuard.NormalizeDurationSeconds(GetInt(root, "musicDuration")));
            }

            var title = GetStr(root, "title");
            var desc = GetStr(root, "desc");
            var author = GetStr(root, "author");
            var notice = picked.IsIncomplete ? "仅解析到部分图片，可重新解析" : string.Empty;

            var pages = picked.Items
                .Select((item, idx) => new DouyinPageItem(
                    idx + 1,
                    item.Url,
                    AudioMediaGuard.IsAudioExtension(item.MotionUrl) ? string.Empty : item.MotionUrl))
                .ToList();

            return new DouyinParseResult(
                WorkId: actualWorkId,
                OriginalInputUrl: detected.Url,
                TargetPageUrl: targetUrl,
                Title: title,
                Desc: string.IsNullOrWhiteSpace(desc) ? title : desc,
                Author: author,
                Source: picked.Source,
                SsrStatus: ssrNote,
                IsIncomplete: picked.IsIncomplete,
                Notice: notice,
                Pages: pages,
                Music: music);
        }
        finally
        {
            // 提取完毕后释放抖音详情页，避免页面停留后台继续发起心跳与埋点连接
            try
            {
                webView.CoreWebView2?.Navigate("about:blank");
            }
            catch
            {
                // 忽略收尾导航异常
            }
            _webViewLock.Release();
        }
    }

    private async Task<DetectedDouyinLink> ExpandShortLinkDirectAsync(DetectedDouyinLink shortLink, CancellationToken ct)
    {
        using var client = NetworkSplitPolicy.CreateDirectHttpClient(TimeSpan.FromSeconds(12), allowAutoRedirect: false);
        var current = shortLink;

        for (int i = 0; i < 5; i++)
        {
            using var req = new HttpRequestMessage(HttpMethod.Get, current.Url);
            req.Headers.TryAddWithoutValidation("User-Agent", DouyinScripts.UaIphone);
            using var resp = await client.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);

            var status = (int)resp.StatusCode;
            var location = resp.Headers.Location?.ToString();
            _logger.Info("DIRECT/HTTP", $"短链展开 HTTP {status} {current.Url} -> {location ?? "<none>"}");

            if (status is < 300 or > 399 || string.IsNullOrWhiteSpace(location))
            {
                break;
            }

            var nextUrl = Uri.TryCreate(current.Url, UriKind.Absolute, out var baseUri) &&
                          Uri.TryCreate(baseUri, location, out var resolvedUri)
                ? resolvedUri.ToString()
                : location;

            var reidentified = DouyinLinkUtils.TryParseDouyinLink(nextUrl);
            if (reidentified is null)
            {
                return current with { Url = nextUrl };
            }

            if (!reidentified.IsShortLink)
            {
                return reidentified;
            }

            current = reidentified;
        }

        if (string.IsNullOrWhiteSpace(current.Id))
        {
            throw new InvalidOperationException($"短链展开未能获取作品 ID：{shortLink.Url}");
        }

        return current;
    }

    public Task<BitmapSource> LoadPreviewBitmapAsync(DouyinPageItem page, string? ffmpegPath, CancellationToken ct = default) =>
        LoadBitmapAsync(page, decodePixelWidth: null, customHeaders: null, useProxy: false, proxyAddress: null, ffmpegPath, ct);

    public Task<BitmapSource> LoadPreviewBitmapAsync(
        DouyinPageItem page,
        IReadOnlyDictionary<string, string>? customHeaders,
        bool useProxy,
        string? proxyAddress,
        string? ffmpegPath,
        CancellationToken ct = default) =>
        LoadBitmapAsync(page, decodePixelWidth: null, customHeaders, useProxy, proxyAddress, ffmpegPath, ct);

    public Task<BitmapSource> LoadThumbnailBitmapAsync(
        DouyinPageItem page,
        int decodePixelWidth,
        IReadOnlyDictionary<string, string>? customHeaders,
        bool useProxy,
        string? proxyAddress,
        string? ffmpegPath,
        CancellationToken ct = default) =>
        LoadBitmapAsync(page, decodePixelWidth, customHeaders, useProxy, proxyAddress, ffmpegPath, ct);

    private async Task<BitmapSource> LoadBitmapAsync(
        DouyinPageItem page,
        int? decodePixelWidth,
        IReadOnlyDictionary<string, string>? customHeaders,
        bool useProxy,
        string? proxyAddress,
        string? ffmpegPath,
        CancellationToken ct)
    {
        if (!page.HasImage)
        {
            throw new InvalidOperationException("当前条目无静态封面图。");
        }

        var bytes = await DownloadBytesAsync(page.ImageUrl, $"预览图 第 {page.PageIndex} 页", customHeaders, useProxy, proxyAddress, ct);
        try
        {
            using var ms = new MemoryStream(bytes);
            if (decodePixelWidth is > 0)
            {
                var probe = BitmapDecoder.Create(ms, BitmapCreateOptions.DelayCreation, BitmapCacheOption.None);
                if (probe.Frames.Count > 0)
                {
                    page.RecordDimensions(probe.Frames[0].PixelWidth, probe.Frames[0].PixelHeight);
                }

                ms.Position = 0;
                var thumb = new BitmapImage();
                thumb.BeginInit();
                thumb.CacheOption = BitmapCacheOption.OnLoad;
                thumb.DecodePixelWidth = decodePixelWidth.Value;
                thumb.StreamSource = ms;
                thumb.EndInit();
                thumb.Freeze();
                return thumb;
            }

            var decoder = BitmapDecoder.Create(ms, BitmapCreateOptions.PreservePixelFormat, BitmapCacheOption.OnLoad);
            var frame = decoder.Frames[0];
            frame.Freeze();
            page.RecordDimensions(frame.PixelWidth, frame.PixelHeight);
            return frame;
        }
        catch
        {
            if (string.IsNullOrWhiteSpace(ffmpegPath) || !File.Exists(ffmpegPath))
            {
                throw new NotSupportedException("系统 WIC 无法直接解码 WebP 且未找到 FFmpeg 辅助转码用于预览（不影响原图保存）。");
            }

            var tmpWebp = Path.Combine(_previewCacheDir, $"prev_{page.PageIndex}_{Guid.NewGuid():N}{DouyinLinkUtils.GuessImageExtension(page.ImageUrl)}");
            var tmpPng = Path.Combine(_previewCacheDir, $"prev_{page.PageIndex}_{Guid.NewGuid():N}.png");
            Process? proc = null;
            try
            {
                await File.WriteAllBytesAsync(tmpWebp, bytes, ct);
                var psi = new ProcessStartInfo
                {
                    FileName = ffmpegPath,
                    CreateNoWindow = true,
                    UseShellExecute = false
                };
                psi.ArgumentList.Add("-y");
                psi.ArgumentList.Add("-loglevel");
                psi.ArgumentList.Add("error");
                psi.ArgumentList.Add("-i");
                psi.ArgumentList.Add(tmpWebp);
                psi.ArgumentList.Add(tmpPng);
                proc = Process.Start(psi) ?? throw new InvalidOperationException("无法启动 FFmpeg 预览转码。");
                using var cancelReg = ct.Register(() =>
                {
                    try { if (!proc.HasExited) proc.Kill(entireProcessTree: true); } catch { }
                });
                await proc.WaitForExitAsync(ct);
                var pngBytes = await File.ReadAllBytesAsync(tmpPng, ct);
                using var msPng = new MemoryStream(pngBytes);
                var bmp = new BitmapImage();
                bmp.BeginInit();
                bmp.CacheOption = BitmapCacheOption.OnLoad;
                if (decodePixelWidth is > 0)
                {
                    bmp.DecodePixelWidth = decodePixelWidth.Value;
                }
                bmp.StreamSource = msPng;
                bmp.EndInit();
                bmp.Freeze();
                return bmp;
            }
            finally
            {
                if (proc is not null)
                {
                    try
                    {
                        if (!proc.HasExited)
                        {
                            proc.Kill(entireProcessTree: true);
                            proc.WaitForExit(2000);
                        }
                    }
                    catch { }
                    proc.Dispose();
                }
                try { if (File.Exists(tmpWebp)) File.Delete(tmpWebp); } catch { }
                try { if (File.Exists(tmpPng)) File.Delete(tmpPng); } catch { }
            }
        }
    }

    public Task<string?> EnsureMotionPreviewFileAsync(string workId, DouyinPageItem page, CancellationToken ct = default) =>
        EnsureMotionPreviewFileAsync(GalleryPlatform.Douyin, workId, page, null, false, null, ct);

    public Task<string?> EnsureMotionPreviewFileAsync(
        string workId,
        DouyinPageItem page,
        IReadOnlyDictionary<string, string>? customHeaders,
        bool useProxy,
        string? proxyAddress,
        CancellationToken ct = default) =>
        EnsureMotionPreviewFileAsync(GalleryPlatform.Douyin, workId, page, customHeaders, useProxy, proxyAddress, ct);

    public async Task<string?> EnsureMotionPreviewFileAsync(
        GalleryPlatform platform,
        string workId,
        DouyinPageItem page,
        IReadOnlyDictionary<string, string>? customHeaders,
        bool useProxy,
        string? proxyAddress,
        CancellationToken ct = default)
    {
        if (!page.HasMotion) return null;

        // 共用路径核验：支持 URL 动图缓存与 Pixiv Ugoira 本地合成文件（无 motionUrl 时仅放行 Pixiv 当前作品第 1 页）
        var trustedLocal = AudioMediaGuard.ResolveTrustedLocalMotionFile(
            platform,
            workId,
            page.PageIndex,
            page.MotionUrl,
            page.LocalMotionFile,
            _previewCacheDir);
        if (trustedLocal is not null)
        {
            page.LocalMotionFile = trustedLocal;
            return trustedLocal;
        }

        // 旧本地路径无效或与当前作品不匹配：仅清空引用，不误删目录外文件
        page.LocalMotionFile = null;

        if (string.IsNullOrWhiteSpace(page.MotionUrl))
        {
            throw new InvalidDataException("本地合成动图无效或与当前作品不匹配，已拒绝预览。");
        }
        if (!NetworkSplitPolicy.IsSafeHttpUrl(page.MotionUrl))
        {
            throw new InvalidOperationException("动图媒体地址无效（仅允许 http/https 地址）。");
        }
        if (AudioMediaGuard.IsAudioExtension(page.MotionUrl))
        {
            throw new InvalidDataException("动图媒体地址为音频扩展名，已拒绝按视频加载。");
        }

        var cacheFileName = AudioMediaGuard.BuildMotionCacheFileName(platform, workId, page.PageIndex, page.MotionUrl);
        var filePath = Path.Combine(_previewCacheDir, cacheFileName);

        if (File.Exists(filePath))
        {
            if (AudioMediaGuard.IsValidMotionVideoFile(filePath))
            {
                page.LocalMotionFile = filePath;
                return filePath;
            }
            if (AudioMediaGuard.IsPathInsideDirectory(filePath, _previewCacheDir))
            {
                try { File.Delete(filePath); } catch { }
            }
        }

        await DownloadFileAsync(
            page.MotionUrl,
            filePath,
            $"动图预览 第 {page.PageIndex} 页",
            customHeaders,
            useProxy,
            proxyAddress,
            ct,
            overwriteExisting: true,
            rejectAudioContentType: true);
        page.LocalMotionFile = filePath;
        return filePath;
    }

    public async Task<DouyinSaveReport> SavePagesAsync(
        DouyinParseResult result,
        IReadOnlyList<DouyinPageItem> pagesToSave,
        string rootOutputDir,
        CancellationToken ct = default,
        Action<int, int, DouyinPageItem>? onProgress = null,
        string? proxyAddress = null,
        PendingDownload? request = null,
        Action<PendingDownload>? checkpoint = null,
        SaveArchiveMode archiveMode = SaveArchiveMode.Flat)
    {
        if (request is not null) request.GalleryTitle ??= result.Title;
        var prefix = GalleryPlatformMeta.GetKey(result.Platform);
        var safeTitle = DouyinLinkUtils.SanitizeFileName(request?.GalleryTitle ?? result.Title, $"{prefix}_{result.WorkId}");
        var postDir = SaveArchivePolicy.ResolveGalleryDirectory(
            rootOutputDir, archiveMode, result.Platform, result.Author, request?.GalleryTitle ?? result.Title, result.WorkId);
        Directory.CreateDirectory(postDir);

        async Task<(string ActualPath, long Length)> SaveOneAsync(string key, string url, string? trustedLocalMotionPath, string path, string tag, bool rejectAudioContentType = false)
        {
            if (request is not null && request.CompletedAssets.TryGetValue(key, out var previous))
            {
                var prevPath = Path.Combine(postDir, previous.FileName);
                if (await previous.MatchesAsync(prevPath, ct))
                {
                    // 断点复用同样须校验真实视频轨，防止把旧断点里的音频文件当动图视频复用
                    if (!rejectAudioContentType || AudioMediaGuard.IsValidMotionVideoFile(prevPath))
                    {
                        return (prevPath, previous.Length);
                    }
                    _logger.Warn("DIRECT/SAVE", $"断点复用校验拒绝非视频文件 key={key}");
                }
            }

            SavedAsset saved;
            if (!string.IsNullOrWhiteSpace(trustedLocalMotionPath) &&
                AudioMediaGuard.IsPathInsideDirectory(trustedLocalMotionPath, _previewCacheDir) &&
                File.Exists(trustedLocalMotionPath))
            {
                Action<string>? localValidator = rejectAudioContentType
                    ? tempPath =>
                    {
                        if (!AudioMediaGuard.IsValidMotionVideoFile(tempPath))
                        {
                            throw new InvalidDataException("本地动图文件不是有效视频内容，已拒绝按 MP4 保存。");
                        }
                    }
                    : null;
                await using var localStream = File.OpenRead(trustedLocalMotionPath);
                saved = await AssetTransfer.SaveAsync(localStream, path, localStream.Length, ct, overwriteExisting: false, validateTempFile: localValidator);
            }
            else
            {
                saved = await DownloadFileAsync(url, path, tag, result.MediaHeaders,
                    result.UseProxyForMedia, proxyAddress, ct, rejectAudioContentType: rejectAudioContentType);
            }
            if (request is not null)
            {
                request.CompletedAssets[key] = saved;
                checkpoint?.Invoke(request);
            }
            return (Path.Combine(postDir, saved.FileName), saved.Length);
        }

        var orderedPages = pagesToSave.OrderBy(p => p.PageIndex).ToList();
        var savedImages = new List<string>();
        var savedVideos = new List<string>();

        for (int i = 0; i < orderedPages.Count; i++)
        {
            var page = orderedPages[i];
            ct.ThrowIfCancellationRequested();
            onProgress?.Invoke(i + 1, orderedPages.Count, page);

            long? imageSize = null;
            if (page.HasImage)
            {
                var ext = DouyinLinkUtils.GuessImageExtension(page.ImageUrl);
                var imgPath = Path.Combine(postDir, $"{safeTitle}_{page.PageIndex:D2}{ext}");
                var (actualImgPath, imgLen) = await SaveOneAsync($"{page.PageIndex}:image", page.ImageUrl, null, imgPath, $"保存静图 p{page.PageIndex}");
                imageSize = imgLen;
                savedImages.Add(actualImgPath);
            }

            if (page.HasMotion)
            {
                if (!string.IsNullOrWhiteSpace(page.MotionUrl) && AudioMediaGuard.IsAudioExtension(page.MotionUrl))
                {
                    page.LocalMotionFile = null;
                    _logger.Warn("DIRECT/SAVE", $"audio/ 防护：跳过音频扩展名动图 URL p{page.PageIndex}");
                }
                else
                {
                    var mp4Path = Path.Combine(postDir, $"{safeTitle}_{page.PageIndex:D2}_motion.mp4");
                    var trustedLocal = AudioMediaGuard.ResolveTrustedLocalMotionFile(
                        result.Platform,
                        result.WorkId,
                        page.PageIndex,
                        page.MotionUrl,
                        page.LocalMotionFile,
                        _previewCacheDir);
                    if (trustedLocal is null && page.HasLocalMotion)
                    {
                        page.LocalMotionFile = null;
                    }
                    if (trustedLocal is null && string.IsNullOrWhiteSpace(page.MotionUrl))
                    {
                        throw new InvalidDataException($"第 {page.PageIndex} 页本地动图校验失败或与当前作品不匹配，已拒绝保存。");
                    }
                    var (actualMp4Path, motionSize) = await SaveOneAsync($"{page.PageIndex}:motion", page.MotionUrl, trustedLocal, mp4Path, $"保存动图 p{page.PageIndex}", rejectAudioContentType: true);
                    savedVideos.Add(actualMp4Path);
                    page.SaveStatus = imageSize is not null
                        ? $"✓ 图 {imageSize.Value / 1024.0:F1} KB + 动图 {DouyinPageItem.FormatBytes(motionSize)}"
                        : $"✓ 视频 {DouyinPageItem.FormatBytes(motionSize)}";
                }
            }
            else if (imageSize is not null)
            {
                page.SaveStatus = $"✓ 已保存 {imageSize.Value / 1024.0:F1} KB";
            }
        }

        _logger.Info(result.UseProxyForMedia ? "PROXY/SAVE" : "DIRECT/SAVE",
            $"保存完成 目录={postDir} 原图={savedImages.Count} 动图MP4={savedVideos.Count}");
        return new DouyinSaveReport(postDir, savedImages, savedVideos);
    }

    /// <summary>
    /// 下载作品背景音乐（`music.playUrl`），按响应 Content-Type 或 URL 自动保存为 `.mp3` 或 `.m4a`，绝不以 `.mp4` 命名。
    /// </summary>
    public async Task<(string SavedPath, long Length)> SaveBackgroundMusicAsync(
        DouyinParseResult result,
        string rootOutputDir,
        CancellationToken ct = default,
        string? proxyAddress = null,
        SaveArchiveMode archiveMode = SaveArchiveMode.Flat)
    {
        var music = result.Music;
        if (music is null || !NetworkSplitPolicy.IsSafeHttpUrl(music.PlayUrl))
        {
            throw new InvalidOperationException("该作品没有可下载的背景音乐链接。");
        }

        var prefix = GalleryPlatformMeta.GetKey(result.Platform);
        var postDir = SaveArchivePolicy.ResolveGalleryDirectory(
            rootOutputDir, archiveMode, result.Platform, result.Author, result.Title, result.WorkId);
        Directory.CreateDirectory(postDir);

        var rawStem = !string.IsNullOrWhiteSpace(music.Title) ? music.Title : result.Title;
        var safeStem = DouyinLinkUtils.SanitizeFileName(rawStem, $"{prefix}_{result.WorkId}_bgm");

        var saved = await ReadAssetAsync(
            music.PlayUrl,
            "保存背景音乐",
            result.MediaHeaders,
            result.UseProxyForMedia,
            proxyAddress,
            ct,
            async (content, token) =>
            {
                var ctHeader = content.Headers.ContentType?.MediaType;
                var headerCheck = AudioMediaGuard.ValidateAudioContentTypeHeader(ctHeader);
                if (!headerCheck.IsValid)
                {
                    throw new InvalidDataException(headerCheck.RejectReason ?? "背景音乐响应类型无效，已拒绝保存。");
                }
                // 先下载到临时文件并校验真实音频容器，再按检测到的实际格式原子防重命名落盘
                var placeholderPath = Path.Combine(postDir, $"{safeStem}.audio");
                await using var stream = await content.ReadAsStreamAsync(token);
                return await AssetTransfer.SaveAsync(
                    stream,
                    placeholderPath,
                    content.Headers.ContentLength,
                    token,
                    overwriteExisting: false,
                    resolveFinalFileName: tempPath =>
                        AudioMediaGuard.ResolveValidatedAudioFileName(tempPath, safeStem, ctHeader, music.PlayUrl));
            });

        var actualPath = Path.Combine(postDir, saved.FileName);
        _logger.Info(result.UseProxyForMedia ? "PROXY/SAVE" : "DIRECT/SAVE",
            $"背景音乐保存完成 文件={saved.FileName} 大小={saved.Length}B");
        return (actualPath, saved.Length);
    }

    internal static async Task<string?> ProbeContentTypeDirectAsync(
        string url,
        IReadOnlyDictionary<string, string>? customHeaders,
        bool useProxy,
        string? proxyAddress,
        CancellationToken ct)
    {
        if (!NetworkSplitPolicy.IsSafeHttpUrl(url)) return null;
        try
        {
            using var client = useProxy
                ? MultiPlatformGalleryService.CreatePixivHttpClient(true, proxyAddress)
                : NetworkSplitPolicy.CreateDirectHttpClient(TimeSpan.FromSeconds(12));
            void ApplyHeaders(HttpRequestMessage req)
            {
                if (customHeaders is not null && customHeaders.Count > 0)
                {
                    foreach (var kv in customHeaders) req.Headers.TryAddWithoutValidation(kv.Key, kv.Value);
                }
                else
                {
                    req.Headers.TryAddWithoutValidation("User-Agent", DouyinScripts.UaIphone);
                    req.Headers.TryAddWithoutValidation("Referer", DouyinScripts.DouyinReferer);
                }
            }

            using (var headReq = new HttpRequestMessage(HttpMethod.Head, url))
            {
                ApplyHeaders(headReq);
                using var headResp = await client.SendAsync(headReq, HttpCompletionOption.ResponseHeadersRead, ct);
                if (headResp.IsSuccessStatusCode)
                {
                    var ctVal = headResp.Content.Headers.ContentType?.MediaType;
                    if (!string.IsNullOrWhiteSpace(ctVal)) return ctVal;
                }
            }

            using var getReq = new HttpRequestMessage(HttpMethod.Get, url);
            ApplyHeaders(getReq);
            getReq.Headers.TryAddWithoutValidation("Range", "bytes=0-0");
            using var getResp = await client.SendAsync(getReq, HttpCompletionOption.ResponseHeadersRead, ct);
            if (getResp.IsSuccessStatusCode || (int)getResp.StatusCode == 206)
            {
                return getResp.Content.Headers.ContentType?.MediaType;
            }
        }
        catch
        {
            // ignore probe error
        }
        return null;
    }

    private static bool IsPathInsideDirectory(string candidatePath, string rootDir)
    {
        try
        {
            var fullRoot = Path.GetFullPath(rootDir).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)
                + Path.DirectorySeparatorChar;
            var fullCandidate = Path.GetFullPath(candidatePath);
            return fullCandidate.StartsWith(fullRoot, StringComparison.OrdinalIgnoreCase);
        }
        catch
        {
            return false;
        }
    }

    private Task<byte[]> DownloadBytesAsync(string url, string tag,
        IReadOnlyDictionary<string, string>? customHeaders, bool useProxy, string? proxyAddress, CancellationToken ct) =>
        ReadAssetAsync(url, tag, customHeaders, useProxy, proxyAddress, ct, async (content, token) =>
        {
            if (content.Headers.ContentLength is > MaxPreviewImageBytes)
            {
                throw new InvalidDataException("预览图片体积过大，已跳过内存加载（可直接保存原图）。");
            }
            await using var stream = await content.ReadAsStreamAsync(token);
            using var ms = new MemoryStream();
            var buf = new byte[65536];
            int read;
            while ((read = await stream.ReadAsync(buf, token)) > 0)
            {
                if (ms.Length + read > MaxPreviewImageBytes)
                {
                    throw new InvalidDataException("预览图片体积超出 32 MB 内存限制，已中止预览加载。");
                }
                ms.Write(buf, 0, read);
            }
            return ms.ToArray();
        });

    private Task<SavedAsset> DownloadFileAsync(string url, string path, string tag,
        IReadOnlyDictionary<string, string>? customHeaders, bool useProxy, string? proxyAddress, CancellationToken ct,
        bool overwriteExisting = false, bool rejectAudioContentType = false) =>
        ReadAssetAsync(url, tag, customHeaders, useProxy, proxyAddress, ct, async (content, token) =>
        {
            var mediaType = content.Headers.ContentType?.MediaType;
            if (rejectAudioContentType && AudioMediaGuard.IsAudioResource(url, mediaType))
            {
                throw new InvalidDataException($"响应为音频类型（{mediaType ?? "audio"}），已拒绝按视频 MP4 保存。");
            }
            await using var stream = await content.ReadAsStreamAsync(token);
            Action<string>? validator = rejectAudioContentType
                ? tempPath =>
                {
                    if (!AudioMediaGuard.IsValidMotionVideoFile(tempPath))
                    {
                        throw new InvalidDataException("下载的动图文件不是有效视频内容（可能为音频或错误页），已拒绝按 MP4 保存。");
                    }
                }
                : null;
            return await AssetTransfer.SaveAsync(stream, path, content.Headers.ContentLength, token, overwriteExisting, validator);
        });

    private async Task<T> ReadAssetAsync<T>(string url, string tag,
        IReadOnlyDictionary<string, string>? customHeaders, bool useProxy, string? proxyAddress, CancellationToken ct,
        Func<HttpContent, CancellationToken, Task<T>> read)
    {
        if (!NetworkSplitPolicy.IsSafeHttpUrl(url))
        {
            throw new InvalidOperationException("媒体地址无效（仅允许 http/https 地址）。");
        }
        using var client = useProxy
            ? MultiPlatformGalleryService.CreatePixivHttpClient(true, proxyAddress)
            : NetworkSplitPolicy.CreateDirectHttpClient(TimeSpan.FromSeconds(45));
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        if (customHeaders is not null && customHeaders.Count > 0)
        {
            foreach (var kv in customHeaders)
            {
                req.Headers.TryAddWithoutValidation(kv.Key, kv.Value);
            }
        }
        else
        {
            req.Headers.TryAddWithoutValidation("User-Agent", DouyinScripts.UaIphone);
            req.Headers.TryAddWithoutValidation("Referer", DouyinScripts.DouyinReferer);
        }

        _logger.Info(useProxy ? "PROXY/HTTP" : "DIRECT/HTTP", $"{tag} GET {url}");
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeout.CancelAfter(client.Timeout);
        using var resp = await client.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, timeout.Token);
        if (!resp.IsSuccessStatusCode)
        {
            throw new HttpRequestException($"请求失败（HTTP {(int)resp.StatusCode}）：{LogSanitizer.SanitizeUrl(url)}");
        }

        return await read(resp.Content, timeout.Token);
    }

    private static async Task<string?> EvaluateWithTimeoutAsync(WebView2 webView, string script, int timeoutMs)
    {
        var evalTask = webView.CoreWebView2.ExecuteScriptAsync(script);
        var completed = await Task.WhenAny(evalTask, Task.Delay(timeoutMs));
        if (completed != evalTask) return null;
        var raw = await evalTask;
        if (string.IsNullOrEmpty(raw) || raw == "null") return null;
        if (raw.StartsWith('"') && raw.EndsWith('"'))
        {
            try { return JsonSerializer.Deserialize<string>(raw); } catch { }
        }
        return raw;
    }

    private static List<DouyinImageItem> ParsePairedItems(JsonElement root, string imagesProp, string? motionsProp)
    {
        if (!root.TryGetProperty(imagesProp, out var imagesEl) || imagesEl.ValueKind != JsonValueKind.Array)
        {
            return new List<DouyinImageItem>();
        }

        JsonElement motionsEl = default;
        var hasMotions = motionsProp is not null &&
                         root.TryGetProperty(motionsProp, out motionsEl) &&
                         motionsEl.ValueKind == JsonValueKind.Array;

        var list = new List<DouyinImageItem>(imagesEl.GetArrayLength());
        int idx = 0;
        foreach (var item in imagesEl.EnumerateArray())
        {
            var url = item.ValueKind == JsonValueKind.String ? item.GetString() : null;
            var motion = string.Empty;
            if (hasMotions && idx < motionsEl.GetArrayLength())
            {
                var mEl = motionsEl[idx];
                if (mEl.ValueKind == JsonValueKind.String)
                {
                    motion = mEl.GetString() ?? string.Empty;
                }
            }

            if (NetworkSplitPolicy.IsSafeHttpUrl(url))
            {
                var safeMotion = NetworkSplitPolicy.IsSafeHttpUrl(motion) ? motion : string.Empty;
                list.Add(new DouyinImageItem(url!, safeMotion));
            }

            idx++;
        }

        return list;
    }

    private static string GetStr(JsonElement root, string name) =>
        root.TryGetProperty(name, out var el) && el.ValueKind == JsonValueKind.String
            ? el.GetString() ?? string.Empty
            : string.Empty;

    private static int GetInt(JsonElement root, string name) =>
        root.TryGetProperty(name, out var el) && el.ValueKind == JsonValueKind.Number && el.TryGetInt32(out var val)
            ? val
            : 0;
}
