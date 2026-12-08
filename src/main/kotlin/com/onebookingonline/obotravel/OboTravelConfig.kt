package com.onebookingonline.obotravel

import java.net.URI
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Settings of an [OboTravelClient].
 *
 * The optional personal [apiKey] is sent as the `X-OBO-Key` header. It is kept
 * private: [toString] shows only whether one is set, and no exception text
 * contains it. A key is refused (IllegalArgumentException) when [baseUrl] is
 * plain http to a host other than localhost, 127.0.0.1 or ::1.
 *
 * @property baseUrl the MCP endpoint.
 * @property timeout the time one call may take, from sending to the last byte.
 * @property userAgent the User-Agent header; null leaves the runtime's own default.
 * @property sourceContext sent by getBookingLink when the call does not say; null sends none.
 * @property maxResponseBytes the largest answer the client reads.
 */
class OboTravelConfig(
    val baseUrl: String = OboTravel.DEFAULT_BASE_URL,
    apiKey: String? = null,
    val timeout: Duration = 30.seconds,
    val userAgent: String? = OboTravel.DEFAULT_USER_AGENT,
    val sourceContext: String? = OboTravel.DEFAULT_SOURCE_CONTEXT,
    val maxResponseBytes: Long = OboTravel.DEFAULT_MAX_RESPONSE_BYTES,
) {
    internal val apiKey: String? = apiKey?.takeIf { it.isNotEmpty() }

    internal val endpoint: URI

    /** True when a personal key was given. The key itself is never exposed. */
    val hasApiKey: Boolean get() = apiKey != null

    init {
        val uri = runCatching { URI(baseUrl) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        require(uri != null && (scheme == "http" || scheme == "https") && !uri.host.isNullOrEmpty()) {
            "the base URL must be an http or https URL"
        }
        require(this.apiKey == null || scheme == "https" || isLoopback(uri.host)) {
            "an API key needs an https base URL (plain http is allowed only for localhost, 127.0.0.1 and ::1)"
        }
        require(this.apiKey == null || this.apiKey.all { it in ' '..'~' }) {
            "the API key may hold only visible ASCII characters (is there a line break at its end?)"
        }
        require(userAgent == null || userAgent.all { it in ' '..'~' }) {
            "the user agent may hold only visible ASCII characters"
        }
        require(timeout.isPositive() && timeout.isFinite()) { "the timeout must be positive" }
        require(maxResponseBytes > 0) { "the response size cap must be positive" }
        endpoint = uri
    }

    override fun toString(): String =
        "OboTravelConfig(baseUrl=$baseUrl, apiKey=${if (hasApiKey) "set" else "none"}, timeout=$timeout, " +
            "userAgent=$userAgent, sourceContext=$sourceContext, maxResponseBytes=$maxResponseBytes)"

    private companion object {
        fun isLoopback(host: String): Boolean =
            host.lowercase() in setOf("localhost", "127.0.0.1", "::1", "[::1]")
    }
}
