package com.example.mmtv.api

import com.example.mmtv.api.NetworkDiagnostics.Kind
import com.example.mmtv.api.NetworkDiagnostics.Phase
import okhttp3.mockwebserver.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ProviderTrafficTest {
    private val pool = Executors.newCachedThreadPool()
    private val server = MockWebServer()
    private val starts = CopyOnWriteArrayList<Long>()
    private val agents = CopyOnWriteArrayList<String>()
    private val base get() = "http://127.0.0.1:${server.port}"
    private val origin get() = base.toHttpUrl()

    @Before fun start() {
        NetworkDiagnostics.enable(true)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                starts.add(System.nanoTime())
                agents.add(requireNotNull(request.getHeader("User-Agent")))
                val path = request.path.orEmpty()
                if (path == "/xmltv.php") return MockResponse().setBody("guide").setBodyDelay(2, TimeUnit.SECONDS)
                if (path == "/busy") return MockResponse().setResponseCode(429).setHeader("Retry-After", "1")
                return MockResponse().setResponseCode(path.drop(1).toIntOrNull() ?: 200).setBody("ok")
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    private fun client(agent: String, owner: Any? = null) =
        ProviderTraffic.configure(OkHttpClient.Builder(), origin, agent,
            if (owner == null) Kind.CATALOG else Kind.VIDEO, owner).build()

    private fun call(client: OkHttpClient, path: String) =
        client.newCall(Request.Builder().url(base + path).build())

    @After fun stop() {
        server.shutdown()
        pool.shutdownNow()
        NetworkDiagnostics.enable(false)
    }

    @Test fun metadataPassesQueuedProviderArtwork() {
        val metadata = client("metadata")
        val artwork = ProviderTraffic.configure(OkHttpClient.Builder(), origin, "image", Kind.IMAGE).build()
        val held = call(metadata, "/first").execute()
        val image = call(artwork, "/image")
        val waiting = pool.submit { image.execute().close() }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (NetworkDiagnostics.snapshot().none { it.kind == Kind.IMAGE && it.phase == Phase.QUEUED }) {
                check(System.nanoTime() < deadline)
                Thread.sleep(5)
            }
        } finally { held.close() }
        call(metadata, "/guide").execute().close()
        waiting.get(4, TimeUnit.SECONDS)
        assertEquals(listOf("metadata", "metadata", "image"), agents.toList())
    }

    @Test fun accountsSharePermitUntilBodyClosedAndPaceEveryRequest() {
        val a = client("A")
        val b = client("B")
        val first = call(a, "/one").execute()
        val second = pool.submit<Int> { call(b, "/two").execute().use { it.code } }
        Thread.sleep(1100)
        assertEquals(1, starts.size)
        first.close()
        assertEquals(200, second.get(3, TimeUnit.SECONDS))
        call(a, "/three").execute().close()
        assertEquals(listOf("A", "B", "A"), agents)
        assertTrue(starts.zipWithNext().all { (x,y) -> y - x >= 990_000_000L })
        assertEquals(1, NetworkDiagnostics.snapshot().maxOf { it.activeMetadata })
        assertEquals(0, NetworkDiagnostics.snapshot().last().activeMetadata)
    }

    @Test fun denialIsTerminalAndCooldownAlsoBlocksVideo() {
        val api = client("private-agent")
        val owner = Any()
        ProviderTraffic.begin(owner)
        try {
            for (code in listOf(401, 403, 429)) {
                val path = if (code == 429) "/busy" else "/$code"
                assertEquals(code, assertThrows(ProviderStop::class.java) {
                    call(api, path).execute().close()
                }.status)
            }
            val video = client("B", owner)
            assertThrows(ProviderStop::class.java) { call(video, "/media").execute().close() }
            assertThrows(ProviderStop::class.java) { call(api, "/xmltv.php").execute().close() }
            assertEquals(3, starts.size)
            Thread.sleep(1050)
            call(video, "/media").execute().close()
            assertEquals(4, starts.size)
            assertFalse(NetworkDiagnostics.snapshot().toString().contains("private-agent"))
        } finally { ProviderTraffic.end(owner) }
    }

    @Test fun retryAfterDatesAndFallback() {
        assertEquals(60_000L, ProviderTraffic.retryMillis(null, 0))
        assertEquals(60_000L, ProviderTraffic.retryMillis("garbage", 0))
        assertEquals(125_000L, ProviderTraffic.retryMillis("125", 0))
        assertEquals(90_000L, ProviderTraffic.retryMillis("Thu, 01 Jan 1970 00:01:30 GMT", 0))
    }

    @Test fun segmentsAreUnpacedAndReplacedSessionCannotReopen() {
        val first = Any()
        val second = Any()
        val a = client("A", first)
        ProviderTraffic.begin(first)
        try {
            val stream = call(a, "/media")
            val response = stream.execute()
            call(a, "/segment").execute().close()
            assertTrue(starts[1] - starts[0] < 900_000_000L)
            ProviderTraffic.begin(second)
            assertTrue(stream.isCanceled())
            response.close()
            assertThrows(ProviderStop::class.java) { call(a, "/late").execute().close() }
            call(client("B", second), "/new").execute().close()
            assertEquals(3, starts.size)
        } finally { ProviderTraffic.end(second) }
    }

    @Test fun abandonedBodiesDrainAfterSwitchAndStopWithoutBlockingNextOwner() {
        val first = Any()
        val second = Any()
        ProviderTraffic.begin(first)
        try {
            val stream = call(client("private-agent", first), "/private-path")
            val abandoned = stream.execute()
            ProviderTraffic.begin(second)
            assertTrue(stream.isCanceled())
            ProviderTraffic.end(first)
            assertTrue(ProviderTraffic.playing())
            val next = call(client("B", second), "/new")
            val active = next.execute()
            ProviderTraffic.end(second)
            assertTrue(next.isCanceled())
            assertFalse(ProviderTraffic.playing())
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (NetworkDiagnostics.snapshot().last().activeVideo != 0 && System.nanoTime() < deadline) {
                Thread.sleep(20)
            }
            val samples = NetworkDiagnostics.snapshot()
            assertEquals(0, samples.last().activeVideo)
            assertEquals(2, samples.count { it.closeMs >= 0 })
            assertTrue(samples.any { it.phase == Phase.HEADERS && it.status == 200 && it.responseMs >= 0 })
            assertFalse(samples.toString().contains("private"))
            abandoned.close()
            active.close()
        } finally {
            ProviderTraffic.end(first)
            ProviderTraffic.end(second)
        }
    }

    @Test fun serverErrorStopsAutomaticVideoRetries() {
        val owner = Any()
        ProviderTraffic.begin(owner)
        try {
            val error = assertThrows(ProviderStop::class.java) {
                call(client("A", owner), "/500").execute().close()
            }
            assertEquals(500, error.status)
            assertEquals(1, starts.size)
        } finally { ProviderTraffic.end(owner) }
    }

    @Test fun playbackPreemptsGuideEvenAfterResponseHeaders() {
        val owner = Any()
        val guide = call(client("A"), "/xmltv.php")
        guide.execute().use { response ->
            ProviderTraffic.begin(owner)
            try {
                assertTrue(guide.isCanceled())
                assertThrows(java.io.IOException::class.java) { response.body!!.string() }
                call(client("A", owner), "/first-frame").execute().close()
                assertEquals(0, NetworkDiagnostics.snapshot().last().activeMetadata)
            } finally { ProviderTraffic.end(owner) }
        }
    }

    @Test fun cancellationWhileQueuedCannotSendLateRequest() {
        val client = client("A")
        val held = call(client, "/first").execute()
        val queued = call(client, "/cancelled")
        val result = pool.submit<Boolean> {
            try {
                queued.execute().close()
                false
            } catch (_: java.io.IOException) { true }
        }
        try {
            queued.cancel()
            assertTrue(result.get(2, TimeUnit.SECONDS))
        } finally { held.close() }
        call(client, "/after").execute().close()
        assertEquals(2, starts.size)
        assertEquals(0, NetworkDiagnostics.snapshot().last().activeMetadata)
    }

    @Test fun missingRetryAfterBlocksBothAccountsForAtLeastOneMinute() {
        val other = MockWebServer()
        other.enqueue(MockResponse().setResponseCode(429))
        other.enqueue(MockResponse().setBody("unexpected"))
        other.start(InetAddress.getByName("localhost"), 0)
        try {
            val url = "http://localhost:${other.port}/"
            val a = ApiClient.getClient(url, "one", "A", login = true)
            val b = ApiClient.getClient(url, "two", "B")
            kotlinx.coroutines.runBlocking {
                try { a.login("one", "dummy"); fail() } catch (e: ProviderStop) { assertEquals(429, e.status) }
                try { b.getLiveCategories("two", "dummy"); fail() } catch (e: ProviderStop) { assertEquals(429, e.status) }
            }
            assertEquals(1, other.requestCount)
            val samples = NetworkDiagnostics.snapshot()
            assertTrue(samples.any { it.status == 429 && it.cooldownMs >= 59_900 })
            assertFalse(samples.toString().contains("dummy"))
        } finally { other.shutdown() }
    }

    @Test fun redirectNeverForwardsAccountAgentToAnotherPort() {
        val other = MockWebServer()
        other.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "$base/external"))
        other.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val url = "http://127.0.0.1:${other.port}/"
            val client = ProviderTraffic.configure(OkHttpClient.Builder(), url.toHttpUrl(), "custom", Kind.LOGIN).build()
            client.newCall(Request.Builder().url(url).build()).execute().close()
            assertEquals("custom", other.takeRequest().getHeader("User-Agent"))
            assertEquals(listOf(ProviderAgent.default), agents)
            assertEquals(2, NetworkDiagnostics.snapshot().count { it.phase == Phase.START })
        } finally { other.shutdown() }
    }
}
