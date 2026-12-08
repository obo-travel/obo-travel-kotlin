package com.onebookingonline.obotravel

import kotlinx.serialization.json.JsonObject
import kotlin.time.Duration

/** The error codes of the server and of this client. */
object ErrorCodes {
    // Tool errors the server documents. Not retryable:
    const val INVALID_INPUT: String = "INVALID_INPUT"
    const val INVALID_DATES: String = "INVALID_DATES"
    const val INVALID_OCCUPANCY: String = "INVALID_OCCUPANCY"
    const val DESTINATION_NOT_FOUND: String = "DESTINATION_NOT_FOUND"
    const val DESTINATION_AMBIGUOUS: String = "DESTINATION_AMBIGUOUS"
    const val HOTEL_NOT_FOUND: String = "HOTEL_NOT_FOUND"
    const val UNSUPPORTED_CURRENCY: String = "UNSUPPORTED_CURRENCY"

    // Retryable:
    const val NO_AVAILABILITY: String = "NO_AVAILABILITY"
    const val UPSTREAM_TIMEOUT: String = "UPSTREAM_TIMEOUT"
    const val UPSTREAM_ERROR: String = "UPSTREAM_ERROR"
    const val RATE_LIMITED: String = "RATE_LIMITED"
    const val OFFER_EXPIRED: String = "OFFER_EXPIRED"
    const val PRICE_CHANGED: String = "PRICE_CHANGED"
    const val TOOL_BUDGET_EXCEEDED: String = "TOOL_BUDGET_EXCEEDED"
    const val INTERNAL: String = "INTERNAL"
    const val OFFER_NOT_AVAILABLE: String = "OFFER_NOT_AVAILABLE"

    /** A tool error that carried no code at all. */
    const val UNKNOWN_ERROR: String = "UNKNOWN_ERROR"

    // Codes of a TransportException. RATE_LIMITED is used there too, for a
    // limit hit on a method other than tools/call.
    const val INVALID_API_KEY: String = "INVALID_API_KEY"
    const val UNAVAILABLE: String = "UNAVAILABLE"
    const val TIMEOUT: String = "TIMEOUT"
    const val NETWORK_ERROR: String = "NETWORK_ERROR"
    const val REDIRECT: String = "REDIRECT"
    const val RESPONSE_TOO_LARGE: String = "RESPONSE_TOO_LARGE"
    const val INVALID_RESPONSE: String = "INVALID_RESPONSE"
    const val HTTP_ERROR: String = "HTTP_ERROR"
    const val RPC_ERROR: String = "RPC_ERROR"

    private val RETRYABLE = setOf(
        NO_AVAILABILITY, UPSTREAM_TIMEOUT, UPSTREAM_ERROR, RATE_LIMITED,
        OFFER_EXPIRED, PRICE_CHANGED, TOOL_BUDGET_EXCEEDED, INTERNAL, OFFER_NOT_AVAILABLE,
    )

    /** True when a documented tool error code usually means a later call may succeed. Unknown codes give false. */
    fun isRetryable(code: String): Boolean = code in RETRYABLE
}

/**
 * Every failure of a call. Nothing in this library calls again by itself: when
 * [retryable] is true, deciding whether and when to call again is yours, and
 * [retryAfter] carries the server's hint when it sent one.
 *
 * The message never contains the personal key: transport failures get a fixed
 * text and never carry the underlying exception.
 */
sealed class OboTravelException(message: String) : Exception(message) {
    /** A code of [ErrorCodes], or a code the server sent that this library does not know yet. */
    abstract val code: String
    abstract val retryable: Boolean
    abstract val retryAfter: Duration?

    /** The HTTP status, or null when there was no response or the call answered normally. */
    abstract val status: Int?

    /** The JSON-RPC error code, or null when the server sent none. */
    abstract val rpcCode: Int?
    abstract val suggestedAction: String?
    abstract val details: JsonObject

    /** Quote it when you report a problem. */
    abstract val correlationId: String?
}

/** A tool answered with `isError: true`. A code this library does not know still arrives here. */
class ToolException(
    override val code: String,
    message: String,
    override val retryable: Boolean,
    override val suggestedAction: String? = null,
    override val details: JsonObject = JsonObject(emptyMap()),
    override val correlationId: String? = null,
    override val retryAfter: Duration? = null,
) : OboTravelException("tool error $code: $message") {
    override val status: Int? get() = null
    override val rpcCode: Int? get() = null
}

/** An HTTP, network, JSON or JSON-RPC level failure. */
class TransportException(
    override val code: String,
    message: String,
    override val retryable: Boolean = false,
    override val status: Int? = null,
    override val rpcCode: Int? = null,
    override val retryAfter: Duration? = null,
    override val details: JsonObject = JsonObject(emptyMap()),
) : OboTravelException("$code: $message") {
    override val suggestedAction: String? get() = null
    override val correlationId: String? get() = null
}
