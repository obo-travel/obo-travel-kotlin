package com.onebookingonline.obotravel

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ToolsTest {
    private val mock = MockMcpServer()
    private val client = newClient(mock.url)

    @AfterTest
    fun stop() = mock.close()

    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    /** Runs one call and checks the single request it sent and that raw is the fixture. */
    private suspend fun <T : OboResult> check(tool: String, expectedArgs: String, call: suspend () -> T): T {
        mock.reset()
        val result = call()
        val request = mock.onlyRequest()
        assertEquals("2.0", request.body!!["jsonrpc"]!!.jsonPrimitive.content)
        assertEquals("tools/call", request.body["method"]!!.jsonPrimitive.content)
        assertEquals(tool, request.body["params"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertJsonEquals(args(expectedArgs), request.arguments, "arguments of $tool")
        assertEquals(MockMcpServer.fixture(tool), result.raw, "raw of $tool")
        return result
    }

    @Test
    fun everyToolSendsItsArgumentsAndParsesItsFixture() = runTest {
        val seen = mutableSetOf<String>()
        suspend fun <T : OboResult> tool(tool: String, expected: String, call: suspend () -> T): T {
            seen += tool
            return check(tool, expected, call)
        }

        tool("search_destinations", """{"query":"Lisbon","limit":3}""") {
            client.searchDestinations(query = "Lisbon", limit = 3)
        }.let { r ->
            assertEquals(2, r.candidates.size)
            assertEquals("d_example_lisbon", r.candidates[0].destinationId)
            assertEquals(listOf("Lisboa"), r.candidates[0].aliases)
            assertEquals("h_example_001", r.candidates[1].hotelId)
            assertNull(r.translatedQuery)
        }

        tool(
            "search_hotels",
            """{"destination":"Lisbon","check_in":"2027-05-12","check_out":"2027-05-15","adults":2,"rooms":1}""",
        ) {
            client.searchHotels(
                checkIn = "2027-05-12", checkOut = "2027-05-15", destination = "Lisbon",
                adults = 2, rooms = Rooms.count(1),
            )
        }.let { r ->
            assertEquals(2, r.results.size)
            assertEquals("300 USD", r.results[0].price!!.text())
            assertNull(r.nextOffset)
            assertEquals(8.5, r.results[0].guestRating!!.score)
            assertEquals("Lowest price with free cancellation.", r.results[0].recommendation!!.reasons[0])
            assertNull(r.results[1].guestRating)
            assertNull(r.results[1].freshness!!.quotedAt)
            assertNull(r.results[1].freshness!!.ageSeconds)
            assertNull(r.results[1].recommendation)
        }

        tool("get_hotel_details", """{"hotel_id":"h_example_001"}""") {
            client.getHotelDetails("h_example_001")
        }.let { r ->
            assertEquals("Harbour View Hotel", r.hotel!!.name)
            assertEquals(2, r.hotel.rooms.size)
            assertEquals(38.7, r.hotel.coordinates!!.lat)
            assertNull(r.hotel.checkInTime)
        }

        tool(
            "get_hotel_offers",
            """{"hotel_id":"h_example_001","check_in":"2027-05-12","check_out":"2027-05-15","currency":"EUR"}""",
        ) {
            client.getHotelOffers("h_example_001", "2027-05-12", "2027-05-15", currency = "EUR")
        }.let { r ->
            val first = r.offers[0]
            assertEquals("0123456789abcdef01234567", first.offerId)
            assertEquals("reserve_now_pay_later", first.payment!!.timing)
            assertEquals(100.0, first.cancellation!!.penalties[0].amount!!.amount)
            assertEquals(false, first.price!!.taxesIncluded)
            assertEquals("EUR", first.price.extraCharges[0].amount!!.currency)
            assertNull(first.availability!!.roomsLeft)
            assertNull(r.offers[1].price!!.taxesIncluded)
            assertEquals(2, r.offers[1].availability!!.roomsLeft)
            assertEquals(300.0, r.summary!!.cheapestTotal!!.amount)
        }

        tool("get_offer_policies", """{"offer_id":"0123456789abcdef01234567"}""") {
            client.getOfferPolicies("0123456789abcdef01234567")
        }.let { r ->
            assertEquals(300.0, r.confirmedPrice!!.totalPrice)
            assertEquals("percent", r.penalties[0].kind)
            assertNull(r.penalties[1].feeMoney)
            assertEquals(false, r.priceChangedSinceSearch)
            assertEquals("Photo ID required at check in.", r.restrictions[0])
        }

        tool(
            "get_price_calendar",
            """{"hotel_id":"h_example_001","start_date":"2027-05-01","end_date":"2027-05-05"}""",
        ) {
            client.getPriceCalendar("h_example_001", "2027-05-01", endDate = "2027-05-05")
        }.let { r ->
            assertEquals(4, r.nights.size)
            assertEquals(90.0, r.nights["2027-05-03"])
            assertTrue("2027-05-04" in r.nights)
            assertNull(r.nights["2027-05-04"])
            assertEquals("2027-05-03", r.cheapestNight!!.date)
        }

        tool("find_deals", """{"destination":"Lisbon","nights":2}""") {
            client.findDeals("Lisbon", nights = 2)
        }.let { r ->
            assertEquals("Harbour View Hotel", r.deals[0].hotel)
            assertEquals(2, r.windowsChecked.size)
            assertEquals("2027-05-26", r.windowsSkipped[0])
        }

        tool("plan_trips", """{"budget":1000,"vibes":["beach"],"min_stars":0}""") {
            client.planTrips(1000.0, vibes = listOf("beach"), minStars = 0)
        }.let { r ->
            assertEquals(1000.0, Json.decodeFromJsonElement(Money.serializer(), r.budget!!).amount)
            assertEquals(760.0, r.offers[0].leftover)
            assertTrue(r.plannerUrl!!.isNotEmpty())
            assertNull(r.offers[0].photoUrl)
        }

        tool("get_trip_ideas", """{}""") {
            client.getTripIdeas()
        }.let { r ->
            assertEquals(1, r.ideas.size)
            assertEquals(listOf("city_break", "beach", "family"), r.availableThemes)
        }

        tool("list_brand_hotels", """{"brand":"Example Collection","region":"europe"}""") {
            client.listBrandHotels("Example Collection", region = "europe")
        }.let { r ->
            assertEquals("example-collection", r.brand!!.slug)
            assertNull(r.brand.worldwidePageUrl)
            assertEquals("80 USD", r.fromPrice!!.text())
            assertEquals("PT", r.countries[0].code)
            assertEquals(1, r.hotels.size)
        }

        tool(
            "compare_hotels",
            """{"hotel_ids":["h_example_001","h_example_002"],"check_in":"2027-05-12","check_out":"2027-05-15"}""",
        ) {
            client.compareHotels(listOf("h_example_001", "h_example_002"), "2027-05-12", "2027-05-15")
        }.let { r ->
            assertEquals(2, r.comparison.size)
            assertNull(r.comparison[1].cheapestRefundableTotal)
            assertEquals("h_example_002", r.winners["cheapest"])
            assertEquals(listOf("Free WiFi"), r.sharedAmenities)
        }

        tool(
            "search_flexible_dates",
            """{"earliest_check_in":"2027-05-01","latest_check_out":"2027-05-31","hotel_id":"h_example_001","nights":3}""",
        ) {
            client.searchFlexibleDates("2027-05-01", "2027-05-31", hotelId = "h_example_001", nights = 3)
        }.let { r ->
            assertEquals("hotel", r.mode)
            assertEquals(30.0, r.results[0].savingsVsMedian)
            assertEquals(330.0, r.medianTotal)
        }

        tool("find_cheapest_weekends", """{"destination":"Lisbon","weeks":8}""") {
            client.findCheapestWeekends(destination = "Lisbon", weeks = 8)
        }.let { r ->
            assertEquals("Lisbon", r.destination)
            assertEquals("Portugal", r.country)
            assertEquals("180 USD", r.weekends[0].price!!.text())
            assertEquals(20.0, r.weekends[0].savingPct)
        }

        tool(
            "get_booking_link",
            """{"offer_id":"0123456789abcdef01234567","source_context":"github-kotlin"}""",
        ) {
            client.getBookingLink(offerId = "0123456789abcdef01234567")
        }.let { r ->
            assertEquals(r.url, r.link!!.url)
            assertEquals("Double Room", r.link.roomName)
            assertEquals("0123456789abcdef01234567", r.offer!!.offerId)
            assertNull(r.destination)
            assertEquals(true, r.revalidate)
            assertTrue(r.stay is JsonObject)
        }

        assertEquals(OboTravel.TOOL_NAMES.toSet(), seen)
    }

    // ---------------------------------------------------------------------
    // Argument names: a hand-kept table of the wire names each function can
    // send, checked against the schemas in tools_list.json, and a call of
    // every function with every argument set, which must send exactly them.
    // ---------------------------------------------------------------------

    private val occupancy = listOf("adults", "children", "children_ages", "rooms")

    private val wireNames: Map<String, List<String>> = mapOf(
        "search_destinations" to listOf("query", "country", "latitude", "longitude", "limit"),
        "search_hotels" to listOf(
            "check_in", "check_out", "destination", "destination_id", "latitude", "longitude", "max_distance_km",
            "min_stars", "star_ratings", "max_total_price", "min_total_price", "guest_rating_min", "meal_plan",
            "refundable_only", "hotel_name", "brand", "neighborhood", "amenities", "currency", "country", "sort",
            "limit", "offset",
        ) + occupancy,
        "get_hotel_details" to listOf("hotel_id"),
        "get_hotel_offers" to listOf("hotel_id", "check_in", "check_out", "currency", "refundable_only", "meal_plan") + occupancy,
        "get_offer_policies" to listOf("offer_id", "currency"),
        "get_price_calendar" to listOf("hotel_id", "start_date", "end_date", "adults", "currency"),
        "find_deals" to listOf("destination", "nights", "currency") + occupancy,
        "plan_trips" to listOf(
            "budget", "currency", "travellers", "children", "child_ages", "rooms", "nights", "when", "min_stars",
            "flex_nights", "board", "refundable_only", "vibes", "destinations", "near_lat", "near_lng", "radius_km",
            "near_label", "free_text",
        ),
        "get_trip_ideas" to listOf("theme"),
        "list_brand_hotels" to listOf("brand", "country", "region", "currency"),
        "compare_hotels" to listOf(
            "hotel_ids", "check_in", "check_out", "currency", "refundable_only", "meal_plan", "latitude", "longitude",
            "point_label",
        ) + occupancy,
        "search_flexible_dates" to listOf(
            "earliest_check_in", "latest_check_out", "hotel_id", "hotel_token", "destination", "destination_id",
            "nights", "currency", "max_total_price", "weekends_only", "min_stars", "guest_rating_min",
        ) + occupancy,
        "find_cheapest_weekends" to listOf("destination", "destination_id", "weeks", "currency"),
        "get_booking_link" to listOf(
            "offer_id", "hotel_id", "hotel_token", "destination", "destination_id", "check_in", "check_out",
            "currency", "source_context",
        ) + occupancy,
    )

    private val schemas: Map<String, Set<String>> =
        (MockMcpServer.fixture("tools_list")["tools"] as JsonArray).associate { tool ->
            val obj = tool.jsonObject
            obj["name"]!!.jsonPrimitive.content to
                obj["inputSchema"]!!.jsonObject["properties"]!!.jsonObject.keys
        }

    @Test
    fun theWireNameTableEqualsTheServerSchemas() {
        assertEquals(OboTravel.TOOL_NAMES.toSet(), schemas.keys)
        assertEquals(OboTravel.TOOL_NAMES.toSet(), wireNames.keys)
        for ((tool, names) in wireNames) {
            assertEquals(names.size, names.toSet().size, "$tool lists a name twice")
            assertEquals(schemas.getValue(tool), names.toSet(), "wire names of $tool")
        }
    }

    @Test
    fun everyFunctionWithEveryArgumentSendsExactlyItsSchemaNames() = runTest {
        val rooms = Rooms.count(1)
        val calls: Map<String, suspend () -> Any> = mapOf(
            "search_destinations" to { client.searchDestinations("Lisbon", "PT", 38.7, -9.1, 3) },
            "search_hotels" to {
                client.searchHotels(
                    "2027-05-12", "2027-05-15", "Lisbon", "d1", 38.7, -9.1, 5.0, 3, listOf(4, 5), 900.0, 100.0, 8.0,
                    "breakfast", true, "Harbour", "Example Collection", "Alfama", listOf("pool"), "EUR", "PT",
                    "rating", 10, 0, 2, 1, listOf(7), rooms,
                )
            },
            "get_hotel_details" to { client.getHotelDetails("h1") },
            "get_hotel_offers" to {
                client.getHotelOffers("h1", "2027-05-12", "2027-05-15", 2, 1, listOf(7), rooms, "EUR", true, "breakfast")
            },
            "get_offer_policies" to { client.getOfferPolicies("0123456789abcdef01234567", "EUR") },
            "get_price_calendar" to { client.getPriceCalendar("h1", "2027-05-01", "2027-05-05", 2, "EUR") },
            "find_deals" to { client.findDeals("Lisbon", 2, 2, 1, listOf(7), rooms, "EUR") },
            "plan_trips" to {
                client.planTrips(
                    1000.0, "EUR", 2, 1, listOf(7), 1, 3, "next_month", 4, true, "breakfast", true, listOf("beach"),
                    listOf("Lisbon"), 38.7, -9.1, 150, "Lisbon", "quiet",
                )
            },
            "get_trip_ideas" to { client.getTripIdeas("beach") },
            "list_brand_hotels" to { client.listBrandHotels("Example Collection", "PT", "europe", "EUR") },
            "compare_hotels" to {
                client.compareHotels(
                    listOf("h1", "h2"), "2027-05-12", "2027-05-15", 2, 1, listOf(7), rooms, "EUR", true, "breakfast",
                    38.7, -9.1, "Old town",
                )
            },
            "search_flexible_dates" to {
                client.searchFlexibleDates(
                    "2027-05-01", "2027-05-31", "h1", "h1", "Lisbon", "d1", 3, 2, 1, listOf(7), rooms, "EUR",
                    900.0, true, 3, 8.0,
                )
            },
            "find_cheapest_weekends" to { client.findCheapestWeekends("Lisbon", "d1", 8, "EUR") },
            "get_booking_link" to {
                client.getBookingLink(
                    "0123456789abcdef01234567", "h1", "h1", "Lisbon", "d1", "2027-05-12", "2027-05-15", 2, 1,
                    listOf(7), rooms, "EUR", "my-app",
                )
            },
        )
        assertEquals(OboTravel.TOOL_NAMES.toSet(), calls.keys)
        for ((tool, call) in calls) {
            mock.reset()
            call()
            val sent = mock.onlyRequest().arguments.keys
            assertEquals(wireNames.getValue(tool).toSet(), sent, "names sent by $tool")
            assertTrue(schemas.getValue(tool).containsAll(sent), "$tool sent a name outside its schema")
        }
    }

    // ---------------------------------------------------------------------
    // Nulls, explicit false and 0, rooms, source context
    // ---------------------------------------------------------------------

    @Test
    fun nullsAreLeftOutAndFalseAndZeroAreKept() = runTest {
        client.searchHotels(checkIn = "2027-05-12", checkOut = "2027-05-15")
        assertJsonEquals(args("""{"check_in":"2027-05-12","check_out":"2027-05-15"}"""), mock.onlyRequest().arguments)

        mock.reset()
        client.searchHotels(
            checkIn = "2027-05-12", checkOut = "2027-05-15", refundableOnly = false, minStars = 0, offset = 0,
            latitude = 0.0, longitude = 0.0, children = 0,
        )
        assertJsonEquals(
            args(
                """{"check_in":"2027-05-12","check_out":"2027-05-15","refundable_only":false,"min_stars":0,""" +
                    """"offset":0,"latitude":0,"longitude":0,"children":0}""",
            ),
            mock.onlyRequest().arguments,
        )
    }

    @Test
    fun roomsAsAList() = runTest {
        client.getHotelOffers(
            "h_example_001", "2027-05-12", "2027-05-15",
            rooms = Rooms.of(RoomSpec(adults = 2, childrenAges = listOf(7)), RoomSpec(adults = 1)),
        )
        assertJsonEquals(
            Json.parseToJsonElement("""[{"adults":2,"children":[7]},{"adults":1}]"""),
            mock.onlyRequest().arguments["rooms"]!!,
        )
    }

    @Test
    fun sourceContextDefaultOverrideAndOff() = runTest {
        suspend fun sent(c: OboTravelClient, block: suspend OboTravelClient.() -> Unit): JsonPrimitive? {
            mock.reset()
            c.block()
            return mock.onlyRequest().arguments["source_context"] as? JsonPrimitive
        }
        assertEquals("github-kotlin", sent(client) { getBookingLink(hotelId = "h1") }?.content)
        assertEquals("call.ctx", sent(client) { getBookingLink(hotelId = "h1", sourceContext = "call.ctx") }?.content)
        assertNull(sent(client) { getBookingLink(hotelId = "h1", sourceContext = null) })
        assertNull(sent(client) { getBookingLink(hotelId = "h1", sourceContext = "") })

        val mine = newClient(mock.url, sourceContext = "my-app")
        assertEquals("my-app", sent(mine) { getBookingLink(hotelId = "h1") }?.content)
        val off = newClient(mock.url, sourceContext = null)
        assertNull(sent(off) { getBookingLink(hotelId = "h1") })
        assertEquals("override", sent(off) { getBookingLink(hotelId = "h1", sourceContext = "override") }?.content)

        // Only get_booking_link sends it.
        assertNull(sent(client) { findCheapestWeekends(destination = "Lisbon") })
        assertFalse(mock.onlyRequest().arguments.containsKey("source_context"))
        assertTrue(mock.onlyRequest().arguments["destination"] !is JsonNull)
    }
}
