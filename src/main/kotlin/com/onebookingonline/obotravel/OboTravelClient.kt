package com.onebookingonline.obotravel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A client of the OBO Travel public MCP server: read only hotel search.
 *
 * Every function sends exactly one HTTP request: nothing is sent twice,
 * nothing waits, nothing loops over dates or pages. Redirects are never
 * followed and answers are capped at [OboTravelConfig.maxResponseBytes].
 * A client is safe for concurrent use; the calls run on [Dispatchers.IO].
 *
 * Results carry links to the website (`bookingUrl`, `hotelUrl`, `searchUrl`,
 * `plannerUrl`): pass them on exactly as received.
 */
class OboTravelClient internal constructor(
    private val config: OboTravelConfig,
    private val transport: Transport,
) {
    constructor(config: OboTravelConfig = OboTravelConfig()) :
        this(config, defaultTransport(config.timeout, config.maxResponseBytes))

    private val ids = AtomicLong()

    val baseUrl: String get() = config.baseUrl

    /** True when a personal key was given. The key itself is never exposed. */
    val hasApiKey: Boolean get() = config.hasApiKey

    /** What [getBookingLink] sends by default, null for none. */
    val sourceContext: String? get() = config.sourceContext

    override fun toString(): String =
        "OboTravelClient(baseUrl=${config.baseUrl}, apiKey=${if (config.hasApiKey) "set" else "none"})"

    // -----------------------------------------------------------------------
    // Protocol methods
    // -----------------------------------------------------------------------

    /** The optional MCP handshake. The server is stateless, so the tools work without it. */
    suspend fun initialize(protocolVersion: String = OboTravel.PROTOCOL_VERSIONS.first()): InitializeResult {
        val params = buildJsonObject {
            put("protocolVersion", protocolVersion)
            put("capabilities", JsonObject(emptyMap()))
            put("clientInfo", buildJsonObject {
                put("name", "obo-travel-kotlin")
                put("version", OboTravel.VERSION)
            })
        }
        return decodeResult(InitializeResult.serializer(), rpc("initialize", params).result)
    }

    /** Checks that the server answers. It does not count against the limits. */
    suspend fun ping() {
        rpc("ping", null)
    }

    /** The server's own tool list, each with its input schema. */
    suspend fun listTools(): List<ServerTool> {
        val tools = rpc("tools/list", null).result["tools"] as? JsonArray ?: return emptyList()
        return tools.filterIsInstance<JsonObject>()
            .map { decodeResult(ServerTool.serializer(), it) }
            .filter { it.name.isNotEmpty() }
    }

    /**
     * Calls any tool by name. Throws [ToolException] when the tool answers with
     * `isError: true`. [arguments] are sent as given.
     */
    suspend fun callTool(name: String, arguments: JsonObject = JsonObject(emptyMap())): ToolResult {
        val params = buildJsonObject {
            put("name", name)
            put("arguments", arguments)
        }
        val reply = rpc("tools/call", params)
        val result = reply.result
        val text = (result["content"] as? JsonArray).orEmpty()
            .filterIsInstance<JsonObject>()
            .filter { it.string("type") == "text" }
            .mapNotNull { it.string("text") }
            .joinToString("\n")
        val structured = result["structuredContent"] as? JsonObject
            ?: runCatching { oboJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: EMPTY_OBJECT
        val correlationId = (result["_meta"] as? JsonObject)?.string("correlation_id")
        if ((result["isError"] as? JsonPrimitive)?.booleanOrNull == true) {
            throw toolException(structured["error"], correlationId, reply.answer.header("Retry-After"))
        }
        return ToolResult(name, structured, text, correlationId, result)
    }

    // -----------------------------------------------------------------------
    // Catalogue tools: they answer from data the site already holds
    // -----------------------------------------------------------------------

    /** Finds places by name or point, each with a destination id. Without [query] it lists covered cities. */
    suspend fun searchDestinations(
        query: String? = null,
        country: String? = null,
        latitude: Double? = null,
        longitude: Double? = null,
        limit: Int? = null,
    ): DestinationSearch {
        val structured = callTool(
            "search_destinations",
            args(
                "query" to query, "country" to country, "latitude" to latitude,
                "longitude" to longitude, "limit" to limit,
            ),
        ).structured
        // Without a query the server lists covered cities under "destinations".
        val shaped = if ("candidates" !in structured && structured["destinations"] is JsonArray) {
            JsonObject(structured + ("candidates" to structured.getValue("destinations")))
        } else {
            structured
        }
        return decodeLenient(DestinationSearch.serializer(), shaped).also { it.raw = structured }
    }

    /** The static details of one hotel. Pass [hotelId] back exactly as received. */
    suspend fun getHotelDetails(hotelId: String): HotelDetails =
        tool("get_hotel_details", HotelDetails.serializer(), "hotel_id" to hotelId)

    /** Destination ideas for a theme (beach, city_break, luxury, budget, culture, family); without one, the themes. */
    suspend fun getTripIdeas(theme: String? = null): TripIdeas =
        tool("get_trip_ideas", TripIdeas.serializer(), "theme" to theme)

    /** The hotels of one brand with from prices. */
    suspend fun listBrandHotels(
        brand: String,
        country: String? = null,
        region: String? = null,
        currency: String? = null,
    ): BrandHotels = tool(
        "list_brand_hotels", BrandHotels.serializer(),
        "brand" to brand, "country" to country, "region" to region, "currency" to currency,
    )

    /**
     * The lowest priced upcoming weekends of a place. The totals are indicative,
     * from tracked prices: confirm them with [searchHotels].
     */
    suspend fun findCheapestWeekends(
        destination: String? = null,
        destinationId: String? = null,
        weeks: Int? = null,
        currency: String? = null,
    ): Weekends = tool(
        "find_cheapest_weekends", Weekends.serializer(),
        "destination" to destination, "destination_id" to destinationId, "weeks" to weeks, "currency" to currency,
    )

    /**
     * A link to book on the website. Pass the URL on exactly as received.
     * [sourceContext] defaults to the client's (`github-kotlin` unless changed);
     * null or "" sends none.
     */
    suspend fun getBookingLink(
        offerId: String? = null,
        hotelId: String? = null,
        hotelToken: String? = null,
        destination: String? = null,
        destinationId: String? = null,
        checkIn: String? = null,
        checkOut: String? = null,
        adults: Int? = null,
        children: Int? = null,
        childrenAges: List<Int>? = null,
        rooms: Rooms? = null,
        currency: String? = null,
        sourceContext: String? = this.sourceContext,
    ): BookingLink = tool(
        "get_booking_link", BookingLink.serializer(),
        "offer_id" to offerId, "hotel_id" to hotelId, "hotel_token" to hotelToken,
        "destination" to destination, "destination_id" to destinationId,
        "check_in" to checkIn, "check_out" to checkOut,
        "adults" to adults, "children" to children, "children_ages" to childrenAges, "rooms" to rooms,
        "currency" to currency, "source_context" to sourceContext?.takeIf { it.isNotEmpty() },
    )

    // -----------------------------------------------------------------------
    // Live tools: each call runs a live price search and counts against the
    // live limits
    // -----------------------------------------------------------------------

    /**
     * A live hotel search, dates as YYYY-MM-DD. One page per call: for the next
     * page call it again yourself with `offset = result.nextOffset`.
     */
    suspend fun searchHotels(
        checkIn: String,
        checkOut: String,
        destination: String? = null,
        destinationId: String? = null,
        latitude: Double? = null,
        longitude: Double? = null,
        maxDistanceKm: Double? = null,
        minStars: Int? = null,
        starRatings: List<Int>? = null,
        maxTotalPrice: Double? = null,
        minTotalPrice: Double? = null,
        guestRatingMin: Double? = null,
        mealPlan: String? = null,
        refundableOnly: Boolean? = null,
        hotelName: String? = null,
        brand: String? = null,
        neighborhood: String? = null,
        amenities: List<String>? = null,
        currency: String? = null,
        country: String? = null,
        sort: String? = null,
        limit: Int? = null,
        offset: Int? = null,
        adults: Int? = null,
        children: Int? = null,
        childrenAges: List<Int>? = null,
        rooms: Rooms? = null,
    ): HotelSearch = tool(
        "search_hotels", HotelSearch.serializer(),
        "check_in" to checkIn, "check_out" to checkOut,
        "destination" to destination, "destination_id" to destinationId,
        "latitude" to latitude, "longitude" to longitude, "max_distance_km" to maxDistanceKm,
        "min_stars" to minStars, "star_ratings" to starRatings,
        "max_total_price" to maxTotalPrice, "min_total_price" to minTotalPrice,
        "guest_rating_min" to guestRatingMin, "meal_plan" to mealPlan, "refundable_only" to refundableOnly,
        "hotel_name" to hotelName, "brand" to brand, "neighborhood" to neighborhood, "amenities" to amenities,
        "currency" to currency, "country" to country, "sort" to sort, "limit" to limit, "offset" to offset,
        "adults" to adults, "children" to children, "children_ages" to childrenAges, "rooms" to rooms,
    )

    /** The live room offers of one hotel. Offer ids expire after about 30 minutes. */
    suspend fun getHotelOffers(
        hotelId: String,
        checkIn: String,
        checkOut: String,
        adults: Int? = null,
        children: Int? = null,
        childrenAges: List<Int>? = null,
        rooms: Rooms? = null,
        currency: String? = null,
        refundableOnly: Boolean? = null,
        mealPlan: String? = null,
    ): HotelOffers = tool(
        "get_hotel_offers", HotelOffers.serializer(),
        "hotel_id" to hotelId, "check_in" to checkIn, "check_out" to checkOut,
        "adults" to adults, "children" to children, "children_ages" to childrenAges, "rooms" to rooms,
        "currency" to currency, "refundable_only" to refundableOnly, "meal_plan" to mealPlan,
    )

    /** Checks one offer live: confirmed price, cancellation and payment terms. */
    suspend fun getOfferPolicies(offerId: String, currency: String? = null): OfferPolicies =
        tool("get_offer_policies", OfferPolicies.serializer(), "offer_id" to offerId, "currency" to currency)

    /** Live nightly prices of one hotel from [startDate] to [endDate] (exclusive). */
    suspend fun getPriceCalendar(
        hotelId: String,
        startDate: String,
        endDate: String? = null,
        adults: Int? = null,
        currency: String? = null,
    ): PriceCalendar = tool(
        "get_price_calendar", PriceCalendar.serializer(),
        "hotel_id" to hotelId, "start_date" to startDate, "end_date" to endDate,
        "adults" to adults, "currency" to currency,
    )

    /** Low priced short stays coming up in a place. */
    suspend fun findDeals(
        destination: String,
        nights: Int? = null,
        adults: Int? = null,
        children: Int? = null,
        childrenAges: List<Int>? = null,
        rooms: Rooms? = null,
        currency: String? = null,
    ): Deals = tool(
        "find_deals", Deals.serializer(),
        "destination" to destination, "nights" to nights,
        "adults" to adults, "children" to children, "children_ages" to childrenAges, "rooms" to rooms,
        "currency" to currency,
    )

    /** Stays that fit a total [budget] (50 to 100000) for the whole stay. */
    suspend fun planTrips(
        budget: Double,
        currency: String? = null,
        travellers: Int? = null,
        children: Int? = null,
        childAges: List<Int>? = null,
        rooms: Int? = null,
        nights: Int? = null,
        `when`: String? = null,
        minStars: Int? = null,
        flexNights: Boolean? = null,
        board: String? = null,
        refundableOnly: Boolean? = null,
        vibes: List<String>? = null,
        destinations: List<String>? = null,
        nearLat: Double? = null,
        nearLng: Double? = null,
        radiusKm: Int? = null,
        nearLabel: String? = null,
        freeText: String? = null,
    ): TripPlan = tool(
        "plan_trips", TripPlan.serializer(),
        "budget" to budget, "currency" to currency, "travellers" to travellers,
        "children" to children, "child_ages" to childAges, "rooms" to rooms, "nights" to nights,
        "when" to `when`, "min_stars" to minStars, "flex_nights" to flexNights, "board" to board,
        "refundable_only" to refundableOnly, "vibes" to vibes, "destinations" to destinations,
        "near_lat" to nearLat, "near_lng" to nearLng, "radius_km" to radiusKm,
        "near_label" to nearLabel, "free_text" to freeText,
    )

    /** Compares 2 to 4 hotels for the same stay. */
    suspend fun compareHotels(
        hotelIds: List<String>,
        checkIn: String,
        checkOut: String,
        adults: Int? = null,
        children: Int? = null,
        childrenAges: List<Int>? = null,
        rooms: Rooms? = null,
        currency: String? = null,
        refundableOnly: Boolean? = null,
        mealPlan: String? = null,
        latitude: Double? = null,
        longitude: Double? = null,
        pointLabel: String? = null,
    ): HotelComparison = tool(
        "compare_hotels", HotelComparison.serializer(),
        "hotel_ids" to hotelIds, "check_in" to checkIn, "check_out" to checkOut,
        "adults" to adults, "children" to children, "children_ages" to childrenAges, "rooms" to rooms,
        "currency" to currency, "refundable_only" to refundableOnly, "meal_plan" to mealPlan,
        "latitude" to latitude, "longitude" to longitude, "point_label" to pointLabel,
    )

    /** The lowest priced dates inside a window, for a hotel or a destination. The server picks the windows. */
    suspend fun searchFlexibleDates(
        earliestCheckIn: String,
        latestCheckOut: String,
        hotelId: String? = null,
        hotelToken: String? = null,
        destination: String? = null,
        destinationId: String? = null,
        nights: Int? = null,
        adults: Int? = null,
        children: Int? = null,
        childrenAges: List<Int>? = null,
        rooms: Rooms? = null,
        currency: String? = null,
        maxTotalPrice: Double? = null,
        weekendsOnly: Boolean? = null,
        minStars: Int? = null,
        guestRatingMin: Double? = null,
    ): FlexibleDates = tool(
        "search_flexible_dates", FlexibleDates.serializer(),
        "earliest_check_in" to earliestCheckIn, "latest_check_out" to latestCheckOut,
        "hotel_id" to hotelId, "hotel_token" to hotelToken,
        "destination" to destination, "destination_id" to destinationId, "nights" to nights,
        "adults" to adults, "children" to children, "children_ages" to childrenAges, "rooms" to rooms,
        "currency" to currency, "max_total_price" to maxTotalPrice, "weekends_only" to weekendsOnly,
        "min_stars" to minStars, "guest_rating_min" to guestRatingMin,
    )

    // -----------------------------------------------------------------------
    // Plumbing
    // -----------------------------------------------------------------------

    private suspend fun <T : OboResult> tool(
        name: String,
        serializer: KSerializer<T>,
        vararg arguments: Pair<String, Any?>,
    ): T = decodeResult(serializer, callTool(name, args(*arguments)).structured)

    private fun <T : OboResult> decodeResult(serializer: KSerializer<T>, obj: JsonObject): T =
        decodeLenient(serializer, obj).also { it.raw = obj }

    private class Reply(val result: JsonObject, val answer: HttpAnswer)

    /** Sends a request and returns its result object. */
    private suspend fun rpc(method: String, params: JsonObject?): Reply {
        val message = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", ids.incrementAndGet())
            put("method", method)
            if (params != null) put("params", params)
        }
        val answer = post(message)
        val payload = parseBody(answer) ?: throw TransportException(
            ErrorCodes.INVALID_RESPONSE, "the server sent no answer to a request", status = answer.status,
        )
        val error = payload["error"]
        if (error is JsonObject) throw rpcException(error, null, answer.header("Retry-After"))
        val result = payload["result"] as? JsonObject ?: throw TransportException(
            ErrorCodes.INVALID_RESPONSE, "the server answer has no result object", status = answer.status,
        )
        return Reply(result, answer)
    }

    private fun parseBody(answer: HttpAnswer): JsonObject? {
        if (answer.status == 202 || answer.body.all { it.toInt().toChar().isWhitespace() }) return null
        return runCatching { oboJson.parseToJsonElement(answer.body.decodeToString()) as? JsonObject }.getOrNull()
            ?: throw TransportException(
                ErrorCodes.INVALID_RESPONSE, "the server answered with invalid JSON", status = answer.status,
            )
    }

    /** One HTTP request; every failure becomes a [TransportException] that carries no underlying text. */
    private suspend fun post(message: JsonObject): HttpAnswer {
        val headers = buildMap {
            put("Content-Type", "application/json")
            put("Accept", "application/json")
            config.userAgent?.let { put("User-Agent", it) }
            config.apiKey?.let { put("X-OBO-Key", it) }
        }
        val body = message.toString().encodeToByteArray()
        val answer = try {
            withContext(Dispatchers.IO) {
                withTimeoutOrNull(config.timeout) {
                    try {
                        transport.post(config.endpoint, headers, body)
                    } catch (e: Exception) {
                        // A read ended by the timeout or a cancellation is that, not a network failure.
                        ensureActive()
                        throw e
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw networkException(e)
        } ?: throw TransportException(ErrorCodes.TIMEOUT, "the request timed out", retryable = true)

        val status = answer.status
        if (status in 300..399) {
            throw TransportException(
                ErrorCodes.REDIRECT,
                "the server answered with a redirect (HTTP $status); redirects are not followed",
                status = status,
            )
        }
        if (status == 401) {
            throw TransportException(
                ErrorCodes.INVALID_API_KEY, "the server did not accept the API key (HTTP 401)", status = status,
            )
        }
        if (answer.body.size > config.maxResponseBytes) throw tooLarge(status)
        if (status !in 200..299) throw httpException(status, answer.body, answer.header("Retry-After"))
        return answer
    }

    private fun tooLarge(status: Int) = TransportException(
        ErrorCodes.RESPONSE_TOO_LARGE, "the server answer is larger than ${config.maxResponseBytes} bytes", status = status,
    )

    // The underlying message is dropped on purpose: it can repeat request
    // details. Only the kind of failure is kept.
    private fun networkException(e: Exception): TransportException {
        val chain = generateSequence<Throwable>(e) { it.cause }.take(16).toList()
        chain.firstNotNullOfOrNull { it as? AnswerTooLarge }?.let { return tooLarge(it.status) }
        if (chain.any { it is SocketTimeoutException }) {
            return TransportException(ErrorCodes.TIMEOUT, "the request timed out", retryable = true)
        }
        return TransportException(ErrorCodes.NETWORK_ERROR, "could not reach the server", retryable = true)
    }

    /** Hides the key, should a server ever repeat it in a message. */
    private fun hide(text: String): String = config.apiKey?.let { text.replace(it, "[hidden]") } ?: text

    private fun toolException(raw: JsonElement?, correlationId: String?, retryAfterHeader: String?): ToolException {
        val error = raw as? JsonObject ?: EMPTY_OBJECT
        val code = error.string("code")?.takeIf { it.isNotEmpty() } ?: ErrorCodes.UNKNOWN_ERROR
        val details = error["details"] as? JsonObject ?: EMPTY_OBJECT
        return ToolException(
            code = code,
            message = hide(error.string("message")?.takeIf { it.isNotEmpty() } ?: "the tool returned an error"),
            retryable = (error["retryable"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
                ?: ErrorCodes.isRetryable(code),
            suggestedAction = error.string("suggested_action")?.let(::hide),
            details = details,
            correlationId = correlationId,
            retryAfter = seconds(details["retry_after_seconds"]) ?: seconds(retryAfterHeader),
        )
    }

    private fun rpcException(error: JsonObject, status: Int?, retryAfterHeader: String?): TransportException {
        val rpcCode = (error["code"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        val message = hide(error.string("message")?.takeIf { it.isNotEmpty() } ?: "JSON-RPC error")
        val data = error["data"] as? JsonObject ?: EMPTY_OBJECT
        val retryAfter = seconds(data["retry_after_seconds"]) ?: seconds(retryAfterHeader)
        val code = data.string("code")?.takeIf { it.isNotEmpty() }
        return if (code == ErrorCodes.RATE_LIMITED) {
            TransportException(code, message, true, status, rpcCode, retryAfter, data)
        } else {
            TransportException(code ?: ErrorCodes.RPC_ERROR, message, (status ?: 0) >= 500, status, rpcCode, retryAfter, data)
        }
    }

    /** A non 2xx answer. Its body counts as JSON-RPC only with a "jsonrpc" member or an integer error code. */
    private fun httpException(status: Int, body: ByteArray, retryAfterHeader: String?): TransportException {
        val payload = runCatching { oboJson.parseToJsonElement(body.decodeToString()) as? JsonObject }.getOrNull()
        val error = payload?.get("error") as? JsonObject
        if (error != null) {
            val code = error["code"] as? JsonPrimitive
            val integerCode = code != null && !code.isString && code.longOrNull != null
            if ("jsonrpc" in payload || integerCode) return rpcException(error, status, retryAfterHeader)
        }
        val retryAfter = seconds(retryAfterHeader)
        return when (status) {
            503 -> TransportException(
                ErrorCodes.UNAVAILABLE, "the server is unavailable (HTTP 503)", true, status, retryAfter = retryAfter,
            )
            429 -> TransportException(
                ErrorCodes.RATE_LIMITED, "too many requests (HTTP 429)", true, status, retryAfter = retryAfter,
            )
            else -> TransportException(
                ErrorCodes.HTTP_ERROR, "HTTP $status from the server", status >= 500, status, retryAfter = retryAfter,
            )
        }
    }

    private companion object {
        fun args(vararg pairs: Pair<String, Any?>): JsonObject = buildJsonObject {
            for ((name, value) in pairs) toJson(value)?.let { put(name, it) }
        }

        fun toJson(value: Any?): JsonElement? = when (value) {
            null -> null
            is JsonElement -> value
            is String -> JsonPrimitive(value)
            is Boolean -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is Rooms -> value.toJson()
            is Iterable<*> -> JsonArray(value.map { toJson(it) ?: JsonNull })
            else -> throw IllegalArgumentException("unsupported argument type")
        }

        fun JsonObject.string(name: String): String? =
            (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

        /** Whole seconds from a JSON number or a numeric string (as in a Retry-After header). */
        fun seconds(value: Any?): Duration? {
            val n = when (value) {
                is JsonPrimitive -> if (value.isString) value.content.trim().toLongOrNull() else value.longOrNull
                    ?: value.content.toDoubleOrNull()?.toLong()
                is String -> value.trim().toLongOrNull()
                else -> null
            }
            return n?.takeIf { it in 0..1_000_000_000 }?.seconds
        }
    }
}
