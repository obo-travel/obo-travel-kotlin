package com.onebookingonline.obotravel

/** Constants of this library and of the public MCP server. */
object OboTravel {
    /** The version of this library. */
    const val VERSION: String = "0.1.0"

    /** The public MCP endpoint. */
    const val DEFAULT_BASE_URL: String = "https://onebookingonline.com/mcp"

    /** What [OboTravelClient.getBookingLink] sends as `source_context` unless told otherwise. */
    const val DEFAULT_SOURCE_CONTEXT: String = "github-kotlin"

    /** The default User-Agent header. */
    const val DEFAULT_USER_AGENT: String = "obo-travel-kotlin/$VERSION"

    /** The largest answer the client reads by default: 8 MB. */
    const val DEFAULT_MAX_RESPONSE_BYTES: Long = 8L * 1024 * 1024

    /** The MCP protocol versions the server speaks, newest first. */
    val PROTOCOL_VERSIONS: List<String> = listOf("2025-06-18", "2025-03-26", "2024-11-05")

    /** The 14 public tools this client has a function for, by their wire name. */
    val TOOL_NAMES: List<String> = listOf(
        "search_destinations",
        "search_hotels",
        "get_hotel_details",
        "get_hotel_offers",
        "get_offer_policies",
        "get_price_calendar",
        "find_deals",
        "plan_trips",
        "get_trip_ideas",
        "list_brand_hotels",
        "compare_hotels",
        "search_flexible_dates",
        "find_cheapest_weekends",
        "get_booking_link",
    )

    private val LIVE_TOOLS = setOf(
        "search_hotels",
        "get_hotel_offers",
        "get_offer_policies",
        "get_price_calendar",
        "find_deals",
        "plan_trips",
        "compare_hotels",
        "search_flexible_dates",
    )

    /**
     * True when a tool runs a live price search, which counts against the live
     * limits. The other tools answer from data the site already holds (a
     * landmark lookup in search_destinations can still count as one live call).
     */
    fun isLiveTool(name: String): Boolean = name in LIVE_TOOLS
}
