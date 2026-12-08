package com.onebookingonline.obotravel

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One room in a list of rooms: [adults] in it and the age (0 to 17) of each child. */
data class RoomSpec(val adults: Int, val childrenAges: List<Int> = emptyList())

/**
 * The `rooms` argument: a number of rooms with the same occupancy each, or
 * the occupancy of each room. Build it with [Rooms.count] or [Rooms.of].
 */
sealed interface Rooms {
    data class Count(val count: Int) : Rooms

    data class PerRoom(val rooms: List<RoomSpec>) : Rooms

    companion object {
        /** [n] rooms (1 to 8), each with the `adults` and `children` of the call. */
        fun count(n: Int): Rooms = Count(n)

        /** One [RoomSpec] per room. */
        fun of(vararg rooms: RoomSpec): Rooms = PerRoom(rooms.toList())
    }
}

internal fun Rooms.toJson(): JsonElement = when (this) {
    is Rooms.Count -> JsonPrimitive(count)
    is Rooms.PerRoom -> JsonArray(
        rooms.map { room ->
            buildJsonObject {
                put("adults", room.adults)
                if (room.childrenAges.isNotEmpty()) put("children", JsonArray(room.childrenAges.map(::JsonPrimitive)))
            }
        },
    )
}
