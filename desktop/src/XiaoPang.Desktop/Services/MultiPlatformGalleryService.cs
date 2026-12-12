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

using System.Net;
using System.Net.Http;
using System.Text;
using XiaoPang.Core.Douyin;
using XiaoPang.Core.Logging;
using XiaoPang.Core.Network;
using XiaoPang.Core.Platforms;

namespace XiaoPang.Desktop.Services;

/// <summary>
/// 小红书 / 微博 / 快手 / Pixiv 桌面解析服务：统一转为 DouyinParseResult 复用画廊预览与队列保存。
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
        CancellationToken ct = default)
    {
        return detected.Platform switch
        {
            GalleryPlatform.Xiaohongshu => await ParseXiaohongshuAsync(detected, ct),
            GalleryPlatform.Weibo => await ParseWeiboAsync(detected, ct),
            GalleryPlatform.Kuaishou => await ParseKuaishouAsync(detected, ct),
            GalleryPlatform.Pixiv => await ParsePixivAsync(detected, useProxyForPixiv, proxyAddress, ct),
            _ => throw new NotSupportedException($"暂不支持直接通过 HTTP 解析平台：{detected.Platform}")
        };
    }

    private async Task<DouyinParseResult> ParseXiaohongshuAsync(DetectedPlatformLink detected, CancellationToken ct)
    {
        using var client = NetworkSplitPolicy.CreateDirectHttpClient(TimeSpan.FromSeconds(20), allowAutoRedirect: true);

        var targetLink = detected;
        if (detected.IsShortLink)
        {
            var expanded = await ExpandRedirectOnceAsync(client, detected.Url, DouyinScripts.UaIphone, ct);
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

        // 先尝试 explore（桌面 UA），失败再回退 discovery（iOS UA + XHR）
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
            var (finalUrl, html) = await GetStringDirectAsync(client, exploreUrl, exploreHeaders, ct);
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
            var (finalUrl, html) = await GetStringDirectAsync(client, discUrl, discHeaders, ct);
            if (IsXhsLoginWall(finalUrl))
            {
                throw new InvalidOperationException("小红书该笔记触发登录校验，当前无法匿名读取。");
            }
            work = MultiPlatformPayloadParser.ParseXhsInitialStateHtml(targetLink.Id, html);
        }

        if (work.Pages.Count > 0)
        {
            var (resolvedPages, fallbackCount) = await ResolveXhsWatermarkFreeAsync(client, work.Pages, work.MediaHeaders, ct);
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

    private async Task<DouyinParseResult> ParseWeiboAsync(DetectedPlatformLink detected, CancellationToken ct)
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

    private async Task<DouyinParseResult> ParseKuaishouAsync(DetectedPlatformLink detected, CancellationToken ct)
    {
        using var client = NetworkSplitPolicy.CreateDirectHttpClient(TimeSpan.FromSeconds(18), allowAutoRedirect: true);
        using var noRedirClient = NetworkSplitPolicy.CreateDirectHttpClient(TimeSpan.FromSeconds(12), allowAutoRedirect: false);

        var pageUrl = await ExpandRedirectOnceAsync(noRedirClient, detected.Url, DouyinScripts.UaIphone, ct);
        pageUrl = pageUrl.Replace("/fw/long-video/", "/fw/photo/", StringComparison.OrdinalIgnoreCase);

        _logger.Info("DIRECT/KS", $"请求快手作品页 {pageUrl}");
        var headers = new Dictionary<string, string>
        {
            ["User-Agent"] = DouyinScripts.UaIphone,
            ["Referer"] = "https://v.kuaishou.com/"
        };
        var (finalUrl, html) = await GetStringDirectAsync(client, pageUrl, headers, ct);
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
        var (_, pagesJson) = await GetStringDirectAsync(client, pagesUrl, headers, ct);
        var work = MultiPlatformPayloadParser.ParsePixivAjaxJson(detected.Id, illustJson, pagesJson);
        return ToUnifiedResult(detected.Url, $"https://www.pixiv.net/artworks/{detected.Id}", work, useProxyForMedia: useProxy);
    }

    private DouyinParseResult ToUnifiedResult(
        string inputUrl,
        string targetUrl,
        ParsedGalleryWork work,
        bool useProxyForMedia)
    {
        var pages = work.Pages
            .Select((m, idx) => new DouyinPageItem(idx + 1, m.ImageUrl, m.MotionUrl))
            .ToList();

        if (pages.Count == 0 && !string.IsNullOrWhiteSpace(work.SingleVideoUrl))
        {
            var previewImg = !string.IsNullOrWhiteSpace(work.CoverUrl) ? work.CoverUrl : string.Empty;
            pages.Add(new DouyinPageItem(1, previewImg, work.SingleVideoUrl));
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

    private async Task<string> ExpandRedirectOnceAsync(
        HttpClient noRedirectClient,
        string url,
        string userAgent,
        CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        req.Headers.TryAddWithoutValidation("User-Agent", userAgent);
        using var resp = await noRedirectClient.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
        var status = (int)resp.StatusCode;
        var location = resp.Headers.Location?.ToString();
        _logger.Info("DIRECT/HTTP", $"短链展开 HTTP {status} {url} -> {location ?? "<none>"}");

        if (status is >= 300 and <= 399 && !string.IsNullOrWhiteSpace(location))
        {
            if (Uri.TryCreate(url, UriKind.Absolute, out var baseUri) &&
                Uri.TryCreate(baseUri, location, out var resolved))
            {
                return resolved.ToString();
            }
            return location;
        }

        return url;
    }

    private static async Task<(string FinalUrl, string Body)> GetStringDirectAsync(
        HttpClient client,
        string url,
        IReadOnlyDictionary<string, string> headers,
        CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        foreach (var kv in headers)
        {
            req.Headers.TryAddWithoutValidation(kv.Key, kv.Value);
        }

        using var resp = await client.SendAsync(req, HttpCompletionOption.ResponseContentRead, ct);
        if (!resp.IsSuccessStatusCode)
        {
            throw new HttpRequestException($"请求失败（HTTP {(int)resp.StatusCode}）：{LogSanitizer.SanitizeUrl(url)}");
        }

        var body = await resp.Content.ReadAsStringAsync(ct);
        var finalUrl = resp.RequestMessage?.RequestUri?.ToString() ?? url;
        return (finalUrl, body);
    }

    private static bool IsXhsLoginWall(string url) =>
        url.Contains("/login", StringComparison.OrdinalIgnoreCase) ||
        url.Contains("website-login", StringComparison.OrdinalIgnoreCase) ||
        url.Contains("captcha", StringComparison.OrdinalIgnoreCase);
}
