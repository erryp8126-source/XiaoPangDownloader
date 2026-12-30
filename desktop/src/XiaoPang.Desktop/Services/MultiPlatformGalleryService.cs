/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
 * Ported to C# (.NET 8 Windows Desktop) from YunX XhsParser.kt, WeiboParser.kt, KuaishouParser.kt, PixivParser.kt.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Net;
using System.Net.Http;
using System.Text;
using XiaoPang.Core.Douyin;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.Logging;
using XiaoPang.Core.Network;
using XiaoPang.Core.Platforms;

namespace XiaoPang.Desktop.Services;

/// <summary>
/// 小红书 / 微博 / 快手 / Pixiv（含动图合成）/ X 图文桌面解析服务：统一转为 DouyinParseResult 复用画廊预览与队列保存。
/// </summary>
public sealed class MultiPlatformGalleryService
{
    private readonly AppLogger _logger;

    public MultiPlatformGalleryService(AppLogger logger)
    {
        _logger = logger;
    }

    public async Task<DouyinParseResult> ParseAsync(
        DetectedPlatformLink detected,
        bool useProxyForPixiv,
        string? proxyAddress,
        CancellationToken ct = default,
        string? ffmpegPath = null,
        string? previewCacheDir = null,
        string? cookieHeader = null)
    {
        return detected.Platform switch
        {
            GalleryPlatform.Xiaohongshu => await ParseXiaohongshuAsync(detected, cookieHeader, ct),
            GalleryPlatform.Weibo => await ParseWeiboAsync(detected, cookieHeader, ct),
            GalleryPlatform.Kuaishou => await ParseKuaishouAsync(detected, cookieHeader, ct),
            GalleryPlatform.Pixiv => await ParsePixivAsync(detected, useProxyForPixiv, proxyAddress, ffmpegPath, previewCacheDir, ct),
            GalleryPlatform.X => await ParseXStatusAsync(detected.Id, detected.Url, useProxyForPixiv, proxyAddress, ct),
            _ => throw new NotSupportedException($"暂不支持直接通过 HTTP 解析平台：{detected.Platform}")
        };
    }

    public async Task<DouyinParseResult> ParseXStatusAsync(
        string statusId,
        string originalUrl,
        bool useProxy,
        string? proxyAddress,
        CancellationToken ct = default)
    {
        using var client = CreatePixivHttpClient(useProxy, proxyAddress);
        var jsonHeaders = new Dictionary<string, string>
        {
            ["User-Agent"] = "XiaoPangDownloader/0.5.3",
            ["Accept"] = "application/json"
        };

        Exception? lastErr = null;
        ParsedGalleryWork? work = null;

        // 1. Primary: FxTwitter public status API (reliable in 2026 for photo & mixed tweets)
        try
        {
            var fxUrl = XStatusGalleryParser.BuildFxTwitterUrl(statusId);
            _logger.Info(useProxy ? "PROXY/X" : "DIRECT/X", $"回退 X 图文解析（FxTwitter）id={statusId}");
            var (_, fxJson) = await GetStringDirectAsync(client, fxUrl, jsonHeaders, ct);
            work = XStatusGalleryParser.ParseFxTwitterJson(statusId, fxJson);
        }
        catch (OperationCanceledException) { throw; }
        catch (Exception ex) { lastErr = ex; }

        // 2. Secondary: VxTwitter JSON API
        if (work is null)
        {
            try
            {
                var vxUrl = XStatusGalleryParser.BuildVxTwitterUrl(statusId);
                _logger.Info(useProxy ? "PROXY/X" : "DIRECT/X", $"回退 X 图文解析（VxTwitter）id={statusId}");
                var (_, vxJson) = await GetStringDirectAsync(client, vxUrl, jsonHeaders, ct);
                work = XStatusGalleryParser.ParseVxTwitterJson(statusId, vxJson);
            }
            catch (OperationCanceledException) { throw; }
            catch (Exception ex) { lastErr = ex; }
        }

        // 3. Tertiary: Twitter Syndication endpoint
        if (work is null)
        {
            try
            {
                var synUrl = XStatusGalleryParser.BuildSyndicationUrl(statusId);
                var synHeaders = new Dictionary<string, string>
                {
                    ["User-Agent"] = DouyinScripts.UaChrome,
                    ["Accept"] = "application/json",
                    ["Referer"] = "https://platform.twitter.com/"
                };
                var (_, synJson) = await GetStringDirectAsync(client, synUrl, synHeaders, ct);
                work = XStatusGalleryParser.ParseSyndicationJson(statusId, synJson);
            }
            catch (OperationCanceledException) { throw; }
            catch (Exception ex) { lastErr = ex; }
        }

        if (work is null)
        {
            throw lastErr ?? new InvalidOperationException("未能从 X 帖子提取图片或媒体。");
        }

        return ToUnifiedResult(originalUrl, $"https://x.com/i/status/{statusId}", work, useProxyForMedia: useProxy);
    }

    private const long MaxUgoiraZipBytes = 100L * 1024 * 1024;
    private const long MaxUgoiraExtractedBytes = 250L * 1024 * 1024;
    private const int MaxUgoiraEntries = 2000;
    private const int MaxSafeRedirectHops = 5;

    private async Task<DouyinParseResult> ParseXiaohongshuAsync(DetectedPlatformLink detected, string? cookieHeader, CancellationToken ct)
    {
        using var noRedirClient = NetworkSplitPolicy.CreateDirectHttpClient(TimeSpan.FromSeconds(20), allowAutoRedirect: false);
        using var mediaProbeClient = NetworkSplitPolicy.CreateDirectHttpClient(TimeSpan.FromSeconds(20), allowAutoRedirect: true);

        var targetLink = detected;
        if (detected.IsShortLink)
        {
            var expanded = await ExpandRedirectChainSafeAsync(
                noRedirClient, detected.Url, DouyinScripts.UaIphone, GalleryPlatform.Xiaohongshu, ct);
            targetLink = PlatformLinkDetector.TryDetect(expanded) ?? detected with { Url = expanded };
        }

        if (string.IsNullOrWhiteSpace(targetLink.Id))
        {
            throw new InvalidOperationException("未能从小红书链接中提取作品 ID，请检查分享链接是否完整。");
        }

        var query = string.Empty;
        if (Uri.TryCreate(targetLink.Url, UriKind.Absolute, out var uri) && !string.IsNullOrEmpty(uri.Query))
        {
            query = uri.Query;
        }

        ParsedGalleryWork? work = null;
        Exception? lastErr = null;

        // 先尝试 explore（桌面 UA），失败再回退 discovery（iOS UA + XHR）；带 Cookie 请求严禁跨站重定向
        try
        {
            var exploreUrl = $"https://www.xiaohongshu.com/explore/{targetLink.Id}{query}";
            _logger.Info("DIRECT/XHS", $"请求 explore {exploreUrl}");
            var exploreHeaders = new Dictionary<string, string>
            {
                ["User-Agent"] = DouyinScripts.UaChrome,
                ["Accept"] = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                ["Referer"] = "https://www.xiaohongshu.com/"
            };
            var (finalUrl, html) = await GetStringWithSafeRedirectsAsync(
                noRedirClient, exploreUrl, exploreHeaders, GalleryPlatform.Xiaohongshu, cookieHeader, ct);
            if (IsXhsLoginWall(finalUrl))
            {
                throw new InvalidOperationException("小红书该笔记触发登录校验（网页版未登录被重定向到登录页）。");
            }
            work = MultiPlatformPayloadParser.ParseXhsInitialStateHtml(targetLink.Id, html);
        }
        catch (OperationCanceledException) { throw; }
        catch (Exception ex) when (!ex.Message.Contains("登录", StringComparison.Ordinal))
        {
            lastErr = ex;
        }

        if (work is null)
        {
            var discUrl = $"https://www.xiaohongshu.com/discovery/item/{targetLink.Id}{query}";
            _logger.Info("DIRECT/XHS", $"回退 discovery {discUrl}");
            var discHeaders = new Dictionary<string, string>
            {
                ["User-Agent"] = DouyinScripts.UaIphone,
                ["Accept"] = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                ["Referer"] = "https://www.xiaohongshu.com/",
                ["Origin"] = "https://www.xiaohongshu.com",
                ["x-requested-with"] = "XMLHttpRequest"
            };
            var (finalUrl, html) = await GetStringWithSafeRedirectsAsync(
                noRedirClient, discUrl, discHeaders, GalleryPlatform.Xiaohongshu, cookieHeader, ct);
            if (IsXhsLoginWall(finalUrl))
            {
                throw new InvalidOperationException("小红书该笔记触发登录校验，当前无法匿名读取。");
            }
            work = MultiPlatformPayloadParser.ParseXhsInitialStateHtml(targetLink.Id, html);
        }

        if (work.Pages.Count > 0)
        {
            var (resolvedPages, fallbackCount) = await ResolveXhsWatermarkFreeAsync(mediaProbeClient, work.Pages, work.MediaHeaders, ct);
            var notice = fallbackCount > 0 ? $"有 {fallbackCount} 张图片无去水印原图，已回退保留原链。" : string.Empty;
            work = work with { Pages = resolvedPages, Notice = notice };
        }

        return ToUnifiedResult(detected.Url, targetLink.Url, work, useProxyForMedia: false);
    }

    private async Task<(IReadOnlyList<ParsedGalleryMedia> Pages, int FallbackCount)> ResolveXhsWatermarkFreeAsync(
        HttpClient client,
        IReadOnlyList<ParsedGalleryMedia> rawPages,
        IReadOnlyDictionary<string, string> headers,
        CancellationToken ct)
    {
        int fallback = 0;
        var results = await Task.WhenAll(rawPages.Select(async item =>
        {
            var clean = MultiPlatformPayloadParser.XhsWatermarkFreeOrRaw(item.ImageUrl);
            if (string.Equals(clean, item.ImageUrl, StringComparison.Ordinal))
            {
                return item;
            }

            try
            {
                using var req = new HttpRequestMessage(HttpMethod.Head, clean);
                foreach (var kv in headers) req.Headers.TryAddWithoutValidation(kv.Key, kv.Value);
                using var resp = await client.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
                if (resp.StatusCode is HttpStatusCode.NotFound or HttpStatusCode.Gone)
                {
                    Interlocked.Increment(ref fallback);
                    return item;
                }
            }
            catch (OperationCanceledException) { throw; }
            catch
            {
                // 探测抖动按去水印地址保留
            }

            return item with { ImageUrl = clean };
        }));

        return (results, fallback);
    }

    private async Task<DouyinParseResult> ParseWeiboAsync(DetectedPlatformLink detected, string? cookieHeader, CancellationToken ct)
    {
        if (detected.Kind == "fid")
        {
            throw new InvalidOperationException("微博单条视频链接建议直接使用首页 yt-dlp 下载，图文多图与 LivePhoto 请使用微博详情页链接。");
        }

        var weiboId = detected.Kind == "tv"
            ? MultiPlatformPayloadParser.MidToId(detected.Id)
            : detected.Id;

        using var client = NetworkSplitPolicy.CreateDirectHttpClient(TimeSpan.FromSeconds(15), allowAutoRedirect: false);
        var apiUrl = $"https://m.weibo.cn/statuses/show?id={weiboId}&_={DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()}";
        _logger.Info("DIRECT/WEIBO", $"请求手机站 JSON {apiUrl}");

        var headers = new Dictionary<string, string>
        {
            ["User-Agent"] = DouyinScripts.UaChrome,
            ["Accept"] = "application/json, text/plain, */*",
            ["Referer"] = $"https://m.weibo.cn/detail/{weiboId}",
            ["Origin"] = "https://m.weibo.cn",
            ["x-requested-with"] = "XMLHttpRequest",
            ["mweibo-pwa"] = "1"
        };
        if (!string.IsNullOrWhiteSpace(cookieHeader)) headers["Cookie"] = cookieHeader;

        using var req = new HttpRequestMessage(HttpMethod.Get, apiUrl);
        foreach (var kv in headers) req.Headers.TryAddWithoutValidation(kv.Key, kv.Value);
        using var resp = await client.SendAsync(req, HttpCompletionOption.ResponseContentRead, ct);
        if (resp.StatusCode != HttpStatusCode.OK)
        {
            throw new InvalidOperationException($"微博请求返回 HTTP {(int)resp.StatusCode}（可能被风控或作品不存在）。");
        }

        var ctHeader = resp.Content.Headers.ContentType?.MediaType ?? string.Empty;
        if (!ctHeader.Contains("json", StringComparison.OrdinalIgnoreCase))
        {
            throw new InvalidOperationException("微博未返回 JSON 数据（可能触发验证页）。");
        }

        var json = await resp.Content.ReadAsStringAsync(ct);
        var work = MultiPlatformPayloadParser.ParseWeiboStatusJson(weiboId, json);
        return ToUnifiedResult(detected.Url, $"https://m.weibo.cn/detail/{weiboId}", work, useProxyForMedia: false);
    }

    private async Task<DouyinParseResult> ParseKuaishouAsync(DetectedPlatformLink detected, string? cookieHeader, CancellationToken ct)
    {
        using var noRedirClient = NetworkSplitPolicy.CreateDirectHttpClient(TimeSpan.FromSeconds(18), allowAutoRedirect: false);

        var pageUrl = await ExpandRedirectChainSafeAsync(
            noRedirClient, detected.Url, DouyinScripts.UaIphone, GalleryPlatform.Kuaishou, ct);
        pageUrl = pageUrl.Replace("/fw/long-video/", "/fw/photo/", StringComparison.OrdinalIgnoreCase);

        if (!Uri.TryCreate(pageUrl, UriKind.Absolute, out var pageUri) ||
            !NetworkSplitPolicy.IsAllowedPlatformHost(GalleryPlatform.Kuaishou, pageUri, requireHttps: false))
        {
            throw new InvalidOperationException("快手短链跳转到非受信任域名，已中止请求。");
        }
        if (pageUri.Scheme.Equals(Uri.UriSchemeHttp, StringComparison.OrdinalIgnoreCase))
        {
            pageUrl = new UriBuilder(pageUri) { Scheme = Uri.UriSchemeHttps, Port = -1 }.Uri.ToString();
        }

        _logger.Info("DIRECT/KS", $"请求快手作品页 {pageUrl}");
        var headers = new Dictionary<string, string>
        {
            ["User-Agent"] = DouyinScripts.UaIphone,
            ["Referer"] = "https://v.kuaishou.com/"
        };
        var (finalUrl, html) = await GetStringWithSafeRedirectsAsync(
            noRedirClient, pageUrl, headers, GalleryPlatform.Kuaishou, cookieHeader, ct);
        var workId = string.IsNullOrWhiteSpace(detected.Id)
            ? DateTimeOffset.UtcNow.ToUnixTimeSeconds().ToString()
            : detected.Id;
        var work = MultiPlatformPayloadParser.ParseKuaishouInitStateHtml(workId, html);
        return ToUnifiedResult(detected.Url, finalUrl, work, useProxyForMedia: false);
    }

    private async Task<DouyinParseResult> ParsePixivAsync(
        DetectedPlatformLink detected,
        bool useProxy,
        string? proxyAddress,
        string? ffmpegPath,
        string? previewCacheDir,
        CancellationToken ct)
    {
        using var client = CreatePixivHttpClient(useProxy, proxyAddress);
        var headers = new Dictionary<string, string>
        {
            ["User-Agent"] = DouyinScripts.UaChrome,
            ["Referer"] = "https://www.pixiv.net/",
            ["Accept"] = "application/json"
        };

        var illustUrl = $"https://www.pixiv.net/ajax/illust/{detected.Id}";
        var pagesUrl = $"https://www.pixiv.net/ajax/illust/{detected.Id}/pages";
        _logger.Info(useProxy ? "PROXY/PIXIV" : "DIRECT/PIXIV", $"请求 Pixiv ajax {illustUrl}");

        var (_, illustJson) = await GetStringDirectAsync(client, illustUrl, headers, ct);
        var isUgoira = MultiPlatformPayloadParser.DetectPixivIllustType(illustJson) == 2;
        var (_, pagesJson) = await GetStringDirectAsync(client, pagesUrl, headers, ct);
        var work = MultiPlatformPayloadParser.ParsePixivAjaxJson(detected.Id, illustJson, pagesJson, allowUgoira: isUgoira);

        string? assembledUgoiraMp4 = null;
        if (isUgoira)
        {
            var assembled = await TryAssemblePixivUgoiraAsync(client, detected.Id, headers, ffmpegPath, previewCacheDir, ct);
            if (!string.IsNullOrWhiteSpace(assembled.Mp4Path))
            {
                assembledUgoiraMp4 = assembled.Mp4Path;
                var cover = work.Pages.FirstOrDefault()?.ImageUrl ?? work.CoverUrl;
                work = work with
                {
                    Pages = [new ParsedGalleryMedia(cover, string.Empty)],
                    Notice = "已由 FFmpeg 将 Pixiv 动图（Ugoira）帧包合成为本地 MP4，可直接预览、保存或导出 GIF。"
                };
            }
            else
            {
                work = work with
                {
                    Notice = assembled.Notice ?? "检测到 Pixiv 动图（Ugoira），但未合成动画（需 FFmpeg），当前仅展示静态封面。"
                };
            }
        }

        var result = ToUnifiedResult(detected.Url, $"https://www.pixiv.net/artworks/{detected.Id}", work, useProxyForMedia: useProxy);
        if (!string.IsNullOrWhiteSpace(assembledUgoiraMp4) && result.Pages.Count > 0 && File.Exists(assembledUgoiraMp4))
        {
            result.Pages[0].LocalMotionFile = assembledUgoiraMp4;
        }
        return result;
    }

    private async Task<(string? Mp4Path, string? Notice)> TryAssemblePixivUgoiraAsync(
        HttpClient client,
        string workId,
        IReadOnlyDictionary<string, string> headers,
        string? ffmpegPath,
        string? previewCacheDir,
        CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(ffmpegPath) || !File.Exists(ffmpegPath) || string.IsNullOrWhiteSpace(previewCacheDir))
        {
            return (null, "检测到 Pixiv 动图（Ugoira），缺少 FFmpeg 无法合成 MP4，当前仅展示静态封面。");
        }

        var safeWorkId = SaveArchivePolicy.SanitizePathSegment(workId, "ugoira", maxLength: 32);
        Directory.CreateDirectory(previewCacheDir);
        var finalMp4 = Path.Combine(previewCacheDir, AudioMediaGuard.BuildPixivUgoiraCacheFileName(workId));
        if (File.Exists(finalMp4))
        {
            if (AudioMediaGuard.IsValidMotionVideoFile(finalMp4))
            {
                return (finalMp4, null);
            }
            if (AudioMediaGuard.IsPathInsideDirectory(finalMp4, previewCacheDir))
            {
                try { File.Delete(finalMp4); } catch { }
            }
        }

        var workDir = Path.Combine(Path.GetTempPath(), $"XiaoPangUgoira_{safeWorkId}_{Guid.NewGuid():N}");
        Directory.CreateDirectory(workDir);
        Process? proc = null;
        try
        {
            var metaUrl = $"https://www.pixiv.net/ajax/illust/{safeWorkId}/ugoira_meta";
            var (_, metaJson) = await GetStringDirectAsync(client, metaUrl, headers, ct);
            var meta = PixivUgoiraPlanner.ParseUgoiraMetaJson(metaJson);

            var zipPath = Path.Combine(workDir, "frames.zip");
            using (var req = new HttpRequestMessage(HttpMethod.Get, meta.ZipUrl))
            {
                foreach (var kv in headers) req.Headers.TryAddWithoutValidation(kv.Key, kv.Value);
                using var resp = await client.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
                resp.EnsureSuccessStatusCode();
                if (resp.Content.Headers.ContentLength is > MaxUgoiraZipBytes)
                {
                    throw new InvalidDataException("Pixiv Ugoira 帧包体积超出安全上限。");
                }
                await using var netStream = await resp.Content.ReadAsStreamAsync(ct);
                await using var fileStream = File.Create(zipPath);
                var buf = new byte[81920];
                long totalZipBytes = 0;
                int read;
                while ((read = await netStream.ReadAsync(buf, ct)) > 0)
                {
                    totalZipBytes += read;
                    if (totalZipBytes > MaxUgoiraZipBytes)
                    {
                        throw new InvalidDataException("Pixiv Ugoira 帧包下载超出安全上限。");
                    }
                    await fileStream.WriteAsync(buf.AsMemory(0, read), ct);
                }
            }

            var framesDir = Path.Combine(workDir, "frames");
            Directory.CreateDirectory(framesDir);
            var fullFramesDirWithSep = Path.GetFullPath(framesDir).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)
                + Path.DirectorySeparatorChar;
            using (var archive = ZipFile.OpenRead(zipPath))
            {
                if (archive.Entries.Count > MaxUgoiraEntries)
                {
                    throw new InvalidDataException("Pixiv Ugoira 帧数量超出安全上限。");
                }

                long totalExtracted = 0;
                var copyBuf = new byte[65536];
                foreach (var entry in archive.Entries)
                {
                    ct.ThrowIfCancellationRequested();
                    if (string.IsNullOrEmpty(entry.Name) || !PixivUgoiraPlanner.IsSafeSingleSegmentName(entry.FullName))
                        continue;
                    var dest = Path.GetFullPath(Path.Combine(fullFramesDirWithSep, entry.FullName));
                    if (!dest.StartsWith(fullFramesDirWithSep, StringComparison.OrdinalIgnoreCase)) continue;

                    await using var entryStream = entry.Open();
                    await using var outStream = File.Create(dest);
                    int read;
                    while ((read = await entryStream.ReadAsync(copyBuf, ct)) > 0)
                    {
                        totalExtracted += read;
                        if (totalExtracted > MaxUgoiraExtractedBytes)
                        {
                            throw new InvalidDataException("Pixiv Ugoira 解压体积超出安全上限。");
                        }
                        await outStream.WriteAsync(copyBuf.AsMemory(0, read), ct);
                    }
                }
            }

            var concatPath = Path.Combine(framesDir, "frames.ffconcat");
            var manifest = PixivUgoiraPlanner.BuildFfconcatManifest(meta.Frames);
            await File.WriteAllTextAsync(concatPath, manifest, new UTF8Encoding(false), ct);

            var tmpMp4 = Path.Combine(workDir, "out.mp4");
            var psi = new ProcessStartInfo
            {
                FileName = ffmpegPath,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true,
                StandardErrorEncoding = Encoding.UTF8
            };
            foreach (var arg in PixivUgoiraPlanner.BuildMp4EncodeArguments(concatPath, tmpMp4))
            {
                psi.ArgumentList.Add(arg);
            }

            proc = Process.Start(psi) ?? throw new InvalidOperationException("无法启动 FFmpeg 合成 Ugoira。");
            using var cancelReg = ct.Register(() =>
            {
                try { if (!proc.HasExited) proc.Kill(entireProcessTree: true); } catch { }
            });
            var stderrTask = proc.StandardError.ReadToEndAsync(ct);
            await proc.WaitForExitAsync(ct);
            _ = await stderrTask;

            if (proc.ExitCode != 0 || !File.Exists(tmpMp4) || new FileInfo(tmpMp4).Length == 0 ||
                !AudioMediaGuard.IsValidMotionVideoFile(tmpMp4))
            {
                return (null, "Pixiv 动图（Ugoira）合成失败，已回退展示静态封面。");
            }

            var finalDir = Path.GetDirectoryName(finalMp4)!;
            Directory.CreateDirectory(finalDir);
            var stagedMp4 = Path.Combine(finalDir, $".{Guid.NewGuid():N}.ugoira.tmp");
            try
            {
                File.Copy(tmpMp4, stagedMp4, overwrite: true);
                File.Move(stagedMp4, finalMp4, overwrite: true);
            }
            finally
            {
                try { if (File.Exists(stagedMp4)) File.Delete(stagedMp4); } catch { }
            }
            return (finalMp4, null);
        }
        catch (OperationCanceledException) { throw; }
        catch (Exception ex)
        {
            _logger.Warn("PIXIV/UGOIRA", $"合成动图失败：{ex.Message}");
            return (null, "Pixiv 动图（Ugoira）合成失败，已回退展示静态封面。");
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
                        proc.WaitForExit(3000);
                    }
                }
                catch { }
                proc.Dispose();
            }
            try { if (Directory.Exists(workDir)) Directory.Delete(workDir, recursive: true); } catch { }
        }
    }

    private DouyinParseResult ToUnifiedResult(
        string inputUrl,
        string targetUrl,
        ParsedGalleryWork work,
        bool useProxyForMedia)
    {
        var pages = work.Pages
            .Select((m, idx) =>
            {
                var safeMotion = AudioMediaGuard.IsAudioExtension(m.MotionUrl) ? string.Empty : m.MotionUrl;
                var isStandaloneVideo = string.IsNullOrWhiteSpace(m.ImageUrl) && !string.IsNullOrWhiteSpace(safeMotion);
                return new DouyinPageItem(idx + 1, m.ImageUrl, safeMotion, isStandaloneVideo: isStandaloneVideo);
            })
            .Where(p => p.HasImage || p.HasMotion)
            .ToList();

        if (pages.Count == 0 &&
            !string.IsNullOrWhiteSpace(work.SingleVideoUrl) &&
            !AudioMediaGuard.IsAudioExtension(work.SingleVideoUrl))
        {
            var previewImg = !string.IsNullOrWhiteSpace(work.CoverUrl) ? work.CoverUrl : string.Empty;
            pages.Add(new DouyinPageItem(1, previewImg, work.SingleVideoUrl, isStandaloneVideo: true));
        }

        if (pages.Count == 0)
        {
            throw new InvalidOperationException($"未能从{GalleryPlatformMeta.GetDisplayName(work.Platform)}提取到图片或视频。");
        }

        return new DouyinParseResult(
            WorkId: work.WorkId,
            OriginalInputUrl: inputUrl,
            TargetPageUrl: targetUrl,
            Title: work.Title,
            Desc: work.Title,
            Author: work.Author,
            Source: DouyinImageSource.Ssr,
            SsrStatus: GalleryPlatformMeta.GetKey(work.Platform),
            IsIncomplete: false,
            Notice: work.Notice,
            Pages: pages,
            Platform: work.Platform,
            MediaHeaders: work.MediaHeaders,
            UseProxyForMedia: useProxyForMedia);
    }

    internal static HttpClient CreatePixivHttpClient(bool useProxy, string? proxyAddress)
    {
        if (useProxy && !string.IsNullOrWhiteSpace(proxyAddress))
        {
            var (ok, cfg, err) = NetworkSplitPolicy.ValidateProxyAddress(proxyAddress);
            if (!ok || cfg is null)
            {
                throw new InvalidOperationException($"Pixiv 代理地址无效：{err}");
            }

            var handler = new HttpClientHandler
            {
                Proxy = new WebProxy(cfg.ProxyUri),
                UseProxy = true,
                AllowAutoRedirect = true,
                AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate
            };
            return new HttpClient(handler, disposeHandler: true)
            {
                Timeout = TimeSpan.FromSeconds(25)
            };
        }

        return NetworkSplitPolicy.CreateDirectHttpClient(TimeSpan.FromSeconds(25), allowAutoRedirect: true);
    }

    private async Task<string> ExpandRedirectChainSafeAsync(
        HttpClient noRedirectClient,
        string url,
        string userAgent,
        GalleryPlatform platform,
        CancellationToken ct)
    {
        var current = url;
        for (int hop = 0; hop < MaxSafeRedirectHops; hop++)
        {
            if (!Uri.TryCreate(current, UriKind.Absolute, out var currentUri) ||
                !NetworkSplitPolicy.IsAllowedPlatformHost(platform, currentUri, requireHttps: false))
            {
                throw new InvalidOperationException("短链跳转到非受信任域名，已中止展开。");
            }

            using var req = new HttpRequestMessage(HttpMethod.Get, currentUri);
            req.Headers.TryAddWithoutValidation("User-Agent", userAgent);
            using var resp = await noRedirectClient.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
            var status = (int)resp.StatusCode;
            var location = resp.Headers.Location?.ToString();
            _logger.Info("DIRECT/HTTP", $"短链展开 HTTP {status} {LogSanitizer.SanitizeUrl(current)} -> {(location is null ? "<none>" : LogSanitizer.SanitizeUrl(location))}");

            if (status is < 300 or > 399 || string.IsNullOrWhiteSpace(location))
            {
                break;
            }

            if (!Uri.TryCreate(currentUri, location, out var nextUri) ||
                !NetworkSplitPolicy.IsAllowedPlatformHost(platform, nextUri, requireHttps: false))
            {
                throw new InvalidOperationException("短链重定向目标不在受信任平台域名内，已中止展开。");
            }

            current = nextUri.ToString();
            var detected = PlatformLinkDetector.TryDetect(current);
            if (detected is not null && !detected.IsShortLink && !string.IsNullOrWhiteSpace(detected.Id))
            {
                break;
            }
        }

        return current;
    }

    private Task<(string FinalUrl, string Body)> GetStringWithSafeRedirectsAsync(
        HttpClient noRedirectClient,
        string url,
        IReadOnlyDictionary<string, string> headers,
        GalleryPlatform platform,
        string? cookieHeader,
        CancellationToken ct) =>
        TransientHttpRetry.ExecuteIdempotentAsync(async token =>
        {
            var current = url;
            for (int hop = 0; hop <= MaxSafeRedirectHops; hop++)
            {
                if (!Uri.TryCreate(current, UriKind.Absolute, out var currentUri) ||
                    !NetworkSplitPolicy.IsAllowedPlatformHost(platform, currentUri, requireHttps: false))
                {
                    throw new InvalidOperationException("请求目标不在受信任平台域名内，已中止。");
                }

                using var req = new HttpRequestMessage(HttpMethod.Get, currentUri);
                foreach (var kv in headers)
                {
                    if (kv.Key.Equals("Cookie", StringComparison.OrdinalIgnoreCase)) continue;
                    req.Headers.TryAddWithoutValidation(kv.Key, kv.Value);
                }

                if (!string.IsNullOrWhiteSpace(cookieHeader) &&
                    NetworkSplitPolicy.IsAllowedPlatformHost(platform, currentUri, requireHttps: true, forCookie: true))
                {
                    req.Headers.TryAddWithoutValidation("Cookie", cookieHeader);
                }

                using var resp = await noRedirectClient.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, token);
                var status = (int)resp.StatusCode;
                if (status is >= 300 and <= 399 && resp.Headers.Location is not null)
                {
                    if (hop == MaxSafeRedirectHops)
                    {
                        throw new InvalidOperationException("重定向次数过多，已中止请求。");
                    }

                    if (!Uri.TryCreate(currentUri, resp.Headers.Location, out var nextUri) ||
                        !NetworkSplitPolicy.IsAllowedPlatformHost(platform, nextUri, requireHttps: false))
                    {
                        throw new InvalidOperationException("站点跳转到非受信任域名，已中止以防 Cookie 泄露。");
                    }

                    current = nextUri.ToString();
                    if (platform == GalleryPlatform.Xiaohongshu && IsXhsLoginWall(current))
                    {
                        return (current, string.Empty);
                    }
                    continue;
                }

                if (!resp.IsSuccessStatusCode)
                {
                    throw new HttpRequestException($"请求失败（HTTP {status}）：{LogSanitizer.SanitizeUrl(current)}", null, resp.StatusCode);
                }

                var body = await resp.Content.ReadAsStringAsync(token);
                return (current, body);
            }

            throw new InvalidOperationException("重定向次数过多，已中止请求。");
        }, ct);

    private static Task<(string FinalUrl, string Body)> GetStringDirectAsync(
        HttpClient client,
        string url,
        IReadOnlyDictionary<string, string> headers,
        CancellationToken ct) =>
        TransientHttpRetry.ExecuteIdempotentAsync(async token =>
        {
            using var req = new HttpRequestMessage(HttpMethod.Get, url);
            foreach (var kv in headers)
            {
                req.Headers.TryAddWithoutValidation(kv.Key, kv.Value);
            }

            using var resp = await client.SendAsync(req, HttpCompletionOption.ResponseContentRead, token);
            if (!resp.IsSuccessStatusCode)
            {
                throw new HttpRequestException($"请求失败（HTTP {(int)resp.StatusCode}）：{LogSanitizer.SanitizeUrl(url)}", null, resp.StatusCode);
            }

            var body = await resp.Content.ReadAsStringAsync(token);
            var finalUrl = resp.RequestMessage?.RequestUri?.ToString() ?? url;
            return (finalUrl, body);
        }, ct);

    private static bool IsXhsLoginWall(string url) =>
        url.Contains("/login", StringComparison.OrdinalIgnoreCase) ||
        url.Contains("website-login", StringComparison.OrdinalIgnoreCase) ||
        url.Contains("captcha", StringComparison.OrdinalIgnoreCase);
}
