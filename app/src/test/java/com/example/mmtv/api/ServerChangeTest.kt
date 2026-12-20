package com.example.mmtv.api

import com.example.mmtv.database.MediaEntity
import com.example.mmtv.model.*
import kotlinx.coroutines.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class ServerChangeTest {
    private val server = MockWebServer()
    private val address get() = "http://127.0.0.1:${server.port}"
    private val user = "test-person-619"
    private val password = "test-secret-985"
    private val agent = "test-agent-721"
    private val samples = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val saved = mutableMapOf<String, String?>("pending_move" to "_move_test", "host" to "https://old.example", "ua_old" to agent,
        "user" to user, "pass" to password, "binding_other" to "other-db")
    private var generation = 7L

    @Before fun setup() {
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        NetworkDiagnostics.enable(true) { samples.add(it.toString()) }
    }

    @After fun close() {
        NetworkDiagnostics.enable(false)
        server.shutdown()
        val output = samples.joinToString()
        listOf(user, password, agent, "username=", "password=").forEach { assertFalse(output.contains(it)) }
    }

    private fun publish(fail: Boolean = false) {
        ServerChange.publish("old", "new", "old", address, "_move_test", generation, saved::get) { map, version ->
            generation = version
            map.forEach { (key, value) -> if (value == null) saved.remove(key) else saved[key] = value }
            !fail || version == 7L
        }
    }

    private suspend fun verify() = ServerChange.verify(address, user, password, agent)
    private fun success() = MockResponse().setBody("""{"user_info":{"auth":1,"status":"Active","username":"$user"}}""")
    private fun movie(id: Int, title: String, category: String) =
        MediaEntity(id, title, "new-art", type = MediaType.MOVIE, categoryId = category, categoryName = "Drama")

    @Test fun verifiedMovePreservesAccountFavoritesOrderHistoryAndPosition() = runBlocking {
        server.enqueue(success())
        verify()
        val request = server.takeRequest()
        assertEquals(user, request.requestUrl!!.queryParameter("username"))
        assertEquals(password, request.requestUrl!!.queryParameter("password"))
        assertEquals(agent, request.getHeader("User-Agent"))
        assertEquals(1, server.requestCount)
        val categories = ServerChange.categoryPlan(MediaType.MOVIE, setOf("7"), mapOf("7" to "Drama"),
            listOf(GroupedMedia("Drama", emptyList(), "9"))).resolve(emptyMap())
        val before = listOf(movie(1, "A", "7").copy(isFavorite = true, favoriteDate = 18),
            movie(2, "B", "7").copy(isFavorite = true, favoriteDate = 12))
        val after = listOf(movie(1, "B", "9"), movie(42, "A", "9"))
        val links = ServerChange.matches(before, after, categories)
        assertEquals(listOf(1, 42), links.values.filter { it.isFavorite }.sortedBy { it.favoriteDate }.map { it.id })
        val source = before.first().identity()
        val moved = ServerChange.history(listOf(MediaSource(1, "A", "old-art", type = MediaType.MOVIE,
            categoryId = "7", categoryName = "Drama", addedDate = source.movieAdded)),
            links.mapKeys { link -> before.single { it.id == link.key }.identity() })
        assertEquals(42, moved.single().id)
        assertEquals("new-art", moved.single().icon)
        assertEquals("9", moved.single().categoryId)
        val target = moved.single().identity()
        val from = requireNotNull(source.playbackKey())
        val to = requireNotNull(target.playbackKey())
        assertEquals(mapOf("pos_$to" to 12L, "duration_$to" to 90L),
            ServerChange.movieProgress(mapOf("pos_$from" to 12L, "duration_$from" to 90L), source, target))
        assertTrue(ServerChange.movieProgress(mapOf("pos_movie:1" to 12L), source, target).isEmpty())
        publish()
        assertEquals(address, saved["host"])
        assertEquals("_move_test", saved["binding_new"])
        assertFalse(saved.containsKey("pending_move"))
        assertEquals("other-db", saved["binding_other"])
        assertEquals(agent, saved["ua_new"])
        assertEquals(password, saved["pass"])
        assertEquals(user, saved["user"])
        assertEquals(8L, generation)
        assertTrue(samples.isNotEmpty())
    }

    @Test fun rejectsUnsafeAddressesAndNormalizesDestination() {
        for (invalid in listOf("ftp://example.org", "example.org", "https://", "https://user:pass@host",
            "http://x?a=b", "https://x#fragment", "http://host:99999", "http://x\\evil", "http://bad host"))
            assertNull(ServerChange.normalize(invalid))
        assertEquals("https://example.org/iptv", ServerChange.normalize(" HTTPS://Example.org:443/iptv/ "))
        assertEquals("http://example.org", ServerChange.normalize("http://example.org:80/"))
        assertEquals(0, server.requestCount)
    }

    @Test fun rejectedAuthenticationIsTerminal() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(success())
        val failure = runCatching { verify(); publish() }.exceptionOrNull()
        assertEquals(401, ProviderStop.from(requireNotNull(failure))?.status)
        assertEquals(1, server.requestCount)
        assertEquals(7L, generation)
    }

    @Test fun rejectedBodyDoesNotPublish() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"user_info":{"auth":0}}"""))
        assertTrue(runCatching { verify(); publish() }.exceptionOrNull() is ChangeRejected)
        assertEquals(1, server.requestCount)
        assertEquals("https://old.example", saved["host"])
    }

    @Test fun timeoutLeavesSourceActive() = runBlocking {
        server.enqueue(success().setHeadersDelay(14, TimeUnit.SECONDS))
        val result = runCatching { verify(); publish() }
        assertTrue(result.exceptionOrNull() is java.io.InterruptedIOException)
        assertEquals(1, server.requestCount)
        assertEquals(7L, generation)
    }

    @Test fun cancellationDuringAuthDoesNotPublish() = runBlocking {
        server.enqueue(success().setBodyDelay(2, TimeUnit.SECONDS))
        val job = launch(Dispatchers.IO) { verify(); publish() }
        assertNotNull(server.takeRequest(4, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertEquals(7L, generation)
        assertEquals("https://old.example", saved["host"])
    }

    @Test fun crossHostRedirectCannotReceiveSecrets() = runBlocking {
        MockWebServer().use { other ->
            other.start(InetAddress.getByName("127.0.0.1"), 0)
            other.enqueue(success())
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://localhost:${other.port}/"))
            assertTrue(runCatching { verify(); publish() }.isFailure)
            assertEquals(0, other.requestCount)
            assertEquals(1, server.requestCount)
            assertEquals(7L, generation)
        }
    }

    @Test fun failedPublicationRestoresOldBinding() {
        val snapshot = saved.toMap()
        assertThrows(IllegalStateException::class.java) { publish(fail = true) }
        assertEquals(snapshot, saved)
        assertEquals(7L, generation)
    }

    @Test fun replacementsMustBeCompleteUniqueAndFromUnusedOptions() {
        val plan = ServerChange.categoryPlan(MediaType.MOVIE, setOf("1", "2", "3"),
            mapOf("1" to "Drama", "2" to "Old", "3" to "Classic"),
            listOf(GroupedMedia("Drama", emptyList(), "8"), GroupedMedia("New", emptyList(), "9"),
                GroupedMedia("Other", emptyList(), "10")))
        assertEquals(mapOf("1" to "8"), plan.automatic)
        assertEquals(setOf("9", "10"), plan.unused.keys)
        for (invalid in listOf(mapOf("2" to "9"), mapOf("2" to "9", "3" to "9"),
            mapOf("2" to "8", "3" to "10"), mapOf("2" to "99", "3" to "10"))) {
            assertThrows(ChangeRejected::class.java) { plan.resolve(invalid) }
        }
        assertEquals(mapOf("1" to "8", "2" to "9", "3" to "10"),
            plan.resolve(mapOf("2" to "9", "3" to "10")))
        assertEquals(7L, generation)
        assertEquals(0, server.requestCount)
    }

    @Test fun replacingCategoryDoesNotAssignHistoryByTitleAlone() {
        val old = listOf(movie(1, "A", "7").copy(isFavorite = true))
        val mapping = mapOf("7" to "9")
        assertTrue(ServerChange.matches(old, listOf(movie(2, "A", "9")), mapping, manual = true).isEmpty())
        assertTrue(ServerChange.matches(old, listOf(movie(1, "B", "9")), mapping, manual = true).isEmpty())
        assertTrue(ServerChange.matches(old, listOf(movie(1, "A", "9")), mapping, manual = true).getValue(1).isFavorite)
    }

    @Test fun ambiguousOrReusedIdentifiersAndOtherAccountsAreNotMerged() {
        assertThrows(ChangeRejected::class.java) { ServerChange.checkOwner("other", "old", true) }
        assertThrows(ChangeRejected::class.java) { ServerChange.checkOwner(null, "old", true) }
        ServerChange.checkOwner("old", "old", true)
        val before = listOf(movie(1, "A", "7"))
        val after = listOf(movie(1, "Different", "7"), movie(6, "A", "7"), movie(7, "A", "7"))
        assertTrue(ServerChange.matches(before, after, mapOf("7" to "7")).isEmpty())
        assertThrows(ChangeRejected::class.java) {
            ServerChange.categoryPlan(MediaType.MOVIE, setOf("7"), mapOf("7" to "Drama"), listOf(GroupedMedia("News", emptyList(), "7"))).resolve(emptyMap())
        }
    }
}
