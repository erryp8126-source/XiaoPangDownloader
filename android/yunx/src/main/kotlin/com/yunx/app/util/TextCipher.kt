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

import android.content.res.Resources
import com.yunx.app.R

/**
 * ArchiveProbe scans DEX strings. Keep its patterns in resources so that
 * it cannot match its own rules. Preserve the original getter API.
 */
internal object TextCipher {
    private lateinit var resources: Resources

    fun install(resources: Resources) {
        this.resources = resources
    }

    val assetDecl get() = resources.getString(R.string.yunx_integrity_a_asset_decl)
    val assetDeclMd5 get() = resources.getString(R.string.yunx_integrity_a_asset_decl_md5)
    val assetDeclText get() = resources.getString(R.string.yunx_integrity_a_asset_decl_text)
    val pCloudInject get() = resources.getString(R.string.yunx_integrity_p_cloudinject)
    val pSadfxg get() = resources.getString(R.string.yunx_integrity_p_sadfxg)
    val pPx get() = resources.getString(R.string.yunx_integrity_p_px)
    val pHelper get() = resources.getString(R.string.yunx_integrity_p_helper)
    val pFasfg get() = resources.getString(R.string.yunx_integrity_p_fasfg)
    val pMgcsq get() = resources.getString(R.string.yunx_integrity_p_mgcsq)
    val pNativeLib get() = resources.getString(R.string.yunx_integrity_p_nativelib)
    val pSpoof get() = resources.getString(R.string.yunx_integrity_p_spoof)
    val pKillPm get() = resources.getString(R.string.yunx_integrity_p_killpm)
    val pKillPath get() = resources.getString(R.string.yunx_integrity_p_killpath)
    val pYunxApp get() = resources.getString(R.string.yunx_integrity_p_yunxapp)
    val pMainAct get() = resources.getString(R.string.yunx_integrity_p_mainact)
    val pMainAct2 get() = resources.getString(R.string.yunx_integrity_p_mainact2)
    val pKami get() = resources.getString(R.string.yunx_integrity_p_kami)
    val pActivate get() = resources.getString(R.string.yunx_integrity_p_activate)
    val pLarkApk get() = resources.getString(R.string.yunx_integrity_p_larkap)
    val pPluginApk get() = resources.getString(R.string.yunx_integrity_p_plugin)
    val pLarkInject get() = resources.getString(R.string.yunx_integrity_p_larkinject)
    val pLarkShadow get() = resources.getString(R.string.yunx_integrity_p_larkshadow)
    val pLarkDevCode get() = resources.getString(R.string.yunx_integrity_p_larkdevcode)
    val pLarkShadowAuth get() = resources.getString(R.string.yunx_integrity_p_larkshadowauth)
    val pLarkInjectPath get() = resources.getString(R.string.yunx_integrity_p_larkinject_path)
    val pLarkShadowPath get() = resources.getString(R.string.yunx_integrity_p_larkshadow_path)
    val pBootFlag get() = resources.getString(R.string.yunx_integrity_p_boot_flag)
    val pNoticeFlag get() = resources.getString(R.string.yunx_integrity_p_notice_flag)
    val dTitle get() = resources.getString(R.string.yunx_integrity_d_title)
    val dBody get() = resources.getString(R.string.yunx_integrity_d_body)
    val dBtn get() = resources.getString(R.string.yunx_integrity_d_btn)
    val dVerifying get() = resources.getString(R.string.yunx_integrity_d_verifying)
    val dCountdown get() = resources.getString(R.string.yunx_integrity_d_countdown)
    val dOfficial get() = resources.getString(R.string.yunx_integrity_d_official)
    val dUrl get() = resources.getString(R.string.yunx_integrity_d_url)
    val dCopied get() = resources.getString(R.string.yunx_integrity_d_copied)
    val dCopy get() = resources.getString(R.string.yunx_integrity_d_copy)
}
