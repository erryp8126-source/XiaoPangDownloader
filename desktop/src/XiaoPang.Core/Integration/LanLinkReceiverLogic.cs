using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using XiaoPang.Core.Douyin;
using XiaoPang.Core.Network;

namespace XiaoPang.Core.Integration;

/// <summary>
/// Pure protocol, token verification, payload extraction, and embedded mobile HTML page builder
/// for the local-LAN phone-to-desktop link receiver.
/// </summary>
public static class LanLinkReceiverLogic
{
    public const int MaxRequestBytes = 16 * 1024;
    public const int DefaultPort = 18766;

    public static string GeneratePairingToken()
    {
        Span<byte> bytes = stackalloc byte[16];
        RandomNumberGenerator.Fill(bytes);
        return Convert.ToHexString(bytes).ToLowerInvariant();
    }

    public static bool VerifyToken(string? provided, string expected)
    {
        if (string.IsNullOrWhiteSpace(provided) || string.IsNullOrWhiteSpace(expected))
        {
            return false;
        }

        var a = Encoding.UTF8.GetBytes(provided.Trim());
        var b = Encoding.UTF8.GetBytes(expected.Trim());
        return a.Length == b.Length && CryptographicOperations.FixedTimeEquals(a, b);
    }

    public static bool TryExtractUrlFromPayload(string? body, string? contentType, out string? url, out string? error)
    {
        url = null;
        error = null;

        if (string.IsNullOrWhiteSpace(body))
        {
            error = "请求体为空。";
            return false;
        }

        if (Encoding.UTF8.GetByteCount(body) > MaxRequestBytes)
        {
            error = "请求体超过大小限制。";
            return false;
        }

        string? rawCandidate = null;
        var trimmed = body.Trim();
        var isJson = (contentType?.Contains("json", StringComparison.OrdinalIgnoreCase) ?? false) || trimmed.StartsWith('{');

        if (isJson)
        {
            try
            {
                using var doc = JsonDocument.Parse(trimmed);
                if (doc.RootElement.ValueKind == JsonValueKind.Object &&
                    doc.RootElement.TryGetProperty("url", out var urlEl) &&
                    urlEl.ValueKind == JsonValueKind.String)
                {
                    rawCandidate = urlEl.GetString();
                }
            }
            catch (JsonException)
            {
                error = "JSON 格式无效。";
                return false;
            }
        }
        else if (trimmed.Contains("url=", StringComparison.OrdinalIgnoreCase))
        {
            foreach (var part in trimmed.Split('&', StringSplitOptions.RemoveEmptyEntries))
            {
                var kv = part.Split('=', 2);
                if (kv.Length == 2 && kv[0].Equals("url", StringComparison.OrdinalIgnoreCase))
                {
                    try
                    {
                        rawCandidate = Uri.UnescapeDataString(kv[1].Replace('+', ' '));
                    }
                    catch (UriFormatException)
                    {
                        error = "表单参数编码无效。";
                        return false;
                    }
                    break;
                }
            }
        }
        else
        {
            rawCandidate = trimmed;
        }

        var extracted = DouyinLinkUtils.ExtractFirstUrl(rawCandidate);
        if (!NetworkSplitPolicy.IsPublicHttpUrl(extracted))
        {
            error = "未找到合法的公网 http:// 或 https:// 链接。";
            return false;
        }

        url = extracted;
        return true;
    }

    public static string FormatLanAddress(string ipv4, int port, string token) =>
        $"http://{ipv4.Trim()}:{port}/?token={Uri.EscapeDataString(token.Trim())}";

    public static string BuildMobilePushPageHtml(string token)
    {
        var safeToken = WebUtility.HtmlEncode(token.Trim());
        var jsToken = JsonSerializer.Serialize(token.Trim());
        return $$"""
        <!doctype html>
        <html lang="zh-CN">
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width,initial-scale=1">
          <title>发送到小庞下载器</title>
          <style>
            body{font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;background:#F3F7F5;color:#0F172A;margin:0;padding:20px}
            .card{max-width:480px;margin:24px auto;background:#fff;border-radius:16px;padding:20px;box-shadow:0 8px 24px rgba(15,23,42,.08)}
            h1{font-size:18px;margin:0 0 8px}
            p{font-size:13px;color:#64748B;margin:0 0 14px;line-height:1.5}
            textarea{width:100%;box-sizing:border-box;min-height:110px;border:1px solid #CBD5E1;border-radius:12px;padding:12px;font-size:14px;resize:vertical}
            button{width:100%;margin-top:12px;height:44px;border:none;border-radius:12px;background:#E34D34;color:#fff;font-size:15px;font-weight:600}
            #st{margin-top:12px;font-size:13px;min-height:20px}
          </style>
        </head>
        <body>
          <div class="card" data-token="{{safeToken}}">
            <h1>发送到电脑 · 小庞下载器</h1>
            <p>粘贴抖音、小红书、微博、快手、Pixiv、X 或视频分享文案，点一下立即送到电脑端解析。</p>
            <textarea id="u" placeholder="粘贴链接或分享文案…"></textarea>
            <button id="b" type="button">发送到电脑小庞</button>
            <div id="st"></div>
          </div>
          <script>
            const tok = {{jsToken}};
            const btn = document.getElementById('b');
            const st = document.getElementById('st');
            const inp = document.getElementById('u');
            btn.onclick = async () => {
              const v = inp.value.trim();
              if (!v) { st.textContent = '请先粘贴链接'; return; }
              btn.disabled = true; st.textContent = '正在发送…';
              try {
                const r = await fetch('/api/send', {
                  method: 'POST',
                  headers: {'Content-Type':'application/json','X-XiaoPang-Token': tok},
                  body: JSON.stringify({url: v})
                });
                const j = await r.json().catch(() => ({}));
                if (r.ok && j.ok) { st.style.color='#15803D'; st.textContent = '已发送到电脑端小庞下载器'; inp.value=''; }
                else { st.style.color='#DC2626'; st.textContent = j.error || ('发送失败 HTTP ' + r.status); }
              } catch (e) { st.style.color='#DC2626'; st.textContent = '连接电脑失败，请确认处于同一局域网'; }
              finally { btn.disabled = false; }
            };
          </script>
        </body>
        </html>
        """;
    }
}
