// Run this by hand only: it is a live price search and counts against the live limits.
//
// It finds a destination, runs one live hotel search for it and prints the
// first results with their links. Nothing here calls again or waits. The
// personal key is optional and read from OBO_KEY by this sample, not by the
// library.
package com.onebookingonline.obotravel.samples.live

import com.onebookingonline.obotravel.OboTravelClient
import com.onebookingonline.obotravel.OboTravelConfig
import com.onebookingonline.obotravel.OboTravelException
import java.time.LocalDate
import kotlin.system.exitProcess

suspend fun main() {
    val client = OboTravelClient(OboTravelConfig(apiKey = System.getenv("OBO_KEY")))
    try {
        val place = client.searchDestinations(query = "Lisbon").candidates.firstOrNull()
        if (place == null) {
            println("No destination found.")
            return
        }
        val checkIn = LocalDate.now().plusMonths(2)
        val found = client.searchHotels(
            checkIn = checkIn.toString(),
            checkOut = checkIn.plusDays(3).toString(),
            destinationId = place.destinationId,
            adults = 2,
            limit = 5,
        )
        for (hotel in found.results) {
            println("${hotel.name}  ${hotel.price?.text()}")
            println("    ${hotel.bookingUrl}")
        }
    } catch (e: OboTravelException) {
        val hint = if (e.retryable) " (you may try again later, server hint ${e.retryAfter})" else ""
        System.err.println("${e.message}$hint")
        exitProcess(1)
    }
}
