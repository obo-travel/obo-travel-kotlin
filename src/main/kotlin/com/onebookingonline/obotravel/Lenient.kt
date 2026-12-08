package com.onebookingonline.obotravel

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** Unknown keys are ignored and a null for a field that cannot hold one gives its default. */
internal val oboJson: Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

/**
 * Decodes [element] into a result type, tolerating a server that changes the
 * JSON type of a field: such a value is dropped before decoding, so the field
 * keeps its default instead of failing the whole result.
 */
internal fun <T> decodeLenient(deserializer: DeserializationStrategy<T>, element: JsonElement): T =
    try {
        oboJson.decodeFromJsonElement(deserializer, fit(element, deserializer.descriptor) ?: JsonObject(emptyMap()))
    } catch (e: SerializationException) {
        throw TransportException(ErrorCodes.INVALID_RESPONSE, "the server answer could not be read as a result")
    } catch (e: IllegalArgumentException) {
        throw TransportException(ErrorCodes.INVALID_RESPONSE, "the server answer could not be read as a result")
    }

/** Returns [element] shaped to [descriptor], or null when it does not fit at all. */
@OptIn(ExperimentalSerializationApi::class)
private fun fit(element: JsonElement, descriptor: SerialDescriptor): JsonElement? {
    if (element is JsonNull) return element
    return when (val kind = descriptor.kind) {
        StructureKind.CLASS, StructureKind.OBJECT -> (element as? JsonObject)?.let { fitObject(it, descriptor) }
        StructureKind.LIST -> (element as? JsonArray)?.let { array ->
            val itemDescriptor = descriptor.getElementDescriptor(0)
            JsonArray(array.mapNotNull { fit(it, itemDescriptor) })
        }
        StructureKind.MAP -> (element as? JsonObject)?.let { obj ->
            val valueDescriptor = descriptor.getElementDescriptor(1)
            JsonObject(
                obj.mapNotNull { (key, value) ->
                    val fitted = fit(value, valueDescriptor) ?: if (valueDescriptor.isNullable) JsonNull else null
                    fitted?.let { key to it }
                }.toMap(),
            )
        }
        is PrimitiveKind -> fitPrimitive(element as? JsonPrimitive ?: return null, kind)
        is PolymorphicKind -> element // JsonElement fields take anything
        else -> element
    }
}

@OptIn(ExperimentalSerializationApi::class)
private fun fitObject(obj: JsonObject, descriptor: SerialDescriptor): JsonObject {
    val out = obj.toMutableMap()
    for (i in 0 until descriptor.elementsCount) {
        val name = descriptor.getElementName(i)
        val value = obj[name] ?: continue
        val child = descriptor.getElementDescriptor(i)
        val fitted = fit(value, child)
        when {
            fitted != null -> out[name] = fitted
            descriptor.isElementOptional(i) -> out.remove(name)
            child.isNullable -> out[name] = JsonNull
        }
    }
    return JsonObject(out)
}

private fun fitPrimitive(value: JsonPrimitive, kind: PrimitiveKind): JsonPrimitive? = when (kind) {
    PrimitiveKind.STRING -> value.takeIf { it.isString }
    PrimitiveKind.BOOLEAN -> value.takeIf { !it.isString && it.booleanOrNull != null }
    PrimitiveKind.DOUBLE, PrimitiveKind.FLOAT -> value.takeIf { !it.isString && it.doubleOrNull != null }
    PrimitiveKind.INT, PrimitiveKind.LONG, PrimitiveKind.SHORT, PrimitiveKind.BYTE -> {
        // A whole number written as 3.0 still reads as 3.
        val whole = if (value.isString) null else value.longOrNull ?: value.doubleOrNull
            ?.takeIf { it % 1.0 == 0.0 && kotlin.math.abs(it) < 9.0e15 }?.toLong()
        val limit = when (kind) {
            PrimitiveKind.LONG -> Long.MIN_VALUE..Long.MAX_VALUE
            PrimitiveKind.INT -> Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()
            PrimitiveKind.SHORT -> Short.MIN_VALUE.toLong()..Short.MAX_VALUE.toLong()
            else -> Byte.MIN_VALUE.toLong()..Byte.MAX_VALUE.toLong()
        }
        whole?.takeIf { it in limit }?.let { JsonPrimitive(it) }
    }
    else -> value
}
