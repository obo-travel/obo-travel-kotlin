// Quickstart: catalogue tools only, no live price search.
//
// Resolves "Lisbon" to a destination, prints the lowest priced upcoming
// weekends and the search link. Pass links on exactly as received.
//
//   --base-url URL   another MCP endpoint (the tests point it at a mock)
package com.onebookingonline.obotravel.samples

import com.onebookingonline.obotravel.OboTravel
import com.onebookingonline.obotravel.OboTravelClient
import com.onebookingonline.obotravel.OboTravelConfig

suspend fun main(args: Array<String>) {
    val flag = args.indexOf("--base-url")
    val baseUrl = if (flag >= 0 && flag + 1 < args.size) args[flag + 1] else OboTravel.DEFAULT_BASE_URL
    val client = OboTravelClient(OboTravelConfig(baseUrl = baseUrl))

    val place = client.searchDestinations(query = "Lisbon", limit = 3).candidates.firstOrNull()
    if (place == null) {
        println("No destination found.")
        return
    }
    println("Destination: ${place.name} (${place.destinationId})")

    // Indicative totals from tracked prices: confirm with searchHotels.
    val found = client.findCheapestWeekends(destinationId = place.destinationId, weeks = 8)
    for (weekend in found.weekends) {
        println("  ${weekend.checkIn} to ${weekend.checkOut}: ${weekend.price?.text()}")
    }
    println("Search link: ${place.searchUrl}")
}
