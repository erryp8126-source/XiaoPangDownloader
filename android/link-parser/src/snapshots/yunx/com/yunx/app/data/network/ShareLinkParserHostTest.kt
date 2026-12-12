/*
 * YunX (云析) - A network drive share-link parser and downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.data.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareLinkParserHostTest {
    @Test
    fun ignoresProviderNamesOutsideTheActualHostForEveryProvider() {
        val providerLinks = listOf(
            "pan.quark.cn/s/Share42",
            "drive.uc.cn/s/UcShare42",
            "pan.xunlei.com/s/Xl-file_42",
            "pan.baidu.com/s/1Baidu_42",
            "yun.139.com/shareweb/#/w/i/Mobile_42",
            "www.123pan.com/s/Ab123-Cd456",
            "42.share.123pan.cn/123pan/Ab123-Cd456",
            "115cdn.com/s/sws8lxs36jf",
            "115rc.com/sws8lxs36jf-n307/",
            "www.guangyapan.com/s/Gy-file_42",
            "abc.lanzn.com/iXnuF4c8sqmb",
            "abc.ilanzou.com/s/Pro-file_42"
        )
        for (providerLink in providerLinks) {
            for (url in listOf(
                "https://example.org/$providerLink",
                "https://example.org/?next=https://$providerLink",
                "https://${providerLink.substringBefore('/')}@example.org/${providerLink.substringAfter('/')}"
            )) assertNull(url, ShareLinkParser.parse(url))
        }
    }

    @Test
    fun rejectsLookalikeHostsAndNestedProviderLinksOnARealProvider() {
        for (url in listOf(
            "https://fakepan.quark.cn/s/Share42",
            "https://pan.quark.cn.example.org/s/Share42",
            "https://pan.quark.cn/?next=https://drive.uc.cn/s/UcShare42",
            "https://pan.quark.cn/drive.uc.cn/s/UcShare42",
            "https://pan.quark.cn/api/srr?sk=Ab123-Cd456",
            "https://123pan.cn.example.org/api/srr?sk=Ab123-Cd456",
            "https://www.123pan.cn/?next=/api/srr?sk=Ab123-Cd456"
        )) assertNull(url, ShareLinkParser.parse(url))
    }

    @Test
    fun preservesRealSubdomainsAlternateHostsPortsAndShareIds() {
        val expected123 = ParsedShare("Ab123-Cd456", "Qa42", SharePlatform.PAN123)
        for (domain in listOf("123pan.com", "123pan.cn", "123865.com", "123865.cn")) {
            val url = "https://fallback.$domain/api/srr?sk=Ab123-Cd456&pwd=Qa42"
            assertEquals(url, expected123, ShareLinkParser.parse(url))
        }
        assertEquals(expected123, ShareLinkParser.parse("https://www.123pan.cn/api/srr?st=s&sk=Ab123-Cd456&pwd=Qa42"))
        assertEquals(expected123, ShareLinkParser.parse("https://42.share.123pan.cn:8443/123pan/Ab123-Cd456?pwd=Qa42"))

        val expected115 = ParsedShare("sws8lxs36jf", "Qa42", SharePlatform.PAN115)
        for (domain in listOf("115.com", "115cdn.com", "115rc.com")) {
            val url = "https://files.$domain:443/s/sws8lxs36jf?password=Qa42"
            assertEquals(url, expected115, ShareLinkParser.parse(url))
        }
        assertEquals(
            ParsedShare("Share42", "Qa42", SharePlatform.QUARK),
            ShareLinkParser.parse("https://user:pass@files.PAN.QUARK.CN.:8443/s/Share42?pwd=Qa42")
        )
        assertEquals(
            ParsedShare("Mobile_42", "Qa42", SharePlatform.C139),
            ShareLinkParser.parse("https://sub.yun.139.com:8443/shareweb/?from=share#/w/i/Mobile_42 提取码：Qa42")
        )
    }

    @Test
    fun standardLanzouAndPremiumLanzouRemainDistinctAcrossDomainVariants() {
        val standard = ParsedShare("iExample42", "Qa42", SharePlatform.LANZOU)
        for (host in listOf("a.lanzoui.com", "a.lanzou-a.net", "a.lanzox.org", "a.lansou.cn", "a.lanzn.com")) {
            val url = "https://$host:8443/iExample42?pass=Qa42"
            assertEquals(url, standard, ShareLinkParser.parse(url))
        }
        val premium = ParsedShare("Pro-file_42", "Qa42", SharePlatform.ILANZOU)
        for (suffix in listOf("com", "net", "org", "cn")) {
            val url = "https://a.ilanzou.$suffix:8443/s/Pro-file_42?passcode=Qa42"
            assertEquals(url, premium, ShareLinkParser.parse(url))
        }
        assertNull(ShareLinkParser.parse("https://a.ilanzou.com/iExample42"))
        assertNull(ShareLinkParser.parse("https://lanzn.com.example.org/iExample42"))
    }
}
