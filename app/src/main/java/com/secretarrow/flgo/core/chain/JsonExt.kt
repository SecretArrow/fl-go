package com.secretarrow.flgo.core.chain

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

// Tolerant JSON accessors for live endpoints whose fields may be strings,
// numbers, nested blocks, or absent — mirrors the parsing policy of the
// Rust core (string-or-number FLOP amounts, nested-or-top-level blocks).

/** `parent[key]` as a JsonObject, or null when absent/not an object. */
internal fun JsonObject?.obj(key: String): JsonObject? =
    (this as? JsonObject)?.get(key) as? JsonObject
        ?: (this as? JsonObject)?.get(key)?.let { runCatching { it.jsonObject }.getOrNull() }

/** `parent[key]` as a string, or null when absent/not a scalar. */
internal fun JsonObject?.str(key: String): String? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.content

/** `parent[key]` as a string-or-number coerced to a decimal string ("0" when absent). */
internal fun JsonObject?.numStr(key: String): String {
    val primitive = (this as? JsonObject)?.get(key) as? JsonPrimitive ?: return "0"
    if (primitive.isString) return primitive.content
    // Numbers: kotlinx keeps the JSON source text in `content` (no exponent form).
    return primitive.content
}

/** Optional variant of [numStr] (null when absent). */
internal fun JsonObject?.numStrOrNull(key: String): String? {
    val primitive = (this as? JsonObject)?.get(key) as? JsonPrimitive ?: return null
    return primitive.content
}

/** `parent[key]` as a Long, or null when absent/not numeric. */
internal fun JsonObject?.longOrNull(key: String): Long? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.content?.toLongOrNull()

/** `parent[key]` as a Double, or null when absent/not numeric. */
internal fun JsonObject?.doubleOrNull(key: String): Double? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.content?.toDoubleOrNull()

/** `parent[key]` as a Boolean, or null when absent/not boolean. */
internal fun JsonObject?.boolOrNull(key: String): Boolean? =
    ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.let {
        when (it.content) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

/** First element of `parent[key]` when it is an array of strings/scalars. */
internal fun JsonObject?.firstString(key: String): String? {
    val element = (this as? JsonObject)?.get(key) ?: return null
    val primitive = element as? JsonPrimitive
    val array = element as? kotlinx.serialization.json.JsonArray
    val first = array?.firstOrNull() as? JsonPrimitive
    return primitive?.content ?: first?.content
}

/** First element of `parent[key]` when it is an array of numbers. */
internal fun JsonObject?.firstLong(key: String): Long? {
    val element = (this as? JsonObject)?.get(key) ?: return null
    val primitive = element as? JsonPrimitive
    val array = element as? kotlinx.serialization.json.JsonArray
    val first = array?.firstOrNull() as? JsonPrimitive
    return primitive?.content?.toLongOrNull() ?: first?.content?.toLongOrNull()
}
