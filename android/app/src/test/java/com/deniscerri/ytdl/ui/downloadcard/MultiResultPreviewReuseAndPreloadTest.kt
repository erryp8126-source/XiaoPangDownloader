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

    @Test
    fun consumePreparedDiscardsPlanWhenCacheExpiresReplacedOrClearedUnderFakeClock() = runBlocking {
        var now = 10_000L
        val cache = PreviewTrackSessionCache(maxEntries = 16, ttlMs = 5_000L, clockMs = { now })
        val preloader = MultiResultPreviewPreloader(cache = cache, maxPrepared = 2)
        val postUrl = "https://x.com/u/status/preload_ttl"

        val oldUrl = "https://video.twimg.com/tweet_video/old_2.mp4"
        val refreshedUrl = "https://video.twimg.com/tweet_video/refreshed_2.mp4"
        val items = listOf(1, 2).map { idx ->
            val fmt = Format(
                format_id = "0",
                container = "mp4",
                vcodec = "",
                acodec = "none",
                protocol = "https",
                url = if (idx == 2) oldUrl else "https://video.twimg.com/tweet_video/old_1.mp4",
            )
            resultItem(
                id = idx.toLong(),
                url = postUrl,
                title = "Item $idx",
                playlistURL = postUrl,
                playlistIndex = idx,
                formats = listOf(fmt),
            )
        }
        val key2 = "playlist:$postUrl#2"

        // Case 1: Preload item #2, then advance clock past TTL -> consumePrepared MUST discard stale plan
        // and resolvePlaybackTracks MUST NOT re-pick oldUrl from item.formats (must fetch fresh).
        val g1 = preloader.nextGeneration()
        assertEquals(listOf(key2), preloader.preloadAdjacent(currentIndex = 0, items = items, generation = g1))
        now += 6_000L
        var remoteCalls = 0
        val afterExpiry = PreviewPlaybackLogic.resolvePlaybackTracks(
            item = items[1],
            siblings = items,
            forceRefresh = false,
            cache = cache,
            preloader = preloader,
            remoteFetcher = {
                remoteCalls++
                listOf(YTDLPUtil.PreviewTrack(refreshedUrl, "https", emptyMap()))
            }
        )
        assertEquals(1, remoteCalls)
        assertFalse(afterExpiry.usedLocalTracks)
        assertEquals(listOf(refreshedUrl), afterExpiry.tracks.map { it.url })

        // Case 2: Preload item #2 with refreshedUrl, then replace cache entry with newerUrl ->
        // consumePrepared MUST discard old plan and normal branch returns newerUrl (0 remote calls).
        val g2 = preloader.nextGeneration()
        assertEquals(listOf(key2), preloader.preloadAdjacent(currentIndex = 0, items = items, generation = g2))
        val newerUrl = "https://video.twimg.com/tweet_video/newer_2.mp4"
        cache.put(key2, listOf(YTDLPUtil.PreviewTrack(newerUrl, "https", emptyMap())))

        val afterReplace = PreviewPlaybackLogic.resolvePlaybackTracks(
            item = items[1],
            siblings = items,
            forceRefresh = false,
            cache = cache,
            preloader = preloader,
            remoteFetcher = {
                remoteCalls++
                error("Should have used replaced live cache entry")
            }
        )
        assertEquals(1, remoteCalls)
        assertTrue(afterReplace.usedLocalTracks)
        assertEquals(listOf(newerUrl), afterReplace.tracks.map { it.url })

        // Case 3: Preload item #2, then cache.clear() -> consumePrepared MUST return null
        val g3 = preloader.nextGeneration()
        assertEquals(listOf(key2), preloader.preloadAdjacent(currentIndex = 0, items = items, generation = g3))
        cache.clear()
        assertNull(preloader.consumePrepared(key2))
    }

    @Test
    fun samePostDifferentContainerUrlAndTopLevelOnlyHitsCacheWithZeroRemoteCallsAndPreservesIndependentItems() = runBlocking {
        val cache = PreviewTrackSessionCache(maxEntries = 32)
        val preloader = MultiResultPreviewPreloader(cache = cache)

        // Scenario A: Shared raw URL vs query-variant container URL (e.g. ?s=20), top-level media URL only (empty formats)
        val rawPostUrl = "https://x.com/prettyleedo/status/2128808998648598888"
        val containerUrlWithQuery = "$rawPostUrl?s=20&t=abc"
        val xItems = (1..6).map { idx ->
            val item = resultItem(
                id = idx.toLong(),
                url = rawPostUrl,
                title = "X $idx",
                playlistURL = containerUrlWithQuery,
                playlistIndex = idx,
                formats = emptyList(),
            )
            PreviewPlaybackLogic.seedFromParsedEntry(
                item = item,
                isMultiEntry = true,
                formats = emptyList(),
                requestedFormats = emptyList(),
                topLevel = PreviewPlaybackLogic.TopLevelMediaCandidate(
                    url = "https://video.twimg.com/tweet_video/top_$idx.mp4",
                    ext = "mp4",
                    protocol = "https",
                    vcodec = "",
                    acodec = "none",
                    webpageUrl = rawPostUrl,
                ),
                cache = cache,
            )
            item
        }
        // Must NOT have polluted direct:<rawPostUrl>
        assertNull(cache.get("direct:$rawPostUrl"))

        var remoteCalls = 0
        for (idx in listOf(6, 2, 5, 1, 4, 3)) {
            val res = PreviewPlaybackLogic.resolvePlaybackTracks(
                item = xItems[idx - 1],
                siblings = xItems,
                forceRefresh = false,
                cache = cache,
                preloader = preloader,
                remoteFetcher = {
                    remoteCalls++
                    error("Unexpected remote fetch for X item $idx")
                }
            )
            assertEquals(listOf("https://video.twimg.com/tweet_video/top_$idx.mp4"), res.tracks.map { it.url })
            assertTrue(res.usedLocalTracks)
        }
        assertEquals(0, remoteCalls)

        // Scenario B: Shared raw URL with completely different container path, top-level media URL only
        val sharedRaw = "https://site.test/shared/player"
        val containerOther = "https://site.test/collection/999"
        val sharedItems = (1..3).map { idx ->
            val item = resultItem(
                id = (100 + idx).toLong(),
                url = sharedRaw,
                title = "Shared $idx",
                playlistURL = containerOther,
                playlistIndex = idx,
                formats = emptyList(),
            )
            PreviewPlaybackLogic.seedFromParsedEntry(
                item = item,
                isMultiEntry = true,
                formats = emptyList(),
                topLevel = PreviewPlaybackLogic.TopLevelMediaCandidate(
                    url = "https://cdn.site.test/clip_$idx.mp4",
                    ext = "mp4",
                    protocol = "https",
                    webpageUrl = sharedRaw,
                ),
                cache = cache,
            )
            item
        }
        // Once item 2 shared rawUrl, direct:<sharedRaw> MUST have been evicted so no wrong item remains
        assertNull(cache.get("direct:$sharedRaw"))
        for (idx in listOf(3, 1, 2)) {
            val res = PreviewPlaybackLogic.resolvePlaybackTracks(
                item = sharedItems[idx - 1],
                siblings = sharedItems,
                forceRefresh = false,
                cache = cache,
                remoteFetcher = {
                    remoteCalls++
                    error("Unexpected remote fetch for shared item $idx")
                }
            )
            assertEquals(listOf("https://cdn.site.test/clip_$idx.mp4"), res.tracks.map { it.url })
        }
        assertEquals(0, remoteCalls)

        // Scenario C: Independent playlist items (e.g. YouTube watch?v=AAA vs watch?v=BBB) MUST keep DirectUrl (no global index)
        val ytPlaylist = "https://www.youtube.com/playlist?list=PL_TEST"
        val yt1 = resultItem(
            id = 201L,
            url = "https://www.youtube.com/watch?v=AAA",
            title = "YT 1",
            playlistURL = ytPlaylist,
            playlistIndex = 1,
            formats = emptyList(),
        )
        val yt2 = resultItem(
            id = 202L,
            url = "https://www.youtube.com/watch?v=BBB",
            title = "YT 2",
            playlistURL = ytPlaylist,
            playlistIndex = 2,
            formats = emptyList(),
        )
        PreviewPlaybackLogic.seedFromParsedEntry(
            item = yt1,
            isMultiEntry = true,
            formats = emptyList(),
            topLevel = PreviewPlaybackLogic.TopLevelMediaCandidate(
                url = "https://cdn.yt.test/aaa.mp4",
                ext = "mp4",
                protocol = "https",
                webpageUrl = yt1.url,
            ),
            cache = cache,
        )
        PreviewPlaybackLogic.seedFromParsedEntry(
            item = yt2,
            isMultiEntry = true,
            formats = emptyList(),
            topLevel = PreviewPlaybackLogic.TopLevelMediaCandidate(
                url = "https://cdn.yt.test/bbb.mp4",
                ext = "mp4",
                protocol = "https",
                webpageUrl = yt2.url,
            ),
            cache = cache,
        )
        assertEquals(
            PreviewPlaybackLogic.PreviewTarget.DirectUrl("https://www.youtube.com/watch?v=BBB"),
            PreviewPlaybackLogic.resolveTarget(yt2, siblings = listOf(yt1, yt2))
        )
        val ytRes = PreviewPlaybackLogic.resolvePlaybackTracks(
            item = yt2,
            siblings = listOf(yt1, yt2),
            forceRefresh = false,
            cache = cache,
            remoteFetcher = {
                remoteCalls++
                error("Unexpected remote fetch for independent YT item")
            }
        )
        assertEquals(listOf("https://cdn.yt.test/bbb.mp4"), ytRes.tracks.map { it.url })
        assertEquals(0, remoteCalls)
    }

    @Test
    fun sameContainerUrlIsStrictOutsideXStatusAndRejectsDuplicateIndexAcrossXVariants() {
        // 1. Non-X same-path different query params MUST NOT be treated as same container
        val clipA = resultItem(
            id = 1L,
            url = "https://example.test/view?clip=A",
            playlistURL = "https://example.test/view?clip=B",
            playlistIndex = 1,
        )
        val clipB = resultItem(
            id = 2L,
            url = "https://example.test/view?clip=B",
            playlistURL = "https://example.test/view?clip=B",
            playlistIndex = 2,
        )
        assertFalse(PreviewPlaybackLogic.sameContainerUrl(clipA.url, clipB.url))
        assertEquals(
            PreviewPlaybackLogic.PreviewTarget.DirectUrl("https://example.test/view?clip=A"),
            PreviewPlaybackLogic.resolveTarget(clipA, siblings = listOf(clipA, clipB))
        )

        // 2. Different ports MUST NOT be treated as same container
        assertFalse(PreviewPlaybackLogic.sameContainerUrl("http://example.test:8080/v/1", "http://example.test:8081/v/1"))
        assertFalse(PreviewPlaybackLogic.sameContainerUrl("https://x.com:8443/u/status/12345", "https://x.com/u/status/12345"))

        // 3. X status URL with unknown query param, non-numeric status, or credentials MUST NOT match loosely
        assertFalse(PreviewPlaybackLogic.sameContainerUrl("https://x.com/u/status/12345?custom=1", "https://x.com/u/status/12345"))
        assertFalse(PreviewPlaybackLogic.sameContainerUrl("https://x.com/u/status/abc?s=20", "https://x.com/u/status/abc"))
        assertFalse(PreviewPlaybackLogic.sameContainerUrl("https://user:pw@x.com/u/status/12345", "https://x.com/u/status/12345"))

        // 4. Genuine X/Twitter status URL variants with known tracking params DO match
        assertTrue(
            PreviewPlaybackLogic.sameContainerUrl(
                "https://x.com/prettyleedo/status/2128808998648598888",
                "https://twitter.com/prettyleedo/status/2128808998648598888?s=20&t=abc&a=1"
            )
        )

        // 5. X same-post URL variants sharing the same container with duplicate or missing index MUST be Ambiguous
        val xDup1 = resultItem(
            id = 10L,
            url = "https://x.com/prettyleedo/status/2128808998648598888",
            playlistURL = "https://x.com/prettyleedo/status/2128808998648598888?s=20",
            playlistIndex = 1,
        )
        val xDup2 = resultItem(
            id = 11L,
            url = "https://twitter.com/prettyleedo/status/2128808998648598888?t=xyz",
            playlistURL = "https://x.com/prettyleedo/status/2128808998648598888?s=20",
            playlistIndex = 1,
        )
        assertTrue(PreviewPlaybackLogic.resolveTarget(xDup1, siblings = listOf(xDup1, xDup2)) is PreviewPlaybackLogic.PreviewTarget.Ambiguous)
        assertTrue(PreviewPlaybackLogic.resolveTarget(xDup2, siblings = listOf(xDup1, xDup2)) is PreviewPlaybackLogic.PreviewTarget.Ambiguous)

        val xNoIdx = xDup1.copy(playlistIndex = null)
        assertTrue(PreviewPlaybackLogic.resolveTarget(xNoIdx, siblings = listOf(xNoIdx, xDup2)) is PreviewPlaybackLogic.PreviewTarget.Ambiguous)
    }

    @Test
    fun adjacentPreloaderRetainsCurrentPagePlanAcrossSlideAndDirectOwnersExpireOrInvalidate() {
        var now = 1_000L
        val cache = PreviewTrackSessionCache(maxEntries = 16, ttlMs = 5_000L, clockMs = { now })
        val preloader = MultiResultPreviewPreloader(cache = cache) // default maxPrepared = 3
        val postUrl = "https://x.com/u/status/888"

        val items = (1..4).map { idx ->
            val fmt = Format(
                format_id = "0",
                container = "mp4",
                vcodec = "",
                acodec = "none",
                protocol = "https",
                url = "https://video.twimg.com/tweet_video/slide_$idx.mp4",
            )
            resultItem(
                id = idx.toLong(),
                url = postUrl,
                title = "Slide $idx",
                playlistURL = postUrl,
                playlistIndex = idx,
                formats = listOf(fmt),
            )
        }

        // Start on index 0 -> preloads #2
        val g1 = preloader.nextGeneration()
        assertEquals(listOf("playlist:$postUrl#2"), preloader.preloadAdjacent(0, items, g1))
        assertNotNull(preloader.peekPrepared("playlist:$postUrl#2"))

        // Swipe to index 1 (#2) -> preloads #3 & #1 while RETAINING already-prepared #2 for immediate Play
        val g2 = preloader.nextGeneration()
        assertEquals(listOf("playlist:$postUrl#3", "playlist:$postUrl#1"), preloader.preloadAdjacent(1, items, g2))
        assertNotNull("Swiped-to page #2 plan must be retained until consumed", preloader.peekPrepared("playlist:$postUrl#2"))
        assertNotNull(preloader.consumePrepared("playlist:$postUrl#2"))

        // directKeyOwners expires after TTL and clears on invalidate
        val directKey = "direct:https://site.test/shared"
        val trackA = listOf(YTDLPUtil.PreviewTrack("https://cdn.test/a.mp4", "https", emptyMap()))
        val trackB = listOf(YTDLPUtil.PreviewTrack("https://cdn.test/b.mp4", "https", emptyMap()))
        cache.putDirectIfUnshared(directKey, "owner1", trackA)
        cache.putDirectIfUnshared(directKey, "owner2", trackB)
        assertNull("Conflicting owners within TTL must evict direct entry", cache.get(directKey))

        // After TTL expires, fresh single-owner seed succeeds again
        now += 6_000L
        cache.putDirectIfUnshared(directKey, "owner3", trackA)
        assertEquals(trackA, cache.get(directKey))

        // Invalidate clears owner tracking so a new owner can re-seed cleanly
        cache.invalidate(directKey)
        cache.putDirectIfUnshared(directKey, "owner4", trackB)
        assertEquals(trackB, cache.get(directKey))
    }
}
