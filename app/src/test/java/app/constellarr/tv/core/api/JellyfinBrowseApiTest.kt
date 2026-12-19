package app.constellarr.tv.core.api

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class JellyfinBrowseApiTest {
    private lateinit var constellarr: MockWebServer
    private lateinit var jellyfin: MockWebServer

    @Before
    fun setUp() {
        constellarr = MockWebServer().apply { start() }
        jellyfin = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        constellarr.shutdown()
        jellyfin.shutdown()
    }

    private fun client() = ApiClient(serverUrl = constellarr.url("").toString().trimEnd('/'), token = "ctlr_tok")

    private fun constellarrAnswers(itemId: String = "jf-ep-1") {
        val jfUrl = jellyfin.url("").toString().trimEnd('/')
        constellarr.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/v1/playback/session" -> MockResponse().setBody(
                    """{"serverURL":"$jfUrl","userId":"u1","accessToken":"jf_secret"}""",
                )
                request.path?.endsWith("/playback") == true -> MockResponse().setBody("""{"itemId":"$itemId"}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    @Test
    fun `watch index maps imdb and tmdb ids to watched state`() = runTest {
        constellarrAnswers()
        jellyfin.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                assertTrue(request.getHeader("Authorization").orEmpty().contains("Token=\"jf_secret\""))
                return MockResponse().setBody(
                    """{"Items":[
                      {"Id":"a","Type":"Movie","ProviderIds":{"Imdb":"tt0001","Tmdb":"11"},"RunTimeTicks":72000000000,"UserData":{"Played":false,"PlaybackPositionTicks":36000000000,"PlayedPercentage":50.0}},
                      {"Id":"b","Type":"Series","ProviderIds":{"Imdb":"TT0002"},"UserData":{"Played":true,"UnplayedItemCount":0}}
                    ]}""",
                )
            }
        }
        val index = JellyfinBrowseApi.watchIndex(client())!!
        val movie = index.lookup("tt0001")!!
        assertTrue(movie.inProgress)
        assertEquals(3600.0, movie.positionSeconds, 0.01)
        assertEquals(movie, index.lookup(null, 11))
        assertTrue(index.lookup("tt0002")!!.played)
        val path = jellyfin.takeRequest().path.orEmpty()
        assertTrue(path.startsWith("/Items?userId=u1"))
        assertTrue(path.contains("IncludeItemTypes=Movie%2CSeries"))
    }

    @Test
    fun `series episodes carry public stills without a token`() = runTest {
        constellarrAnswers("jf-ep-1")
        jellyfin.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/Items/jf-ep-1?userId=u1" -> MockResponse().setBody("""{"Id":"jf-ep-1","SeriesId":"show-1"}""")
                request.path.orEmpty().startsWith("/Shows/show-1/Episodes") -> MockResponse().setBody(
                    """{"Items":[
                      {"Id":"e1","Name":"Pilot","ParentIndexNumber":1,"IndexNumber":1,"Overview":"It begins.","RunTimeTicks":30000000000,"ImageTags":{"Primary":"tag1"},"UserData":{"Played":true}},
                      {"Id":"e2","Name":"Two","ParentIndexNumber":1,"IndexNumber":2,"UserData":{"Played":false}},
                      {"Id":"x","Name":"No number"}
                    ]}""",
                )
                else -> MockResponse().setResponseCode(404)
            }
        }
        val episodes = JellyfinBrowseApi.seriesEpisodes(client(), PlaybackTarget.Episode("s1", "c-ep-1"))!!
        assertEquals(2, episodes.size)
        val pilot = episodes.first()
        assertEquals("It begins.", pilot.overview)
        assertEquals(50, pilot.runtimeMinutes)
        assertTrue(pilot.watch.played)
        val still = pilot.still!!
        assertTrue(still.endsWith("/Items/e1/Images/Primary?fillWidth=480&quality=85&tag=tag1"))
        assertFalse(still.contains("jf_secret"))
        assertNull(episodes[1].still)
    }

    @Test
    fun `mark watched falls back to the per-user path on older Jellyfin`() = runTest {
        constellarrAnswers()
        val paths = mutableListOf<String>()
        jellyfin.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                paths += "${request.method} ${request.path}"
                return if (request.path.orEmpty().startsWith("/UserPlayedItems/")) {
                    MockResponse().setResponseCode(404)
                } else {
                    MockResponse().setResponseCode(200).setBody("{}")
                }
            }
        }
        JellyfinBrowseApi.markWatched(client(), "item-9")
        assertEquals(listOf("POST /UserPlayedItems/item-9?userId=u1", "POST /Users/u1/PlayedItems/item-9"), paths)
    }
}
