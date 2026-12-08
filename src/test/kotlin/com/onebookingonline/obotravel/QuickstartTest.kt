package com.onebookingonline.obotravel

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import com.onebookingonline.obotravel.samples.main as quickstart

class QuickstartTest {
    @Test
    fun quickstartRunsAgainstTheMock() = runTest {
        MockMcpServer().use { mock ->
            val captured = ByteArrayOutputStream()
            val original = System.out
            System.setOut(PrintStream(captured, true, "UTF-8"))
            try {
                quickstart(arrayOf("--base-url", mock.url))
            } finally {
                System.setOut(original)
            }
            val out = captured.toString("UTF-8")
            assertTrue("Destination: Lisbon (d_example_lisbon)" in out, out)
            assertTrue("  2027-05-14 to 2027-05-16: 180 USD" in out, out)
            assertTrue("  2027-05-21 to 2027-05-23: 200 USD" in out, out)
            assertTrue("Search link: https://" in out, out)
            val tools = mock.requests.map { it.body!!["params"]!!.jsonObject["name"]!!.jsonPrimitive.content }
            assertEquals(listOf("search_destinations", "find_cheapest_weekends"), tools)
        }
    }

    @Test
    fun liveSearchIsMarkedAsManual() {
        val first = File("samples/jvm/LiveSearch.kt").readLines().first()
        assertEquals(
            "// Run this by hand only: it is a live price search and counts against the live limits.",
            first,
        )
    }
}
