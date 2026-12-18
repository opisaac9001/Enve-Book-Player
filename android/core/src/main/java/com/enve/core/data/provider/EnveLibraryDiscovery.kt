package com.enve.core.data.provider

import com.enve.core.data.model.BookSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

fun isEnveLibraryV1(body: String): Boolean {
    val marker = try {
        Json.parseToJsonElement(body) as? JsonObject ?: return false
    } catch (_: IllegalArgumentException) {
        return false
    }
    return marker["product"] == JsonPrimitive(BookSource.ENVE_LIBRARY.displayName) &&
        marker["apiVersion"] == JsonPrimitive(1)
}
