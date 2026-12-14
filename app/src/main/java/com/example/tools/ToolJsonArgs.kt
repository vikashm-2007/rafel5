package com.example.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Safe JSON argument extraction utilities for tool calls emitted by Gemini Live,
 * Gemini REST function calling, or local regex routing.
 *
 * Unlike `element.jsonPrimitive.content`, these helpers never convert JSON `null` (`JsonNull`)
 * into the literal string `"null"`, and safely coerce numeric/boolean strings when needed.
 */
object ToolJsonArgs {

    fun JsonElement?.safeStringOrNull(): String? {
        val primitive = (this as? JsonPrimitive) ?: return null
        if (this is JsonNull) return null
        val content = primitive.contentOrNull?.trim() ?: return null
        if (content.isEmpty() || content.equals("null", ignoreCase = true) || content.equals("undefined", ignoreCase = true)) {
            return null
        }
        return content
    }

    fun JsonObject.safeString(vararg keys: String): String? {
        for (key in keys) {
            val value = this[key].safeStringOrNull()
            if (value != null) return value
        }
        return null
    }

    fun JsonObject.safeInt(vararg keys: String): Int? {
        for (key in keys) {
            val el = this[key] as? JsonPrimitive ?: continue
            if (el is JsonNull) continue
            el.intOrNull?.let { return it }
            el.doubleOrNull?.let { return it.toInt() }
            el.contentOrNull?.trim()?.toIntOrNull()?.let { return it }
            el.contentOrNull?.trim()?.toDoubleOrNull()?.let { return it.toInt() }
        }
        return null
    }

    fun JsonObject.safeLong(vararg keys: String): Long? {
        for (key in keys) {
            val el = this[key] as? JsonPrimitive ?: continue
            if (el is JsonNull) continue
            el.longOrNull?.let { return it }
            el.doubleOrNull?.let { return it.toLong() }
            el.contentOrNull?.trim()?.toLongOrNull()?.let { return it }
        }
        return null
    }

    fun JsonObject.safeDouble(vararg keys: String): Double? {
        for (key in keys) {
            val el = this[key] as? JsonPrimitive ?: continue
            if (el is JsonNull) continue
            el.doubleOrNull?.let { return it }
            el.contentOrNull?.trim()?.toDoubleOrNull()?.let { return it }
        }
        return null
    }

    fun JsonObject.safeBoolean(vararg keys: String): Boolean? {
        for (key in keys) {
            val el = this[key] as? JsonPrimitive ?: continue
            if (el is JsonNull) continue
            el.booleanOrNull?.let { return it }
            when (el.contentOrNull?.trim()?.lowercase()) {
                "true", "1", "yes", "on" -> return true
                "false", "0", "no", "off" -> return false
            }
        }
        return null
    }

    fun JsonObject.safeIntList(key: String): List<Int>? {
        val array = this[key] as? JsonArray ?: return null
        val parsed = array.mapNotNull { el ->
            val p = el as? JsonPrimitive ?: return@mapNotNull null
            if (p is JsonNull) return@mapNotNull null
            p.intOrNull ?: p.contentOrNull?.trim()?.toIntOrNull()
        }
        return parsed.takeIf { it.isNotEmpty() }
    }

    fun JsonObject.safeStringList(key: String): List<String> {
        val array = this[key] as? JsonArray ?: return emptyList()
        return array.mapNotNull { it.safeStringOrNull() }
    }
}
