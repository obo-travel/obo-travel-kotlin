package com.onebookingonline.obotravel

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.math.BigDecimal

// The result types describe the fields known today. Unknown fields are
// ignored, missing fields keep their default, a field whose JSON type changes
// keeps its default instead of failing the call, and every top level result
// keeps the untouched structured answer in `raw`. Read new server fields from
// there.

internal val EMPTY_OBJECT: JsonObject = JsonObject(emptyMap())

/** The base of every top level result: [raw] is the structured answer as received. */
abstract class OboResult {
    var raw: JsonObject = EMPTY_OBJECT
        internal set
}

/** What [OboTravelClient.callTool] returns. */
class ToolResult(
    val name: String,
    /** `result.structuredContent`, or the JSON object in the text content when that is missing, or `{}`. */
    val structured: JsonObject,
    /** The text content parts joined by newlines. */
    val text: String,
    /** `result._meta.correlation_id`; quote it when you report a problem. */
    val correlationId: String?,
    /** The whole JSON-RPC result object. */
    val raw: JsonObject,
) {
    /** Reads [structured] as your own @Serializable type, with the same tolerance as the typed functions. */
    fun <T> decode(deserializer: kotlinx.serialization.DeserializationStrategy<T>): T =
        decodeLenient(deserializer, structured)

    override fun toString(): String = "ToolResult(name=$name, correlationId=$correlationId, structured=$structured)"
}

/** One tool as tools/list describes it. */
@Serializable
data class ServerTool(
    val name: String = "",
    val description: String? = null,
    val inputSchema: JsonObject = EMPTY_OBJECT,
) : OboResult()

@Serializable
data class ServerInfo(val name: String? = null, val version: String? = null)

/** What [OboTravelClient.initialize] returns. */
@Serializable
data class InitializeResult(
    val protocolVersion: String? = null,
    val serverInfo: ServerInfo? = null,
    val instructions: String? = null,
    val capabilities: JsonObject? = null,
) : OboResult()

// ---------------------------------------------------------------------------
// Shared parts
// ---------------------------------------------------------------------------

/** An amount in a currency. */
@Serializable
data class Money(val amount: Double? = null, val currency: String? = null) {
    /** Such as "300 USD", or "" without an amount. */
    fun text(): String {
        val number = amount?.let { BigDecimal.valueOf(it).stripTrailingZeros().toPlainString() } ?: return ""
        return if (currency.isNullOrEmpty()) number else "$number $currency"
    }
}

/** A charge not in the total, such as a city tax paid at the property. */
@Serializable
data class ExtraCharge(
    val name: String? = null,
    val amount: Money? = null,
    @SerialName("payable_at") val payableAt: String? = null,
)

/** The price block used across results. `taxesIncluded` and `feesIncluded` are null when unknown. */
@Serializable
data class Price(
    val total: Money? = null,
    val nightly: Money? = null,
    @SerialName("total_usd") val totalUsd: Double? = null,
    @SerialName("nightly_usd") val nightlyUsd: Double? = null,
    @SerialName("taxes_included") val taxesIncluded: Boolean? = null,
    @SerialName("fees_included") val feesIncluded: Boolean? = null,
    @SerialName("extra_charges") val extraCharges: List<ExtraCharge> = emptyList(),
    @SerialName("inclusions_note") val inclusionsNote: String? = null,
) {
    /** The total, such as "300 USD", or "" when there is none. */
    fun text(): String = total?.text().orEmpty()
}

/** How old a price is. `source` is "live" or "cache". */
@Serializable
data class Freshness(
    @SerialName("quoted_at") val quotedAt: String? = null,
    @SerialName("age_seconds") val ageSeconds: Double? = null,
    val source: String? = null,
)

@Serializable
data class GuestRating(val score: Double? = null, val count: Int? = null)

@Serializable
data class HotelRef(@SerialName("hotel_id") val hotelId: String? = null, val name: String? = null)

/** One step of a cancellation fee schedule. */
@Serializable
data class Penalty(val from: String? = null, val amount: Money? = null)

@Serializable
data class Cancellation(
    val kind: String? = null,
    val deadline: String? = null,
    val label: String? = null,
    val penalties: List<Penalty> = emptyList(),
    val refundable: Boolean? = null,
)

/** When an offer is paid: `timing` is "pay_now" or "reserve_now_pay_later". */
@Serializable
data class Payment(
    val timing: String? = null,
    @SerialName("charge_at") val chargeAt: String? = null,
    val note: String? = null,
)

/** `status` is "available", "on_request" or "limited". */
@Serializable
data class Availability(val status: String? = null, @SerialName("rooms_left") val roomsLeft: Int? = null)

/** Why a result ranks where it does. */
@Serializable
data class Recommendation(val score: Double? = null, val mode: String? = null, val reasons: List<String> = emptyList())

// ---------------------------------------------------------------------------
// search_destinations
// ---------------------------------------------------------------------------

/** One place that matches. `type` is city, hotel, airport, landmark, region or neighbourhood. */
@Serializable
data class DestinationCandidate(
    @SerialName("destination_id") val destinationId: String? = null,
    val name: String? = null,
    val type: String? = null,
    val city: String? = null,
    val region: String? = null,
    val country: String? = null,
    @SerialName("country_code") val countryCode: String? = null,
    val aliases: List<String> = emptyList(),
    val latitude: Double? = null,
    val longitude: Double? = null,
    @SerialName("distance_km") val distanceKm: Double? = null,
    val confidence: Double? = null,
    @SerialName("hotel_count") val hotelCount: Int? = null,
    @SerialName("search_url") val searchUrl: String? = null,
    @SerialName("hotel_id") val hotelId: String? = null,
    val stars: Double? = null,
)

/** The result of search_destinations. Without a query the server lists covered cities; they arrive in [candidates] too. */
@Serializable
data class DestinationSearch(
    val query: String? = null,
    @SerialName("translated_query") val translatedQuery: String? = null,
    val incomplete: Boolean? = null,
    val candidates: List<DestinationCandidate> = emptyList(),
    val ambiguous: Boolean? = null,
    val count: Int? = null,
    val note: String? = null,
) : OboResult()

// ---------------------------------------------------------------------------
// search_hotels
// ---------------------------------------------------------------------------

@Serializable
data class HotelResult(
    @SerialName("hotel_id") val hotelId: String? = null,
    val name: String? = null,
    val stars: Double? = null,
    val city: String? = null,
    val country: String? = null,
    @SerialName("country_code") val countryCode: String? = null,
    @SerialName("distance_km") val distanceKm: Double? = null,
    @SerialName("guest_rating") val guestRating: GuestRating? = null,
    val price: Price? = null,
    val board: String? = null,
    @SerialName("free_cancellation_until") val freeCancellationUntil: String? = null,
    @SerialName("refundable_available") val refundableAvailable: Boolean? = null,
    @SerialName("breakfast_available") val breakfastAvailable: Boolean? = null,
    @SerialName("booking_url") val bookingUrl: String? = null,
    @SerialName("hotel_url") val hotelUrl: String? = null,
    @SerialName("photo_url") val photoUrl: String? = null,
    val freshness: Freshness? = null,
    val recommendation: Recommendation? = null,
)

/** The result of search_hotels. [nextOffset] is null on the last page. */
@Serializable
data class HotelSearch(
    val results: List<HotelResult> = emptyList(),
    val total: Int? = null,
    val offset: Int? = null,
    @SerialName("next_offset") val nextOffset: Int? = null,
    val partial: Boolean? = null,
    val freshness: Freshness? = null,
    val currency: String? = null,
    val nights: Int? = null,
    @SerialName("all_results_url") val allResultsUrl: String? = null,
    @SerialName("unrecognized_arguments") val unrecognizedArguments: List<String> = emptyList(),
) : OboResult()

// ---------------------------------------------------------------------------
// get_hotel_details
// ---------------------------------------------------------------------------

@Serializable
data class Coordinates(val lat: Double? = null, val lng: Double? = null)

@Serializable
data class HotelRoom(val name: String? = null, @SerialName("max_occupancy") val maxOccupancy: Int? = null)

@Serializable
data class HotelInfo(
    @SerialName("hotel_id") val hotelId: String? = null,
    val name: String? = null,
    val stars: Double? = null,
    @SerialName("guest_rating") val guestRating: GuestRating? = null,
    val address: String? = null,
    val coordinates: Coordinates? = null,
    val facilities: List<String> = emptyList(),
    val description: String? = null,
    @SerialName("image_count") val imageCount: Int? = null,
    @SerialName("check_in_time") val checkInTime: String? = null,
    @SerialName("check_out_time") val checkOutTime: String? = null,
    val rooms: List<HotelRoom> = emptyList(),
    @SerialName("hotel_url") val hotelUrl: String? = null,
)

@Serializable
data class HotelDetails(val hotel: HotelInfo? = null, val note: String? = null) : OboResult()

// ---------------------------------------------------------------------------
// get_hotel_offers
// ---------------------------------------------------------------------------

/** One room offer. [offerId] expires after about 30 minutes. */
@Serializable
data class RoomOffer(
    @SerialName("offer_id") val offerId: String? = null,
    val room: String? = null,
    @SerialName("room_name") val roomName: String? = null,
    val board: String? = null,
    @SerialName("meal_plan") val mealPlan: String? = null,
    val price: Price? = null,
    val refundable: Boolean? = null,
    @SerialName("free_cancellation_until") val freeCancellationUntil: String? = null,
    val cancellation: Cancellation? = null,
    val payment: Payment? = null,
    val availability: Availability? = null,
    val freshness: Freshness? = null,
    @SerialName("booking_url") val bookingUrl: String? = null,
)

@Serializable
data class OffersSummary(
    @SerialName("cheapest_total") val cheapestTotal: Money? = null,
    @SerialName("cheapest_refundable_total") val cheapestRefundableTotal: Money? = null,
)

@Serializable
data class HotelOffers(
    val hotel: HotelRef? = null,
    val offers: List<RoomOffer> = emptyList(),
    val available: Boolean? = null,
    @SerialName("booking_url") val bookingUrl: String? = null,
    val freshness: Freshness? = null,
    val summary: OffersSummary? = null,
    @SerialName("offer_expires_at") val offerExpiresAt: String? = null,
) : OboResult()

// ---------------------------------------------------------------------------
// get_offer_policies
// ---------------------------------------------------------------------------

@Serializable
data class ConfirmedPrice(
    @SerialName("total_price") val totalPrice: Double? = null,
    @SerialName("per_night") val perNight: Double? = null,
    val currency: String? = null,
    @SerialName("total_price_usd") val totalPriceUsd: Double? = null,
    @SerialName("per_night_usd") val perNightUsd: Double? = null,
)

/** One step of a cancellation fee schedule. `kind` is fixed, percent or nights. */
@Serializable
data class PolicyPenalty(
    val from: String? = null,
    val to: String? = null,
    val kind: String? = null,
    @SerialName("fee_usd") val feeUsd: Double? = null,
    @SerialName("fee_percent") val feePercent: Double? = null,
    @SerialName("fee_nights") val feeNights: Double? = null,
    val fee: Double? = null,
    @SerialName("fee_currency") val feeCurrency: String? = null,
    @SerialName("fee_money") val feeMoney: Money? = null,
)

@Serializable
data class OfferPolicies(
    @SerialName("offer_id") val offerId: String? = null,
    val hotel: HotelRef? = null,
    val room: String? = null,
    val board: String? = null,
    @SerialName("meal_plan") val mealPlan: String? = null,
    @SerialName("check_in") val checkIn: String? = null,
    @SerialName("check_out") val checkOut: String? = null,
    val nights: Int? = null,
    @SerialName("confirmed_price") val confirmedPrice: ConfirmedPrice? = null,
    val price: Price? = null,
    @SerialName("price_changed_since_search") val priceChangedSinceSearch: Boolean? = null,
    val currency: String? = null,
    @SerialName("free_cancellation") val freeCancellation: Boolean? = null,
    @SerialName("free_cancellation_until") val freeCancellationUntil: String? = null,
    val cancellation: Cancellation? = null,
    val penalties: List<PolicyPenalty> = emptyList(),
    val restrictions: List<String> = emptyList(),
    val payment: Payment? = null,
    val note: String? = null,
    @SerialName("booking_url") val bookingUrl: String? = null,
) : OboResult()

// ---------------------------------------------------------------------------
// get_price_calendar
// ---------------------------------------------------------------------------

@Serializable
data class CheapestNight(val date: String? = null, val amount: Double? = null)

/** [nights] maps a date to the nightly amount, null when there is no price. */
@Serializable
data class PriceCalendar(
    val hotel: HotelRef? = null,
    @SerialName("start_date") val startDate: String? = null,
    @SerialName("end_date") val endDate: String? = null,
    val currency: String? = null,
    val nights: Map<String, Double?> = emptyMap(),
    @SerialName("nights_with_prices") val nightsWithPrices: Int? = null,
    @SerialName("cheapest_night") val cheapestNight: CheapestNight? = null,
    val freshness: Freshness? = null,
    val partial: Boolean? = null,
) : OboResult()

// ---------------------------------------------------------------------------
// find_deals
// ---------------------------------------------------------------------------

@Serializable
data class Deal(
    @SerialName("check_in") val checkIn: String? = null,
    @SerialName("check_out") val checkOut: String? = null,
    @SerialName("hotel_id") val hotelId: String? = null,
    val hotel: String? = null,
    val stars: Double? = null,
    val board: String? = null,
    @SerialName("meal_plan") val mealPlan: String? = null,
    @SerialName("free_cancellation_until") val freeCancellationUntil: String? = null,
    val price: Price? = null,
    @SerialName("booking_url") val bookingUrl: String? = null,
)

/** [windowsChecked] holds the check-in dates looked at, [windowsSkipped] those not checked this time. */
@Serializable
data class Deals(
    val destination: String? = null,
    val nights: Int? = null,
    val deals: List<Deal> = emptyList(),
    @SerialName("windows_checked") val windowsChecked: List<String> = emptyList(),
    @SerialName("windows_skipped") val windowsSkipped: List<String> = emptyList(),
    val currency: String? = null,
    val partial: Boolean? = null,
    val note: String? = null,
) : OboResult()

// ---------------------------------------------------------------------------
// plan_trips
// ---------------------------------------------------------------------------

@Serializable
data class TripOffer(
    @SerialName("hotel_id") val hotelId: String? = null,
    val name: String? = null,
    val city: String? = null,
    val country: String? = null,
    @SerialName("check_in") val checkIn: String? = null,
    @SerialName("check_out") val checkOut: String? = null,
    @SerialName("total_price") val totalPrice: Double? = null,
    @SerialName("per_night") val perNight: Double? = null,
    val price: Price? = null,
    val leftover: Double? = null,
    val currency: String? = null,
    @SerialName("over_budget") val overBudget: Boolean? = null,
    val why: String? = null,
    @SerialName("photo_url") val photoUrl: String? = null,
    @SerialName("booking_url") val bookingUrl: String? = null,
)

/** [budget] is a Money object in current answers; older ones sent a number, so it is kept as JSON. */
@Serializable
data class TripPlan(
    val budget: JsonElement? = null,
    val offers: List<TripOffer> = emptyList(),
    @SerialName("planner_url") val plannerUrl: String? = null,
    @SerialName("min_price_found") val minPriceFound: Double? = null,
    val relaxed: Boolean? = null,
) : OboResult()

// ---------------------------------------------------------------------------
// get_trip_ideas
// ---------------------------------------------------------------------------

@Serializable
data class TripIdea(
    val city: String? = null,
    val why: String? = null,
    @SerialName("hotels_on_obo") val hotelsOnObo: Int? = null,
    @SerialName("search_url") val searchUrl: String? = null,
    @SerialName("destination_id") val destinationId: String? = null,
)

@Serializable
data class TripIdeas(
    val theme: String? = null,
    val ideas: List<TripIdea> = emptyList(),
    @SerialName("available_themes") val availableThemes: List<String> = emptyList(),
) : OboResult()

// ---------------------------------------------------------------------------
// list_brand_hotels
// ---------------------------------------------------------------------------

@Serializable
data class Brand(
    val name: String? = null,
    val slug: String? = null,
    val family: String? = null,
    @SerialName("hotels_on_obo") val hotelsOnObo: Int? = null,
    val countries: Int? = null,
    @SerialName("has_worldwide_page") val hasWorldwidePage: Boolean? = null,
    @SerialName("worldwide_page_url") val worldwidePageUrl: String? = null,
    @SerialName("index_url") val indexUrl: String? = null,
)

@Serializable
data class BrandRegion(
    val region: String? = null,
    val label: String? = null,
    val hotels: Int? = null,
    val countries: Int? = null,
    @SerialName("from_price") val fromPrice: Money? = null,
)

@Serializable
data class BrandCountry(
    val code: String? = null,
    val name: String? = null,
    val region: String? = null,
    val hotels: Int? = null,
    @SerialName("from_price") val fromPrice: Money? = null,
    val cities: JsonElement? = null,
    val url: String? = null,
)

@Serializable
data class BrandHotel(val url: String? = null, val price: Money? = null)

@Serializable
data class BrandHotels(
    val brand: Brand? = null,
    val threshold: String? = null,
    @SerialName("from_price") val fromPrice: Money? = null,
    val regions: List<BrandRegion> = emptyList(),
    val countries: List<BrandCountry> = emptyList(),
    val hotels: List<BrandHotel> = emptyList(),
    val url: String? = null,
    val currency: String? = null,
) : OboResult()

// ---------------------------------------------------------------------------
// compare_hotels
// ---------------------------------------------------------------------------

@Serializable
data class ComparisonRow(
    @SerialName("hotel_id") val hotelId: String? = null,
    val available: Boolean? = null,
    val total: Money? = null,
    val nightly: Money? = null,
    @SerialName("total_usd") val totalUsd: Double? = null,
    @SerialName("cheapest_refundable_total") val cheapestRefundableTotal: Money? = null,
    @SerialName("cheapest_offer_id") val cheapestOfferId: String? = null,
    @SerialName("booking_url") val bookingUrl: String? = null,
    val freshness: Freshness? = null,
)

/** [winners] maps a category such as "cheapest" to a hotel id. */
@Serializable
data class HotelComparison(
    val comparison: List<ComparisonRow> = emptyList(),
    val winners: Map<String, String?> = emptyMap(),
    @SerialName("shared_amenities") val sharedAmenities: List<String> = emptyList(),
) : OboResult()

// ---------------------------------------------------------------------------
// search_flexible_dates
// ---------------------------------------------------------------------------

@Serializable
data class FlexibleDateResult(
    @SerialName("check_in") val checkIn: String? = null,
    @SerialName("check_out") val checkOut: String? = null,
    val nights: Int? = null,
    val price: Price? = null,
    @SerialName("savings_vs_median") val savingsVsMedian: Double? = null,
    val hotel: HotelRef? = null,
    @SerialName("search_url") val searchUrl: String? = null,
    @SerialName("booking_url") val bookingUrl: String? = null,
    val freshness: Freshness? = null,
)

@Serializable
data class FlexibleDates(
    val mode: String? = null,
    val results: List<FlexibleDateResult> = emptyList(),
    @SerialName("median_total") val medianTotal: Double? = null,
    val freshness: Freshness? = null,
    val partial: Boolean? = null,
) : OboResult()

// ---------------------------------------------------------------------------
// find_cheapest_weekends
// ---------------------------------------------------------------------------

/** One upcoming weekend. Its price is indicative, from tracked prices: confirm it with a live search. */
@Serializable
data class Weekend(
    @SerialName("check_in") val checkIn: String? = null,
    @SerialName("check_out") val checkOut: String? = null,
    val label: String? = null,
    val price: Price? = null,
    @SerialName("saving_pct") val savingPct: Double? = null,
    @SerialName("search_url") val searchUrl: String? = null,
)

@Serializable
data class Weekends(
    val destination: String? = null,
    val country: String? = null,
    val tracked: Boolean? = null,
    val weeks: Int? = null,
    val currency: String? = null,
    val note: String? = null,
    val weekends: List<Weekend> = emptyList(),
) : OboResult()

// ---------------------------------------------------------------------------
// get_booking_link
// ---------------------------------------------------------------------------

@Serializable
data class LinkInfo(
    val url: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    val revalidate: Boolean? = null,
    @SerialName("room_name") val roomName: String? = null,
    val note: String? = null,
)

@Serializable
data class OfferRef(@SerialName("offer_id") val offerId: String? = null)

/** The result of get_booking_link. Pass [url] on exactly as received. */
@Serializable
data class BookingLink(
    val url: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    val revalidate: Boolean? = null,
    val link: LinkInfo? = null,
    val hotel: HotelRef? = null,
    val offer: OfferRef? = null,
    /** An object or a string, as the server sends it. */
    val destination: JsonElement? = null,
    val stay: JsonElement? = null,
) : OboResult()
