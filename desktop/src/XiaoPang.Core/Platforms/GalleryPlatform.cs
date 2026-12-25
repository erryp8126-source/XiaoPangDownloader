/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
 * Ported to C# (.NET 8 Windows Desktop) from YunX VideoPlatform.kt & VideoLinkRules.kt.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

namespace XiaoPang.Core.Platforms;

public enum GalleryPlatform
{
    Douyin,
    Xiaohongshu,
    Weibo,
    Kuaishou,
    Pixiv,
    X
}

public sealed record DetectedPlatformLink(
    GalleryPlatform Platform,
    string Kind,
    string Id,
    string Url,
    bool IsShortLink = false);

public static class GalleryPlatformMeta
{
    public static string GetKey(GalleryPlatform platform) => platform switch
    {
        GalleryPlatform.Douyin => "douyin",
        GalleryPlatform.Xiaohongshu => "xhs",
        GalleryPlatform.Weibo => "weibo",
        GalleryPlatform.Kuaishou => "kuaishou",
        GalleryPlatform.Pixiv => "pixiv",
        GalleryPlatform.X => "x",
        _ => "gallery"
    };

    public static string GetDisplayName(GalleryPlatform platform) => platform switch
    {
        GalleryPlatform.Douyin => "抖音",
        GalleryPlatform.Xiaohongshu => "小红书",
        GalleryPlatform.Weibo => "微博",
        GalleryPlatform.Kuaishou => "快手",
        GalleryPlatform.Pixiv => "Pixiv",
        GalleryPlatform.X => "X",
        _ => "图文"
    };

    public static string GetRouteHint(GalleryPlatform platform) => platform switch
    {
        GalleryPlatform.Douyin => "抖音直连",
        GalleryPlatform.Xiaohongshu => "小红书直连",
        GalleryPlatform.Weibo => "微博直连",
        GalleryPlatform.Kuaishou => "快手直连",
        GalleryPlatform.Pixiv => "Pixiv 图集",
        GalleryPlatform.X => "X 图文",
        _ => "图文直连"
    };

    public static bool UsesConfiguredProxy(GalleryPlatform platform) =>
        platform is GalleryPlatform.Pixiv or GalleryPlatform.X;
}
