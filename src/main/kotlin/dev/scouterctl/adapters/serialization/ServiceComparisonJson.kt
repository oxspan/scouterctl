package dev.scouterctl.adapters.serialization

import dev.scouterctl.core.ComparedService
import dev.scouterctl.core.ServiceDelta
import dev.scouterctl.core.ServicePresence
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class ServicePresenceDto {
    @SerialName("both")
    BOTH,

    @SerialName("before-only")
    BEFORE_ONLY,

    @SerialName("after-only")
    AFTER_ONLY,
}

@Serializable
data class ServiceDeltaDto(
    val requests: Int,
    val errors: Int,
    val errorRatePercentagePoints: Double,
    val elapsedTotalMs: Long,
    val averageElapsedMs: Double,
    val maxElapsedMs: Long,
)

@Serializable
data class ComparedServiceDto(
    val serviceHash: Int,
    val presence: ServicePresenceDto,
    val identityConflict: Boolean,
    val before: ServiceAggregateDto?,
    val after: ServiceAggregateDto?,
    val delta: ServiceDeltaDto?,
)

fun ServicePresence.toDto(): ServicePresenceDto = ServicePresenceDto.valueOf(name)

fun ServicePresenceDto.toModel(): ServicePresence = ServicePresence.valueOf(name)

fun ServiceDelta.toDto(): ServiceDeltaDto = ServiceDeltaDto(
    requests,
    errors,
    errorRatePercentagePoints,
    elapsedTotalMs,
    averageElapsedMs,
    maxElapsedMs,
)

fun ServiceDeltaDto.toModel(): ServiceDelta = ServiceDelta(
    requests,
    errors,
    errorRatePercentagePoints,
    elapsedTotalMs,
    averageElapsedMs,
    maxElapsedMs,
)

fun ComparedService.toDto(): ComparedServiceDto = ComparedServiceDto(
    serviceHash,
    presence.toDto(),
    identityConflict,
    before?.toDto(),
    after?.toDto(),
    delta?.toDto(),
)

fun ComparedServiceDto.toModel(): ComparedService = ComparedService(
    serviceHash,
    presence.toModel(),
    identityConflict,
    before?.toModel(),
    after?.toModel(),
    delta?.toModel(),
)
