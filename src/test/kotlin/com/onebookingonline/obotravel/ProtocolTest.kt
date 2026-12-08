package com.onebookingonline.obotravel

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@Serializable
private data class MyIdeas(val theme: String? = null)

class ProtocolTest {
    private val mock = MockMcpServer()
    private val client = newClient(mock.url)

    @AfterTest
    fun stop() = mock.close()

    @Test
    fun initializePingAndListTools() = runTest {
        val info = client.initialize()
        assertEquals("2025-06-18", info.protocolVersion)
        assertEquals("obo-travel-mock", info.serverInfo!!.name)
        assertTrue(info.instructions!!.isNotEmpty())
        val params = mock.onlyRequest().body!!["params"]!!.jsonObject
        assertEquals("2025-06-18", params["protocolVersion"]!!.jsonPrimitive.content)
        assertEquals("obo-travel-kotlin", params["clientInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        mock.reset()
        assertEquals("2024-11-05", client.initialize("2024-11-05").protocolVersion)

        mock.reset()
        client.ping()
        assertEquals("ping", mock.onlyRequest().body!!["method"]!!.jsonPrimitive.content)

        mock.reset()
        val tools = client.listTools()
        mock.onlyRequest()
        assertEquals(14, tools.size)
        assertEquals(OboTravel.TOOL_NAMES.sorted(), tools.map { it.name }.sorted())
        assertTrue(tools.all { it.inputSchema.isNotEmpty() && !it.description.isNullOrEmpty() })
    }

    @Test
    fun callToolReturnsStructuredTextAndCorrelationId() = runTest {
        val result = client.callTool("get_trip_ideas", buildJsonObject { put("theme", "beach") })
        assertEquals("corr_mock_0001", result.correlationId)
        assertEquals("get_trip_ideas", result.name)
        assertTrue(result.text.isNotEmpty())
        assertEquals("city_break", result.decode(TripIdeas.serializer()).theme)
        assertEquals("beach", mock.onlyRequest().arguments["theme"]!!.jsonPrimitive.content)

        assertEquals(MyIdeas("city_break"), result.decode(MyIdeas.serializer()))

        mock.reset()
        client.callTool("get_trip_ideas")
        assertEquals(JsonObject(emptyMap()), mock.onlyRequest().arguments)
    }

    @Test
    fun structuredContentIsReadFromTheTextWhenMissing() = runTest {
        val body = """{"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text",""" +
            """"text":"{\"theme\":\"beach\",\"ideas\":[{\"city\":\"Faro\"}]}"}],"isError":false}}"""
        CannedServer(200, body).use { server ->
            val ideas = newClient(server.url).getTripIdeas()
            assertEquals("beach", ideas.theme)
            assertEquals("Faro", ideas.ideas[0].city)
        }
    }

    @Test
    fun unknownMissingAndChangedFieldsAreTolerated() = runTest {
        val structured = """{"results":[{"hotel_id":"h1","name":"X","stars":"four","nights":3.0,""" +
            """"new_field":{"a":1},"price":{"total":{"amount":10,"currency":"USD"}},"guest_rating":[1]}],""" +
            """"total":"many","nights":3.0,"brand_new":true}"""
        CannedServer(200, toolAnswer(structured)).use { server ->
            val res = newClient(server.url).searchHotels(checkIn = "2027-05-12", checkOut = "2027-05-13")
            val hotel = res.results.single()
            assertEquals("h1", hotel.hotelId)
            assertNull(hotel.stars)
            assertNull(hotel.guestRating)
            assertEquals("10 USD", hotel.price!!.text())
            assertNull(res.total)
            assertEquals(3, res.nights)
            assertNull(res.freshness)
            assertEquals(JsonPrimitive(true), res.raw["brand_new"])
            assertTrue("new_field" in res.raw["results"].toString())
        }
        CannedServer(200, toolAnswer("{}")).use { server ->
            val empty = newClient(server.url).getHotelOffers("h1", "2027-05-12", "2027-05-13")
            assertTrue(empty.offers.isEmpty())
            assertNull(empty.hotel)
        }
    }

    @Test
    fun searchDestinationsWithoutQueryReadsDestinations() = runTest {
        val structured = """{"destinations":[{"destination_id":"d1","name":"Faro"}],"count":1}"""
        CannedServer(200, toolAnswer(structured)).use { server ->
            val res = newClient(server.url).searchDestinations(country = "PT")
            assertEquals("Faro", res.candidates.single().name)
            assertFalse("candidates" in res.raw)
        }
    }

    @Test
    fun headers() = runTest {
        client.ping()
        val request = mock.onlyRequest()
        assertEquals("application/json", request.header("Content-Type"))
        assertEquals("obo-travel-kotlin/0.1.0", request.header("User-Agent"))
        assertNull(request.header("X-OBO-Key"))

        mock.reset()
        newClient(mock.url, userAgent = "my-tool/1.0").ping()
        assertEquals("my-tool/1.0", mock.onlyRequest().header("User-Agent"))
    }

    @Test
    fun concurrentCallsUseUniqueIds() = runTest {
        List(8) { async { client.getTripIdeas() } }.awaitAll()
        val ids = mock.requests.map { it.body!!["id"].toString() }.toSet()
        assertEquals(8, ids.size)
    }

    @Test
    fun configValidatesAndHasDefaults() {
        assertFailsWith<IllegalArgumentException> { OboTravelConfig(baseUrl = "ftp://example.com/mcp") }
        assertFailsWith<IllegalArgumentException> { OboTravelConfig(baseUrl = "not a url") }
        assertFailsWith<IllegalArgumentException> { OboTravelConfig(timeout = 0.seconds) }
        assertFailsWith<IllegalArgumentException> { OboTravelConfig(timeout = (-1).seconds) }
        assertFailsWith<IllegalArgumentException> { OboTravelConfig(maxResponseBytes = 0) }

        val defaults = OboTravelConfig()
        assertEquals("https://onebookingonline.com/mcp", defaults.baseUrl)
        assertEquals(30.seconds, defaults.timeout)
        assertEquals("obo-travel-kotlin/0.1.0", defaults.userAgent)
        assertEquals("github-kotlin", defaults.sourceContext)
        assertEquals(8L * 1024 * 1024, defaults.maxResponseBytes)
        assertFalse(defaults.hasApiKey)
        val client = OboTravelClient()
        assertEquals("github-kotlin", client.sourceContext)
        assertFalse(client.hasApiKey)
    }

    @Test
    fun liveToolsAreMarked() {
        assertTrue(OboTravel.isLiveTool("search_hotels"))
        assertFalse(OboTravel.isLiveTool("find_cheapest_weekends"))
        assertEquals(8, OboTravel.TOOL_NAMES.count(OboTravel::isLiveTool))
    }
}
