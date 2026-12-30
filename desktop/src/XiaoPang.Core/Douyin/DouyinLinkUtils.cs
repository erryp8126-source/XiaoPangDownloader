/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
 * Ported to C# (.NET 8 Windows Desktop Prototype) from YunX VideoLinkParser / DouyinParser.kt.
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

using System.Text.RegularExpressions;

namespace XiaoPang.Core.Douyin;

public sealed record DetectedDouyinLink(
    string Kind,
    string Id,
    string Url,
    bool IsShortLink);

public static class DouyinLinkUtils
{
    private static readonly Regex HttpUrlRegex = new(
        @"https?://[^\s\u3000""'<>()（）【】\[\]]+",
        RegexOptions.IgnoreCase | RegexOptions.Compiled);

    private static readonly Regex DouyinPathRegex = new(
        @"/(?:share/)?(video|note|slides)/(\d+)",
        RegexOptions.IgnoreCase | RegexOptions.Compiled);

    private static readonly Regex ModalIdRegex = new(
        @"[?&]modal_id=(\d+)",
        RegexOptions.IgnoreCase | RegexOptions.Compiled);

    public static string? ExtractFirstUrl(string? input)
    {
        if (string.IsNullOrWhiteSpace(input))
        {
            return null;
        }

        var match = HttpUrlRegex.Match(input);
        if (!match.Success)
        {
            return null;
        }

        return match.Value.TrimEnd('.', ',', ';', ':', '!', '?', '。', '，', '；', '：', '！', '？');
    }

    public static bool IsDouyinHost(string? host)
    {
        if (string.IsNullOrWhiteSpace(host))
        {
            return false;
        }

        var h = host.Trim().ToLowerInvariant();
        return h == "douyin.com" || h.EndsWith(".douyin.com", StringComparison.Ordinal)
            || h == "iesdouyin.com" || h.EndsWith(".iesdouyin.com", StringComparison.Ordinal);
    }

    public static DetectedDouyinLink? TryParseDouyinLink(string? textOrUrl)
    {
        var url = ExtractFirstUrl(textOrUrl);
        if (url is null || !Uri.TryCreate(url, UriKind.Absolute, out var uri) || !IsDouyinHost(uri.Host))
        {
            return null;
        }

        if (uri.Host.Equals("v.douyin.com", StringComparison.OrdinalIgnoreCase))
        {
            return new DetectedDouyinLink(Kind: "short", Id: string.Empty, Url: url, IsShortLink: true);
        }

        var pathMatch = DouyinPathRegex.Match(uri.AbsolutePath);
        if (pathMatch.Success)
        {
            var kind = pathMatch.Groups[1].Value.ToLowerInvariant();
            if (kind == "slides" || uri.Query.Contains("is_slides=1", StringComparison.OrdinalIgnoreCase))
            {
                kind = "slides";
            }

            return new DetectedDouyinLink(
                Kind: kind,
                Id: pathMatch.Groups[2].Value,
                Url: url,
                IsShortLink: false);
        }

        var modalMatch = ModalIdRegex.Match(uri.Query);
        if (modalMatch.Success)
        {
            var kind = uri.Query.Contains("is_slides=1", StringComparison.OrdinalIgnoreCase) ? "slides" : "video";
            return new DetectedDouyinLink(
                Kind: kind,
                Id: modalMatch.Groups[1].Value,
                Url: url,
                IsShortLink: false);
        }

        return null;
    }

    private static readonly HashSet<string> WindowsReservedDeviceNames = new(StringComparer.OrdinalIgnoreCase)
    {
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    };

    public static string SanitizeFileName(string? title, string fallback)
    {
        var cleaned = (title ?? string.Empty).Trim();
        if (!string.IsNullOrEmpty(cleaned))
        {
            var invalid = Path.GetInvalidFileNameChars();
            cleaned = new string(cleaned.Select(ch => invalid.Contains(ch) || char.IsControl(ch) ? '_' : ch).ToArray());
            cleaned = Regex.Replace(cleaned, @"\s+", " ").Trim().Trim('.');
            if (cleaned.Length > 80)
            {
                cleaned = cleaned[..80].Trim().Trim('.');
            }
            if (!string.IsNullOrWhiteSpace(cleaned))
            {
                var dotIdx = cleaned.IndexOf('.');
                var stemBeforeDot = dotIdx >= 0 ? cleaned[..dotIdx].TrimEnd() : cleaned;
                if (WindowsReservedDeviceNames.Contains(stemBeforeDot))
                {
                    cleaned = "_" + cleaned;
                }
            }
        }

        return string.IsNullOrWhiteSpace(cleaned) ? fallback : cleaned;
    }

    public static string GuessImageExtension(string? url)
    {
        if (string.IsNullOrWhiteSpace(url))
        {
            return ".jpg";
        }

        var pathOnly = url.Split('?')[0].ToLowerInvariant();
        if (pathOnly.Contains(".webp", StringComparison.Ordinal)) return ".webp";
        if (pathOnly.Contains(".png", StringComparison.Ordinal)) return ".png";
        if (pathOnly.Contains(".jpeg", StringComparison.Ordinal) || pathOnly.Contains(".jpg", StringComparison.Ordinal)) return ".jpg";
        return ".jpg";
    }
}
