package com.deniscerri.ytdl.ui.downloadcard

import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.util.extractors.ytdlp.YTDLPUtil
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiResultPreviewReuseAndPreloadTest {

    private fun resultItem(
        id: Long = 0L,
        url: String = "https://x.com/prettyleedo/status/2128808998648598888",
        title: String = "GIF",
        playlistURL: String? = "",
        playlistIndex: Int? = null,
        playlistTitle: String = "Thread",
        formats: List<Format> = emptyList(),
    ) = ResultItem(
        id = id,
        url = url,
        title = title,
        author = "author",
        duration = "0:03",
        thumb = "",
        website = "Twitter",
        playlistTitle = playlistTitle,
        formats = formats,
        urls = "",
        chapters = null,
        playlistURL = playlistURL,
        playlistIndex = playlistIndex,
    )

    @Test
    fun fourteenSamePostGifsHitExactIndexWithZeroRemoteCallsAndNoCrossClip() = runBlocking {
        val cache = PreviewTrackSessionCache(maxEntries = 32, ttlMs = 300_000L)
        val preloader = MultiResultPreviewPreloader(cache = cache)
        val postUrl = "https://x.com/prettyleedo/status/2128808998648598888"

        // Simulate 14 items from the same X post where playlistURL was blank during single-line JSON parse
        // and each item has a silent tweet_video MP4 with acodec="none" and missing vcodec.
        val items = (1..14).map { idx ->
            val fmt = Format(
                format_id = "http-0",
                container = "mp4",
                vcodec = "",
                acodec = "none",
                protocol = "https",
                url = "https://video.twimg.com/tweet_video/gif_$idx.mp4",
            )
            val item = resultItem(
                id = idx.toLong(),
                url = postUrl,
                title = "GIF $idx",
                playlistURL = "",
                playlistIndex = idx,
                formats = listOf(fmt),
            )
            cache.rememberHeaders(
                fmt.url!!,
                mapOf("Referer" to "https://x.com/", "Cookie" to "auth_token=SECRET")
            )
            val seeded = PreviewPlaybackLogic.seedFromParsedEntry(
                item = item,
                isMultiEntry = true,
                formats = listOf(fmt),
                cache = cache,
            )
            assertEquals(1, seeded.size)
            assertEquals("https://video.twimg.com/tweet_video/gif_$idx.mp4", seeded[0].url)
            item
        }

        var remoteCalls = 0
        // Play all 14 items in non-sequential order (6, 1, 14, 2..5, 7..13)
        val order = listOf(6, 1, 14) + (2..5) + (7..13)
        for (idx in order) {
            val res = PreviewPlaybackLogic.resolvePlaybackTracks(
                item = items[idx - 1],
                siblings = items,
                forceRefresh = false,
                cache = cache,
                preloader = preloader,
                remoteFetcher = {
                    remoteCalls++
                    error("Should not call remoteFetcher for seeded item $idx")
                }
            )
            assertTrue("Item $idx should use local tracks", res.usedLocalTracks)
            assertTrue("Item $idx should detect tweet_video loop", res.isLoopingAnimation)
            assertEquals(
                listOf("https://video.twimg.com/tweet_video/gif_$idx.mp4"),
                res.tracks.map { it.url }
            )
            assertEquals(mapOf("Referer" to "https://x.com/"), res.tracks[0].headers)
        }
        assertEquals(0, remoteCalls)
    }

    @Test
    fun silentTweetVideoWithMissingVcodecIsAcceptedWhileExplicitVcodecNoneAcodecNoneIsRejected() {
        val silentMissingVcodec = Format(
            format_id = "gif-0",
            container = "mp4",
            vcodec = "",
            acodec = "none",
            protocol = "https",
            url = "https://video.twimg.com/tweet_video/silent_missing_v.mp4",
        )
        val tracks = PreviewPlaybackLogic.selectPreviewTracksFromFormats(listOf(silentMissingVcodec))
        assertEquals(listOf("https://video.twimg.com/tweet_video/silent_missing_v.mp4"), tracks.map { it.url })

        val silentUnknownVcodec = silentMissingVcodec.copy(vcodec = "unknown")
        assertEquals(
            listOf("https://video.twimg.com/tweet_video/silent_missing_v.mp4"),
            PreviewPlaybackLogic.selectPreviewTracksFromFormats(listOf(silentUnknownVcodec)).map { it.url }
        )

        val neitherVideoNorAudio = Format(
            format_id = "meta-0",
            container = "mp4",
            vcodec = "none",
            acodec = "none",
            protocol = "https",
            url = "https://cdn.example.com/not_media.mp4",
        )
        assertTrue(PreviewPlaybackLogic.selectPreviewTracksFromFormats(listOf(neitherVideoNorAudio)).isEmpty())
    }

    @Test
    fun missingFormatsFallsBackToRequestedFormatsAndTopLevelDirectMediaOnly() {
        val cache = PreviewTrackSessionCache()

        // 1. Missing formats -> uses requested_formats (video + audio)
        val itemReq = resultItem(url = "https://example.com/watch/req1", playlistTitle = "", formats = emptyList())
        val reqVideo = Format(
            format_id = "v1",
            container = "mp4",
            vcodec = "avc1",
            acodec = "none",
            protocol = "https",
            _height = "720",
            url = "https://cdn.example.com/v720.mp4",
        )
        val reqAudio = Format(
            format_id = "a1",
            container = "m4a",
            vcodec = "none",
            acodec = "mp4a",
            protocol = "https",
            url = "https://cdn.example.com/a128.m4a",
        )
        val seededReq = PreviewPlaybackLogic.seedFromParsedEntry(
            item = itemReq,
            isMultiEntry = false,
            formats = emptyList(),
            requestedFormats = listOf(reqVideo, reqAudio),
            topLevel = null,
            cache = cache,
        )
        assertEquals(
            listOf("https://cdn.example.com/v720.mp4", "https://cdn.example.com/a128.m4a"),
            seededReq.map { it.url }
        )

        // 2. Missing formats & requested_formats -> uses safe top-level direct media URL
        val itemTop = resultItem(url = "https://x.com/u/status/top1", playlistTitle = "", formats = emptyList())
        val seededTop = PreviewPlaybackLogic.seedFromParsedEntry(
            item = itemTop,
            isMultiEntry = false,
            formats = emptyList(),
            requestedFormats = emptyList(),
            topLevel = PreviewPlaybackLogic.TopLevelMediaCandidate(
                url = "https://video.twimg.com/tweet_video/top_only.mp4",
                ext = "mp4",
                protocol = "https",
                vcodec = "",
                acodec = "none",
                webpageUrl = "https://x.com/u/status/top1",
                headers = mapOf("Referer" to "https://x.com/", "Authorization" to "Bearer SECRET"),
            ),
            cache = cache,
        )
        assertEquals(listOf("https://video.twimg.com/tweet_video/top_only.mp4"), seededTop.map { it.url })
        assertEquals(mapOf("Referer" to "https://x.com/"), seededTop[0].headers)

        // 3. Webpage URL / DRM / playlist / credentialed top-level URLs MUST be rejected
        val webpageCandidate = PreviewPlaybackLogic.TopLevelMediaCandidate(
            url = "https://x.com/u/status/999",
            ext = "mp4",
            protocol = "https",
            webpageUrl = "https://x.com/u/status/999",
        )
        assertTrue(PreviewPlaybackLogic.selectTopLevelPreviewTracks(webpageCandidate).isEmpty())

        val htmlCandidate = PreviewPlaybackLogic.TopLevelMediaCandidate(
            url = "https://example.com/page.html",
            ext = "html",
            protocol = "https",
        )
        assertTrue(PreviewPlaybackLogic.selectTopLevelPreviewTracks(htmlCandidate).isEmpty())

        val drmCandidate = PreviewPlaybackLogic.TopLevelMediaCandidate(
            url = "https://cdn.example.com/drm.mp4",
            ext = "mp4",
            protocol = "https",
            hasDrm = true,
        )
        assertTrue(PreviewPlaybackLogic.selectTopLevelPreviewTracks(drmCandidate).isEmpty())

        val playlistCandidate = PreviewPlaybackLogic.TopLevelMediaCandidate(
            url = "https://cdn.example.com/list.mp4",
            ext = "mp4",
            protocol = "https",
            type = "playlist",
        )
        assertTrue(PreviewPlaybackLogic.selectTopLevelPreviewTracks(playlistCandidate).isEmpty())
    }

    @Test
    fun expiredOrFailedCacheNeverRepicksSameStaleUrlAndCapsAutoRefresh() = runBlocking {
        var now = 1_000L
        val cache = PreviewTrackSessionCache(maxEntries = 16, ttlMs = 5_000L, clockMs = { now })
        val preloader = MultiResultPreviewPreloader(cache = cache)

        val staleUrl = "https://video.twimg.com/tweet_video/stale.mp4"
        val freshUrl = "https://video.twimg.com/tweet_video/fresh.mp4"
        val item = resultItem(
            url = "https://x.com/u/status/555",
            playlistURL = "https://x.com/u/status/555",
            playlistIndex = 1,
            formats = listOf(Format(format_id = "0", container = "mp4", vcodec = "", acodec = "none", protocol = "https", url = staleUrl)),
        )
        val siblings = listOf(item)
        PreviewPlaybackLogic.seedFromParsedEntry(item, isMultiEntry = true, formats = item.formats, cache = cache)

        // Advance past TTL -> cache expires and MUST NOT re-pick staleUrl from item.formats!
        now += 6_000L
        var remoteCalls = 0
        val afterExpiry = PreviewPlaybackLogic.resolvePlaybackTracks(
            item = item,
            siblings = siblings,
            forceRefresh = false,
            cache = cache,
            preloader = preloader,
            remoteFetcher = {
                remoteCalls++
                listOf(YTDLPUtil.PreviewTrack(freshUrl, "https", emptyMap()))
            }
        )
        assertEquals(1, remoteCalls)
        assertFalse(afterExpiry.usedLocalTracks)
        assertEquals(listOf(freshUrl), afterExpiry.tracks.map { it.url })

        // Now simulate playback failure on freshUrl: invalidate + single auto-refresh (forceRefresh=true)
        val key = PreviewPlaybackLogic.resolveTarget(item, siblings).cacheKey!!
        cache.invalidate(key, failedUrls = listOf(freshUrl))
        preloader.invalidate(key)

        val retryUrl = "https://video.twimg.com/tweet_video/retried.mp4"
        val autoRefresh = PreviewPlaybackLogic.resolvePlaybackTracks(
            item = item,
            siblings = siblings,
            forceRefresh = true,
            cache = cache,
            preloader = preloader,
            remoteFetcher = {
                remoteCalls++
                listOf(YTDLPUtil.PreviewTrack(retryUrl, "https", emptyMap()))
            }
        )
        assertEquals(2, remoteCalls)
        // usedLocalTracks == false guarantees onPlayerError will NOT auto-refresh a second time
        assertFalse(autoRefresh.usedLocalTracks)
        assertEquals(listOf(retryUrl), autoRefresh.tracks.map { it.url })

        // If playback fails again and user later taps Play without forceRefresh, staleUrl in item.formats is still blocked!
        cache.invalidate(key, failedUrls = listOf(retryUrl))
        assertNull(PreviewPlaybackLogic.resolveLocalTracks(item, siblings = siblings, cache = cache))
    }

    @Test
    fun adjacentPreloaderHonorsBoundariesEvictsStaleAndPreventsGenerationPollution() = runBlocking {
        val cache = PreviewTrackSessionCache(maxEntries = 32)
        val preloader = MultiResultPreviewPreloader(cache = cache, maxPrepared = 2)
        val postUrl = "https://x.com/u/status/777"

        val items = (1..14).map { idx ->
            val fmt = Format(
                format_id = "0",
                container = "mp4",
                vcodec = "",
                acodec = "none",
                protocol = "https",
                url = "https://video.twimg.com/tweet_video/p_$idx.mp4",
            )
            resultItem(
                id = idx.toLong(),
                url = postUrl,
                title = "P $idx",
                playlistURL = postUrl,
                playlistIndex = idx,
                formats = listOf(fmt),
            )
        }

        // Start boundary: index 0 -> only preloads index 1 (item #2)
        val g1 = preloader.nextGeneration()
        val atStart = preloader.preloadAdjacent(currentIndex = 0, items = items, generation = g1)
        assertEquals(listOf("playlist:$postUrl#2"), atStart)
        assertEquals(1, preloader.preparedSize)

        // Middle: index 5 (item #6) -> preloads only #7 and #5 (bounded to 2, evicts #2)
        val g2 = preloader.nextGeneration()
        val atMid = preloader.preloadAdjacent(currentIndex = 5, items = items, generation = g2)
        assertEquals(listOf("playlist:$postUrl#7", "playlist:$postUrl#5"), atMid)
        assertEquals(2, preloader.preparedSize)
        assertNull(preloader.peekPrepared("playlist:$postUrl#2"))
        assertNotNull(preloader.peekPrepared("playlist:$postUrl#7"))
        assertNotNull(preloader.peekPrepared("playlist:$postUrl#5"))

        // Stale generation task MUST NOT pollute current window
        val staleResult = preloader.preloadAdjacent(currentIndex = 0, items = items, generation = g1)
        assertTrue(staleResult.isEmpty())
        assertNull(preloader.peekPrepared("playlist:$postUrl#2"))
        assertEquals(2, preloader.preparedSize)

        // End boundary: index 13 (item #14) -> only preloads index 12 (item #13)
        val g3 = preloader.nextGeneration()
        val atEnd = preloader.preloadAdjacent(currentIndex = 13, items = items, generation = g3)
        assertEquals(listOf("playlist:$postUrl#13"), atEnd)
        assertEquals(1, preloader.preparedSize)

        // Consuming preloaded #13 resolves with 0 remote calls
        var remoteCalls = 0
        val resolved13 = PreviewPlaybackLogic.resolvePlaybackTracks(
            item = items[12],
            siblings = items,
            forceRefresh = false,
            cache = cache,
            preloader = preloader,
            remoteFetcher = {
                remoteCalls++
                error("Should have used preloaded plan")
            }
        )
        assertEquals(0, remoteCalls)
        assertTrue(resolved13.usedLocalTracks)
        assertEquals(listOf("https://video.twimg.com/tweet_video/p_13.mp4"), resolved13.tracks.map { it.url })
    }

    @Test
    fun noUsableLocalTrackFallsBackSafelyToRemoteFetcher() = runBlocking {
        val cache = PreviewTrackSessionCache()
        val item = resultItem(
            url = "https://x.com/u/status/no_local",
            playlistTitle = "",
            formats = listOf(
                Format(format_id = "sb", container = "mhtml", vcodec = "images", acodec = "none", format_note = "storyboard", url = "https://cdn.test/sb.mhtml")
            ),
        )
        var remoteCalls = 0
        val res = PreviewPlaybackLogic.resolvePlaybackTracks(
            item = item,
            siblings = listOf(item),
            forceRefresh = false,
            cache = cache,
            remoteFetcher = { target ->
                remoteCalls++
                assertEquals(PreviewPlaybackLogic.PreviewTarget.DirectUrl("https://x.com/u/status/no_local"), target)
                listOf(YTDLPUtil.PreviewTrack("https://video.twimg.com/tweet_video/remote_ok.mp4", "https", emptyMap()))
            }
        )
        assertEquals(1, remoteCalls)
        assertFalse(res.usedLocalTracks)
        assertTrue(res.isLoopingAnimation)
        assertEquals(listOf("https://video.twimg.com/tweet_video/remote_ok.mp4"), res.tracks.map { it.url })
    }
}
