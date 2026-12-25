package com.deniscerri.ytdl.ui.downloadcard

import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.util.DownloadFailure
import com.deniscerri.ytdl.util.DownloadFailure.Action
import com.deniscerri.ytdl.util.DownloadFailure.Source
import com.deniscerri.ytdl.util.DownloadFailure.Type
import com.deniscerri.ytdl.util.extractors.ytdlp.YTDLPUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidR4BehaviorTest {

    private fun resultItem(
        id: Long = 0L,
        url: String = "https://example.com/v1",
        title: String = "Clip",
        duration: String = "0:10",
        thumb: String = "",
        website: String = "Example",
        playlistURL: String? = "",
        playlistIndex: Int? = null,
        formats: List<Format> = emptyList(),
    ) = ResultItem(
        id = id,
        url = url,
        title = title,
        author = "author",
        duration = duration,
        thumb = thumb,
        website = website,
        playlistTitle = "",
        formats = formats,
        urls = "",
        chapters = null,
        playlistURL = playlistURL,
        playlistIndex = playlistIndex
    )

    // --- 1. Multi-select, duplicate/zero IDs, stale selection never falls back to all ---

    @Test
    fun multiSelectHandlesZeroAndDuplicateIdsAndSharedUrlsWithoutCollision() {
        val item1 = resultItem(id = 0L, url = "https://x.com/u/status/1", playlistIndex = 1, title = "Clip 1")
        val item2 = resultItem(id = 0L, url = "https://x.com/u/status/1", playlistIndex = 2, title = "Clip 2")
        val item3 = resultItem(id = 7L, url = "https://x.com/u/status/1", playlistIndex = 3, title = "Clip 3")
        val item4 = resultItem(id = 7L, url = "https://x.com/u/status/1", playlistIndex = 4, title = "Clip 4")

        val keys = listOf(item1, item2, item3, item4).mapIndexed { idx, it ->
            MultiResultCardLogic.buildRowKey(idx, it)
        }
        assertEquals(4, keys.toSet().size)

        // Toggle second item only
        var selected = MultiResultCardLogic.toggleSelection(emptySet(), keys[1])
        val summary = MultiResultCardLogic.summarizeSelection(selected, keys)
        assertEquals(1, summary.selectedCount)
        assertTrue(summary.hasSelection)
        assertFalse(summary.allSelected)

        // Press "Download selected (1)" -> ONLY item2
        val resolved = MultiResultCardLogic.resolveBatchTargets(
            rows = listOf(item1, item2, item3, item4).zip(keys),
            selectedKeysSnapshot = selected,
            selectedMode = true,
            keyOf = { it.second }
        )
        assertTrue(resolved is MultiResultCardLogic.BatchTargetResolution.Ready)
        val targets = (resolved as MultiResultCardLogic.BatchTargetResolution.Ready).targets
        assertEquals(listOf("Clip 2"), targets.map { it.first.title })

        // Select all -> toggle again clears all
        selected = MultiResultCardLogic.toggleSelectAll(selected, keys)
        assertEquals(4, selected.size)
        assertTrue(MultiResultCardLogic.summarizeSelection(selected, keys).allSelected)
        selected = MultiResultCardLogic.toggleSelectAll(selected, keys)
        assertTrue(selected.isEmpty())
    }

    @Test
    fun emptyOrStaleSelectionInSelectedModeNeverSilentlyDownloadsAll() {
        val rows = listOf("k1", "k2", "k3")
        val emptyRes = MultiResultCardLogic.resolveBatchTargets(
            rows = rows,
            selectedKeysSnapshot = emptySet(),
            selectedMode = true,
            keyOf = { it }
        )
        assertEquals(MultiResultCardLogic.BatchTargetResolution.EmptySelection, emptyRes)

        val staleRes = MultiResultCardLogic.resolveBatchTargets(
            rows = rows,
            selectedKeysSnapshot = setOf("stale_key_99"),
            selectedMode = true,
            keyOf = { it }
        )
        assertEquals(MultiResultCardLogic.BatchTargetResolution.EmptySelection, staleRes)

        // When selectedMode == false (unselected default), downloads all
        val allRes = MultiResultCardLogic.resolveBatchTargets(
            rows = rows,
            selectedKeysSnapshot = emptySet(),
            selectedMode = false,
            keyOf = { it }
        )
        assertTrue(allRes is MultiResultCardLogic.BatchTargetResolution.Ready)
        assertEquals(rows, (allRes as MultiResultCardLogic.BatchTargetResolution.Ready).targets)
    }

    // --- 2. Preview target resolution: independent URL vs shared playlist URL vs ambiguous ---

    @Test
    fun previewTargetNeverAppliesGlobalPlaylistIndexToIndependentUrls() {
        val item1 = resultItem(
            id = 1L,
            url = "https://www.youtube.com/watch?v=AAA",
            playlistURL = "https://www.youtube.com/playlist?list=PL1",
            playlistIndex = 1
        )
        val item2 = resultItem(
            id = 2L,
            url = "https://www.youtube.com/watch?v=BBB",
            playlistURL = "https://www.youtube.com/playlist?list=PL1",
            playlistIndex = 2
        )

        val target2 = PreviewPlaybackLogic.resolveTarget(item2, siblings = listOf(item1, item2))
        assertEquals(PreviewPlaybackLogic.PreviewTarget.DirectUrl("https://www.youtube.com/watch?v=BBB"), target2)

        val plan = PreviewPlaybackLogic.buildRequestPlan("https://www.youtube.com/watch?v=BBB", playlistIndex = null)
        assertTrue(plan.useNoPlaylist)
        assertEquals("1", plan.playlistItemsArg)
    }

    @Test
    fun previewTargetUsesExactPlaylistIndexForSharedPostUrlAndRejectsAmbiguousItems() {
        val shared1 = resultItem(
            id = 1L,
            url = "https://x.com/user/status/999",
            playlistURL = "https://x.com/user/status/999",
            playlistIndex = 1
        )
        val shared2 = resultItem(
            id = 2L,
            url = "https://x.com/user/status/999",
            playlistURL = "https://x.com/user/status/999",
            playlistIndex = 2
        )

        val t1 = PreviewPlaybackLogic.resolveTarget(shared1, siblings = listOf(shared1, shared2))
        val t2 = PreviewPlaybackLogic.resolveTarget(shared2, siblings = listOf(shared1, shared2))
        assertEquals(PreviewPlaybackLogic.PreviewTarget.PlaylistItem("https://x.com/user/status/999", 1), t1)
        assertEquals(PreviewPlaybackLogic.PreviewTarget.PlaylistItem("https://x.com/user/status/999", 2), t2)
        assertNotEquals(t1.cacheKey, t2.cacheKey)

        val plan2 = PreviewPlaybackLogic.buildRequestPlan("https://x.com/user/status/999", playlistIndex = 2)
        assertFalse(plan2.useNoPlaylist)
        assertEquals("2", plan2.playlistItemsArg)

        // Missing playlistIndex on shared URL -> explicit Ambiguous failure (never silently plays item 1)
        val missingIdx1 = resultItem(id = 1L, url = "https://x.com/user/status/888", playlistIndex = null)
        val missingIdx2 = resultItem(id = 2L, url = "https://x.com/user/status/888", playlistIndex = null)
        val amb = PreviewPlaybackLogic.resolveTarget(missingIdx2, siblings = listOf(missingIdx1, missingIdx2))
        assertTrue(amb is PreviewPlaybackLogic.PreviewTarget.Ambiguous)

        // Duplicate playlistIndex on shared URL -> explicit Ambiguous failure
        val dup1 = resultItem(id = 1L, url = "https://x.com/user/status/777", playlistIndex = 1)
        val dup2 = resultItem(id = 2L, url = "https://x.com/user/status/777", playlistIndex = 1)
        assertTrue(PreviewPlaybackLogic.resolveTarget(dup2, siblings = listOf(dup1, dup2)) is PreviewPlaybackLogic.PreviewTarget.Ambiguous)
    }

    // --- 3. PreviewTrackSessionCache TTL, LRU, invalidation ---

    @Test
    fun previewTrackSessionCacheHonorsTtlEvictionAndInvalidation() {
        var now = 1_000L
        val cache = PreviewTrackSessionCache(maxEntries = 2, ttlMs = 5_000L, clockMs = { now })
        val t1 = listOf(YTDLPUtil.PreviewTrack("https://cdn.test/1.mp4", "https", emptyMap()))
        val t2 = listOf(YTDLPUtil.PreviewTrack("https://cdn.test/2.mp4", "https", emptyMap()))
        val t3 = listOf(YTDLPUtil.PreviewTrack("https://cdn.test/3.mp4", "https", emptyMap()))

        cache.put("k1", t1)
        cache.put("k2", t2)
        assertEquals(t1, cache.get("k1")) // k1 becomes most-recently-used

        cache.put("k3", t3) // evicts k2
        assertNotNull(cache.get("k1"))
        assertNull(cache.get("k2"))
        assertNotNull(cache.get("k3"))

        // Invalidate on failure/retry
        cache.invalidate("k1")
        assertNull(cache.get("k1"))

        // TTL expiry
        now += 6_000L
        assertNull(cache.get("k3"))
    }

    // --- 4. GIF / animated video detection without false positives ---

    @Test
    fun gifLoopDetectionMatchesExplicitGifAndTweetVideoWithoutFalsePositives() {
        val tweetGif = resultItem(
            url = "https://x.com/user/status/1",
            formats = listOf(
                Format(format_id = "0", container = "mp4", vcodec = "avc1", acodec = "none", url = "https://video.twimg.com/tweet_video/abc123.mp4")
            )
        )
        assertTrue(PreviewPlaybackLogic.isLoopingAnimation(tweetGif))

        val explicitGifFormat = resultItem(
            url = "https://example.com/anim",
            formats = listOf(Format(format_id = "gif", container = "gif", vcodec = "gif", acodec = "none"))
        )
        assertTrue(PreviewPlaybackLogic.isLoopingAnimation(explicitGifFormat))

        // Normal short silent video whose title mentions "GIF" MUST NOT auto-loop
        val normalVideoWithGifTitle = resultItem(
            url = "https://example.com/watch?v=123",
            title = "How to make a GIF in 3 seconds",
            duration = "0:03",
            formats = listOf(
                Format(format_id = "137", container = "mp4", vcodec = "avc1.640028", acodec = "none", url = "https://cdn.example.com/video.mp4")
            )
        )
        assertFalse(PreviewPlaybackLogic.isLoopingAnimation(normalVideoWithGifTitle))
    }

    // --- 5. Direct mode never prompts proxy + Cookie redaction after semicolons ---

    @Test
    fun directYtDlpFailureNeverPromptsProxyAndSanitizesFullCookieHeader() {
        val proxyErr = "Unable to connect to proxy 127.0.0.1:7890"
        val directRes = DownloadFailure.classify(proxyErr, Source.YT_DLP, proxyConfigured = false)
        assertEquals(Type.CONNECTION, directRes.type)
        assertEquals(listOf(Action.RETRY), directRes.actions)
        assertFalse(directRes.actions.contains(Action.PROXY_SETTINGS))
        assertFalse(directRes.actions.contains(Action.CHECK_PROXY))

        val timeoutDirect = DownloadFailure.classify("Read timed out", Source.YT_DLP, proxyConfigured = false)
        assertEquals(listOf(Action.RETRY), timeoutDirect.actions)

        val rawWithSecrets = "ERROR: HTTP 403 https://cdn.example.com/v.mp4?x-sig=SECRET1&token=SECRET2\nCookie: a=1; sessionid=SUPERSECRET; auth_token=LEAKME"
        val clean = DownloadFailure.sanitizeDetail(rawWithSecrets)
        assertFalse(clean.contains("SECRET1"))
        assertFalse(clean.contains("SECRET2"))
        assertFalse(clean.contains("SUPERSECRET"))
        assertFalse(clean.contains("LEAKME"))
        assertTrue(clean.contains("https://cdn.example.com/v.mp4?<redacted>"))
    }

    // --- 6. Simplified quality summary ---

    @Test
    fun formatSimpleSummaryHighlightsRecommendationResolutionContainerAndKnownSize() {
        val hd = Format(
            format_id = "137",
            container = "mp4",
            vcodec = "avc1.640028",
            acodec = "none",
            filesize = 25_165_824L,
            isFilesizeApprox = true,
            format_note = "1080p",
            _width = "1920",
            _height = "1080"
        )
        val summaryRec = StudioFormatCurator.formatSimpleSummary(hd, isRecommended = true)
        assertEquals("推荐 · 1080P · MP4 · 约 24 MB", summaryRec)
        assertFalse(summaryRec.contains("H.264"))
        assertFalse(summaryRec.contains("137"))

        val unknownSize = hd.copy(filesize = 0L)
        val summaryNoSize = StudioFormatCurator.formatSimpleSummary(unknownSize, isRecommended = false)
        assertEquals("1080P · MP4", summaryNoSize)
        assertFalse(summaryNoSize.contains("未知"))
    }

    // --- 7. Parsed-format preview selection & header cache ---

    @Test
    fun selectPreviewTracksPicksXTweetVideoSilentGifAndPrefersUnder720() {
        val formats = listOf(
            Format(
                format_id = "http-2176",
                container = "mp4",
                vcodec = "avc1.640020",
                acodec = "none",
                protocol = "https",
                _width = "1080",
                _height = "1080",
                tbr = "2176k",
                url = "https://video.twimg.com/tweet_video/big.mp4"
            ),
            Format(
                format_id = "http-832",
                container = "mp4",
                vcodec = "avc1.4d401f",
                acodec = "none",
                protocol = "https",
                _width = "720",
                _height = "720",
                tbr = "832k",
                url = "https://video.twimg.com/tweet_video/mid.mp4"
            ),
            Format(
                format_id = "http-256",
                container = "mp4",
                vcodec = "avc1.4d4015",
                acodec = "none",
                protocol = "https",
                _width = "320",
                _height = "320",
                tbr = "256k",
                url = "https://video.twimg.com/tweet_video/small.mp4"
            )
        )
        val tracks = PreviewPlaybackLogic.selectPreviewTracksFromFormats(formats) { url ->
            mapOf("Referer" to "https://x.com/", "Cookie" to "auth_token=SECRET", "User-Agent" to "TestUA")
        }
        assertEquals(1, tracks.size)
        assertEquals("https://video.twimg.com/tweet_video/mid.mp4", tracks[0].url)
        assertEquals("https", tracks[0].protocol)
        assertEquals(mapOf("Referer" to "https://x.com/", "User-Agent" to "TestUA"), tracks[0].headers)
    }

    @Test
    fun selectPreviewTracksSupportsGenericDirectMp4WithMissingCodecs() {
        val rawGeneric = listOf(
            Format(
                format_id = "0",
                container = "mp4",
                vcodec = "",
                acodec = "",
                protocol = "https",
                url = "https://cdn.example.com/direct.mp4"
            )
        )
        assertEquals(
            listOf("https://cdn.example.com/direct.mp4"),
            PreviewPlaybackLogic.selectPreviewTracksFromFormats(rawGeneric).map { it.url }
        )

        val fallbackParsed = listOf(
            Format(
                format_id = "0",
                container = "mp4",
                vcodec = "mp4",
                acodec = "",
                protocol = "https",
                url = "https://cdn.example.com/parsed.mp4"
            )
        )
        assertEquals(
            listOf("https://cdn.example.com/parsed.mp4"),
            PreviewPlaybackLogic.selectPreviewTracksFromFormats(fallbackParsed).map { it.url }
        )
    }

    @Test
    fun selectPreviewTracksPrefersProgressiveMuxedUnder720Over1080AndM3u8() {
        val formats = listOf(
            Format(
                format_id = "hls-720",
                container = "mp4",
                vcodec = "avc1",
                acodec = "mp4a",
                protocol = "m3u8_native",
                _height = "720",
                tbr = "2500k",
                url = "https://cdn.example.com/hls720.m3u8"
            ),
            Format(
                format_id = "mp4-1080",
                container = "mp4",
                vcodec = "avc1",
                acodec = "mp4a",
                protocol = "https",
                _height = "1080",
                tbr = "4000k",
                url = "https://cdn.example.com/full1080.mp4"
            ),
            Format(
                format_id = "mp4-720",
                container = "mp4",
                vcodec = "avc1",
                acodec = "mp4a",
                protocol = "https",
                _height = "720",
                tbr = "1500k",
                url = "https://cdn.example.com/prog720.mp4"
            )
        )
        val tracks = PreviewPlaybackLogic.selectPreviewTracksFromFormats(formats)
        assertEquals(1, tracks.size)
        assertEquals("https://cdn.example.com/prog720.mp4", tracks[0].url)
    }

    @Test
    fun selectPreviewTracksMergesDashVideoUnder720AndBestAudioWithTbrTieBreak() {
        val formats = listOf(
            Format(
                format_id = "v-1080",
                container = "mp4",
                vcodec = "avc1",
                acodec = "none",
                protocol = "https",
                _height = "1080",
                tbr = "3500k",
                url = "https://cdn.example.com/v1080.mp4"
            ),
            Format(
                format_id = "v-720-low",
                container = "mp4",
                vcodec = "avc1",
                acodec = "none",
                protocol = "https",
                _height = "720",
                tbr = "900.5k",
                url = "https://cdn.example.com/v720-low.mp4"
            ),
            Format(
                format_id = "v-720-high",
                container = "mp4",
                vcodec = "avc1",
                acodec = "none",
                protocol = "https",
                _height = "720",
                tbr = "1800.2k",
                url = "https://cdn.example.com/v720-high.mp4"
            ),
            Format(
                format_id = "a-low",
                container = "m4a",
                vcodec = "none",
                acodec = "mp4a.40.2",
                protocol = "https",
                tbr = "64k",
                url = "https://cdn.example.com/a64.m4a"
            ),
            Format(
                format_id = "a-high",
                container = "m4a",
                vcodec = "none",
                acodec = "mp4a.40.2",
                protocol = "https",
                tbr = "128k",
                url = "https://cdn.example.com/a128.m4a"
            )
        )
        val tracks = PreviewPlaybackLogic.selectPreviewTracksFromFormats(formats)
        assertEquals(
            listOf("https://cdn.example.com/v720-high.mp4", "https://cdn.example.com/a128.m4a"),
            tracks.map { it.url }
        )
    }

    @Test
    fun selectPreviewTracksExcludesInvalidNonMediaAndCredentialedUrls() {
        val formats = listOf(
            Format(format_id = "sb", container = "mhtml", vcodec = "images", acodec = "none", format_note = "storyboard", url = "https://cdn.example.com/sb.mhtml"),
            Format(format_id = "img", container = "jpg", vcodec = "none", acodec = "none", url = "https://cdn.example.com/thumb.jpg"),
            Format(format_id = "sub", container = "vtt", vcodec = "none", acodec = "none", url = "https://cdn.example.com/sub.vtt"),
            Format(format_id = "file", container = "mp4", vcodec = "avc1", acodec = "mp4a", url = "file:///data/local/v.mp4"),
            Format(format_id = "cred", container = "mp4", vcodec = "avc1", acodec = "mp4a", url = "https://user:pass@cdn.example.com/v.mp4"),
            Format(format_id = "dash", container = "mp4", vcodec = "avc1", acodec = "mp4a", protocol = "http_dash_segments", url = "https://cdn.example.com/manifest.mpd")
        )
        assertTrue(PreviewPlaybackLogic.selectPreviewTracksFromFormats(formats).isEmpty())
        assertTrue(PreviewPlaybackLogic.selectPreviewTracksFromFormats(emptyList()).isEmpty())
    }

    @Test
    fun filterAllowedHeadersKeepsAllowlistDedupesAndRejectsCrlfAndCredentials() {
        val filtered = PreviewPlaybackLogic.filterAllowedHeaders(
            mapOf(
                "Referer" to "https://site.a/",
                "Origin" to "https://site.a",
                "Cookie" to "sid=SECRET",
                "Authorization" to "Bearer SECRET",
                "X-Csrf-Token" to "CSRF_SECRET",
                "Proxy-Authorization" to "Basic SECRET",
                "Accept" to "*/*"
            ),
            mapOf(
                "referer" to "https://site.b/",
                "User-Agent" to "Bad\r\nInjected: 1"
            )
        )
        assertEquals(
            mapOf(
                "referer" to "https://site.b/",
                "Origin" to "https://site.a",
                "Accept" to "*/*"
            ),
            filtered
        )
    }

    @Test
    fun previewTrackSessionCacheRetainsAtLeastTwentyItemsAndManagesHeaderLifecycle() {
        var now = 10_000L
        val cache = PreviewTrackSessionCache(clockMs = { now })

        for (i in 1..25) {
            cache.put("playlist:https://x.com/u/status/1#$i", listOf(YTDLPUtil.PreviewTrack("https://cdn.test/$i.mp4", "https", emptyMap())))
        }
        assertEquals(25, cache.size)
        assertNotNull(cache.get("playlist:https://x.com/u/status/1#1"))
        assertNotNull(cache.get("playlist:https://x.com/u/status/1#25"))

        cache.rememberHeaders(
            "https://cdn.test/1.mp4",
            mapOf("Referer" to "https://x.com/", "Cookie" to "SECRET")
        )
        assertEquals(mapOf("Referer" to "https://x.com/"), cache.getHeaders("https://cdn.test/1.mp4"))

        cache.invalidateHeaders(listOf("https://cdn.test/1.mp4"))
        assertTrue(cache.getHeaders("https://cdn.test/1.mp4").isEmpty())

        cache.rememberHeaders("https://cdn.test/2.mp4", mapOf("Origin" to "https://x.com"))
        now += 301_000L
        assertTrue(cache.getHeaders("https://cdn.test/2.mp4").isEmpty())
        assertNull(cache.get("playlist:https://x.com/u/status/1#25"))
    }
}
