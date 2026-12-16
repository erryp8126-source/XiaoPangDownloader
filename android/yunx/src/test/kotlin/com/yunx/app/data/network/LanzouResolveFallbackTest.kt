/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 *
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.data.network

import com.yunx.app.data.repository.LanzouResolveRepository
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException

class LanzouResolveFallbackTest {

    @Test
    fun fallsBackToTrustedStandardLanzouMirrorOnTimeoutOrTlsErrorWithoutForwardingCredentials() = runBlocking {
        val attemptedUrls = mutableListOf<String>()
        val clearedFallbackHosts = mutableListOf<String>()

        val resolvedFrom = LanzouShareSupport.executeWithBoundedMirrorFallback(
            shareUrl = "https://user:cookie_secret@www.lanzou.com/inD1m2kc7oab?cookie=ylogin_123",
            networkErrorMessage = { "蓝奏云网络连接或证书校验失败" },
            onBeforeFallbackHost = { host -> clearedFallbackHosts += host }
        ) { candidateUrl, isFallback ->
            attemptedUrls += candidateUrl
            assertFalse("Must never forward userinfo or query credentials", candidateUrl.contains("secret") || candidateUrl.contains("ylogin"))
            assertTrue("Must keep full HTTPS TLS scheme", candidateUrl.startsWith("https://"))
            when {
                candidateUrl.contains("www.lanzou.com") -> {
                    assertFalse(isFallback)
                    throw SocketTimeoutException("failed to connect to www.lanzou.com after 15000ms")
                }
                candidateUrl.contains("pan.lanzoui.com") -> {
                    assertTrue(isFallback)
                    // 模拟第二个旧镜像出现 TLS 证书链校验失败（不关闭证书验证，继续尝试下一个受信域名）
                    throw SSLHandshakeException("Trust anchor for certification path not found")
                }
                else -> {
                    assertTrue(isFallback)
                    candidateUrl
                }
            }
        }

        assertEquals("https://www.lanzoui.com/inD1m2kc7oab", resolvedFrom)
        assertEquals(
            listOf(
                "https://www.lanzou.com/inD1m2kc7oab",
                "https://pan.lanzoui.com/inD1m2kc7oab",
                "https://www.lanzoui.com/inD1m2kc7oab"
            ),
            attemptedUrls
        )
        assertEquals(listOf("pan.lanzoui.com", "www.lanzoui.com"), clearedFallbackHosts)
    }

    @Test
    fun distinguishesWrongPasscodeExpiredAndNetworkErrorsAndDoesNotFallbackOnBusinessErrors() = runBlocking {
        // 1. 提取码错误：立即终止，不重试备用域名
        var wrongPwdAttempts = 0
        try {
            LanzouShareSupport.executeWithBoundedMirrorFallback(
                shareUrl = "https://pan.lanzoui.com/inD1m2kc7oab",
                networkErrorMessage = { "网络错误" }
            ) { _, _ ->
                wrongPwdAttempts++
                throw LanzouShareException(LanzouErrorKind.PASSCODE_WRONG, "蓝奏提取码错误，请检查后重新解析")
            }
            fail("Expected PASSCODE_WRONG")
        } catch (e: LanzouShareException) {
            assertEquals(LanzouErrorKind.PASSCODE_WRONG, e.kind)
            assertEquals(1, wrongPwdAttempts)
        }

        // 2. 分享失效 / 已取消：立即终止，不重试备用域名
        var expiredAttempts = 0
        try {
            LanzouShareSupport.executeWithBoundedMirrorFallback(
                shareUrl = "https://pan.lanzoui.com/inD1m2kc7oab",
                networkErrorMessage = { "网络错误" }
            ) { _, _ ->
                expiredAttempts++
                throw LanzouShareException(LanzouErrorKind.EXPIRED, "蓝奏文件已取消分享或不存在")
            }
            fail("Expected EXPIRED")
        } catch (e: LanzouShareException) {
            assertEquals(LanzouErrorKind.EXPIRED, e.kind)
            assertEquals(1, expiredAttempts)
        }

        // 3. 所有有界受信域名均超时：归类为 NETWORK，且总尝试数严格有界（1 主域 + 3 备用域 = 4）
        var networkAttempts = 0
        try {
            LanzouShareSupport.executeWithBoundedMirrorFallback(
                shareUrl = "https://www.lanzou.com/inD1m2kc7oab",
                networkErrorMessage = { "蓝奏云网络连接或证书校验失败，请检查网络后重试" }
            ) { _, _ ->
                networkAttempts++
                throw SocketTimeoutException("connect timed out")
            }
            fail("Expected NETWORK")
        } catch (e: LanzouShareException) {
            assertEquals(LanzouErrorKind.NETWORK, e.kind)
            assertEquals("蓝奏云网络连接或证书校验失败，请检查网络后重试", e.message)
            assertEquals(4, networkAttempts)
        }

        // 4. 蓝奏优享（ilanzou）保持独立，绝不回退到标准蓝奏云域名
        val ilanzouAttempts = mutableListOf<String>()
        try {
            LanzouShareSupport.executeWithBoundedMirrorFallback(
                shareUrl = "https://www.ilanzou.com/s/ProShare42",
                networkErrorMessage = { "优享网络错误" }
            ) { url, _ ->
                ilanzouAttempts += url
                throw SocketTimeoutException("timeout")
            }
            fail("Expected NETWORK")
        } catch (_: LanzouShareException) {
            assertEquals(listOf("https://www.ilanzou.com/s/ProShare42"), ilanzouAttempts)
        }
    }

    @Test
    fun extractsSignAndRealFileNameFromProtectedSingleFilePageWithJsCommentsAndPlaceholderTitle() {
        // 脱敏自真实样本 inD1m2kc7oab：<title>文件</title> + 双重 var isngis + 注释诱饵 //data:{...}
        val sanitizedHtml = """
            <!DOCTYPE html>
            <html>
            <head><title>文件</title><meta name="description" content="文件大小：13.9 K" /></head>
            <body>
            <div class="n_box">
              <div class="n_box_ico"><span class="filename"><img src="https://images.bakstotre.com/assets/images/type/docx_max.gif"></span></div>
              <div class="n_box_3fn" id="filenajax">文件</div>
              <div class="n_file_info"><span class="n_file_infos">2025-01-08</span> <span class="n_file_infos">Win桌面</span></div>
              <div class="n_file"><div class="n_filesize">大小：13.9 K</div></div>
            </div>
            <script type="text/javascript">
            function down_p(){
                var kdns =1;
                var isngis = '';
                var isngis = 'REAL_SIGN_PAYLOAD_SAMPLE_12345';
                //data : { 'action':'downprocess','sign':isngis,'kd':kdns,'p':pwd, },
                $.ajax({
                    type : 'post',
                    url : 'https://apifile2.woozooo.com/ajaxfile.php?file=217288271',////
                    //data : { 'action':'downprocess','sign':isngis,'kd':kdns,'p':pwd, },/////data
                    data : { 'action':'downprocess','sign':isngis,'kd':kdns,'p':pwd, },//
                    //data : { 'action':'downprocess','sign':v,'kd':kdns,'p':pwd, },//
                    dataType : 'json'
                });
            }
            </script>
            </body>
            </html>
        """.trimIndent()

        // 占位词「文件」不会被当成真实文件名
        assertEquals("", LanzouShareSupport.extractMeaningfulTitle(sanitizedHtml))
        assertEquals("2025-01-08", LanzouShareSupport.extractUploadDate(sanitizedHtml))
        assertEquals("docx", LanzouShareSupport.extractIconTypeExtension(sanitizedHtml))

        val spec = LanzouShareSupport.extractDownprocessSpec(
            html = sanitizedHtml,
            origin = "https://pan.lanzoui.com",
            fallbackFileId = null,
            pwd = "a1b2",
            needsPwd = true
        )
        assertNotNull(spec)
        assertEquals("217288271", spec!!.fileId)
        assertEquals("https://apifile2.woozooo.com/ajaxfile.php?file=217288271", spec.ajaxUrl)
        val fieldMap = spec.fields.toMap()
        assertEquals("downprocess", fieldMap["action"])
        assertEquals("REAL_SIGN_PAYLOAD_SAMPLE_12345", fieldMap["sign"])
        assertEquals("a1b2", fieldMap["p"])
        assertEquals("1", fieldMap["kd"])

        // 密码校验返回的 date.inf 还原真实完整文件名；无 inf 时兜底带扩展名的 shareId 而非裸「文件」
        assertEquals(
            "建设项目环境影响评价公众意见表.docx",
            LanzouShareSupport.chooseSingleFileName(
                ajaxInf = "建设项目环境影响评价公众意见表.docx",
                htmlTitle = "",
                iconExt = "docx",
                shareId = "inD1m2kc7oab"
            )
        )
        assertEquals(
            "inD1m2kc7oab.docx",
            LanzouShareSupport.chooseSingleFileName(
                ajaxInf = null,
                htmlTitle = "",
                iconExt = "docx",
                shareId = "inD1m2kc7oab"
            )
        )
    }

    @Test
    fun parsesLanzovAndNoSpaceChineseCommaShareSentencesCleanly() {
        val parsed = ShareLinkParser.parse("公众意见表下载链接：https://wwyi.lanzov.com/inD1m2kc7oab，密码:6q0c")
        assertNotNull(parsed)
        assertEquals(SharePlatform.LANZOU, parsed!!.platform)
        assertEquals("inD1m2kc7oab", parsed.shareId)
        assertEquals("6q0c", parsed.pwd)

        assertEquals(
            "https://www.lanzou.com/inD1m2kc7oab",
            LanzouConstants.normalizeShareUrl("https://www.lanzou.com/inD1m2kc7oab 密码:6q0c")
        )
    }

    @Test
    fun extractsObfuscatedFolderParamsDocumentTitleAndAjaxFilesPluralEndpoint() {
        val folderHtml = """
            <html><head><title></title></head><body>
            <script>
            var imz1jr = '25.1.15公参文件夹';
            document.title = imz1jr;
            var ib2dg5 = '1797233935';
            var _h0phy = '35ba95deb211586b0a0b66e5be5ed521';
            function file() {
                $.ajax({
                    type: 'post',
                    url: '/filemoreajax.php?file=11317392',
                    data: {
                        'lx': 2,
                        'fid': 11317392,
                        'uid': '2531959',
                        'puid': 'PUBLIC_PUID_TOKEN',
                        'pg': pgs,
                        'rep': '0',
                        't': ib2dg5,
                        'k': _h0phy,
                        'up': 1,
                        'ls': 1,
                        'pwd': pwd
                    }
                });
            }
            </script></body></html>
        """.trimIndent()

        assertEquals("25.1.15公参文件夹", LanzouShareSupport.extractMeaningfulTitle(folderHtml))
        val folderSpec = LanzouShareSupport.extractFolderAjaxSpec(folderHtml, "https://pan.lanzoui.com", "b004i57vfc")
        assertNotNull(folderSpec)
        assertEquals("https://pan.lanzoui.com/filemoreajax.php?file=11317392", folderSpec!!.ajaxUrl)
        val folderFields = folderSpec.baseFields.toMap()
        assertEquals("2", folderFields["lx"])
        assertEquals("11317392", folderFields["fid"])
        assertEquals("1797233935", folderFields["t"])
        assertEquals("35ba95deb211586b0a0b66e5be5ed521", folderFields["k"])
        assertEquals("PUBLIC_PUID_TOKEN", folderFields["puid"])

        val iframeHtml = """
            <script>
            var wp_sign = 'WP_SIGN_SAMPLE';
            var ajaxdata = 'PSS0';
            var kdns = 1;
            $.ajax({
                type: 'post',
                url: '/ajaxfiles.php?file=218419726',
                data: { 'action':'downprocess','websignkey':ajaxdata,'signs':ajaxdata,'sign':wp_sign,'websign':'2','kd':kdns,'ves':1 }
            });
            </script>
        """.trimIndent()
        val downSpec = LanzouShareSupport.extractDownprocessSpec(iframeHtml, "https://pan.lanzoui.com", null, null, false)
        assertNotNull(downSpec)
        assertEquals("https://pan.lanzoui.com/ajaxfiles.php?file=218419726", downSpec!!.ajaxUrl)
    }

    @Test
    fun encryptedFolderMemberRecognizesLandingPageAndPasscodeIndependentlyWithOrWithoutQueryAndOwnPassword() {
        // 1. 加密文件夹（父提取码 bx21）下的子项：无论带 ?webpage=... 查询串还是不带查询串，都完整构造成员落地页 URL
        assertEquals(
            "https://pan.lanzoui.com/iLowW2l0gplg?webpage=sig123",
            LanzouShareSupport.buildFolderMemberUrl("https://pan.lanzoui.com", "iLowW2l0gplg?webpage=sig123")
        )
        assertEquals(
            "https://pan.lanzoui.com/inD1m2kc7oab",
            LanzouShareSupport.buildFolderMemberUrl("https://pan.lanzoui.com/", "/inD1m2kc7oab")
        )

        val unpasswordedMemberIframe = """
            <script>
            var wp_sign = 'WP_SIGN_SAMPLE';
            var ajaxdata = 'PSS0';
            ${'$'}.ajax({ url: '/ajaxfiles.php?file=218419726', data: { 'action':'downprocess','websignkey':ajaxdata,'signs':ajaxdata,'sign':wp_sign,'kd':1,'ves':1 } });
            </script>
        """.trimIndent()

        // 父文件夹需要密码（bx21），但子文件本身无密码：不得继承 needsPwd 或误传 bx21
        val noPwdPolicy = LanzouShareSupport.resolveMemberPasscodePolicy(
            memberUrl = "https://pan.lanzoui.com/iLowW2l0gplg?webpage=sig123",
            parentNeedsPwd = true,
            targetHtml = unpasswordedMemberIframe,
            providedPwd = "bx21"
        )
        assertFalse(noPwdPolicy.passwordRequired)
        assertEquals(null, noPwdPolicy.effectivePwd)

        // 2. 子文件本身有独立密码（含 function down_p）：父文件夹密码 bx21 绝不能冒充子文件密码
        val ownPwdMemberHtml = """
            <div id="pwbox"><script>function down_p(){ var isngis='SIG_OWN'; $.ajax({ url:'/ajaxfile.php?file=99', data:{'action':'downprocess','sign':isngis,'kd':1,'p':pwd} }); }</script></div>
        """.trimIndent()
        val ownPwdMissing = LanzouShareSupport.resolveMemberPasscodePolicy(
            memberUrl = "https://pan.lanzoui.com/bareItemId",
            parentNeedsPwd = true,
            targetHtml = ownPwdMemberHtml,
            providedPwd = "bx21",
            subItemPwd = null
        )
        assertTrue(ownPwdMissing.passwordRequired)
        assertEquals(null, ownPwdMissing.effectivePwd)

        // 若显式提供子文件独立密码，则按子文件密码放行
        val ownPwdSupplied = LanzouShareSupport.resolveMemberPasscodePolicy(
            memberUrl = "https://pan.lanzoui.com/bareItemId",
            parentNeedsPwd = true,
            targetHtml = ownPwdMemberHtml,
            providedPwd = "bx21",
            subItemPwd = "own9"
        )
        assertTrue(ownPwdSupplied.passwordRequired)
        assertEquals("own9", ownPwdSupplied.effectivePwd)
    }

    @Test
    fun infZeroStatusDoesNotOverwriteRealNameWhileLegitimateNumericNamesAndPathSafetyArePreserved() {
        // 无密码接口返回数值 0 或 "0" 状态码：忽略之，保留真实文件名与 .docx 后缀
        assertEquals(null, LanzouShareSupport.extractAjaxInfFileName(0, isPasswordVerifyEndpoint = false))
        assertEquals(null, LanzouShareSupport.extractAjaxInfFileName("0", isPasswordVerifyEndpoint = false))
        assertEquals(
            "附件1-建设项目环境影响评价公众意见表.docx",
            LanzouShareSupport.chooseSingleFileName(
                ajaxInf = LanzouShareSupport.extractAjaxInfFileName(0, isPasswordVerifyEndpoint = false),
                htmlTitle = "附件1-建设项目环境影响评价公众意见表.docx",
                iconExt = "",
                shareId = "iLowW2l0gplg",
                urlPathHint = "https://pdf3.webgetstore.com/hash/5b5d.docx?"
            )
        )

        // 合法纯数字文件名（无论带后缀 "0.txt" 或不带后缀 "123456" / 密码校验接口返回 "007"）必须完整保留
        assertEquals(
            "0.txt",
            LanzouShareSupport.chooseSingleFileName(
                ajaxInf = null,
                htmlTitle = "0.txt",
                iconExt = "",
                shareId = "iNum1"
            )
        )
        assertEquals(
            "123456",
            LanzouShareSupport.chooseSingleFileName(
                ajaxInf = null,
                htmlTitle = "123456",
                iconExt = "",
                shareId = "iNum2"
            )
        )
        assertEquals(
            "123456",
            LanzouShareSupport.extractAjaxInfFileName("123456", isPasswordVerifyEndpoint = true)
        )

        // 路径越界防御：拒绝 ".."、净化分隔符
        assertEquals("", LanzouShareSupport.sanitizeSingleFileName("../.."))
        val sanitized = LanzouShareSupport.chooseSingleFileName(
            ajaxInf = "../../etc/passwd",
            htmlTitle = "",
            iconExt = "",
            shareId = "safeId"
        )
        assertFalse(sanitized.contains('/'))
        assertFalse(sanitized.contains('\\'))
    }

    @Test
    fun validFileNameContainingBuCunZaiIsNotMisclassifiedAsExpiredAndChallengeCookiesAreIsolated() {
        val validHtmlWithBuCunZai = """
            <html><head><title>不存在的骑士.docx - 蓝奏云</title></head>
            <body>
            <div class="n_box_3fn" id="filenajax">不存在的骑士.docx</div>
            <iframe src="/fn?abc123"></iframe>
            <script>
            $.ajax({ url: '/ajaxfiles.php?file=123456', data: { 'action':'downprocess','sign':'S1','websignkey':'K1' } });
            </script>
            </body></html>
        """.trimIndent()
        assertFalse(LanzouShareSupport.isExpiredShareHtml(validHtmlWithBuCunZai))
        assertEquals(
            "不存在的骑士.docx",
            LanzouShareSupport.chooseSingleFileName(
                ajaxInf = "不存在的骑士.docx",
                htmlTitle = "不存在的骑士.docx",
                iconExt = "docx",
                shareId = "iKnight"
            )
        )

        val trulyExpiredHtml = """
            <html><body><div class="off"><div class="o_t">文件取消分享了</div><p>您访问的文件不存在或已失效</p></div></body></html>
        """.trimIndent()
        assertTrue(LanzouShareSupport.isExpiredShareHtml(trulyExpiredHtml))

        // 请求级挑战 Cookie 隔离：并发请求同一镜像域名互不污染，清理回退 host 互不影响
        val storeA = LanzouChallengeCookieStore()
        val storeB = LanzouChallengeCookieStore()
        storeA.set("pan.lanzoui.com", "acw_sc__v2", "cookieA")
        storeB.set("pan.lanzoui.com", "acw_sc__v2", "cookieB")
        assertEquals("acw_sc__v2=cookieA", storeA.headerFor("pan.lanzoui.com"))
        assertEquals("acw_sc__v2=cookieB", storeB.headerFor("pan.lanzoui.com"))
        storeA.clearHost("pan.lanzoui.com")
        assertEquals("", storeA.headerFor("pan.lanzoui.com"))
        assertEquals("acw_sc__v2=cookieB", storeB.headerFor("pan.lanzoui.com"))
    }

    @Test
    fun repositoryForwardsSubItemPwdOnlyWhenSuppliedWithoutLeakingParentPasscode() = runBlocking {
        val ajaxPasswordsSent = mutableListOf<String>()
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                fun resp(code: Int, contentType: String, bodyText: String = ""): Response =
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("OK")
                        .body(bodyText.toResponseBody(contentType.toMediaType()))
                        .build()

                when {
                    url == "https://pan.lanzoui.com/bParent1" -> resp(
                        200,
                        "text/html",
                        """
                        <html><head><title>测试加密文件夹</title></head><body>
                        <div id="pwdload"></div>
                        <script>
                        var ib = '1001'; var hk = 'hkey';
                        ${'$'}.ajax({ url: '/filemoreajax.php?file=1001', data: {'lx':2,'fid':1001,'uid':'9','pg':pg,'rep':'0','t':ib,'k':hk,'pwd':pwd} });
                        </script></body></html>
                        """.trimIndent()
                    )
                    url == "https://pan.lanzoui.com/iChildOwnPwd" -> resp(
                        200,
                        "text/html",
                        """
                        <html><head><title>子项加密.pdf - 蓝奏云</title></head><body>
                        <div id="pwbox"></div>
                        <script>
                        function down_p(){
                            var isngis = 'CHILD_SIGN';
                            ${'$'}.ajax({ url: '/ajaxfile.php?file=99', data: {'action':'downprocess','sign':isngis,'kd':1,'p':pwd} });
                        }
                        </script></body></html>
                        """.trimIndent()
                    )
                    url == "https://pan.lanzoui.com/ajaxfile.php?file=99" -> {
                        val form = req.body as FormBody
                        val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
                        ajaxPasswordsSent += fields["p"].orEmpty()
                        // Return HTTP 429 after capturing FormBody so Android SDK's stub JSONObject is not invoked on JVM.
                        resp(429, "text/plain", "rate limited after recording form body")
                    }
                    else -> resp(404, "text/plain", "unexpected url $url")
                }
            }
            .build()

        val repo = LanzouResolveRepository(LanzouApi { fakeClient })
        val session = repo.createSession("https://pan.lanzoui.com/bParent1", pwd = "bx21", cookie = "").getOrThrow()
        val child = com.yunx.app.data.network.model.ShareFile(
            fid = "iChildOwnPwd",
            fname = "子项加密.pdf",
            fsize = 2048L,
            isdir = false,
            pdirFid = "",
            fidToken = "https://pan.lanzoui.com/iChildOwnPwd"
        )

        // 1. 不传子项提取码时，不得继承父文件夹提取码 bx21，明确返回 PASSCODE_REQUIRED
        val missingRes = repo.getGuestShareDownloadLink(session, child, subItemPwd = null)
        assertTrue(missingRes.isFailure)
        assertEquals(LanzouErrorKind.PASSCODE_REQUIRED, (missingRes.exceptionOrNull() as LanzouShareException).kind)
        assertTrue(ajaxPasswordsSent.isEmpty())

        // 2. getShareDownloadLink 重载同样透传并受独立密码校验约束
        val missingViaShareRes = repo.getShareDownloadLink(session, child, cookie = "", subItemPwd = null)
        assertTrue(missingViaShareRes.isFailure)
        assertEquals(LanzouErrorKind.PASSCODE_REQUIRED, (missingViaShareRes.exceptionOrNull() as LanzouShareException).kind)

        // 3. 传入子项独立提取码 own9 时，真正提交至 ajaxfile 表单的 p 字段精确为 own9
        repo.getGuestShareDownloadLink(session, child, subItemPwd = "own9")
        assertEquals(listOf("own9"), ajaxPasswordsSent)
    }
}
