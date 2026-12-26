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

package com.yunx.app.data.repository

import com.yunx.app.R
import com.yunx.app.data.network.HttpClients
import com.yunx.app.data.network.video.AudioMediaGuard
import com.yunx.app.data.network.video.DetectedVideoLink
import com.yunx.app.data.network.video.VideoHttp
import com.yunx.app.data.network.video.VideoLinkParser
import com.yunx.app.data.network.video.VideoMediaKind
import com.yunx.app.data.network.video.VideoParseErrorKind
import com.yunx.app.data.network.video.VideoParseException
import com.yunx.app.data.network.video.VideoParseResult
import com.yunx.app.data.network.video.VideoParsers
import com.yunx.app.data.network.video.VideoPlatform
import com.yunx.app.util.AppStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import java.util.Locale

/**
 * 视频链接解析仓库：把「识别链接 → 展开短链 → 按平台取 Cookie → 交给解析器」串成一步。
 *
 * 存在的意义：解析页只拿到一段用户文本，不应该知道短链展开、账号 Cookie 这些细节；
 * 各平台解析器也只需要「已识别的链接 + Cookie」。
 *
 * ★ 可见性：构造函数是 internal 的（参数 [VideoAccountRepository] 是 internal），
 *   但类本身是 public —— 否则 public 的 `ResolveViewModel` / `Factory` 无法把它放进构造签名。
 */
class VideoParseRepository internal constructor(
    private val accounts: VideoAccountRepository,
    private val clientProvider: () -> OkHttpClient = { HttpClients.apiClient() }
) {

    /** 从任意文本里识别并解析视频；识别不到视频链接返回 null（调用方据此回退到网盘解析） */
    suspend fun parse(text: String): VideoParseResult? {
        val link = VideoLinkParser.parse(text) ?: return null
        return parse(link)
    }

    /** 解析一条已识别的链接；识别到但解析失败一律抛 [VideoParseException] */
    suspend fun parse(link: DetectedVideoLink): VideoParseResult {
        val resolved = if (link.isShortLink) expandShortLink(link) else link
        val parser = VideoParsers.of(resolved.platform)
            ?: throw VideoParseException(
                VideoParseErrorKind.UNSUPPORTED,
                AppStrings.get(R.string.er_video_platform_unsupported, resolved.platform.displayName)
            )
        // Cookie 用「当前生效账号」（主账号优先）；未登录为空串，由解析器决定匿名可用还是提示登录
        val cookie = accounts.activeCookie(resolved.platform)
        val parsed = parser.parse(resolved, cookie).withSecureMediaUrls()
        return guardAudioAndResolveMusicMime(parsed)
    }

    /**
     * 展开短链（v.douyin.com / xhslink.com / b23.tv …）：跟随一次重定向拿到最终地址后重新识别。
     * 最多跟 5 跳防御性兜底；拿到终址却识别不出资源 id 时，退回带终址的原结果交给解析器处理。
     */
    private suspend fun expandShortLink(link: DetectedVideoLink): DetectedVideoLink {
        var current = link
        repeat(5) {
            val next = VideoHttp.expandRedirect(
                url = current.url,
                // ★ 短链也要带对 UA：抖音的分享短链认 iOS UA（参考实现用的就是 ios_headers），
                //   拿桌面 UA 去请求容易被引导到需要 JS 的页面，拿不到 Location
                headers = mapOf("User-Agent" to shortLinkUserAgent(current.platform)),
                clientProvider = clientProvider
            ) ?: return current
            val reidentified = VideoLinkParser.parse(next) ?: return current.copy(url = next)
            if (!reidentified.isShortLink) return reidentified
            current = reidentified
        }
        return current
    }

    private fun shortLinkUserAgent(platform: VideoPlatform): String = when (platform) {
        // 抖音与快手的分享短链都认移动端 UA（参考实现用的是 ios_headers）：
        // 拿桌面 UA 请求时会被引到「桌面 SPA」页，既拿不到 Location 也拿不到 SSR 数据
        VideoPlatform.DOUYIN, VideoPlatform.KUAISHOU -> VideoHttp.UA_IPHONE
        else -> VideoHttp.UA_CHROME
    }

    /**
     * 把结果里所有直链归一化成 https（含 B站 DASH 的音轨、动态照片动图轨与背景音乐）。
     *
     * ★ 只在这一处做：所有平台都从这里出结果，新增平台不必各自记得处理；
     *   而不做的后果是「预览 + 下载同时失败」（小红书返回的就是 http 明文链），
     *   原因藏在系统网络策略里、光看解析结果看不出来 —— 详见 [VideoHttp.secureUrl]。
     */
    private fun VideoParseResult.withSecureMediaUrls(): VideoParseResult = copy(
        medias = medias.map {
            it.copy(
                url = VideoHttp.secureUrl(it.url),
                audioUrl = VideoHttp.secureUrl(it.audioUrl),
                motionUrl = VideoHttp.secureUrl(it.motionUrl)
            )
        },
        music = music?.let { m -> m.copy(url = VideoHttp.secureUrl(m.url)) }
    )

    /**
     * 统一 `audio/` 类型防护（覆盖全部解析器、视频项与无扩展名动图 `motionUrl`）并按需探测背景音乐的 `Content-Type`：
     * - 同一次解析内对相同 `(url, headers)` 仅探测一次并复用结果；
     * - 探测受有界并发（最多 [MAX_PROBE_CONCURRENCY] 路）与单次短超时约束，取消可立即传播，失败不阻塞正常视频。
     */
    private suspend fun guardAudioAndResolveMusicMime(result: VideoParseResult): VideoParseResult =
        guardAudioAndResolveMusicMime(result) { url, headers ->
            VideoHttp.probeContentType(url, headers, clientProvider)
        }

    internal companion object {
        internal const val MAX_PROBE_CONCURRENCY = 3

        private data class ProbeKey(
            val url: String,
            val headers: List<Pair<String, String>>
        )

        private fun probeKeyOf(url: String, headers: Map<String, String>): ProbeKey = ProbeKey(
            url = url.trim(),
            headers = headers.entries
                .map { (k, v) -> k.trim().lowercase(Locale.ROOT) to v.trim() }
                .sortedWith(compareBy<Pair<String, String>>({ it.first }, { it.second }))
        )

        internal suspend fun guardAudioAndResolveMusicMime(
            result: VideoParseResult,
            maxConcurrency: Int = MAX_PROBE_CONCURRENCY,
            probe: suspend (url: String, headers: Map<String, String>) -> String?
        ): VideoParseResult {
            val targets = LinkedHashMap<ProbeKey, Pair<String, Map<String, String>>>()

            for (media in result.medias) {
                when (media.kind) {
                    VideoMediaKind.VIDEO -> {
                        if (media.url.isNotBlank() && !media.isHls && !AudioMediaGuard.isAudioExtension(media.url)) {
                            val key = probeKeyOf(media.url, media.headers)
                            targets.putIfAbsent(key, media.url to media.headers)
                        }
                    }
                    VideoMediaKind.IMAGE -> {
                        if (media.motionUrl.isNotBlank() && !AudioMediaGuard.isAudioExtension(media.motionUrl)) {
                            val key = probeKeyOf(media.motionUrl, media.headers)
                            targets.putIfAbsent(key, media.motionUrl to media.headers)
                        }
                    }
                    VideoMediaKind.AUDIO -> Unit
                }
            }

            val music = result.music
            if (music != null &&
                music.url.isNotBlank() &&
                music.mimeType.isBlank() &&
                !AudioMediaGuard.isAudioExtension(music.url)
            ) {
                val key = probeKeyOf(music.url, music.headers)
                targets.putIfAbsent(key, music.url to music.headers)
            }

            val probedTypes: Map<ProbeKey, String> = if (targets.isEmpty()) {
                emptyMap()
            } else {
                val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))
                coroutineScope {
                    targets.entries.map { (key, target) ->
                        async {
                            semaphore.withPermit {
                                val ct = try {
                                    probe(target.first, target.second)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    null
                                }
                                if (!ct.isNullOrBlank()) key to ct else null
                            }
                        }
                    }.awaitAll().filterNotNull().toMap()
                }
            }

            val sanitized = AudioMediaGuard.sanitizeParseResult(
                result = result,
                contentTypeProvider = { media -> probedTypes[probeKeyOf(media.url, media.headers)] },
                motionContentTypeProvider = { media ->
                    if (media.motionUrl.isBlank()) null else probedTypes[probeKeyOf(media.motionUrl, media.headers)]
                }
            )

            val sanitizedMusic = sanitized.music ?: return sanitized
            if (sanitizedMusic.url.isBlank() ||
                sanitizedMusic.mimeType.isNotBlank() ||
                AudioMediaGuard.isAudioExtension(sanitizedMusic.url)
            ) {
                return sanitized
            }
            val probedMusicCt = probedTypes[probeKeyOf(sanitizedMusic.url, sanitizedMusic.headers)].orEmpty()
            return if (probedMusicCt.isNotBlank()) {
                sanitized.copy(music = sanitizedMusic.copy(mimeType = probedMusicCt))
            } else {
                sanitized
            }
        }
    }
}
