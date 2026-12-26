/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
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

package com.yunx.app.data.network.video

import com.yunx.app.R
import com.yunx.app.data.download.DownloadPathPolicy
import com.yunx.app.data.network.HttpClients
import com.yunx.app.util.AppStrings
import com.yunx.app.util.DiagnosticLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * 抖音解析器（视频 + 图文/图集）。
 *
 * - **平台**：抖音（`VideoPlatform.DOUYIN`）。
 * - **数据来源手法**：请求 iesdouyin 分享页的 SSR，从 HTML 里抠出 `window._ROUTER_DATA`
 *   （抖音给移动端 Web 的预渲染数据，字段语义见参考实现 `douyin/video.py`），再对视频走
 *   `aweme/v1/play` 端点探测**无水印**直链。
 * - **是否需要登录**：不需要。但抖音要求先带上一枚匿名 `ttwid` Cookie，否则返回验证页
 *   （见 [ensureTtwid]）。
 * - **产出形态**：视频命中 → 单条 [VideoMediaKind.VIDEO] 直链；图文命中 → 多条
 *   [VideoMediaKind.IMAGE] 原图。二者互斥（与参考实现的 `if/elif` 一致）。
 *
 * 已知限制：
 * 1. `slides`（幻灯片 / 动图集）：不再单列一条路 —— `www.douyin.com/video/<id>` 会被抖音 302 到真正的
 *    作品页（图文/动图落到 `/note/<id>`），详情从 SSR 的 `#RENDER_DATA`（`app.videoDetail`）取，
 *    动图资源在 `images[].video.playAddr`（2026-10-22 实测可用）；
 * 2. `ttwid` 用进程内缓存（见 [ensureTtwid]）；缓存那枚被风控标记时由 [fetchWorkData] 自动重注册
 *    重试一次（**不需要用户重启 App**）。
 *
 * ⚠️ **重要现状（2026-10 实测：本机 curl 直连 + 无头浏览器双核对）**：分享页这条路已经走不通 ——
 *    - `iesdouyin.com/share/{video|note}/{id}/` 会 **302 到 `www.douyin.com/{video|note}/{id}`**；
 *      纯 HTTP 拿到的是一张 **`byted_acrawler` JS 挑战页**（约 72KB，内容是
 *      `window.byted_acrawler.init({aid:99999999})` + 用 `__ac_nonce` 算出 `__ac_signature` 写回
 *      Cookie 再 `location.reload()`），页面里**没有作品数据**。
 *    - **真实浏览器跑完这段 JS 后** reload 到的页面是**服务端直出**的：`<script id="RENDER_DATA">`
 *      （约 200KB URL 编码 JSON）、`window.SSR_RENDER_DATA` 里就有图文/视频与作者数据，
 *      图片直链是 DOM 里带 `s=PackSourceEnum_AWEME_DETAIL` 的 `p*-pc-sign.douyinpic.com` 链接。
 *      也就是说**数据是有的，只是被 acrawler 挑战挡在纯 HTTP 之外**。
 *      另注：`share/slides/{id}/` 连 `_ROUTER_DATA` 都没有。
 *    - 页面里那几个 JSON 接口（`/web/api/v2/aweme/iteminfo/`（参数 `item_ids`/`aweme_type`/
 *      `reflow_id`/`share_scene`/`share_token`/`scene_from`）、`/web/api/v2/aweme/slidesinfo/`、
 *      `/aweme/v1/web/aweme/detail/`）**一律要签名**：不带签名是 `200 + Content-Length: 0`，
 *      detail 直接 `403 Blocked by ArgusSecurityPlugin Uifid Not Found`；页面实际请求里能看到的
 *      签名料是 `a_bogus`（每请求不同）、`verifyFp`/`fp`、`uifid`、`webid`，部分接口还要
 *      `msToken` 与 `x-secsdk-web-signature` + `timestamp`。
 *    - 光带 `ttwid` 解锁不了（实测 ttwid 注册接口当前返回 `{"status_code":1001,"parse params fail"}`）。
 *
 *    结论：要让抖音恢复可用，**得让 JS 跑起来**（用 WebView 打开分享页/详情页，等 acrawler 挑战过完
 *    与页面直出后，从页面里取直链；或者让 WebView 只负责把 `__ac_signature` 等 Cookie 算出来，再交回
 *    OkHttp 走 HTTP）。在本文件里改字段名是没用的。
 */
object DouyinParser : VideoParser {

    override val platform: VideoPlatform = VideoPlatform.DOUYIN

    private const val TTWID_REGISTER_URL = "https://ttwid.bytedance.com/ttwid/union/register/"
    private const val IESDOUYIN_REFERER = "https://www.iesdouyin.com/"

    /** 探测无水印直链时依次尝试的清晰度（顺序与参考实现一致，最终取体积最大的一路） */
    private val PLAY_RATIOS = listOf("1080p", "720p", "540p", "360p")

    /** 从 play_addr 直链里反查 video_id 查询参数 */
    private val VIDEO_ID_REGEX = Regex("""[?&]video_id=([^&\s]+)""")

    /** 内容区间 `bytes 0-1/12345` 里的总长度 */
    private val CONTENT_RANGE_TOTAL_REGEX = Regex("""/(\d+)\s*$""")

    /**
     * 进程内缓存的匿名 ttwid。
     *
     * 之所以缓存而不每次解析都注册：ttwid 有效期较长，重复注册是白白多挨一次风控。
     * 并发下最坏情况是两个解析同时注册并互相覆盖缓存，结果等价、无副作用，故不加锁。
     *
     * ★ 这枚可能被风控标记，**不需要用户重启 App**：[fetchWorkData] 在「服务端没给作品数据」时会
     *   调 [renewTtwid] 丢掉缓存、重注册一枚再试。
     */
    @Volatile
    private var cachedTtwid: String? = null

    private data class ResolvedMedia(val url: String, val size: Long, val headers: Map<String, String>)

    override suspend fun parse(link: DetectedVideoLink, cookie: String): VideoParseResult {
        // ★ 主路线：隐藏 WebView 真跑一遍页面。纯 HTTP 拿不到数据 —— 先要过 byted_acrawler 挑战，
        //   而真页面里数据又只渲染在 DOM 里（见类注释的「重要现状」）。
        fetchViaWebView(link)?.let { return buildFromWebView(link, it) }

        // 回退：老的 HTTP + SSR 路线。2026-10 起基本必然拿不到数据，保留只为抖音万一回退回去。
        val shareUrl = buildShareUrl(link)
        val data = fetchWorkData(link, shareUrl, cookie)
        val mediaHeaders = buildMediaHeaders(shareUrl)

        val title = data.optStringAny("desc")
        val medias = mutableListOf<VideoMedia>()
        var cover = ""

        val images = data.optArrayAny("images")
        val video = data.optObjectAny("video")
        if (images != null && images.length() > 0) {
            // 图文：参考实现对每张图随机取一条 url_list，这里固定取第一条以保证结果可复现
            for (i in 0 until images.length()) {
                val image = images.optJSONObject(i) ?: continue
                val url = firstUrl(image) ?: continue
                if (cover.isBlank()) cover = url
                medias += VideoMedia(
                    url = url,
                    kind = VideoMediaKind.IMAGE,
                    fileName = imageFileName(link.id, title, i + 1),
                    quality = AppStrings.get(R.string.em_quality_original),
                    headers = mediaHeaders
                )
            }
        } else if (video != null) {
            val resolved = resolveVideo(video, mediaHeaders)
            if (resolved != null) {
                cover = firstUrl(video.optObjectAny("cover")).orEmpty()
                medias += VideoMedia(
                    url = resolved.url,
                    kind = VideoMediaKind.VIDEO,
                    fileName = videoFileName(link.id, title),
                    size = resolved.size,
                    headers = resolved.headers
                )
            }
        }

        val author = data.optObjectAny("author")
        val music = extractMusicFromJson(data.optObjectAny("music"), mediaHeaders)
        return VideoParseResult(
            platform = platform,
            title = title,
            author = author?.optStringAny("nickname").orEmpty(),
            // 参考实现优先 avatar_thumb，退化到 avatar_medium
            avatar = firstUrl(author?.optObjectAny("avatar_thumb", "avatar_medium")).orEmpty(),
            cover = cover,
            // 抖音的「文案」就是 desc（标题也取它），单独落到 text 供结果页展示/复制
            text = title,
            timestampSeconds = data.optLongAny("create_time", "createTime"),
            url = link.url,
            medias = medias,
            music = music
        )
    }

    // ------------------------------------------------------------------ 分享页

    /**
     * 拉分享页并取出作品对象；**服务端没给作品数据时，换一枚新的匿名 ttwid 再试一次**。
     *
     * ★ 为什么要重试：抖音是按**匿名 Cookie（ttwid）**决定要不要在 SSR 里塞作品数据的。缓存里那枚
     *   一旦被风控标记，后续每次都只会返回「有元数据、没有 `videoInfoRes`」的页面 —— 表象就是
     *   「videoInfoRes.item_list 为空」。旧实现只在进程内缓存、被标记后要**重启 App** 才能恢复
     *   （见 [cachedTtwid] 原来的说明），用户完全无从下手；这里改成自己重注册一枚自愈。
     * ★ 只在**失败路径**上多花一次请求：第一次就成功的话行为和以前完全一致。
     */
    private suspend fun fetchWorkData(
        link: DetectedVideoLink,
        shareUrl: String,
        cookie: String
    ): JSONObject {
        for (attempt in 0..1) {
            val ttwid = if (attempt == 0) ensureTtwid() else renewTtwid()
            // 抖音无需登录，cookie 正常为空；带上只是兼容万一上层塞了账号 Cookie 的情况
            val cookieHeader = if (cookie.isBlank()) ttwid else "$ttwid; $cookie"
            try {
                val html = VideoHttp.getText(
                    url = shareUrl,
                    headers = mapOf(
                        "User-Agent" to VideoHttp.UA_IPHONE,
                        "Referer" to IESDOUYIN_REFERER,
                        "Cookie" to cookieHeader
                    ),
                    what = AppStrings.get(R.string.em_what_douyin_page)
                )
                val routerJson = VideoHttp.extractInlineJson(html, "window._ROUTER_DATA")
                    ?: throw VideoParseException(
                        VideoParseErrorKind.UNKNOWN,
                        AppStrings.get(R.string.em_douyin_no_router_data)
                    )
                return extractVideoData(routerJson, link.id)
            } catch (e: VideoParseException) {
                // 只有「页面/数据不对」这一类值得换 ttwid 重试；网络失败再试一次也是白搭。
                // 第二次仍失败就把它抛出去（带上面那串实测事实）。
                if (e.kind != VideoParseErrorKind.UNKNOWN || attempt == 1) throw e
            }
        }
        // 上面每一轮都以 return 或 throw 结束，这里只是为了满足编译器的可达性检查
        throw VideoParseException(
            VideoParseErrorKind.UNKNOWN,
            AppStrings.get(R.string.em_douyin_parse_failed)
        )
    }

    // ------------------------------------------------------------------ 隐藏 WebView 路线

    /** 隐藏 WebView 从**页面自己的详情响应**里取回的作品事实 */
    private data class WebPayload(
        val title: String,
        val author: String,
        val images: List<String>,
        val video: String,
        val cover: String,
        /** 与 [images] 一一对应的**动图资源**（Live Photo 的短视频）；没有动图时是等长的空串 */
        val motions: List<String> = emptyList(),
        /** 详情接口里的文案原文（`desc`）；页面没给时为空，上层退回 [title] */
        val text: String = "",
        /** 非致命提示（如退回 DOM 兜底导致图片可能不全） */
        val notice: String = "",
        /** 作品背景音乐（`music.playUrl`），无有效地址时为 null */
        val music: DouyinMusicInfo? = null
    )

    /**
     * 用隐藏 WebView 打开作品页并取回事实；拿不到（超时 / 页面没渲染出东西 / 没有前台 Activity）返回 null。
     *
     * ★ 走 `www.douyin.com/{note|video}/{id}`：分享域 `iesdouyin.com/share/...` 只是 302 到这里，
     *   直接打开终点域名可省一次跳转。
     * ★ 用桌面 UA（`UA_CHROME`）：站点是 PC 版详情页，桌面 UA 才走那条渲染分支。
     */
    private suspend fun fetchViaWebView(link: DetectedVideoLink): WebPayload? {
        val type = pathType(link)
        val url = "https://www.douyin.com/$type/${link.id}"
        val json = HeadlessWebView.loadAndExtract(
            url = url,
            userAgent = VideoHttp.UA_CHROME,
            readyCheckJs = primaryReadyCheckJs(link.id),
            extractJs = extractJs(link.id),
            // 页面要在 WebView 里跑完 acrawler 挑战 → 重载 → 挂载 → 再自己发详情请求才拿到数据，
            // 实测视频页冷启动要 25s 上下，所以留足余量（比默认值大）
            timeoutMs = 40_000L,
            // 钩子必须在文档开始前挂上，才能拿到页面自己发出的详情响应（视频那条路要用）
            extraDocumentStartJs = listOf(XHR_DETAIL_HOOK_JS),
            fallbackReadyCheckJs = domFallbackReadyCheckJs(link.id),
            fallbackAfterMs = DouyinImagePicker.DOM_FALLBACK_MIN_WAIT_MS
        ) ?: return null
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return null
        obj.optString("error").takeIf { it.isNotBlank() && it != "null" }?.let { err ->
            DiagnosticLog.warn(DiagnosticLog.NETWORK, "douyin_webview_extract_failed", err)
            return null
        }
        val ssrItems = parseImageItems(obj.optJSONArray("ssrImages"), obj.optJSONArray("ssrMotions"))
        val hookItems = parseImageItems(obj.optJSONArray("hookImages"), obj.optJSONArray("hookMotions"))
        val domItems = parseImageItems(obj.optJSONArray("domImages"), motions = null)
        val picked = DouyinImagePicker.pickImages(
            ssr = ssrItems,
            hook = hookItems,
            dom = domItems
        )
        val ssrNote = obj.optString("ssr").takeIf { it != "null" }.orEmpty()
        val ssrRawCount = obj.optInt("ssrRawCount", 0)
        val hookRawCount = obj.optInt("hookRawCount", 0)
        val imgKeys = when (picked.source) {
            DouyinImageSource.SSR -> obj.optString("ssrImgKeys")
            DouyinImageSource.HOOK -> obj.optString("hookImgKeys")
            else -> ""
        }
        val videoKeys = when (picked.source) {
            DouyinImageSource.SSR -> obj.optString("ssrVideoKeys")
            DouyinImageSource.HOOK -> obj.optString("hookVideoKeys")
            else -> ""
        }
        val motionCount = picked.items.count { it.motionUrl.isNotBlank() }
        // 诊断：数据源决策结果、各源条数（含原始/过滤后对比）、是否走入残缺兜底、动图条数与首项字段名
        DiagnosticLog.warn(
            DiagnosticLog.NETWORK, "douyin_webview_media",
            "src=${picked.source.logName} images=${picked.items.size} motions=$motionCount " +
                "ssr=$ssrNote ssrLen=${picked.ssrCount} ssrRaw=$ssrRawCount " +
                "hookLen=${picked.hookCount} hookRaw=$hookRawCount domLen=${picked.domCount} " +
                "incomplete=${picked.isIncomplete} imgKeys=$imgKeys videoKeys=$videoKeys"
        )
        if (picked.sourceCountMismatch) {
            DiagnosticLog.warn(
                DiagnosticLog.NETWORK, "douyin_webview_source_mismatch",
                "picked=${picked.source.logName} ssrLen=${picked.ssrCount} hookLen=${picked.hookCount} ssr=$ssrNote"
            )
        }
        val rawVideo = obj.optString("video").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
        val video = if (AudioMediaGuard.isAudioExtension(rawVideo)) "" else rawVideo
        val musicUrl = obj.optString("musicUrl").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
        val music = if (musicUrl.isNotBlank()) {
            DouyinMusicInfo(
                playUrl = musicUrl,
                title = obj.optString("musicTitle").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
                author = obj.optString("musicAuthor").takeIf { it.isNotBlank() && it != "null" }.orEmpty(),
                durationSeconds = AudioMediaGuard.normalizeDurationSeconds(obj.optLong("musicDuration", 0L))
            )
        } else {
            null
        }
        if (picked.items.isEmpty() && video.isBlank()) {
            DiagnosticLog.warn(DiagnosticLog.NETWORK, "douyin_webview_no_media", "页面没有给出可用的图/视频直链")
            return null
        }
        return WebPayload(
            title = obj.optString("title").takeIf { it != "null" }.orEmpty(),
            author = obj.optString("author").takeIf { it != "null" }.orEmpty(),
            images = picked.items.map { it.url },
            video = video,
            cover = obj.optString("cover").takeIf { it != "null" }.orEmpty(),
            motions = picked.items.map { it.motionUrl },
            text = obj.optString("desc").takeIf { it != "null" }.orEmpty(),
            notice = if (picked.isIncomplete) AppStrings.get(R.string.em_douyin_partial_images) else "",
            music = music
        )
    }

    /** 成对读取图片与动图清单，保留空动图占位以维持下标一致 */
    private fun parseImageItems(images: JSONArray?, motions: JSONArray?): List<DouyinImageItem> {
        if (images == null) return emptyList()
        return buildList(images.length()) {
            for (i in 0 until images.length()) {
                val url = images.optString(i, "")
                if (url.isBlank()) continue
                val motion = motions?.optString(i, "").orEmpty()
                add(DouyinImageItem(url = url, motionUrl = motion))
            }
        }
    }

    /** 把 WebView 取回的事实拼成解析结果（图文优先：详情里 `images` 有值就是图文） */
    private fun buildFromWebView(link: DetectedVideoLink, payload: WebPayload): VideoParseResult {
        val mediaHeaders = buildMediaHeaders("https://www.douyin.com/")
        val base = safeTitle(payload.title, "douyin_${link.id}")
        val medias = mutableListOf<VideoMedia>()
        if (payload.images.isNotEmpty()) {
            payload.images.forEachIndexed { index, url ->
                val rawMotionUrl = payload.motions.getOrNull(index).orEmpty()
                val motionUrl = if (AudioMediaGuard.isAudioExtension(rawMotionUrl)) "" else rawMotionUrl
                val isMotion = motionUrl.isNotBlank()
                medias += VideoMedia(
                    url = url,
                    kind = VideoMediaKind.IMAGE,
                    // 动图下载后是「动态照片」JPEG（静图会由 MotionPhotoWriter 转码），扩展名要按产物给，
                    // 否则会存成 `xxx_1.webp` 再被 MediaStore 补一个扩展名，看着很别扭
                    fileName = "${base}_${index + 1}${if (isMotion) ".jpg" else imageExtension(url)}",
                    headers = mediaHeaders,
                    // 动图（Live Photo）：带上「会动的那一半」，下载时合成动态照片
                    quality = if (isMotion) AppStrings.get(R.string.em_quality_motion) else "",
                    motionUrl = motionUrl
                )
            }
        } else if (payload.video.isNotBlank() && !AudioMediaGuard.isAudioExtension(payload.video)) {
            medias += VideoMedia(
                url = payload.video,
                kind = VideoMediaKind.VIDEO,
                fileName = "$base.mp4",
                headers = mediaHeaders
            )
        }
        val music = payload.music?.takeIf { it.playUrl.isNotBlank() }?.let { m ->
            VideoBackgroundMusic(
                url = m.playUrl,
                title = m.title,
                author = m.author,
                durationSeconds = m.durationSeconds,
                headers = mediaHeaders
            )
        }
        return VideoParseResult(
            platform = platform,
            title = payload.title,
            author = payload.author,
            // 详情里给了封面就用它，没给（图文）退回首图
            cover = payload.cover.ifBlank { payload.images.firstOrNull().orEmpty() },
            // 文案原文（完整 desc）：页面没给 desc 时退回标题（标题也是从同一份详情取的，只是可能被截过）
            text = payload.text.ifBlank { payload.title },
            url = link.url,
            medias = medias,
            notice = payload.notice,
            music = music
        )
    }

    /** 从直链里猜图片扩展名（抖音图集是 `~tplv-dy-aweme-images:q75.webp` 这类，不能一律当 jpg） */
    private fun imageExtension(url: String): String = when {
        url.contains(".webp") -> ".webp"
        url.contains(".png") -> ".png"
        url.contains(".jpeg") || url.contains(".jpg") -> ".jpg"
        else -> ".jpg"
    }

    /**
     * 「文档开始前」注入的 XHR 钩子：把页面**自己发出的**作品详情响应原文存到 `window.__yunxAwemeDetail`。
     *
     * ★ 为什么不再抓 DOM（实测 2026-10 的教训）：详情接口的响应才是干净的结构化数据 ——
     *   图文页 `body.innerText` 只有 186 字（8 张图全在轮播里，`<img>` 上抓不到），
     *   视频页播放器还可能走 MSE（`blob:`）拿不到直链。钩住这个响应后，图文与视频都能从**同一条 JSON**
     *   取数，而且认的一定是**本条作品**（不会是「相关推荐」里的别人）。
     * ★ 必须挂在文档开始前：挂晚了页面自己的请求已经发完了。
     * ★ 只认 `aweme/v1/web/aweme/detail`（CDP 抓包实测页面就是请求这个接口拿详情的），且只收 200 且响应体非空。
     */
    private const val XHR_DETAIL_HOOK_JS = """
(function () {
  try {
    if (window.__yunxDetailHookInstalled) return;
    window.__yunxDetailHookInstalled = true;
    var rawOpen = XMLHttpRequest.prototype.open;
    var rawSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function (method, url) {
      try { this.__yunxUrl = String(url || ''); } catch (e) { this.__yunxUrl = ''; }
      return rawOpen.apply(this, arguments);
    };
    XMLHttpRequest.prototype.send = function () {
      var xhr = this;
      try {
        xhr.addEventListener('load', function () {
          try {
            var url = xhr.__yunxUrl || '';
            if (url.indexOf('aweme/v1/web/aweme/detail') < 0) return;
            if (xhr.status !== 200) return;
            // ★ 不能只读 responseText：页面若把 responseType 设成 'json'，读 responseText 会抛
            //   InvalidStateError（被 try 吞掉 → 钩子永远拿不到值，表现就是「一直不就绪」）。
            var text = '';
            try { text = xhr.responseText || ''; } catch (e) { text = ''; }
            if (!text) {
              try {
                var r = xhr.response;
                if (r) text = (typeof r === 'string') ? r : JSON.stringify(r);
              } catch (e) { text = ''; }
            }
            if (text) window.__yunxAwemeDetail = text;
          } catch (e) {}
        });
      } catch (e) {}
      return rawSend.apply(this, arguments);
    };
  } catch (e) {}
})()
"""

    private fun sharedJsHelpers(expectedId: String): String {
        val quotedId = JSONObject.quote(expectedId)
        return """
    var expectedId = $quotedId;
    function firstUrl(node) {
      if (!node) return '';
      var list = node.url_list || node.urlList || null;
      if (list && list.length) return String(list[0] || '');
      return '';
    }

    function keysOf(node) {
      if (!node || typeof node !== 'object') return '';
      var keys = [];
      for (var p in node) keys.push(p);
      return keys.join(',');
    }

    function motionUrl(item) {
      if (!item) return '';
      var v = item.video;
      if (!v) return '';
      var direct = firstUrl(v.playAddr) || firstUrl(v.play_addr)
          || firstUrl(v.playApi) || firstUrl(v.play_addr_h264)
          || firstUrl(v.downloadAddr) || firstUrl(v.download_addr);
      if (direct) return direct;
      var list = v.playAddr || v.play_addr || null;
      if (list && list.length) {
        var first = list[0];
        if (first) return String(first.src || first.url || '');
      }
      return '';
    }

    function pickVideoUrl(v) {
      if (!v) return '';
      var video = firstUrl(v.play_addr) || firstUrl(v.playAddr) || firstUrl(v.play_addr_h264);
      if (!video && v.playAddr && v.playAddr.length && v.playAddr[0]) {
        video = String(v.playAddr[0].src || v.playAddr[0].url || '');
      }
      if (!video && v.bit_rate && v.bit_rate.length) {
        for (var i = 0; i < v.bit_rate.length; i++) {
          var candidate = firstUrl(v.bit_rate[i].play_addr) || firstUrl(v.bit_rate[i].playAddr);
          if (candidate) { video = candidate; break; }
        }
      }
      return video ? video.replace('/playwm/', '/play/') : '';
    }

    function detailMatchesExpected(detail, wrapperAwemeId) {
      if (!expectedId) return true;
      var cid = String(wrapperAwemeId || (detail && (detail.awemeId || detail.aweme_id)) || '');
      return !cid || cid === expectedId;
    }

    function findPaceDetailInNode(node, depth) {
      if (!node || typeof node !== 'object' || depth > 10) return null;
      if (node.aweme && node.aweme.detail && detailMatchesExpected(node.aweme.detail, node.awemeId)) {
        return node.aweme.detail;
      }
      if (Array.isArray(node)) {
        for (var i = 0; i < node.length; i++) {
          var r = findPaceDetailInNode(node[i], depth + 1);
          if (r) return r;
        }
      } else {
        for (var k in node) {
          if (!Object.prototype.hasOwnProperty.call(node, k)) continue;
          var r2 = findPaceDetailInNode(node[k], depth + 1);
          if (r2) return r2;
        }
      }
      return null;
    }

    function readPaceSsrDetail() {
      var scripts = document.querySelectorAll('script');
      for (var i = 0; i < scripts.length; i++) {
        var t = (scripts[i].textContent || '').trim();
        if (t.indexOf('self.__pace_f.push(') !== 0 || t.indexOf('detail') < 0) continue;
        var inner = t.slice('self.__pace_f.push('.length).trim();
        if (inner.slice(-2) === ');') inner = inner.slice(0, -2);
        else if (inner.slice(-1) === ')') inner = inner.slice(0, -1);
        try {
          var outer = JSON.parse(inner);
          var flight = outer && outer[1];
          if (typeof flight !== 'string') continue;
          var lines = flight.split('\n');
          for (var l = 0; l < lines.length; l++) {
            var ln = lines[l];
            if (!ln) continue;
            var colon = ln.indexOf(':');
            if (colon < 0) continue;
            try {
              var row = JSON.parse(ln.slice(colon + 1));
              var d = findPaceDetailInNode(row, 0);
              if (d) return d;
            } catch (eLine) {}
          }
        } catch (eOuter) {}
      }
      return null;
    }

    var ssrNote = 'none';
    function readSsrDetail() {
      var node = document.querySelector('#RENDER_DATA');
      if (node && node.textContent) {
        try {
          var app = JSON.parse(decodeURIComponent(node.textContent)).app;
          if (app && app.videoDetail && detailMatchesExpected(app.videoDetail, '')) {
            ssrNote = 'rd-ok';
            return app.videoDetail;
          }
          ssrNote = 'rd-no-videoDetail';
        } catch (e) {
          ssrNote = 'rd-' + (e && e.name ? e.name : 'parse-fail');
        }
      } else {
        ssrNote = 'rd-missing';
      }
      try {
        var ssr = window.SSR_RENDER_DATA;
        if (ssr && ssr.app && ssr.app.videoDetail && detailMatchesExpected(ssr.app.videoDetail, '')) {
          ssrNote += '+global-ok';
          return ssr.app.videoDetail;
        }
        ssrNote += '+global-' + (typeof ssr);
      } catch (e) {}
      var pace = readPaceSsrDetail();
      if (pace) {
        ssrNote += '+pace-ok';
        return pace;
      }
      ssrNote += '+pace-missing';
      return null;
    }

    function imagesFrom(node) {
      if (!node || !node.length) return { images: [], motions: [], rawCount: 0, imgKeys: '', videoKeys: '' };
      var list = [];
      var mlist = [];
      for (var i = 0; i < node.length; i++) {
        var item = node[i];
        if (!item) continue;
        var u = firstUrl(item);
        if (!u && item.display_image) u = firstUrl(item.display_image);
        if (!u && item.owner_watermark_image) u = firstUrl(item.owner_watermark_image);
        if (u) {
          list.push(u);
          mlist.push(motionUrl(item));
        }
      }
      return {
        images: list,
        motions: mlist,
        rawCount: node.length,
        imgKeys: node.length ? keysOf(node[0]) : '',
        videoKeys: node.length ? keysOf(node[0] && node[0].video) : ''
      };
    }

    // 限定在当前激活作品的播放器容器内扫描 DOM，排除「相关推荐」「TA的作品」评论区与非激活滑动卡片
    function domWorkImages() {
      var scope = document.querySelector('[data-e2e="feed-active-video"] [data-e2e="player-container"]')
          || document.querySelector('[data-e2e="note-detail"] [data-e2e="player-container"]')
          || document.querySelector('[data-e2e="feed-active-video"]')
          || document.querySelector('[data-e2e="note-detail"]')
          || document;
      var inActiveFeed = !!(scope !== document && scope.closest && scope.closest('[data-e2e="feed-active-video"]'));
      var blockedE2e = {
        'comment-list': 1,
        'comment-item': 1,
        'related-video': 1,
        'related-video-card': 1,
        'related-video-card-login-guide': 1,
        'user-post-list': 1,
        'user-post-item': 1,
        'user-like-list': 1,
        'feed-recommend': 1,
        'live-avatar': 1,
        'user-info': 1,
        'recommend-list': 1
      };
      var result = [];
      var seenKeys = {};
      var all = scope.querySelectorAll('img');
      for (var i = 0; i < all.length; i++) {
        var img = all[i];
        var src = img.src || '';
        if (src.indexOf('douyinpic') < 0) continue;
        if (src.indexOf('WEBPC_RELATED') >= 0 || src.indexOf('biz_tag=aweme_comment') >= 0
            || src.indexOf('biz_tag=pcweb_cover') >= 0) continue;
        var isWork = src.indexOf('biz_tag=aweme_images') >= 0 || src.indexOf('tplv-dy-aweme-images') >= 0;
        if (!isWork) continue;
        var rejected = false;
        var cur = img;
        while (cur && cur !== scope && cur !== document.body) {
          if (cur.getAttribute) {
            var e2e = cur.getAttribute('data-e2e') || '';
            if (blockedE2e[e2e]) { rejected = true; break; }
            if (e2e === 'feed-video' && !inActiveFeed) { rejected = true; break; }
          }
          cur = cur.parentElement;
        }
        if (rejected) continue;
        var anchor = img.closest ? img.closest('a') : null;
        if (anchor) {
          var href = anchor.getAttribute('href') || '';
          if (href.indexOf('/user/') >= 0) continue;
          if (expectedId) {
            var lm = href.match(/\/(?:note|video)\/(\d+)/);
            if (lm && lm[1] && lm[1] !== expectedId) continue;
          }
        }
        var km = src.match(/tos-cn-[^\/]+\/[^~?]+/);
        var dedupeKey = km ? km[0] : src;
        if (!seenKeys[dedupeKey]) {
          seenKeys[dedupeKey] = true;
          result.push(src);
        }
      }
      return result;
    }
"""
    }

    /**
     * 主就绪判断：**优先等待 SSR 数据或 XHR 钩子数据**，不再因为 DOM 刚出图就提前截断。
     *
     * ★ SSR 必须真带出可用图或视频地址才算就绪（避免拿到无媒体壳子提前退出）。
     */
    private fun primaryReadyCheckJs(expectedId: String): String = """
(function () {
  try {
    var raw = window.__yunxAwemeDetail;
    if (typeof raw === 'string' && raw.length > 0) return 'true';
    ${sharedJsHelpers(expectedId)}
    var ssr = readSsrDetail();
    if (!ssr) return 'false';
    var ssrNode = (ssr.images && ssr.images.length) ? ssr.images
        : (ssr.image_post_info && ssr.image_post_info.images);
    if (imagesFrom(ssrNode).images.length > 0) return 'true';
    if (pickVideoUrl(ssr.video)) return 'true';
    return 'false';
  } catch (e) {
    return 'false';
  }
})()
"""

    /**
     * DOM 兜底就绪判断：仅在超过 [DouyinImagePicker.DOM_FALLBACK_MIN_WAIT_MS] 仍无 SSR/钩子时启用，
     * 且严格只看当前激活作品容器内的 DOM 图片。
     */
    private fun domFallbackReadyCheckJs(expectedId: String): String = """
(function () {
  try {
    ${sharedJsHelpers(expectedId)}
    return domWorkImages().length > 0 ? 'true' : 'false';
  } catch (e) {
    return 'false';
  }
})()
"""

    /**
     * 取数脚本：只把 `ssr`、`hook`、`dom` 三路原始候选集与诊断元数据回传给 Kotlin，
     * 由 Kotlin 纯函数 [DouyinImagePicker.pickImages] 做来源择优与残缺判定。
     */
    private fun extractJs(expectedId: String): String = """
(function () {
  try {
    ${sharedJsHelpers(expectedId)}
    function hookDetail() {
      var raw = window.__yunxAwemeDetail || '';
      if (!raw) return null;
      try {
        var root = JSON.parse(raw);
        return root.aweme_detail || root.awemeDetail || (root.data && root.data.aweme_detail) || null;
      } catch (e) { return null; }
    }

    var hooked = hookDetail();
    var ssr = readSsrDetail();

    var ssrNode = (ssr && ssr.images && ssr.images.length) ? ssr.images
        : (ssr && ssr.image_post_info && ssr.image_post_info.images);
    var ssrPicked = imagesFrom(ssrNode);

    var hookNode = (hooked && hooked.images && hooked.images.length) ? hooked.images
        : (hooked && hooked.image_post_info && hooked.image_post_info.images);
    var hookPicked = imagesFrom(hookNode);

    var domImgs = domWorkImages();

    // 视频直链：钩子优先（视频页的详情在这里），其次 SSR
    var v = (hooked && hooked.video) || (ssr && ssr.video) || null;
    var video = pickVideoUrl(v);

    var d = hooked || ssr;
    var author = '';
    if (d && d.author) author = d.author.nickname || d.author.unique_id || '';
    if (!author && d && d.authorInfo) author = d.authorInfo.nickname || d.authorInfo.nickName || '';

    function pickMusicUrl(m) {
      if (!m) return '';
      var pu = m.playUrl || m.play_url || null;
      if (!pu) return '';
      if (typeof pu === 'string') return pu;
      var u = firstUrl(pu);
      if (u) return u;
      if (typeof pu.uri === 'string' && (pu.uri.indexOf('http://') === 0 || pu.uri.indexOf('https://') === 0 || pu.uri.indexOf('//') === 0)) {
        return pu.uri;
      }
      if (Array.isArray(pu) && pu.length && pu[0]) {
        return typeof pu[0] === 'string' ? pu[0] : String(pu[0].src || pu[0].url || '');
      }
      return '';
    }

    var m = (hooked && hooked.music) || (ssr && ssr.music) || null;
    var musicUrl = pickMusicUrl(m);
    if (!musicUrl && ssr && ssr.music && ssr.music !== m) {
      m = ssr.music;
      musicUrl = pickMusicUrl(m);
    }
    var musicTitle = (m && m.title) ? String(m.title) : '';
    var musicAuthor = (m && (m.author || m.ownerNickname || m.owner_nickname)) ? String(m.author || m.ownerNickname || m.owner_nickname) : '';
    var musicDuration = (m && typeof m.duration === 'number') ? Math.round(m.duration) : 0;

    var title = (d && d.desc) || '';
    if (!title) {
      var pageTitle = document.title || '';
      var tail = pageTitle.lastIndexOf(' - 抖音');
      if (tail > 0) pageTitle = pageTitle.substring(0, tail);
      title = pageTitle;
    }

    return {
      title: title,
      desc: (d && d.desc) || '',
      author: author,
      video: video,
      musicUrl: musicUrl,
      musicTitle: musicTitle,
      musicAuthor: musicAuthor,
      musicDuration: musicDuration,
      ssr: ssrNote,
      ssrImages: ssrPicked.images,
      ssrMotions: ssrPicked.motions,
      ssrRawCount: ssrPicked.rawCount,
      ssrImgKeys: ssrPicked.imgKeys,
      ssrVideoKeys: ssrPicked.videoKeys,
      hookImages: hookPicked.images,
      hookMotions: hookPicked.motions,
      hookRawCount: hookPicked.rawCount,
      hookImgKeys: hookPicked.imgKeys,
      hookVideoKeys: hookPicked.videoKeys,
      domImages: domImgs,
      cover: (v && (firstUrl(v.cover) || firstUrl(v.origin_cover))) || ''
    };
  } catch (e) {
    return { error: 'js: ' + e };
  }
})()
"""

    /** 作品页类型（`note` = 图文/实况 / `video` = 视频）：图文及 `slides`（实况动图集）统一打开 `/note/<id>` 以稳定命中首屏 Pace SSR；其余先按 `video` 打开（抖音若需要会自行 302）。 */
    private fun pathType(link: DetectedVideoLink): String =
        DouyinImagePicker.webPathType(link.url, link.kind)

    /** 老的分享页地址（仅回退路线用；主路线直接打开 `www.douyin.com/{type}/{id}`） */
    private fun buildShareUrl(link: DetectedVideoLink): String =
        "https://www.iesdouyin.com/share/${pathType(link)}/${link.id}/"

    /**
     * 从 `window._ROUTER_DATA` 里取出作品对象。
     *
     * 字段名按参考实现的 msgspec 结构走：显式 `name=` 过的键是 camelCase（`videoInfoRes`、
     * `video_(id)/page`），其余字段直接用 Python 字段名（snake_case，如 `item_list`）。
     * 为容忍不同端点的 casing 差异，叶子键用 [optObjectAny]/[optArrayAny] 做候选匹配。
     *
     * @param expectedId 识别层给出的作品 id，只用于失败时把「服务端回显的 id」和它对照
     */
    private fun extractVideoData(routerJson: String, expectedId: String): JSONObject {
        val router = try {
            JSONObject(routerJson)
        } catch (e: Exception) {
            throw VideoParseException(
                VideoParseErrorKind.UNKNOWN,
                AppStrings.get(R.string.em_douyin_router_invalid_json),
                e
            )
        }
        val loaderData = router.optJSONObject("loaderData")
            ?: throw VideoParseException(
                VideoParseErrorKind.UNKNOWN,
                AppStrings.get(R.string.em_douyin_no_loader_data)
            )
        val page = loaderData.optJSONObject("video_(id)/page")
            ?: loaderData.optJSONObject("note_(id)/page")
            ?: loaderData.optJSONObject("slides_(id)/page")
            ?: throw VideoParseException(
                VideoParseErrorKind.UNKNOWN,
                AppStrings.get(R.string.em_douyin_no_page)
            )
        val videoInfoRes = page.optObjectAny("videoInfoRes", "video_info_res")
        val itemList = videoInfoRes?.optArrayAny("item_list", "itemList")
        // 参考实现是 choice(item_list) 随机取一条，这里固定取第一条（通常也只有一条）
        itemList?.optJSONObject(0)?.let { return it }
        // ★ 走到这里说明**服务端没给作品数据**：这种页面本身不报错（HTTP 200），只是没有 videoInfoRes。
        //   把实测到的事实带进报错里，让「哪一层缺了 / id 对不对 / 是否被判成爬虫」一眼可辨 ——
        //   字段名取自真实返回（不存在的 id 也会回显 itemId 与 isSpider）。
        val echoedId = page.optStringAny("itemId", "item_id")
        val detail = buildString {
            append("videoInfoRes=").append(
                if (videoInfoRes == null) {
                    AppStrings.get(R.string.em_flag_missing)
                } else {
                    AppStrings.get(R.string.em_flag_present)
                }
            )
            append(", item_list=").append(
                if (itemList == null) {
                    AppStrings.get(R.string.em_flag_missing)
                } else {
                    AppStrings.get(R.string.em_detail_length, itemList.length())
                }
            )
            append(", itemId=").append(echoedId.ifBlank { AppStrings.get(R.string.em_flag_missing) })
            append(AppStrings.get(R.string.em_detail_request_id)).append(expectedId)
            append(", isSpider=").append(page.optBoolean("isSpider"))
        }
        throw VideoParseException(
            VideoParseErrorKind.UNKNOWN,
            AppStrings.get(R.string.em_douyin_no_data, detail)
        )
    }

    // ------------------------------------------------------------------ 直链

    private suspend fun resolveVideo(video: JSONObject, mediaHeaders: Map<String, String>): ResolvedMedia? {
        val playAddr = video.optObjectAny("play_addr", "playAddr")
        extractPlayToken(playAddr)?.let { token ->
            // 优先走 play 端点：能同时拿到无水印直链与真实文件大小
            probePlay(token, mediaHeaders)?.let { return it }
        }
        // 回退：直接用 play_addr 直链，把 playwm 换成 play 去水印（参考实现的关键一步）
        val fallback = firstUrl(playAddr)?.replace("playwm", "play") ?: return null
        return ResolvedMedia(fallback, -1L, mediaHeaders)
    }

    /** 有 `uri` 用 `uri`，否则遍历 play_addr 直链从 `video_id` 查询参数里取（与参考实现一致） */
    private fun extractPlayToken(playAddr: JSONObject?): String? {
        val uri = playAddr?.optStringAny("uri").orEmpty()
        if (uri.isNotBlank()) return uri
        val urlList = playAddr?.optArrayAny("url_list", "urlList") ?: return null
        for (i in 0 until urlList.length()) {
            val videoId = VIDEO_ID_REGEX.find(urlList.optString(i))?.groupValues?.getOrNull(1)
            if (!videoId.isNullOrBlank()) return videoId
        }
        return null
    }

    /**
     * 逐个清晰度探测 play 端点，取**总文件体积最大**的一路。
     *
     * 各 ratio 指向同一视频的不同转码，体积大即更清晰；用 `Range: bytes=0-1` 只取 1 字节即可
     * 从 `Content-Range`/`Content-Length` 拿到总长。单路失败（超时/被拒）不影响其它清晰度。
     */
    private suspend fun probePlay(videoId: String, mediaHeaders: Map<String, String>): ResolvedMedia? {
        var best: ResolvedMedia? = null
        for (ratio in PLAY_RATIOS) {
            val url = "https://aweme.snssdk.com/aweme/v1/play/?video_id=$videoId&ratio=$ratio"
            val response = try {
                VideoHttp.request(url, headers = mediaHeaders + ("Range" to "bytes=0-1"))
            } catch (e: VideoParseException) {
                continue
            }
            if (response.status !in 200..299) continue
            if (AudioMediaGuard.isAudioResource(response.finalUrl, headerIgnoreCase(response.headers, "Content-Type"))) {
                continue
            }
            val size = extractResponseSize(response.headers)
            if (size <= 0L) continue
            val candidate = ResolvedMedia(response.finalUrl, size, mediaHeaders)
            if (best == null || candidate.size > best.size) best = candidate
        }
        return best
    }

    private fun extractResponseSize(headers: Map<String, String>): Long {
        headerIgnoreCase(headers, "Content-Range")?.let { contentRange ->
            CONTENT_RANGE_TOTAL_REGEX.find(contentRange)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
        }
        return headerIgnoreCase(headers, "Content-Length")?.trim()?.toLongOrNull() ?: 0L
    }

    private fun headerIgnoreCase(headers: Map<String, String>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    /** 媒体直链请求头：参考实现只带 iOS UA + Referer（不含 Cookie，直链是 CDN 静态文件） */
    private fun buildMediaHeaders(referer: String): Map<String, String> = mapOf(
        "User-Agent" to VideoHttp.UA_IPHONE,
        "Referer" to referer
    )

    // ------------------------------------------------------------------ ttwid

    private suspend fun ensureTtwid(): String {
        cachedTtwid?.let { return it }
        return registerTtwid().also { cachedTtwid = it }
    }

    /** 丢掉缓存里的 ttwid 并重新注册一枚（缓存那枚可能已被风控标记，见 [fetchWorkData]） */
    private suspend fun renewTtwid(): String {
        cachedTtwid = null
        return registerTtwid().also { cachedTtwid = it }
    }

    /**
     * 注册匿名 ttwid。
     *
     * ★ 这是本解析器**唯一**不走 [VideoHttp.request] 的请求：ttwid 藏在响应的多条 `Set-Cookie`
     *   里，而 VideoHttp 把响应头拍平成「同名互相覆盖」的 Map，取不全所有 Set-Cookie。
     *   因此这里直接用底层 OkHttp 客户端读 `headers.values("Set-Cookie")`。
     */
    private suspend fun registerTtwid(): String = withContext(Dispatchers.IO) {
        val client = HttpClients.apiClient()
        val body = """{"region":"cn","aid":1768,"needFid":false,"service":"www.iesdouyin.com","union":true,"fid":""}"""
            .toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url(TTWID_REGISTER_URL)
            .header("User-Agent", VideoHttp.UA_IPHONE)
            .header("Referer", IESDOUYIN_REFERER)
            .post(body)
            .build()
        val response = try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            throw VideoParseException(
                VideoParseErrorKind.NETWORK,
                AppStrings.get(R.string.em_douyin_ttwid_request_failed),
                e
            )
        }
        response.use { resp ->
            if (!resp.isSuccessful) {
                throw VideoParseException(
                    VideoParseErrorKind.UNKNOWN,
                    AppStrings.get(R.string.em_douyin_ttwid_failed, resp.code)
                )
            }
            val registered = resp.headers.values("Set-Cookie").firstNotNullOfOrNull { extractTtwid(it) }
            val redirectUrl = try {
                JSONObject(resp.body?.string().orEmpty()).optString("redirect_url")
            } catch (e: Exception) {
                ""
            }
            // 参考实现会再请求一次 redirect_url 补全 union 注册；这里尽力而为，失败不影响本次解析
            val fromCallback = if (redirectUrl.isBlank()) null else try {
                callbackTtwid(client, redirectUrl)
            } catch (e: IOException) {
                null
            }
            fromCallback ?: registered
                ?: throw VideoParseException(
                    VideoParseErrorKind.UNKNOWN,
                    AppStrings.get(R.string.em_douyin_ttwid_no_cookie)
                )
        }
    }

    /** 跟随 register 返回的 `redirect_url` 再收一次 Set-Cookie（阻塞调用，仅在 IO 线程里用） */
    private fun callbackTtwid(client: OkHttpClient, url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", VideoHttp.UA_IPHONE)
            .header("Referer", IESDOUYIN_REFERER)
            .get()
            .build()
        return client.newBuilder().followRedirects(false).build().newCall(request).execute().use { resp ->
            resp.headers.values("Set-Cookie").firstNotNullOfOrNull { extractTtwid(it) }
        }
    }

    private fun extractTtwid(setCookie: String): String? =
        Regex("""ttwid=([^;]+)""").find(setCookie)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }

    // ------------------------------------------------------------------ 工具

    private fun extractMusicFromJson(music: JSONObject?, headers: Map<String, String>): VideoBackgroundMusic? {
        if (music == null) return null
        val playUrlNode = music.optObjectAny("playUrl", "play_url")
        val playUrl = firstUrl(playUrlNode)
            ?: playUrlNode?.optStringAny("uri")?.takeIf {
                it.startsWith("http://") || it.startsWith("https://") || it.startsWith("//")
            }
            ?: music.optStringAny("playUrl", "play_url").takeIf {
                it.startsWith("http://") || it.startsWith("https://") || it.startsWith("//")
            }
            ?: return null
        return VideoBackgroundMusic(
            url = playUrl,
            title = music.optStringAny("title"),
            author = music.optStringAny("author", "ownerNickname", "owner_nickname"),
            durationSeconds = AudioMediaGuard.normalizeDurationSeconds(music.optLongAny("duration")),
            headers = headers
        )
    }

    private fun firstUrl(node: JSONObject?): String? {
        val urlList = node?.optArrayAny("url_list", "urlList") ?: return null
        for (i in 0 until urlList.length()) {
            val url = urlList.optString(i)
            if (url.isNotBlank()) return url
        }
        return null
    }

    private fun videoFileName(id: String, title: String): String = "${safeTitle(title, "douyin_$id")}.mp4"

    private fun imageFileName(id: String, title: String, index: Int): String =
        "${safeTitle(title, "douyin_$id")}_$index.jpg"

    /** 清洗标题里的非法文件名字符并截断（清洗交给共享的 [DownloadPathPolicy]） */
    private fun safeTitle(title: String, fallback: String): String =
        DownloadPathPolicy.sanitizeName(title).take(80).ifBlank { fallback }
}

// ---------------------------------------------------------------------- JSON 取值
// 抖音分享页同一字段在不同端点上 casing 不一致（snake_case / camelCase 混用），
// 这里统一按「候选键」取值，避免因改版把整条解析打挂。

private fun JSONObject.optStringAny(vararg keys: String): String {
    for (key in keys) {
        if (isNull(key)) continue
        val value = optString(key, "")
        if (value.isNotBlank()) return value
    }
    return ""
}

private fun JSONObject.optLongAny(vararg keys: String): Long {
    for (key in keys) {
        if (!isNull(key)) return optLong(key, 0L)
    }
    return 0L
}

private fun JSONObject.optObjectAny(vararg keys: String): JSONObject? {
    for (key in keys) {
        if (isNull(key)) continue
        optJSONObject(key)?.let { return it }
    }
    return null
}

private fun JSONObject.optArrayAny(vararg keys: String): JSONArray? {
    for (key in keys) {
        if (isNull(key)) continue
        optJSONArray(key)?.let { return it }
    }
    return null
}
