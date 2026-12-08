package com.onebookingonline.obotravel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * The Android path, proven on the JVM. The build runs this class only in the
 * fallbackTest task, with the java.net.http module hidden, so every client
 * here is built the way an app builds it and must use HttpURLConnection.
 */
class FallbackTest {
    private val key = "fake-key-for-tests-only"
    private val mock = MockMcpServer()

    @AfterTest
    fun stop() = mock.close()

    private fun client(url: String = mock.url, apiKey: String? = null, maxBytes: Long = OboTravel.DEFAULT_MAX_RESPONSE_BYTES,
                       timeout: kotlin.time.Duration = 30.seconds) =
        OboTravelClient(OboTravelConfig(baseUrl = url, apiKey = apiKey, maxResponseBytes = maxBytes, timeout = timeout))

    private fun assertNoKey(e: Throwable) {
        assertFalse(key in e.toString(), "the key is in $e")
        assertFalse(key in e.stackTraceToString(), "the key is in the stack trace")
    }

    @Test
    fun javaNetHttpIsHiddenAndTheFallbackIsChosen() {
        assertTrue(runCatching { Class.forName("java.net.http.HttpClient") }.isFailure, "java.net.http is visible")
        assertIs<UrlConnectionTransport>(defaultTransport(30.seconds, 1000))
    }

    @Test
    fun oneRequestWithTheKeyHeader() = runBlocking {
        val c = client(apiKey = key)
        assertEquals("Harbour View Hotel", c.getHotelDetails("h_example_001").hotel?.name)
        assertEquals(1, mock.requests.size)
        assertEquals(key, mock.requests.single().header("X-OBO-Key"))
    }

    @Test
    fun keyOverRemotePlainHttpIsRefused() {
        val e = assertFailsWith<IllegalArgumentException> { client(url = "http://example.com/mcp", apiKey = key) }
        assertNoKey(e)
    }

    @Test
    fun redirectIsNotFollowed() = runBlocking {
        mock.mode = MockMcpServer.Mode.REDIRECT
        val e = assertFailsWith<TransportException> { client(apiKey = key).getHotelDetails("h1") }
        assertEquals(ErrorCodes.REDIRECT, e.code)
        assertEquals(1, mock.requests.size)
        assertEquals("/mcp", mock.requests.single().path)
        assertNoKey(e)
    }

    @Test
    fun errorModesAndFixedTexts() = runBlocking {
        val cases = mapOf(
            MockMcpServer.Mode.HTTP_401 to "INVALID_API_KEY: the server did not accept the API key (HTTP 401)",
            MockMcpServer.Mode.HTTP_503 to "UNAVAILABLE: the server is unavailable (HTTP 503)",
            MockMcpServer.Mode.OVERSIZED to "RESPONSE_TOO_LARGE: the server answer is larger than 8388608 bytes",
        )
        for ((mode, text) in cases) {
            mock.reset()
            mock.mode = mode
            val e = assertFailsWith<TransportException>(mode.name) { client(apiKey = key).getHotelDetails("h1") }
            assertEquals(text, e.message, mode.name)
            assertEquals(1, mock.requests.size, mode.name)
            assertNoKey(e)
        }
    }

    @Test
    fun theSizeCapHolds() = runBlocking {
        val e = assertFailsWith<TransportException> { client(maxBytes = 1000).getHotelDetails("h_example_001") }
        assertEquals(ErrorCodes.RESPONSE_TOO_LARGE, e.code)
        CannedServer(200, " ".repeat(2000), declaredLength = 2000).use { server ->
            val d = assertFailsWith<TransportException> { client(url = server.url, maxBytes = 1000).ping() }
            assertEquals(ErrorCodes.RESPONSE_TOO_LARGE, d.code)
        }
    }

    @Test
    fun aNetworkFailureIsAFixedTextNotAnError() = runBlocking {
        val url = MockMcpServer().use { it.url }
        val e = assertFailsWith<TransportException> { client(url = url, apiKey = key).ping() }
        assertEquals("NETWORK_ERROR: could not reach the server", e.message)
        assertTrue(e.retryable)
        assertNoKey(e)
    }

    /** A server that answers 200 and then sends one byte every 200 ms for 8 seconds. */
    private class DripServer : AutoCloseable {
        private val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val accepted = AtomicInteger()
        val url get() = "http://127.0.0.1:${socket.localPort}/mcp"

        init {
            thread(isDaemon = true) {
                runCatching {
                    socket.accept().use { s ->
                        accepted.incrementAndGet()
                        val input = s.getInputStream()
                        val head = StringBuilder()
                        while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
                        val length = Regex("(?i)content-length: *(\\d+)").find(head)!!.groupValues[1].toInt()
                        input.readNBytes(length)
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 40\r\n\r\n".toByteArray())
                        out.flush()
                        repeat(40) {
                            out.write(' '.code)
                            out.flush()
                            Thread.sleep(200)
                        }
                    }
                }
            }
        }

        override fun close() = socket.close()
    }

    @Test
    fun aDripFeedEndsAtTheTimeout() = runBlocking {
        DripServer().use { server ->
            val start = System.nanoTime()
            val e = assertFailsWith<TransportException> { client(url = server.url, timeout = 1.seconds).ping() }
            val millis = (System.nanoTime() - start) / 1_000_000
            assertEquals(ErrorCodes.TIMEOUT, e.code)
            assertTrue(e.retryable)
            assertTrue(millis < 2500, "the call ended after $millis ms")
            assertEquals(1, server.accepted.get())
        }
    }

    @Test
    fun aDripFeedEndsOnCancellation() = runBlocking {
        DripServer().use { server ->
            val start = System.nanoTime()
            val call = async { client(url = server.url).ping() }
            delay(500)
            call.cancel()
            assertFailsWith<CancellationException> { call.await() }
            call.join()
            val millis = (System.nanoTime() - start) / 1_000_000
            assertTrue(millis < 2000, "the call was joined after $millis ms")
        }
    }
}
