package dev.scouterctl.adapters.serialization

import kotlinx.serialization.Serializable

@Serializable
data class CollectorTimezoneDto(
    val id: String,
    val utcOffsetSeconds: Int,
    val referenceTimeEpochMs: Long,
    val idSource: String = "jvm-property",
    val offsetSource: String = "client-zone-rules",
)
