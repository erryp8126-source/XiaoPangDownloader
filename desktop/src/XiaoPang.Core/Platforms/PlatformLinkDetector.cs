/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
 * Ported to C# (.NET 8 Windows Desktop) from YunX link-parser VideoLinkRules.kt.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

using System.Text;
using System.Text.RegularExpressions;

namespace XiaoPang.Core.Platforms;

/// <summary>
/// 严格按 URI host 边界识别多平台图文/实况链接（抖音 / 小红书 / 微博 / 快手 / Pixiv）。
/// </summary>
public static partial class PlatformLinkDetector
{
    private const string TrailingPunctuation = "。，,；;)]}\"'、！？…";

    [GeneratedRegex(@"https?://[^\s<>“”「」『』，。；、]+", RegexOptions.IgnoreCase)]
    private static partial Regex UrlRegex();

    private sealed record Rule(GalleryPlatform Platform, string Kind, Regex Regex);

    private static readonly IReadOnlyList<Rule> Rules = new List<Rule>
    {
        // ---------- 抖音 ----------
        new(GalleryPlatform.Douyin, "short", new Regex(@"v\.douyin\.com/[A-Za-z0-9_\-]+", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        new(GalleryPlatform.Douyin, "short", new Regex(@"jx\.douyin\.com/[A-Za-z0-9_\-]+", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        new(GalleryPlatform.Douyin, "video", new Regex(@"(?:www\.)?douyin\.com/(video|note)/(\d{10,})", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        new(GalleryPlatform.Douyin, "video", new Regex(@"douyin\.com/[^\s]*[?&]modal_id=(\d{10,})", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        new(GalleryPlatform.Douyin, "video", new Regex(@"iesdouyin\.com/share/(?:slides|video|note)/(\d{10,})", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        new(GalleryPlatform.Douyin, "video", new Regex(@"m\.douyin\.com/share/(?:slides|video|note)/(\d{10,})", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        new(GalleryPlatform.Douyin, "video", new Regex(@"jingxuan\.douyin\.com/m/(?:slides|video|note)/(\d{10,})", RegexOptions.IgnoreCase | RegexOptions.Compiled)),

        // ---------- 小红书 ----------
        new(GalleryPlatform.Xiaohongshu, "short", new Regex(@"xhslink\.(?:com|cn)/[A-Za-z0-9._?%&+=/#@\-]+", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        new(GalleryPlatform.Xiaohongshu, "note", new Regex(@"xiaohongshu\.com/(?:explore|discovery/item|discovery)/([0-9a-zA-Z]{10,})", RegexOptions.IgnoreCase | RegexOptions.Compiled)),

        // ---------- 快手 ----------
        new(GalleryPlatform.Kuaishou, "short", new Regex(@"v\.kuaishou\.com/[A-Za-z\d._?%&+\-=/#]+", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        new(GalleryPlatform.Kuaishou, "photo", new Regex(@"(?:www\.)?kuaishou\.com/(?:short-video|fw/photo|fw/long-video)/([A-Za-z\d]+)", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        new(GalleryPlatform.Kuaishou, "photo", new Regex(@"(?:www\.)?kuaishou\.com/f/([A-Za-z\d]+)", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        new(GalleryPlatform.Kuaishou, "photo", new Regex(@"(?:v\.m\.)?chenzhongtech\.com/fw/(?:photo|long-video)/([A-Za-z\d]+)", RegexOptions.IgnoreCase | RegexOptions.Compiled)),

        // ---------- 微博 ----------
        new(GalleryPlatform.Weibo, "tv", new Regex(@"weibo\.com/tv/show/\d{4}:\d+\?mid=(\d+)", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        new(GalleryPlatform.Weibo, "fid", new Regex(@"video\.weibo\.com/show\?fid=(\d+:\d+)", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        new(GalleryPlatform.Weibo, "status", new Regex(@"weibo\.cn/(?:status|statuses|detail)/([0-9a-zA-Z]+)", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        new(GalleryPlatform.Weibo, "status", new Regex(@"weibo\.com/\d+/([0-9a-zA-Z]{6,})", RegexOptions.IgnoreCase | RegexOptions.Compiled)),

        // ---------- Pixiv ----------
        new(GalleryPlatform.Pixiv, "artwork", new Regex(@"pixiv\.net/(?:[a-z]{2}/)?artworks/(\d+)", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        new(GalleryPlatform.Pixiv, "artwork", new Regex(@"pixiv\.net/member_illust\.php\?[^\s]*illust_id=(\d+)", RegexOptions.IgnoreCase | RegexOptions.Compiled))
    };

    public static DetectedPlatformLink? TryDetect(string? text)
    {
        if (string.IsNullOrWhiteSpace(text))
        {
            return null;
        }

        var matchUrl = UrlRegex().Match(text.Trim());
        if (!matchUrl.Success)
        {
            return null;
        }

        var url = matchUrl.Value.TrimEnd(TrailingPunctuation.ToCharArray());
        if (!Uri.TryCreate(url, UriKind.Absolute, out var uri) || string.IsNullOrWhiteSpace(uri.Host))
        {
            return null;
        }

        var host = uri.Host.TrimEnd('.');
        var scheme = uri.Scheme.ToLowerInvariant();
        if (scheme != Uri.UriSchemeHttp && scheme != Uri.UriSchemeHttps)
        {
            return null;
        }

        var hostStart = scheme.Length + 3;
        var hostEnd = hostStart + host.Length;
        var candidate = new StringBuilder()
            .Append(scheme)
            .Append("://")
            .Append(host)
            .Append(uri.AbsolutePath)
            .Append(uri.Query)
            .Append(uri.Fragment)
            .ToString();

        foreach (var rule in Rules)
        {
            var m = rule.Regex.Match(candidate, hostStart);
            if (!m.Success)
            {
                continue;
            }

            var start = m.Index;
            if (start >= hostEnd || (start > hostStart && candidate[start - 1] != '.'))
            {
                continue;
            }

            var id = string.Empty;
            for (int g = m.Groups.Count - 1; g >= 1; g--)
            {
                if (!string.IsNullOrWhiteSpace(m.Groups[g].Value))
                {
                    id = m.Groups[g].Value;
                    break;
                }
            }

            var isShort = rule.Kind == "short";
            var colonIdx = url.IndexOf(':');
            var normalizedUrl = colonIdx > 0 ? scheme + url[colonIdx..] : url;

            return new DetectedPlatformLink(
                Platform: rule.Platform,
                Kind: isShort ? "short" : rule.Kind,
                Id: isShort ? string.Empty : id,
                Url: normalizedUrl,
                IsShortLink: isShort);
        }

        return null;
    }
}
