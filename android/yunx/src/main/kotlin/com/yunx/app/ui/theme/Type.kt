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

package com.yunx.app.ui.theme

import android.content.res.Resources
import android.util.TypedValue
import androidx.annotation.DimenRes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.yunx.app.R

/** Read the unscaled resource value. Compose applies the user's font scale at layout time. */
internal fun Resources.token(@DimenRes id: Int): Float {
    val value = TypedValue()
    getValue(id, value, true)
    return TypedValue.complexToFloat(value.data)
}

internal fun studioTypography(resources: Resources): Typography {
    fun text(@DimenRes size: Int, @DimenRes line: Int, weight: FontWeight) = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = weight,
        fontSize = resources.token(size).sp,
        lineHeight = resources.token(line).sp
    )

    val page = text(R.dimen.studio_token_title_page, R.dimen.studio_token_line_page, FontWeight.SemiBold)
    val section = text(R.dimen.studio_token_title_section, R.dimen.studio_token_line_section, FontWeight.SemiBold)
    val body = text(R.dimen.studio_token_body, R.dimen.studio_token_line_body, FontWeight.Normal)
    val label = text(R.dimen.studio_token_label, R.dimen.studio_token_line_label, FontWeight.Medium)
    val caption = text(R.dimen.studio_token_caption, R.dimen.studio_token_line_caption, FontWeight.Normal)
    return Typography(
        headlineLarge = page,
        headlineMedium = page,
        headlineSmall = section,
        titleLarge = section,
        titleMedium = body.copy(fontWeight = FontWeight.Medium),
        titleSmall = label,
        bodyLarge = body,
        bodyMedium = body,
        bodySmall = caption,
        labelLarge = label,
        labelMedium = caption.copy(fontWeight = FontWeight.Medium),
        labelSmall = caption.copy(fontWeight = FontWeight.Medium)
    )
}
