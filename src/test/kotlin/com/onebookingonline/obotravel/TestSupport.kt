package com.onebookingonline.obotravel

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Both transports: java.net.http (the JVM default) and HttpURLConnection (used where java.net.http is missing). */
internal val TRANSPORTS: Map<String, (Duration, Long) -> Transport> = mapOf(
    "java.net.http" to { t, m -> JdkHttpTransport(t, m) },
    "HttpURLConnection" to { t, m -> UrlConnectionTransport(t, m) },
)

internal fun newClient(
    baseUrl: String,
    apiKey: String? = null,
    transport: String = "java.net.http",
    timeout: Duration = 30.seconds,
    maxResponseBytes: Long = OboTravel.DEFAULT_MAX_RESPONSE_BYTES,
    sourceContext: String? = OboTravel.DEFAULT_SOURCE_CONTEXT,
    userAgent: String? = OboTravel.DEFAULT_USER_AGENT,
): OboTravelClient {
    val config = OboTravelConfig(
        baseUrl = baseUrl, apiKey = apiKey, timeout = timeout, maxResponseBytes = maxResponseBytes,
        sourceContext = sourceContext, userAgent = userAgent,
    )
    return OboTravelClient(config, TRANSPORTS.getValue(transport)(timeout, maxResponseBytes))
}

fun MockMcpServer.onlyRequest(): MockMcpServer.Recorded {
    val all = requests
    if (all.size != 1) fail("want exactly 1 request, got ${all.size}")
    return all.single()
}

/** Numbers compared by value, so 3 and 3.0 are equal. */
fun normalize(element: JsonElement): JsonElement = when (element) {
    is JsonObject -> JsonObject(element.mapValues { normalize(it.value) })
    is JsonArray -> JsonArray(element.map(::normalize))
    is JsonPrimitive -> if (!element.isString && element.doubleOrNull != null && element.content != "true" &&
        element.content != "false"
    ) {
        JsonPrimitive(element.doubleOrNull)
    } else {
        element
    }
}

fun assertJsonEquals(expected: JsonElement, actual: JsonElement, message: String? = null) =
    assertEquals(normalize(expected), normalize(actual), message)

inline fun <reified T : OboTravelException> expectFailure(block: () -> Unit): T {
    try {
        block()
    } catch (e: OboTravelException) {
        return assertIs<T>(e, "got ${e::class.simpleName}: ${e.message}")
    }
    fail("no exception")
}

fun toolAnswer(structured: String): String =
    """{"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text","text":"see structuredContent"}],""" +
        """"structuredContent":$structured,"isError":false,"_meta":{"correlation_id":"corr_test"}}}"""
