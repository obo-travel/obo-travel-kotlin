package com.onebookingonline.obotravel

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * An in-repo mock of the MCP server on 127.0.0.1, answering from the invented
 * fixtures in src/test/resources/fixtures. Every request is recorded. It never
 * contacts anything else.
 */
class MockMcpServer : AutoCloseable {
    enum class Mode {
        /** Answers from the fixtures. */
        OK,

        /** tools/call: a RATE_LIMITED tool error with Retry-After; other methods but ping: JSON-RPC -32000. */
        RATE_LIMITED,

        /** tools/call: a tool error with the code of [errorCode]. */
        TOOL_ERROR,

        /** HTTP 503 with a plain JSON body and Retry-After. */
        HTTP_503,

        /** HTTP 401, as for a key the server does not accept. */
        HTTP_401,

        /** HTTP 200 with a body that is not JSON. */
        MALFORMED,

        /** HTTP 400 with JSON-RPC error -32700. */
        HTTP_400,

        /** HTTP 302 to /elsewhere on the same server. */
        REDIRECT,

        /** HTTP 200 with a body over 8 MB and no Content-Length. */
        OVERSIZED,

        /** HTTP 202 and no body, as for a notification. */
        ACCEPTED,
    }

    class Recorded(val path: String, val headers: Map<String, List<String>>, val body: JsonObject?) {
        fun header(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

        /** params.arguments of a tools/call request. */
        val arguments: JsonObject
            get() = (body!!["params"] as JsonObject)["arguments"] as JsonObject
    }

    @Volatile var mode: Mode = Mode.OK
    @Volatile var errorCode: String = "INVALID_INPUT"
    @Volatile var errorDetails: JsonObject = JsonObject(emptyMap())

    private val recorded = CopyOnWriteArrayList<Recorded>()
    private val executor = Executors.newCachedThreadPool()
    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)

    init {
        server.executor = executor
        server.createContext("/") { exchange ->
            try {
                handle(exchange)
            } finally {
                exchange.close()
            }
        }
        server.start()
    }

    val url: String get() = "http://127.0.0.1:${server.address.port}/mcp"

    val requests: List<Recorded> get() = recorded.toList()

    fun reset() {
        mode = Mode.OK
        errorCode = "INVALID_INPUT"
        errorDetails = JsonObject(emptyMap())
        recorded.clear()
    }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }

    private fun handle(exchange: HttpExchange) {
        val raw = exchange.requestBody.readNBytes(1 shl 20).decodeToString()
        val body = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
        recorded += Recorded(exchange.requestURI.path, exchange.requestHeaders.toMap(), body)

        if (exchange.requestMethod != "POST") return send(exchange, 405, null)
        if (exchange.requestURI.path != "/mcp") return send(exchange, 404, null)
        when (mode) {
            Mode.REDIRECT -> {
                exchange.responseHeaders.add("Location", "/elsewhere")
                return send(exchange, 302, null)
            }
            Mode.HTTP_503 -> return send(
                exchange, 503,
                buildJsonObject { put("error", buildJsonObject { put("code", "UNAVAILABLE"); put("message", "Down for maintenance.") }) },
                "Retry-After" to "90",
            )
            Mode.HTTP_401 -> return send(
                exchange, 401,
                buildJsonObject { put("error", buildJsonObject { put("code", "INVALID_API_KEY"); put("message", "Unknown key.") }) },
            )
            Mode.HTTP_400 -> return send(exchange, 400, rpcError(JsonNull, -32700, "Parse error"))
            Mode.ACCEPTED -> return send(exchange, 202, null)
            else -> Unit
        }
        if (body == null) return send(exchange, 400, rpcError(JsonNull, -32700, "Parse error"))
        val method = (body["method"] as? JsonPrimitive)?.content
            ?: return send(exchange, 400, rpcError(JsonNull, -32600, "Invalid Request"))
        val id = body["id"] ?: return send(exchange, 202, null)
        when (mode) {
            Mode.MALFORMED -> return sendText(exchange, 200, "{this is not json")
            Mode.OVERSIZED -> {
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, 0) // chunked, no Content-Length
                val chunk = ByteArray(64 * 1024) { ' '.code.toByte() }
                runCatching { repeat((8 * 1024 * 1024) / chunk.size + 1) { exchange.responseBody.write(chunk) } }
                return
            }
            else -> Unit
        }
        val params = body["params"] as? JsonObject ?: JsonObject(emptyMap())
        if (mode == Mode.RATE_LIMITED && method != "tools/call" && method != "ping") {
            return send(
                exchange, 200,
                rpcError(id, -32000, "Rate limit reached.", buildJsonObject { put("code", "RATE_LIMITED"); put("retry_after_seconds", 42) }),
            )
        }
        when (method) {
            "initialize" -> {
                val asked = (params["protocolVersion"] as? JsonPrimitive)?.content
                val version = if (asked in OboTravel.PROTOCOL_VERSIONS) asked!! else "2025-06-18"
                send(
                    exchange, 200,
                    rpcResult(
                        id,
                        buildJsonObject {
                            put("protocolVersion", version)
                            put("capabilities", buildJsonObject { put("tools", JsonObject(emptyMap())) })
                            put("serverInfo", buildJsonObject { put("name", "obo-travel-mock"); put("version", "0.0.0") })
                            put("instructions", "Mock server for tests. Read only.")
                        },
                    ),
                )
            }
            "ping" -> send(exchange, 200, rpcResult(id, JsonObject(emptyMap())))
            "tools/list" -> send(exchange, 200, rpcResult(id, fixture("tools_list")))
            "tools/call" -> toolsCall(exchange, id, params)
            else -> send(exchange, 200, rpcError(id, -32601, "Method not found"))
        }
    }

    private fun toolsCall(exchange: HttpExchange, id: JsonElement, params: JsonObject) {
        when (mode) {
            Mode.RATE_LIMITED -> return toolError(
                exchange, id, "RATE_LIMITED", buildJsonObject { put("retry_after_seconds", 30) }, "Retry-After" to "30",
            )
            Mode.TOOL_ERROR -> return toolError(exchange, id, errorCode, errorDetails)
            else -> Unit
        }
        val name = (params["name"] as? JsonPrimitive)?.content
        if (name !in OboTravel.TOOL_NAMES) {
            return toolError(exchange, id, "INVALID_INPUT", buildJsonObject { put("tool", name) })
        }
        val data = fixture(name!!)
        send(
            exchange, 200,
            rpcResult(
                id,
                buildJsonObject {
                    put("content", buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", data.toString()) }) })
                    put("structuredContent", data)
                    put("isError", false)
                    put("_meta", buildJsonObject { put("correlation_id", "corr_mock_0001") })
                },
            ),
        )
    }

    private fun toolError(exchange: HttpExchange, id: JsonElement, code: String, details: JsonObject, vararg headers: Pair<String, String>) {
        val error = buildJsonObject {
            put("code", code)
            put("message", "Mock tool error $code.")
            put("retryable", ErrorCodes.isRetryable(code))
            put("suggested_action", "Mock suggested action.")
            put("details", details)
        }
        val structured = buildJsonObject { put("error", error) }
        send(
            exchange, 200,
            rpcResult(
                id,
                buildJsonObject {
                    put("content", buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", structured.toString()) }) })
                    put("structuredContent", structured)
                    put("isError", true)
                    put("_meta", buildJsonObject { put("correlation_id", "corr_mock_error") })
                },
            ),
            *headers,
        )
    }

    companion object {
        /** The parsed fixtures/<name>.json. */
        fun fixture(name: String): JsonObject {
            val stream = MockMcpServer::class.java.getResourceAsStream("/fixtures/$name.json")
                ?: error("no fixture $name")
            return Json.parseToJsonElement(stream.use { it.readBytes().decodeToString() }).jsonObject
        }

        fun rpcError(id: JsonElement, code: Int, message: String, data: JsonObject? = null) = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("error", buildJsonObject {
                put("code", code)
                put("message", message)
                if (data != null) put("data", data)
            })
        }

        fun rpcResult(id: JsonElement, result: JsonObject) = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("result", result)
        }

        private fun send(exchange: HttpExchange, status: Int, payload: JsonObject?, vararg headers: Pair<String, String>) {
            headers.forEach { (k, v) -> exchange.responseHeaders.add(k, v) }
            if (payload == null) {
                exchange.sendResponseHeaders(status, -1)
                return
            }
            val bytes = payload.toString().encodeToByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.write(bytes)
        }

        private fun sendText(exchange: HttpExchange, status: Int, text: String) {
            val bytes = text.encodeToByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.write(bytes)
        }
    }
}

/** A server that answers every request with one fixed answer, counting requests. */
class CannedServer(
    private val status: Int,
    private val body: String,
    private val headers: Map<String, String> = emptyMap(),
    /** Declared Content-Length, when it should differ from the body; null sends the real length. */
    private val declaredLength: Long? = null,
    /** When set, only this many bytes of the body are sent, then nothing for five seconds. */
    private val stallAfterBytes: Int? = null,
) : AutoCloseable {
    @Volatile var count: Int = 0
        private set
    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)

    init {
        server.createContext("/") { exchange ->
            exchange.let {
                count++
                it.requestBody.readAllBytes()
                headers.forEach { (k, v) -> it.responseHeaders.add(k, v) }
                val bytes = body.encodeToByteArray()
                it.sendResponseHeaders(status, declaredLength ?: if (bytes.isEmpty()) -1 else bytes.size.toLong())
                if (stallAfterBytes != null) {
                    runCatching {
                        it.responseBody.write(bytes, 0, stallAfterBytes ?: 0)
                        it.responseBody.flush()
                        Thread.sleep(5000)
                    }
                } else {
                    runCatching { it.responseBody.write(bytes) }
                }
                it.close()
            }
        }
        server.start()
    }

    val url: String get() = "http://127.0.0.1:${server.address.port}/mcp"

    override fun close() = server.stop(0)
}
