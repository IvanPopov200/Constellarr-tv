package app.constellarr.tv.core.api

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class PlaybackApiTest {
    private lateinit var constellarrServer: MockWebServer
    private lateinit var jellyfinServer: MockWebServer

    @Before
    fun setUp() {
        constellarrServer = MockWebServer()
        jellyfinServer = MockWebServer()
        constellarrServer.start()
        jellyfinServer.start()
    }

    @After
    fun tearDown() {
        constellarrServer.shutdown()
        jellyfinServer.shutdown()
    }

    private fun constellarrUrl() = constellarrServer.url("").toString().trimEnd('/')
    private fun jellyfinUrl() = jellyfinServer.url("").toString().trimEnd('/')

    private fun enqueueConstellarrPlayback(itemId: String = "jf-item-1") {
        constellarrServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"serverURL":"${jellyfinUrl()}","userId":"jf-user-1","accessToken":"jf_tok_secret"}"""),
        )
        constellarrServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"itemId":"$itemId"}"""),
        )
    }

    @Test
    fun `loadPlayback uses DirectPlay original by default with ApiKey query param and external subtitles`() = runTest {
        enqueueConstellarrPlayback("jf-item-1")

        var playbackInfoBody: JsonObject? = null
        jellyfinServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when {
                    request.path == "/Items/jf-item-1?userId=jf-user-1" -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """{"Name":"Pilot","SeriesName":"Andor","ParentIndexNumber":1,"IndexNumber":2,"RunTimeTicks":36000000000,"UserData":{"PlaybackPositionTicks":1200000000}}""",
                        )

                    request.path == "/Items/jf-item-1/PlaybackInfo?userId=jf-user-1" -> {
                        playbackInfoBody = ApiJson.parseToJsonElement(request.body.readUtf8()).jsonObject
                        MockResponse()
                            .setResponseCode(200)
                            .setBody(
                                """{
                                  "PlaySessionId": "ps-1",
                                  "MediaSources": [{
                                    "Id": "ms-1",
                                    "VideoType": "VideoFile",
                                    "MediaStreams": [
                                      {"Type": "Video", "Index": 0, "Codec": "HEVC", "Width": 3832, "Height": 1600, "VideoRangeType": "DOVIWithHDR10",
                                       "BitDepth": 10, "AverageFrameRate": 23.976, "RealFrameRate": 24},
                                      {"Type": "Subtitle", "Index": 3, "IsExternal": true, "Codec": "subrip", "DisplayTitle": "English"}
                                    ]
                                  }]
                                }""",
                            )
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = ApiClient(serverUrl = constellarrUrl(), token = "ctlr_tok")
        val plan = PlaybackApi.loadPlayback(
            client = client,
            target = PlaybackTarget.Episode(seriesId = "s1", episodeId = "e2"),
            mayReach = { true },
        )

        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertEquals("Pilot", plan.title)
        assertEquals("Andor · S01E02", plan.subtitle)
        assertEquals(3600.0, plan.durationSeconds, 0.01)
        assertEquals(120.0, plan.resumeSeconds, 0.01)
        assertTrue(plan.source.contains("/Videos/jf-item-1/stream?"))
        assertTrue(plan.source.contains("static=true"))
        assertTrue(plan.source.contains("ApiKey=jf_tok_secret"))
        assertFalse(plan.source.contains("api_key="))
        assertEquals(1, plan.externalSubtitles.size)
        assertTrue(plan.externalSubtitles[0].uri.endsWith("/Subtitles/3/Stream.srt?ApiKey=jf_tok_secret"))
        assertEquals("English", plan.externalSubtitles[0].label)
        assertEquals(
            OriginalVideo("hevc", 3832, 1600, dolbyVisionOnly = false, rangeType = "DOVIWithHDR10", bitDepth = 10, frameRate = 23.976),
            plan.originalVideo,
        )

        // Verify DirectPlay profile sent to Jellyfin.
        val body = playbackInfoBody!!
        assertTrue(body["EnableDirectPlay"]!!.jsonPrimitive.boolean)
        assertFalse(body["EnableTranscoding"]!!.jsonPrimitive.boolean)
        assertEquals("-1", body["SubtitleStreamIndex"]!!.jsonPrimitive.content)
        assertEquals(1, body["DeviceProfile"]!!.jsonObject["DirectPlayProfiles"]!!.jsonArray.size)
        assertEquals(0, body["DeviceProfile"]!!.jsonObject["TranscodingProfiles"]!!.jsonArray.size)

        // Verify toString redacts secrets.
        assertFalse(plan.toString().contains("jf_tok_secret"))
        assertFalse(plan.session.toString().contains("jf_tok_secret"))
    }

    @Test
    fun `loadPlayback uses Transcode fallback profile when maxBitrate is specified and rewrites legacy api_key`() = runTest {
        enqueueConstellarrPlayback("jf-item-2")

        var playbackInfoBody: JsonObject? = null
        jellyfinServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when {
                    request.path?.startsWith("/Items/jf-item-2?") == true -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"Name":"Dune","RunTimeTicks":72000000000}""")

                    request.path?.startsWith("/Items/jf-item-2/PlaybackInfo") == true -> {
                        playbackInfoBody = ApiJson.parseToJsonElement(request.body.readUtf8()).jsonObject
                        MockResponse()
                            .setResponseCode(200)
                            .setBody(
                                """{
                                  "PlaySessionId": "ps-2",
                                  "MediaSources": [{
                                    "Id": "ms-2",
                                    "MediaStreams": [{"Type":"Video","Codec":"hevc","VideoRangeType":"HDR10","RealFrameRate":24}],
                                    "TranscodingUrl": "/videos/jf-item-2/master.m3u8?api_key=jf_tok_secret&VideoCodec=h264"
                                  }]
                                }""",
                            )
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = ApiClient(serverUrl = constellarrUrl(), token = "ctlr_tok")
        val plan = PlaybackApi.loadPlayback(
            client = client,
            target = PlaybackTarget.Movie("m1"),
            mayReach = { true },
            maxBitrate = 8_000_000L,
        )

        assertEquals(PlayMethod.Transcode, plan.method)
        assertEquals("HDR10", plan.originalVideo?.rangeType)
        assertEquals(24.0, plan.originalVideo?.frameRate)
        assertTrue(plan.source.contains("?ApiKey=jf_tok_secret&VideoCodec=h264"))
        assertFalse(plan.source.contains("api_key="))

        val body = playbackInfoBody!!
        assertFalse(body["EnableDirectPlay"]!!.jsonPrimitive.boolean)
        assertTrue(body["EnableTranscoding"]!!.jsonPrimitive.boolean)
        assertEquals(1, body["DeviceProfile"]!!.jsonObject["TranscodingProfiles"]!!.jsonArray.size)
        // Jellyfin honours "no subtitle" only beside the media source it applies to; without it one is burnt in.
        assertEquals("jf-item-2", body["MediaSourceId"]!!.jsonPrimitive.content)
        assertEquals("-1", body["SubtitleStreamIndex"]!!.jsonPrimitive.content)
    }

    @Test
    fun `loadPlayback marks Dolby Vision without a fallback layer and tolerates a missing video stream`() = runTest {
        suspend fun originalVideoFor(itemId: String, mediaStreams: String): OriginalVideo? {
            enqueueConstellarrPlayback(itemId)
            jellyfinServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.path?.startsWith("/Items/$itemId?") == true ->
                        MockResponse().setResponseCode(200).setBody("""{"Name":"Title"}""")

                    request.path?.startsWith("/Items/$itemId/PlaybackInfo") == true ->
                        MockResponse().setResponseCode(200).setBody(
                            """{"PlaySessionId":"ps","MediaSources":[{"Id":"ms","MediaStreams":$mediaStreams}]}""",
                        )

                    else -> MockResponse().setResponseCode(404)
                }
            }
            val client = ApiClient(serverUrl = constellarrUrl(), token = "ctlr_tok")
            return PlaybackApi.loadPlayback(client, PlaybackTarget.Movie(itemId), mayReach = { true }).originalVideo
        }

        assertEquals(
            OriginalVideo(codec = "hevc", width = 3840, height = 2160, dolbyVisionOnly = true, rangeType = "DOVI"),
            originalVideoFor(
                "jf-dv",
                """[{"Type":"Video","Codec":"hevc","Width":3840,"Height":2160,"VideoRangeType":"DOVI"}]""",
            ),
        )
        assertEquals(null, originalVideoFor("jf-audio-only", """[{"Type":"Audio","Codec":"aac"}]"""))
    }

    @Test
    fun `loadPlayback flags conversionRequired for BluRay folder in original mode`() = runTest {
        enqueueConstellarrPlayback("jf-disc")

        jellyfinServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when {
                    request.path?.startsWith("/Items/jf-disc?") == true ->
                        MockResponse().setResponseCode(200).setBody("""{"Name":"Disc Movie"}""")

                    request.path?.startsWith("/Items/jf-disc/PlaybackInfo") == true ->
                        MockResponse().setResponseCode(200).setBody(
                            """{"PlaySessionId":"ps-3","MediaSources":[{"Id":"ms-3","VideoType":"BluRay"}]}""",
                        )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = ApiClient(serverUrl = constellarrUrl(), token = "ctlr_tok")
        try {
            PlaybackApi.loadPlayback(client, PlaybackTarget.Movie("m1"), mayReach = { true })
            fail("Expected conversionRequired ApiError")
        } catch (error: ApiError) {
            assertEquals(ApiErrorKind.Invalid, error.kind)
            assertTrue(isConversionRequired(error))
        }
    }

    @Test
    fun `loadPlayback surfaces passwordRequired and jellyfin_cleartext errors`() = runTest {
        val client = ApiClient(serverUrl = constellarrUrl(), token = "ctlr_tok")

        constellarrServer.enqueue(
            MockResponse()
                .setResponseCode(409)
                .setBody("""{"error":"password required","passwordRequired":true}"""),
        )
        try {
            PlaybackApi.loadPlayback(client, PlaybackTarget.Movie("m1"), mayReach = { true })
            fail("Expected passwordRequired ApiError")
        } catch (error: ApiError) {
            assertEquals(409, error.status)
            assertTrue(isPasswordRequired(error))
        }

        constellarrServer.enqueue(
            MockResponse()
                .setResponseCode(409)
                .setBody("""{"error":"cleartext","code":"jellyfin_cleartext"}"""),
        )
        try {
            PlaybackApi.loadPlayback(client, PlaybackTarget.Movie("m1"), mayReach = { true })
            fail("Expected jellyfin_cleartext ApiError")
        } catch (error: ApiError) {
            assertEquals(409, error.status)
            assertEquals(JELLYFIN_CLEARTEXT_MESSAGE, error.message)
            assertTrue(isJellyfinCleartext(error))
        }
    }

    @Test
    fun `loadPlayback respects mayReach gate and refuses Jellyfin redirects`() = runTest {
        enqueueConstellarrPlayback("jf-item-3")
        val client = ApiClient(serverUrl = constellarrUrl(), token = "ctlr_tok")

        try {
            PlaybackApi.loadPlayback(client, PlaybackTarget.Movie("m1"), mayReach = { false })
            fail("Expected cleartext gate refusal")
        } catch (error: ApiError) {
            assertEquals(ApiErrorKind.Invalid, error.kind)
            assertEquals(0, jellyfinServer.requestCount)
        }

        enqueueConstellarrPlayback("jf-item-4")
        jellyfinServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(302).setHeader("Location", "https://evil.example/steal")
        }
        try {
            PlaybackApi.loadPlayback(client, PlaybackTarget.Movie("m1"), mayReach = { true })
            fail("Expected redirected error")
        } catch (error: ApiError) {
            assertEquals(ApiErrorKind.Redirected, error.kind)
            assertFalse(error.message.contains("jf_tok_secret"))
        }
    }

    @Test
    fun `reportPlayback sends Failed only on Stopped and uses PlayMethod and PositionTicks`() = runTest {
        jellyfinServer.enqueue(MockResponse().setResponseCode(204))
        jellyfinServer.enqueue(MockResponse().setResponseCode(204))

        val plan = PlaybackPlan(
            session = JellyfinSession(jellyfinUrl(), "jf-user-1", "jf_tok_secret"),
            itemId = "jf-item-1",
            mediaSourceId = "ms-1",
            playSessionId = "ps-1",
            method = PlayMethod.DirectPlay,
            source = "${jellyfinUrl()}/Videos/jf-item-1/stream?ApiKey=jf_tok_secret",
            externalSubtitles = emptyList(),
            title = "Movie",
            subtitle = null,
            artworkUrl = "${jellyfinUrl()}/Items/jf-item-1/Images/Primary",
            durationSeconds = 3600.0,
            resumeSeconds = 0.0,
        )

        PlaybackApi.reportPlayback(plan, PlaybackEvent.Progress, PlaybackReportState(positionSeconds = 12.5, paused = false))
        val progressReq = jellyfinServer.takeRequest()
        assertEquals("/Sessions/Playing/Progress", progressReq.path)
        val progressJson = ApiJson.parseToJsonElement(progressReq.body.readUtf8()).jsonObject
        assertEquals("125000000", progressJson["PositionTicks"]!!.jsonPrimitive.content)
        assertEquals("DirectPlay", progressJson["PlayMethod"]!!.jsonPrimitive.content)
        assertFalse(progressJson.containsKey("Failed"))

        PlaybackApi.reportPlayback(plan, PlaybackEvent.Stopped, PlaybackReportState(positionSeconds = 12.5, paused = true, failed = true))
        val stoppedReq = jellyfinServer.takeRequest()
        assertEquals("/Sessions/Playing/Stopped", stoppedReq.path)
        val stoppedJson = ApiJson.parseToJsonElement(stoppedReq.body.readUtf8()).jsonObject
        assertTrue(stoppedJson["Failed"]!!.jsonPrimitive.boolean)
    }
}
