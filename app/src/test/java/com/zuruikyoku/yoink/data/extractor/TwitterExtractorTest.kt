package com.zuruikyoku.yoink.data.extractor

import com.zuruikyoku.yoink.data.platform.Platform
import com.zuruikyoku.yoink.data.platform.UrlDetector
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class TwitterExtractorTest {
    private val id = "2100000000000000001"
    private val link = "https://x.com/example/status/$id"
    private val video = "https://video.twimg.com/tweet_video/loop.mp4?tag=21"
    private val thumb = "https://pbs.twimg.com/tweet_video_thumb/loop.jpg"
    private val forbidden = 403 to """{"error":"Forbidden."}"""
    private val requests = mutableListOf<Request>()

    // A finite response script catches unwanted retries without making network calls.
    private fun extract(vararg replies: Pair<Int, String>, url: String = link): ExtractionResult {
        requests.clear()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (code, body) = replies[requests.size]
            requests.add(request)
            if (code == 0) throw IOException("Offline")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("test").body(body.toResponseBody()).build()
        }.build()
        return runBlocking { TwitterExtractor(client).extract(url) }
    }

    private fun fx(media: String) = 200 to
        """{"code":200,"status":{"id":"$id","provider":"twitter","type":"status","media":$media}}"""

    private fun ExtractionResult.items() = (this as ExtractionResult.Success).media
    private fun ExtractionResult.reason() = (this as ExtractionResult.Error).reason

    @Test fun deniedEmbedUsesOnlyPostIdAndSelectsBestPlayableMp4() {
        val input = "$link?Ob=sample&s=19"
        assertEquals(link, UrlDetector.detect(input)?.url)
        val media = extract(forbidden, fx("""
            {"all":[{"type":"video","url":"$video","thumbnail_url":"$thumb","formats":[
                {"container":"m3u8","url":"https://video.twimg.com/stream.m3u8","bitrate":5000000},
                {"container":"mp4","url":"$video","bitrate":632000},
                {"container":"mp4","url":"https://video.twimg.com/hd.mp4?tag=1","bitrate":2176000},
                {"container":"mp4","url":"https://video.twimg.com/mid.mp4","bitrate":950000}
            ]}]}
        """), url = input).items().single()

        assertEquals("cdn.syndication.twimg.com", requests.first().url.host)
        assertEquals(id, requests.first().url.queryParameter("id"))
        val fallback = requests.last()
        assertEquals("https://api.fxtwitter.com/2/status/$id", fallback.url.toString())
        assertNull(fallback.header("Referer"))
        assertNull(fallback.header("Authorization"))
        assertNull(fallback.header("Cookie"))
        assertEquals(ExtractedMedia("https://video.twimg.com/hd.mp4?tag=1",
            MediaType.VIDEO, Platform.TWITTER, input, thumb), media)
    }

    @Test fun embedGifWithoutBitrateDoesNotNeedFallback() {
        val media = extract(200 to """
            {"mediaDetails":[{"type":"animated_gif","media_url_https":"$thumb","video_info":{
                "variants":[null,{"content_type":"video/mp4","url":"$video"}]}}]}
        """).items().single()
        assertEquals(1, requests.size)
        assertEquals(MediaType.GIF, media.mediaType)
        assertTrue(media.mediaType.isVideoLike)
        assertEquals(video, media.mediaUrl)
        assertEquals(thumb, media.thumbnailUrl)
    }

    @Test fun fallbackKeepsOriginalMixedMediaOrderAndIgnoresBrokenEntries() {
        val media = extract(forbidden, fx("""
            {"all":[null, {"type":"gif","formats":[{"url":"$video"}]},
               {"type":"photo","url":"https://pbs.twimg.com/media/a.jpg?name=small"},
               {"type":"video","url":"https://video.twimg.com/clip.mp4","formats":[]},
               {"type":"mosaic_photo","url":"https://pbs.twimg.com/media/collage.jpg"}],
             "photos":[{"type":"photo","url":"https://pbs.twimg.com/media/a.jpg"}]}
        """)).items()
        assertEquals(listOf(MediaType.GIF, MediaType.IMAGE, MediaType.VIDEO), media.map { it.mediaType })
        assertEquals(video, media[0].mediaUrl)
        assertEquals("https://pbs.twimg.com/media/a.jpg?name=orig", media[1].mediaUrl)
        assertEquals("https://video.twimg.com/clip.mp4", media[2].mediaUrl)
        assertTrue(media.all { it.sourceUrl == link && it.platform == Platform.TWITTER })
    }

    @Test fun fallbackCanUseDirectGifUrlAndSeparateLists() {
        val reply = fx("""{"videos":[{"type":"gif","url":"$video","thumbnail_url":null}]}""")
        for (primary in listOf(0 to "", 200 to "", 200 to "<html>", 200 to "{}", 503 to "")) {
            val media = extract(primary, reply).items().single()
            assertEquals(MediaType.GIF, media.mediaType)
            assertEquals(video, media.mediaUrl)
            assertNull(media.thumbnailUrl)
        }
    }

    @Test fun playlistOnlyEmbedGetsOneChanceToFindAnMp4() {
        val playlist = 200 to """
            {"mediaDetails":[{"type":"video","video_info":{"variants":[
                {"content_type":"application/x-mpegURL","url":"https://video.twimg.com/a.m3u8"}
            ]}}]}
        """
        val fallback = fx("""{"all":[{"type":"video","url":"$video"}]}""")
        assertEquals(video, extract(playlist, fallback).items().single().mediaUrl)
        assertEquals(2, requests.size)
    }

    @Test fun unavailableOrSignInRequiredDoesNotTriggerFallback() {
        assertEquals(ExtractionError.X_SIGN_IN_REQUIRED, extract(401 to "").reason())
        val unavailable = 200 to """{"__typename":"TweetUnavailable"}"""
        assertEquals(ExtractionError.NOT_FOUND_OR_PRIVATE, extract(unavailable).reason())
        assertEquals(ExtractionError.X_SIGN_IN_REQUIRED, extract(forbidden, 401 to "").reason())
    }

    @Test fun directPhotosAndVideosKeepQualityAndOrder() {
        val media = extract(200 to """
            {"mediaDetails":[
                {"type":"photo","media_url_https":"https://pbs.twimg.com/media/a?format=png&name=small"},
                {"type":"video","video_info":{"variants":[
                    {"content_type":"video/mp4","bitrate":0,"url":"https://video.twimg.com/low.mp4"},
                    {"content_type":"video/mp4","bitrate":100,"url":"$video"}
                ]}}
            ]}
        """).items()
        assertEquals(2, media.size)
        assertEquals("https://pbs.twimg.com/media/a?format=png&name=orig", media[0].mediaUrl)
        assertEquals(video, media[1].mediaUrl)
    }

    @Test fun explicitNegativeResultsStopWithoutSharingTheId() {
        for (reply in listOf(404 to "", 410 to "", 200 to """{"__typename":"TweetTombstone"}""")) {
            assertEquals(ExtractionError.NOT_FOUND_OR_PRIVATE, extract(reply).reason())
        }
        assertEquals(ExtractionError.RATE_LIMITED, extract(429 to "").reason())
        assertEquals(ExtractionError.NO_MEDIA_FOUND, extract(200 to """{"__typename":"Tweet","text":"test"}""").reason())
        assertEquals(ExtractionError.INVALID_URL, extract(url = "https://notx.com/example/status/$id").reason())
        assertTrue(requests.isEmpty())
    }

    @Test fun providerFailuresAreNotReportedAsDeleted() {
        for (reply in listOf(forbidden, 500 to "oops", 200 to """{"code":403}""",
            200 to """{"code":200,"status":{"id":"42"}}""", 200 to "not JSON")) {
            assertEquals(ExtractionError.X_LOOKUP_FAILED, extract(forbidden, reply).reason())
        }
        assertEquals(ExtractionError.NETWORK_ERROR, extract(forbidden, 0 to "").reason())
        assertEquals(ExtractionError.RATE_LIMITED, extract(forbidden, 200 to """{"code":429}""").reason())
        assertEquals(ExtractionError.NOT_FOUND_OR_PRIVATE, extract(forbidden, 200 to """{"code":404}""").reason())
        assertEquals(ExtractionError.NOT_FOUND_OR_PRIVATE, extract(forbidden,
            200 to """{"code":200,"status":{"type":"tombstone","reason":"private"}}""").reason())
    }

    @Test fun rejectOffsiteAndNonPlayableFiles() {
        val reply = fx("""
            {"all":[
                {"type":"photo","url":"https://pbs.twimg.com.bad.example/photo.jpg"},
                {"type":"gif","url":"http://video.twimg.com/file.mp4"},
                {"type":"video","url":"https://video.twimg.com/stream.m3u8?file=clip.mp4"},
                {"type":"video","url":"https://video.twimg.com@bad.example/file.mp4"},
                {"type":"gif","url":"$thumb","formats":[null,{"container":"m3u8","url":"$video"}]}
            ]}
        """)
        assertEquals(ExtractionError.NO_MEDIA_FOUND, extract(forbidden, reply).reason())
    }
}
