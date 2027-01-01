package dev.scouterctl.adapters.serialization

import dev.scouterctl.core.CollectorStatus
import dev.scouterctl.core.CollectorTimezone
import dev.scouterctl.core.QueryTimezoneCheck
import dev.scouterctl.core.ServerInfo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

@Serializable
data class CollectorTimezoneDto(
    val id: String,
    val utcOffsetSeconds: Int,
    val referenceTimeEpochMs: Long,
    val idSource: String = "jvm-property",
    val offsetSource: String = "client-zone-rules",
)

private fun CollectorTimezone?.toJson(): JsonElement = this?.let {
    json.encodeToJsonElement(CollectorTimezoneDto(it.id, it.utcOffsetSeconds, it.referenceTimeEpochMs))
} ?: JsonNull

fun QueryTimezoneCheck.toJson(): JsonObject = buildJsonObject {
    put("status", if (collectorTimezone == null) "unavailable" else "reported-offset-match")
    put("collectorTimezone", collectorTimezone.toJson())
}

fun ServerInfo.toLiveJson(timezone: CollectorTimezone?): JsonObject = JsonObject(json.encodeToJsonElement(toDto()).jsonObject + ("timezone" to timezone.toJson()))

fun CollectorStatus.toLiveJson(info: ServerInfo, timezone: CollectorTimezone?): JsonObject = JsonObject(json.encodeToJsonElement(toDto(info)).jsonObject + ("collector" to info.toLiveJson(timezone)))
