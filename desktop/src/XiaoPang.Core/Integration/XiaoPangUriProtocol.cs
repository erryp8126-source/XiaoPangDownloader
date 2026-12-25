using XiaoPang.Core.Network;

namespace XiaoPang.Core.Integration;

/// <summary>
/// Parses and builds custom xiaopang:// launch URIs for browser one-click handoff
/// and generates a lightweight Tampermonkey / Violentmonkey userscript.
/// </summary>
public static class XiaoPangUriProtocol
{
    public const string Scheme = "xiaopang";
    public const int MaxUriLength = 4096;

    public static bool TryParseLaunchUri(string? rawUri, out string? targetUrl, out string? error)
    {
        targetUrl = null;
        error = null;

        if (string.IsNullOrWhiteSpace(rawUri))
        {
            error = "协议链接为空。";
            return false;
        }

        var trimmed = rawUri.Trim().Trim('"');
        if (trimmed.Length > MaxUriLength)
        {
            error = "协议链接长度超限。";
            return false;
        }

        if (trimmed.IndexOfAny(['\r', '\n', '\0']) >= 0)
        {
            error = "协议链接包含非法控制字符。";
            return false;
        }

        if (!Uri.TryCreate(trimmed, UriKind.Absolute, out var uri) ||
            !uri.Scheme.Equals(Scheme, StringComparison.OrdinalIgnoreCase))
        {
            error = "不是有效的 xiaopang:// 协议链接。";
            return false;
        }

        var action = uri.Host.Trim().ToLowerInvariant();
        if (action is not ("parse" or "open" or ""))
        {
            error = $"不支持的协议动作：{action}";
            return false;
        }

        string? decodedTarget = null;
        foreach (var pair in uri.Query.TrimStart('?').Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            var kv = pair.Split('=', 2);
            if (kv.Length == 2 && kv[0].Equals("url", StringComparison.OrdinalIgnoreCase))
            {
                try
                {
                    decodedTarget = Uri.UnescapeDataString(kv[1].Replace('+', ' ')).Trim();
                }
                catch (UriFormatException)
                {
                    error = "协议链接的 url 参数编码无效。";
                    return false;
                }
                break;
            }
        }

        if (string.IsNullOrWhiteSpace(decodedTarget))
        {
            error = "协议链接缺少 url 参数。";
            return false;
        }

        if (!NetworkSplitPolicy.IsPublicHttpUrl(decodedTarget))
        {
            error = "目标链接仅支持合法的公网 http:// 或 https:// 地址。";
            return false;
        }

        targetUrl = decodedTarget;
        return true;
    }

    public static string BuildLaunchUri(string targetUrl)
    {
        if (string.IsNullOrWhiteSpace(targetUrl) ||
            !Uri.TryCreate(targetUrl.Trim(), UriKind.Absolute, out var uri) ||
            (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps) ||
            string.IsNullOrWhiteSpace(uri.Host))
        {
            throw new ArgumentException("Target URL must be a valid HTTP(S) URL.", nameof(targetUrl));
        }

        return $"{Scheme}://parse?url={Uri.EscapeDataString(targetUrl.Trim())}";
    }

    public static string BuildUserscript() =>
        """
        // ==UserScript==
        // @name         发送到小庞下载器
        // @namespace    https://github.com/erryp8126-source/XiaoPangDownloader
        // @version      0.5.0
        // @description  在抖音、小红书、微博、快手、Pixiv、X、YouTube、B站 页面右下角添加一键发送到小庞下载器桌面端按钮
        // @match        https://www.douyin.com/*
        // @match        https://www.xiaohongshu.com/*
        // @match        https://weibo.com/*
        // @match        https://m.weibo.cn/*
        // @match        https://www.kuaishou.com/*
        // @match        https://www.pixiv.net/*
        // @match        https://x.com/*
        // @match        https://twitter.com/*
        // @match        https://www.youtube.com/*
        // @match        https://www.bilibili.com/*
        // @grant        none
        // ==/UserScript==

        (function () {
          'use strict';
          if (document.getElementById('xiaopang-send-btn')) return;
          const btn = document.createElement('button');
          btn.id = 'xiaopang-send-btn';
          btn.textContent = '发送到小庞';
          Object.assign(btn.style, {
            position: 'fixed',
            right: '18px',
            bottom: '22px',
            zIndex: '2147483647',
            padding: '8px 14px',
            borderRadius: '999px',
            border: 'none',
            background: '#E34D34',
            color: '#FFFFFF',
            fontSize: '13px',
            fontWeight: '600',
            cursor: 'pointer',
            boxShadow: '0 4px 14px rgba(0,0,0,0.22)'
          });
          btn.addEventListener('click', () => {
            const target = encodeURIComponent(window.location.href);
            window.location.href = 'xiaopang://parse?url=' + target;
          });
          document.body.appendChild(btn);
        })();
        """;
}
