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

import com.yunx.linkparser.VideoLinkRules
import com.yunx.linkparser.VideoPlatformId

/**
 * 识别结果：一条链接属于哪个平台、是哪种资源。
 *
 * [kind] 用平台自己的词（`video` / `note` / `slides` / `short` / `status` / `fid` / `artwork` / `ac`），
 * 解析器按它决定走哪条解析路径。[isShortLink] 为 true 时 [id] 为空 —— 短链要先跟随重定向拿到
 * 最终地址，再由 [VideoLinkParser] 重新识别（这一步统一在 `VideoParseRepository` 里做）。
 */
data class DetectedVideoLink(
    val platform: VideoPlatform,
    val kind: String,
    val id: String,
    val url: String,
    val isShortLink: Boolean = false
)

/**
 * 从用户粘贴的任意文本里识别视频平台链接。
 *
 * 与 [com.yunx.app.data.network.ShareLinkParser] 同构（先抓 URL 再按平台正则顺序匹配），
 * 但两套识别是**分开**的：网盘链接与视频链接互不干扰，解析页先试 GitHub、再试视频、
 * 最后才是网盘，任何一个命中就分流到对应页面。
 *
 * 正则全部照搬参考实现 `maibot-platform-parser` 的 `core/parsers` 目录（已逐条核对），
 * 只做两处收紧：
 * 1. **不识别裸的数字 ID**（参考实现允许「一段 18-20 位数字就是抖音」）。那样会把网盘提取码、
 *    迅雷口令里的数字全吃进来，误判代价远大于少支持一种输入；
 * 2. 短链只认固定域名前缀，不做泛化。
 */
object VideoLinkParser {

    /**
     * 识别文本里的视频链接；识别不到返回 null（规则委托给纯 Kotlin `:link-parser` 公共模块）。
     *
     * ★ 只在**链接**上做匹配（不看链接外的文案）：抖音/快手的分享文案里常带一堆数字，
     *   拿整段文本匹配必然误判。
     */
    fun parse(text: String): DetectedVideoLink? {
        val parsed = VideoLinkRules.parse(text) ?: return null
        return DetectedVideoLink(
            platform = parsed.platform.toVideoPlatform(),
            kind = parsed.kind,
            id = parsed.id,
            url = parsed.url,
            isShortLink = parsed.isShortLink
        )
    }

    /** 剪贴板建议用：这段文本里有没有可解析的视频链接 */
    fun looksLikeVideoLink(text: String): Boolean = parse(text) != null

    private fun VideoPlatformId.toVideoPlatform(): VideoPlatform = when (this) {
        VideoPlatformId.DOUYIN -> VideoPlatform.DOUYIN
        VideoPlatformId.XHS -> VideoPlatform.XHS
        VideoPlatformId.KUAISHOU -> VideoPlatform.KUAISHOU
        VideoPlatformId.WEIBO -> VideoPlatform.WEIBO
        VideoPlatformId.ACFUN -> VideoPlatform.ACFUN
        VideoPlatformId.BILIBILI -> VideoPlatform.BILIBILI
        VideoPlatformId.PIXIV -> VideoPlatform.PIXIV
    }
}
