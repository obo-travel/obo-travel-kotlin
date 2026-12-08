package com.onebookingonline.obotravel

import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecurityTest {
    private val key = "fake-key-for-tests-only"
    private val mock = MockMcpServer()

    @AfterTest
    fun stop() = mock.close()

    private fun assertNoKey(where: String, text: String?) {
        assertFalse(text.orEmpty().contains(key), "$where shows the key: $text")
    }

    private fun assertNoKeyIn(e: Throwable) {
        assertNoKey("message", e.message)
        assertNoKey("toString", e.toString())
        assertNoKey("stack trace", e.stackTraceToString())
        generateSequence(e.cause) { it.cause }.forEach { assertNoKey("cause", it.toString()) }
    }

    @Test
    fun keyIsSentInTheHeader() = runTest {
        for (transport in TRANSPORTS.keys) {
            mock.reset()
            val client = newClient(mock.url, apiKey = key, transport = transport)
            client.getHotelDetails("h_example_001")
            assertEquals(key, mock.onlyRequest().header("X-OBO-Key"), transport)
            assertTrue(client.hasApiKey)
        }
    }

    @Test
    fun keyIsRefusedOverRemotePlainHttp() {
        for (url in listOf("http://example.com/mcp", "http://10.0.0.1/mcp", "http://localhost.example.com/mcp")) {
            val e = assertFailsWith<IllegalArgumentException>(url) { OboTravelConfig(baseUrl = url, apiKey = key) }
            assertNoKeyIn(e)
            for (transport in TRANSPORTS.keys) {
                val t = assertFailsWith<IllegalArgumentException>("$url over $transport") {
                    newClient(url, apiKey = key, transport = transport)
                }
                assertNoKeyIn(t)
            }
        }
        for (url in listOf("http://localhost:8080/mcp", "http://127.0.0.1/mcp", "http://[::1]:9000/mcp", "https://example.com/mcp")) {
            OboTravelConfig(baseUrl = url, apiKey = key)
        }
        // Without a key, plain http is allowed anywhere.
        OboTravelConfig(baseUrl = "http://example.com/mcp")
    }

    @Test
    fun toStringNeverShowsTheKey() {
        val config = OboTravelConfig(baseUrl = mock.url, apiKey = key)
        val client = OboTravelClient(config)
        assertNoKey("config", config.toString())
        assertNoKey("client", client.toString())
        assertNoKey("in a list", listOf(config, client).toString())
        assertTrue("apiKey=set" in client.toString())
        assertTrue("apiKey=none" in OboTravelConfig().toString())
    }

    @Test
    fun noExceptionShowsTheKey() = runTest {
        for (transport in TRANSPORTS.keys) noExceptionShowsTheKey(transport)
    }

    private suspend fun noExceptionShowsTheKey(transport: String) {
        val client = newClient(mock.url, apiKey = key, transport = transport)
        for (mode in MockMcpServer.Mode.entries.filter { it != MockMcpServer.Mode.OK }) {
            mock.reset()
            mock.mode = mode
            for (call in listOf<suspend () -> Unit>({ client.getHotelDetails("h1") }, { client.ping() })) {
                try {
                    call()
                } catch (e: OboTravelException) {
                    assertNoKeyIn(e)
                }
            }
        }
    }

    @Test
    fun aTransportFailureThatRepeatsTheKeyIsReplacedByAFixedText() = runTest {
        val leaky = Transport { _, headers, _ ->
            throw IOException("connect failed while sending X-OBO-Key " + headers["X-OBO-Key"])
        }
        val client = OboTravelClient(OboTravelConfig(baseUrl = "https://example.invalid/mcp", apiKey = key), leaky)
        val e = expectFailure<TransportException> { client.getHotelDetails("h1") }
        assertEquals(ErrorCodes.NETWORK_ERROR, e.code)
        assertTrue(e.retryable)
        assertNoKeyIn(e)
        val again = expectFailure<TransportException> { client.listTools() }
        assertNoKeyIn(again)
    }

    @Test
    fun aServerThatEchoesTheKeyInAMessageDoesNotLeakIt() = runTest {
        val body = """{"jsonrpc":"2.0","id":1,"result":{"structuredContent":{"error":{"code":"INVALID_INPUT",""" +
            """"message":"bad key $key","suggested_action":"drop $key"}},"isError":true}}"""
        CannedServer(200, body).use { server ->
            val e = expectFailure<ToolException> { newClient(server.url, apiKey = key).getHotelDetails("h1") }
            assertNoKeyIn(e)
            assertNoKey("suggested action", e.suggestedAction)
        }
        val rpc = """{"jsonrpc":"2.0","id":1,"error":{"code":-32602,"message":"bad key $key"}}"""
        CannedServer(200, rpc).use { server ->
            assertNoKeyIn(expectFailure<TransportException> { newClient(server.url, apiKey = key).ping() })
        }
    }
}
