package com.drdisagree.teledrive.core.telegram.tdjson

import kotlin.io.encoding.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * A TDLib object as JSON. TDLib writes int64 values as strings and bytes as base64; the accessors
 * accept either form and fall back to TL defaults, since TDLib omits empty fields.
 */
class TdObject(val json: JsonObject) {

    val type: String get() = string("@type")

    operator fun get(name: String): TdObject? = (json[name] as? JsonObject)?.let(::TdObject)

    fun string(name: String): String = (json[name] as? JsonPrimitive)?.contentOrNull.orEmpty()

    fun stringOrNull(name: String): String? =
        (json[name] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull

    fun long(name: String): Long {
        val value = json[name] as? JsonPrimitive ?: return 0L
        return value.longOrNull ?: value.contentOrNull?.toLongOrNull() ?: value.doubleOrNull?.toLong() ?: 0L
    }

    fun int(name: String): Int = long(name).toInt()

    fun double(name: String): Double = (json[name] as? JsonPrimitive)?.doubleOrNull ?: 0.0

    fun bool(name: String): Boolean = (json[name] as? JsonPrimitive)?.booleanOrNull ?: false

    fun bytes(name: String): ByteArray? = stringOrNull(name)?.let { encoded ->
        runCatching { Base64.decode(encoded) }.getOrNull()
    }

    fun objects(name: String): List<TdObject> =
        (json[name] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::TdObject) }.orEmpty()

    fun longs(name: String): List<Long> = (json[name] as? JsonArray)?.mapNotNull { element ->
        val value = element as? JsonPrimitive ?: return@mapNotNull null
        value.longOrNull ?: value.contentOrNull?.toLongOrNull()
    }.orEmpty()

    fun strings(name: String): List<String> =
        (json[name] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

    override fun toString(): String = type

    companion object {
        val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): TdObject? =
            runCatching { TdObject(json.parseToJsonElement(text).jsonObject) }.getOrNull()
    }
}

/** Builds a request or nested object: `td("getChat") { put("chat_id", id) }`. */
inline fun td(type: String, fields: JsonObjectBuilder.() -> Unit = {}): JsonObject =
    buildJsonObject {
        put("@type", type)
        fields()
    }

fun JsonObjectBuilder.putBytes(name: String, bytes: ByteArray) {
    put(name, Base64.encode(bytes))
}

fun JsonObjectBuilder.putLongs(name: String, values: Collection<Long>) {
    put(name, buildJsonArray { values.forEach { add(JsonPrimitive(it)) } })
}

fun JsonObjectBuilder.putObject(name: String, value: JsonElement?) {
    put(name, value ?: JsonNull)
}

fun formattedText(text: String): JsonObject = td("formattedText") {
    put("text", text)
    put("entities", JsonArray(emptyList()))
}
