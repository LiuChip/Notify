package com.example.qqaihelper.agent

import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import org.json.JSONArray
import org.json.JSONObject

/** Strictly parses bounded JSON function arguments, including nested objects and arrays. */
internal object ChatToolArguments {
    fun parse(raw: String): JSONObject? {
        if (raw.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null
        return try {
            JsonReader(StringReader(raw)).use { reader ->
                reader.isLenient = false
                val value = readValue(reader, 0)
                if (value !is JSONObject || reader.peek() != JsonToken.END_DOCUMENT) null else value
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readValue(reader: JsonReader, depth: Int): Any {
        require(depth <= MAX_DEPTH)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JSONObject().apply {
                reader.beginObject()
                var members = 0
                while (reader.hasNext()) {
                    require(++members <= MAX_MEMBERS)
                    val name = reader.nextName()
                    require(name.length <= 256 && !has(name))
                    put(name, readValue(reader, depth + 1))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JSONArray().apply {
                reader.beginArray()
                var members = 0
                while (reader.hasNext()) {
                    require(++members <= MAX_MEMBERS)
                    put(readValue(reader, depth + 1))
                }
                reader.endArray()
            }
            JsonToken.STRING -> reader.nextString().also { require(it.length <= MAX_BYTES && '\u0000' !in it) }
            JsonToken.NUMBER -> reader.nextDouble().also { require(it.isFinite()) }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
            else -> throw IllegalArgumentException("Expected JSON value")
        }
    }

    private const val MAX_BYTES = 8 * 1024
    private const val MAX_DEPTH = 12
    private const val MAX_MEMBERS = 256
}

/** Applies the advertised JSON schema to the complete value before a tool can run. */
internal object ChatToolSchema {
    fun accepts(schemaText: String, args: JSONObject): Boolean = try {
        accepts(JSONObject(schemaText), args, 0)
    } catch (_: Exception) {
        false
    }

    private fun accepts(schema: JSONObject, value: Any, depth: Int): Boolean {
        if (depth > MAX_DEPTH) return false
        val type = schema.opt("type")
        if (type is String && !matchesType(type, value)) return false
        if (type is JSONArray && (0 until type.length()).none { type.optString(it).let { t -> matchesType(t, value) } }) return false

        if (value is String) {
            if (value.length < schema.optInt("minLength", 0)) return false
            if (value.length > schema.optInt("maxLength", MAX_STRING_LENGTH)) return false
        }
        if (value is Number) {
            val number = value.toDouble()
            if (!number.isFinite()) return false
            if (schema.has("minimum") && number < schema.optDouble("minimum")) return false
            if (schema.has("maximum") && number > schema.optDouble("maximum")) return false
        }
        if (schema.has("enum")) {
            val choices = schema.optJSONArray("enum") ?: return false
            if ((0 until choices.length()).none { choices.opt(it).jsonEquivalent(value) }) return false
        }

        if (value is JSONObject) {
            val properties = schema.optJSONObject("properties") ?: JSONObject()
            val required = schema.optJSONArray("required")
            if (required != null && (0 until required.length()).any { !value.has(required.optString(it)) }) return false
            val extra = schema.opt("additionalProperties")
            val keys = value.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val child = value.opt(key) ?: JSONObject.NULL
                val propertySchema = properties.optJSONObject(key)
                when {
                    propertySchema != null -> if (!accepts(propertySchema, child, depth + 1)) return false
                    extra == false -> return false
                    extra is JSONObject -> if (!accepts(extra, child, depth + 1)) return false
                }
            }
        }
        if (value is JSONArray) {
            if (value.length() < schema.optInt("minItems", 0)) return false
            if (value.length() > schema.optInt("maxItems", MAX_ARRAY_ITEMS)) return false
            val itemSchema = schema.optJSONObject("items")
            if (itemSchema != null) for (index in 0 until value.length()) {
                if (!accepts(itemSchema, value.opt(index), depth + 1)) return false
            }
        }
        return true
    }

    private fun matchesType(type: String, value: Any): Boolean = when (type) {
        "object" -> value is JSONObject
        "array" -> value is JSONArray
        "string" -> value is String
        "number" -> value is Number && value.toDouble().isFinite()
        "integer" -> value is Number && value.toDouble().isFinite() && value.toDouble() % 1.0 == 0.0
        "boolean" -> value is Boolean
        "null" -> value === JSONObject.NULL
        else -> false
    }

    private fun Any?.jsonEquivalent(other: Any): Boolean = when (this) {
        null -> other === JSONObject.NULL
        is JSONObject, is JSONArray -> this.toString() == other.toString()
        else -> this == other || (this is Number && other is Number && toDouble() == other.toDouble())
    }

    private const val MAX_DEPTH = 12
    private const val MAX_STRING_LENGTH = 8 * 1024
    private const val MAX_ARRAY_ITEMS = 256
}
