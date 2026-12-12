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

package com.yunx.app.util

import android.content.Intent
import com.yunx.linkparser.DeepLinkRules

/**
 * 深链接 intent 的解析（纯逻辑，可单测）。
 *
 * 只负责「从 intent 里取出待处理的文本」，不碰网络也不碰组件状态：
 * 拿到的文本是分享链接、中文口令还是一整句带链接的文案都行 —— 后面统一交给解析链路
 * （[com.yunx.app.data.network.ShareLinkParser] / GitHub / 迅雷与星海口令兜底）自己认。
 *
 * ★ 一律不用 `android.net.Uri`：JVM 单测里它是空壳（见 Agent.md §4），所以手写串解析。
 */
object DeepLinks {

    /**
     * 从 intent 的三要素里取出待解析文本；null = 这个 intent 不是「链接唤起 / 分享 / 选中文本解析」。
     *
     * @param action    `Intent.action`
     * @param data      `Intent.dataString`（ACTION_VIEW：点链接 / yunx:// / magnet:）
     * @param extraText 文本类 action 带过来的文本：
     *                  ACTION_SEND 用 `EXTRA_TEXT`，ACTION_PROCESS_TEXT 用 `EXTRA_PROCESS_TEXT`（选中文本）
     */
    fun textFrom(action: String?, data: String?, extraText: String?): String? = when (action) {
        Intent.ACTION_VIEW -> DeepLinkRules.unwrapYunxViewData(data)
        // 分享 / 选中文本解析：文本本身就是待解析内容（可能是链接、中文口令，或一整句带链接的文案）
        Intent.ACTION_SEND, Intent.ACTION_PROCESS_TEXT ->
            extraText?.trim()?.takeIf { it.isNotEmpty() }
        else -> null
    }
}
