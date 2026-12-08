# obo-travel-kotlin

A Kotlin client for the OBO Travel public MCP server, a read only hotel search service run by One Booking Online. It gives you one `suspend` function for each of the 14 public search tools, with named arguments and `@Serializable` results, for the JVM, with a path meant for Android (see Android below).

The library is used from this GitHub repository: publish it to your local Maven repository, or include the build.

```bash
git clone https://github.com/obo-travel/obo-travel-kotlin
cd obo-travel-kotlin
gradle publishToMavenLocal
```

> **Warning:** this library is not on Maven Central or any other registry. Build it only from the GitHub address shown above. A package with the coordinates `com.onebookingonline:obo-travel-kotlin` on a registry is not ours.

```kotlin
// settings.gradle.kts: mavenLocal() in your repositories, or instead
// includeBuild("../obo-travel-kotlin")
dependencies {
    implementation("com.onebookingonline:obo-travel-kotlin:0.1.0")
}
```

```kotlin
import com.onebookingonline.obotravel.OboTravelClient

suspend fun main() {
    val client = OboTravelClient()
    val place = client.searchDestinations(query = "Lisbon").candidates.firstOrNull() ?: return
    println("${place.name} ${place.destinationId}")

    val found = client.findCheapestWeekends(destinationId = place.destinationId, weeks = 8)
    for (weekend in found.weekends) {
        // Indicative totals from tracked prices: confirm with searchHotels.
        println("${weekend.checkIn} to ${weekend.checkOut} ${weekend.price?.text()}")
    }
}
```

Against the mock server in the tests it prints (real answers differ). `samples/jvm/Quickstart.kt` does the same with a little more output, and the tests run it against the mock:

```text
Lisbon d_example_lisbon
2027-05-14 to 2027-05-16 180 USD
2027-05-21 to 2027-05-23 200 USD
```

Both calls are catalogue tools: they answer from data the site already holds instead of running a live price search (a landmark lookup in `searchDestinations` can still count as one live call). [The tool reference](https://onebookingonline.com/mcp) gives an overview; `client.listTools()` returns every tool with its full input schema. JVM 17 or newer; building needs Gradle 8.14 or newer (no wrapper is committed: use your own `gradle` or the official `gradle` image).

## The client

```kotlin
val client = OboTravelClient(
    OboTravelConfig(
        apiKey = null,                    // optional personal key, sent as X-OBO-Key
        timeout = 30.seconds,             // the default
        sourceContext = "github-kotlin",  // sent by getBookingLink; null sends none
        // baseUrl, userAgent (null leaves the runtime's own) and maxResponseBytes (default 8 MB) too
    ),
)
```

- One `suspend` function per tool: `searchDestinations`, `searchHotels`, `getHotelDetails`, `getHotelOffers`, `getOfferPolicies`, `getPriceCalendar`, `findDeals`, `planTrips`, `getTripIdeas`, `listBrandHotels`, `compareHotels`, `searchFlexibleDates`, `findCheapestWeekends`, `getBookingLink`. The argument names are the server's, in camel case (`checkIn` is `check_in`).
- Required arguments come first; the rest are named and default to `null`, and `null` is left out of the request. `false` and `0` are sent.
- Dates are `YYYY-MM-DD` strings. Occupancy: `adults` (1 to 8 per room), `children` (0 to 4 per room), `childrenAges`, and `rooms` as `Rooms.count(2)` or `Rooms.of(RoomSpec(adults = 2, childrenAges = listOf(7)))`.
- Results are `@Serializable` data classes (`HotelSearch`, `HotelOffers`, `Weekends`, `BookingLink` and so on) with nullable fields and defaults. Unknown fields are ignored, missing ones keep their default, a field whose JSON type changes keeps its default instead of failing the call, and `raw` holds the structured answer as a `JsonObject`. New server fields never break your code.
- `client.callTool(name, arguments)` is the generic path. It returns a `ToolResult` with `structured`, `text`, `correlationId` and `raw`; `decode(MyType.serializer())` reads your own type.
- `listTools()`, `ping()` and `initialize()` are there too. You do not need to call `initialize()` first: the server is stateless.
- Results carry links to the website (`bookingUrl`, `hotelUrl`, `searchUrl`, `plannerUrl`). Show them or pass them on exactly as received.
- `searchHotels` returns one page per call. For the next page, call it again yourself with `offset = result.nextOffset`.
- Each function sends exactly one HTTP request, on `Dispatchers.IO`, and can be cancelled like any coroutine. A client is safe for concurrent use.

## Android

- `java.net.http` is not part of the Android runtime, so where it is missing the client uses `HttpURLConnection`, with the same rules: no redirects, the size cap, one request per call, the timeout and cancellation. That path is tested on the JVM with `java.net.http` hidden (the `fallbackTest` task); we have not yet run it on an Android device. One limit of that path, measured on the JVM: a server that goes silent after sending its headers is ended by the read timeout, so such a call can last up to about twice the timeout.
- Add `<uses-permission android:name="android.permission.INTERNET" />`. Call the functions from a coroutine scope such as `lifecycleScope` or `viewModelScope`; the client moves its work off the main thread itself.
- Do not put a personal key into an app: anyone who has the app can read it.
- Open result links in the browser or a Custom Tab exactly as received; booking happens on the website.
- `samples/android/` has a short activity that lists the cheapest weekends and opens a row's `searchUrl` in a Custom Tab, with notes on adding it to an Android Studio project. It is source only: this repository's build does not compile it.

## Errors and limits

A failed call throws an `OboTravelException`, a sealed class with two subclasses:

```kotlin
try {
    client.searchHotels(checkIn = "2027-05-12", checkOut = "2027-05-15", destination = "Lisbon")
} catch (e: ToolException) {
    println("${e.code} ${e.message} ${e.suggestedAction} ${e.retryAfter}")
} catch (e: TransportException) {
    println("${e.code} ${e.status} ${e.retryAfter}")
}
```

Both carry `code`, `retryable`, `retryAfter` (a `Duration` or null), `status`, `rpcCode`, `suggestedAction`, `details` and `correlationId`. `retryable` is the flag the server sent; without one it comes from the code. Cancellation is not an error: it arrives as `CancellationException`, as usual.

| Situation | Type and `code` | Retryable |
| --- | --- | --- |
| `INVALID_INPUT`, `INVALID_DATES`, `INVALID_OCCUPANCY`, `DESTINATION_NOT_FOUND`, `DESTINATION_AMBIGUOUS`, `HOTEL_NOT_FOUND`, `UNSUPPORTED_CURRENCY` | `ToolException` | no |
| `NO_AVAILABILITY`, `UPSTREAM_TIMEOUT`, `UPSTREAM_ERROR`, `RATE_LIMITED`, `OFFER_EXPIRED`, `PRICE_CHANGED`, `TOOL_BUDGET_EXCEEDED`, `INTERNAL`, `OFFER_NOT_AVAILABLE` | `ToolException` | yes |
| A code this library does not know yet | `ToolException` | as the server says |
| A tool error that carried no code | `ToolException`, `UNKNOWN_ERROR` | as the server says |
| HTTP 401: the server did not accept the personal key | `TransportException`, `INVALID_API_KEY` | no |
| A limit hit on `tools/list` or `initialize` (JSON-RPC -32000) | `TransportException`, `RATE_LIMITED` | yes |
| HTTP 503 | `TransportException`, `UNAVAILABLE` | yes |
| HTTP 429 without a JSON-RPC body | `TransportException`, `RATE_LIMITED` | yes |
| Another HTTP status | `TransportException`, `HTTP_ERROR` | yes for 5xx, no otherwise |
| JSON-RPC errors such as -32700 or -32601 | `TransportException`, `RPC_ERROR` | no (yes with HTTP 5xx) |
| Network failure, timeout | `TransportException`, `NETWORK_ERROR`, `TIMEOUT` | yes |
| Bad JSON, a redirect, an answer over the size cap | `TransportException`, `INVALID_RESPONSE`, `REDIRECT`, `RESPONSE_TOO_LARGE` | no |

The limits count per IP address: all requests together and, separately, the live price tools, each per minute and per day; some live tools count as more than one call. The tool reference linked above has the figures. A personal key, created by a signed-in user on the website's developer page, makes the limits count per key instead.

The client never calls again by itself and never waits. When an error is retryable, deciding whether and when to call again is up to you; `retryAfter` carries the server's hint when it sent one.

## The personal key

The key is optional. It is taken only from `OboTravelConfig(apiKey = ...)`, kept in a private field and sent as the `X-OBO-Key` header. `toString()` of the config and the client shows only `apiKey=set` or `apiKey=none`, and no exception text contains it: network failures get a fixed text and never carry the underlying exception. A key is refused (`IllegalArgumentException`) when the base URL is plain http to anything other than localhost, 127.0.0.1 or ::1. Redirects are never followed (a 3xx is an error), so the header is never sent to another address. The library never reads a key from a file or the environment.

## What this does not do

- This client has no booking, payment or account function. Booking happens on the website, [One Booking Online](https://onebookingonline.com), through the links in each result.
- No automatic retries, no sleeping, no loops over dates or pages, no caching.
- It does not read keys or settings from files.

## Development

```bash
gradle --no-daemon build
```

`build` compiles the library and `samples/jvm`, and runs the tests. The tests start a mock MCP server on 127.0.0.1 that answers from invented fixtures in `src/test/resources/fixtures`; they never reach the real server. The `fallbackTest` task, part of `build`, runs the transport rules again with the `java.net.http` module hidden, as on Android, so the `HttpURLConnection` path is tested on its own: one request, the key header, redirects, the size cap, fixed error texts, and a server that sends one byte at a time ending at the timeout and on cancellation. `samples/jvm/LiveSearch.kt` makes one real live price search: run it by hand only. Dependency versions are pinned and locked in `gradle.lockfile`; refresh the locks with `gradle dependencies --write-locks`.

## Licence

MIT. See `LICENSE`.
