package com.onebookingonline.obotravel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ErrorsTest {
    private val mock = MockMcpServer()

    @AfterTest
    fun stop() = mock.close()

    private suspend fun catalogueCall(client: OboTravelClient) {
        client.getHotelDetails("h_example_001")
    }

    @Test
    fun everyToolErrorCodeMaps() = runTest {
        val client = newClient(mock.url)
        val codes = mapOf(
            ErrorCodes.INVALID_INPUT to false,
            ErrorCodes.INVALID_DATES to false,
            ErrorCodes.INVALID_OCCUPANCY to false,
            ErrorCodes.DESTINATION_NOT_FOUND to false,
            ErrorCodes.DESTINATION_AMBIGUOUS to false,
            ErrorCodes.HOTEL_NOT_FOUND to false,
            ErrorCodes.UNSUPPORTED_CURRENCY to false,
            ErrorCodes.NO_AVAILABILITY to true,
            ErrorCodes.UPSTREAM_TIMEOUT to true,
            ErrorCodes.UPSTREAM_ERROR to true,
            ErrorCodes.RATE_LIMITED to true,
            ErrorCodes.OFFER_EXPIRED to true,
            ErrorCodes.PRICE_CHANGED to true,
            ErrorCodes.TOOL_BUDGET_EXCEEDED to true,
            ErrorCodes.INTERNAL to true,
            ErrorCodes.OFFER_NOT_AVAILABLE to true,
            "A_CODE_FROM_A_NEWER_SERVER" to false,
        )
        for ((code, retryable) in codes) {
            mock.reset()
            mock.mode = MockMcpServer.Mode.TOOL_ERROR
            mock.errorCode = code
            mock.errorDetails = buildJsonObject { put("field", "check_in") }
            val e = expectFailure<ToolException> { catalogueCall(client) }
            assertEquals(code, e.code)
            assertEquals(retryable, e.retryable, code)
            assertEquals(retryable, ErrorCodes.isRetryable(code), code)
            assertEquals("corr_mock_error", e.correlationId)
            assertEquals("Mock suggested action.", e.suggestedAction)
            assertEquals("check_in", e.details["field"]!!.jsonPrimitive.content)
            assertTrue(e.message!!.contains("Mock tool error $code."))
            assertNull(e.status)
            assertNull(e.retryAfter)
            mock.onlyRequest()
        }
    }

    @Test
    fun toolErrorWithoutFlagOrCode() = runTest {
        val noFlag = """{"jsonrpc":"2.0","id":1,"result":{"content":[],"structuredContent":""" +
            """{"error":{"code":"UPSTREAM_TIMEOUT","message":"slow"}},"isError":true}}"""
        CannedServer(200, noFlag).use { server ->
            val e = expectFailure<ToolException> { catalogueCall(newClient(server.url)) }
            assertTrue(e.retryable)
            assertTrue(e.details.isEmpty())
        }
        CannedServer(200, """{"jsonrpc":"2.0","id":1,"result":{"isError":true}}""").use { server ->
            val e = expectFailure<ToolException> { catalogueCall(newClient(server.url)) }
            assertEquals(ErrorCodes.UNKNOWN_ERROR, e.code)
            assertFalse(e.retryable)
        }
    }

    @Test
    fun rateLimitedTool() = runTest {
        mock.mode = MockMcpServer.Mode.RATE_LIMITED
        val e = expectFailure<ToolException> { catalogueCall(newClient(mock.url)) }
        assertEquals(ErrorCodes.RATE_LIMITED, e.code)
        assertTrue(e.retryable)
        assertEquals(30.seconds, e.retryAfter)
        mock.onlyRequest()
    }

    @Test
    fun rateLimitedRpcAndFreePing() = runTest {
        val client = newClient(mock.url)
        mock.mode = MockMcpServer.Mode.RATE_LIMITED
        val e = expectFailure<TransportException> { client.listTools() }
        assertEquals(ErrorCodes.RATE_LIMITED, e.code)
        assertEquals(-32000, e.rpcCode)
        assertTrue(e.retryable)
        assertEquals(42.seconds, e.retryAfter)
        mock.onlyRequest()

        mock.reset()
        mock.mode = MockMcpServer.Mode.RATE_LIMITED
        client.ping()
    }

    private class ModeCase(
        val mode: MockMcpServer.Mode,
        val code: String,
        val status: Int?,
        val rpcCode: Int?,
        val retryable: Boolean,
        val retryAfterSeconds: Int?,
    )

    @Test
    fun transportErrorModesOnBothTransports() = runTest {
        val cases = listOf(
            ModeCase(MockMcpServer.Mode.HTTP_503, ErrorCodes.UNAVAILABLE, 503, null, true, 90),
            ModeCase(MockMcpServer.Mode.HTTP_401, ErrorCodes.INVALID_API_KEY, 401, null, false, null),
            ModeCase(MockMcpServer.Mode.MALFORMED, ErrorCodes.INVALID_RESPONSE, 200, null, false, null),
            ModeCase(MockMcpServer.Mode.HTTP_400, ErrorCodes.RPC_ERROR, 400, -32700, false, null),
            ModeCase(MockMcpServer.Mode.REDIRECT, ErrorCodes.REDIRECT, 302, null, false, null),
            ModeCase(MockMcpServer.Mode.OVERSIZED, ErrorCodes.RESPONSE_TOO_LARGE, 200, null, false, null),
            ModeCase(MockMcpServer.Mode.ACCEPTED, ErrorCodes.INVALID_RESPONSE, 202, null, false, null),
        )
        for (transport in TRANSPORTS.keys) {
            for (case in cases) {
                mock.reset()
                mock.mode = case.mode
                val label = "${case.mode} over $transport"
                val e = expectFailure<TransportException> { catalogueCall(newClient(mock.url, transport = transport)) }
                assertEquals(case.code, e.code, label)
                assertEquals(case.status, e.status, label)
                assertEquals(case.rpcCode, e.rpcCode, label)
                assertEquals(case.retryable, e.retryable, label)
                assertEquals(case.retryAfterSeconds?.seconds, e.retryAfter, label)
                assertEquals("/mcp", mock.onlyRequest().path, label)
            }
        }
    }

    @Test
    fun redirectIsNotFollowedAndTheKeyGoesNowhereElse() = runTest {
        for (transport in TRANSPORTS.keys) {
            mock.reset()
            mock.mode = MockMcpServer.Mode.REDIRECT
            val client = newClient(mock.url, apiKey = "fake-key-for-tests-only", transport = transport)
            val e = expectFailure<TransportException> { catalogueCall(client) }
            assertEquals(ErrorCodes.REDIRECT, e.code)
            assertEquals("/mcp", mock.onlyRequest().path, transport)
        }
    }

    @Test
    fun sizeCapOnBothTransports() = runTest {
        for (transport in TRANSPORTS.keys) {
            mock.reset()
            val small = newClient(mock.url, transport = transport, maxResponseBytes = 1000)
            assertEquals(ErrorCodes.RESPONSE_TOO_LARGE, expectFailure<TransportException> { catalogueCall(small) }.code)

            // A declared Content-Length over the cap fails before the body is read.
            CannedServer(200, " ".repeat(2000), declaredLength = 2000).use { server ->
                val client = newClient(server.url, transport = transport, maxResponseBytes = 1000)
                assertEquals(ErrorCodes.RESPONSE_TOO_LARGE, expectFailure<TransportException> { catalogueCall(client) }.code)
            }

            // Exactly at the cap is fine.
            val body = toolAnswer("""{"hotel":{"name":"X"}}""")
            CannedServer(200, body).use { server ->
                val client = newClient(server.url, transport = transport, maxResponseBytes = body.length.toLong())
                assertEquals("X", client.getHotelDetails("h1").hotel!!.name)
            }
        }
    }

    @Test
    fun plainBodiesAndOtherStatusesOnBothTransports() = runTest {
        for (transport in TRANSPORTS.keys) plainBodiesAndOtherStatuses(transport)
    }

    @Test
    fun aStalledBodyEndsInATimeoutOnBothTransports() = runTest {
        val body = toolAnswer("""{"hotel":{"name":"X"}}""")
        for (transport in TRANSPORTS.keys) {
            CannedServer(200, body, stallAfterBytes = 10).use { server ->
                val client = newClient(server.url, transport = transport, timeout = 700.milliseconds)
                val start = System.nanoTime()
                val e = expectFailure<TransportException> { catalogueCall(client) }
                val millis = (System.nanoTime() - start) / 1_000_000
                assertEquals(ErrorCodes.TIMEOUT, e.code, transport)
                assertTrue(e.retryable, transport)
                assertTrue(millis < 3000, "$transport ended after $millis ms")
                assertEquals(1, server.count, transport)
            }
        }
    }

    private suspend fun plainBodiesAndOtherStatuses(transport: String) {
        fun newClient(url: String) = newClient(url, transport = transport)
        CannedServer(503, "Service unavailable", mapOf("Retry-After" to "120")).use { server ->
            val e = expectFailure<TransportException> { catalogueCall(newClient(server.url)) }
            assertEquals(ErrorCodes.UNAVAILABLE, e.code)
            assertEquals(120.seconds, e.retryAfter)
            assertTrue(e.retryable)
        }
        CannedServer(500, """{"oops":true}""").use { server ->
            val e = expectFailure<TransportException> { catalogueCall(newClient(server.url)) }
            assertEquals(ErrorCodes.HTTP_ERROR, e.code)
            assertEquals(500, e.status)
            assertTrue(e.retryable)
        }
        CannedServer(429, "slow down", mapOf("Retry-After" to "5")).use { server ->
            val e = expectFailure<TransportException> { catalogueCall(newClient(server.url)) }
            assertEquals(ErrorCodes.RATE_LIMITED, e.code)
            assertEquals(5.seconds, e.retryAfter)
        }
        // A plain JSON error body without "jsonrpc" or an integer code is not JSON-RPC.
        CannedServer(503, """{"error":{"code":"UNAVAILABLE","message":"x"}}""").use { server ->
            assertEquals(ErrorCodes.UNAVAILABLE, expectFailure<TransportException> { catalogueCall(newClient(server.url)) }.code)
        }
        CannedServer(400, """{"jsonrpc":"2.0","id":null,"error":{"code":-32600,"message":"Invalid Request"}}""").use { server ->
            val e = expectFailure<TransportException> { catalogueCall(newClient(server.url)) }
            assertEquals(-32600, e.rpcCode)
            assertEquals(400, e.status)
            assertFalse(e.retryable)
        }
        CannedServer(200, """{"jsonrpc":"2.0","id":1,"result":[1,2]}""").use { server ->
            assertEquals(ErrorCodes.INVALID_RESPONSE, expectFailure<TransportException> { catalogueCall(newClient(server.url)) }.code)
        }
        CannedServer(200, """{"jsonrpc":"2.0","id":1,"error":{"code":-32601,"message":"Method not found"}}""").use { server ->
            val e = expectFailure<TransportException> { catalogueCall(newClient(server.url)) }
            assertEquals(ErrorCodes.RPC_ERROR, e.code)
            assertEquals(-32601, e.rpcCode)
            assertEquals(1, server.count)
        }
    }

    @Test
    fun timeoutGivesARetryableTransportException() = runTest {
        val hang = Transport { _, _, _ -> awaitCancellation() }
        val client = OboTravelClient(OboTravelConfig(baseUrl = "https://example.invalid/mcp", timeout = 50.milliseconds), hang)
        val e = expectFailure<TransportException> { catalogueCall(client) }
        assertEquals(ErrorCodes.TIMEOUT, e.code)
        assertTrue(e.retryable)
    }

    @Test
    fun cancellationPropagates() = runTest {
        val started = CompletableDeferred<Unit>()
        val hang = Transport { _, _, _ ->
            started.complete(Unit)
            awaitCancellation()
        }
        val client = OboTravelClient(OboTravelConfig(baseUrl = "https://example.invalid/mcp"), hang)
        val call = async { catalogueCall(client) }
        started.await()
        call.cancel()
        assertFailsWith<CancellationException> { call.await() }
    }

    @Test
    fun networkFailureIsRetryable() = runTest {
        // Nothing listens on a port that a server just gave back.
        val url = MockMcpServer().use { it.url }
        for (transport in TRANSPORTS.keys) {
            val e = expectFailure<TransportException> { catalogueCall(newClient(url, transport = transport)) }
            assertEquals(ErrorCodes.NETWORK_ERROR, e.code, transport)
            assertEquals("NETWORK_ERROR: could not reach the server", e.message, transport)
            assertTrue(e.retryable)
        }
    }
}
