package dev.scouterctl.adapters.serialization

import dev.scouterctl.core.CaptureComparison
import dev.scouterctl.core.ComparisonCapture
import dev.scouterctl.core.ComparisonWarning
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class ComparisonWarningDto {
    @SerialName("traffic-coverage-unverified")
    TRAFFIC_COVERAGE_UNVERIFIED,

    @SerialName("different-server")
    DIFFERENT_SERVER,

    @SerialName("different-collector-version")
    DIFFERENT_COLLECTOR_VERSION,

    @SerialName("different-object")
    DIFFERENT_OBJECT,

    @SerialName("different-timezone")
    DIFFERENT_TIMEZONE,

    @SerialName("different-duration")
    DIFFERENT_DURATION,

    @SerialName("overlapping-windows")
    OVERLAPPING_WINDOWS,

    @SerialName("incomplete-capture")
    INCOMPLETE_CAPTURE,

    @SerialName("unavailable-profiles")
    UNAVAILABLE_PROFILES,

    @SerialName("unresolved-service-names")
    UNRESOLVED_SERVICE_NAMES,

    @SerialName("service-identity-conflict")
    SERVICE_IDENTITY_CONFLICT,
}

@Serializable
data class ComparisonCaptureDto(
    val source: ServerInfoDto,
    val query: QueryDto,
    val durationMs: Long,
    val captureExecutionComplete: Boolean,
    val lastFailure: ErrorCodeDto?,
    val textStored: Boolean,
    val upstreamCoverage: String,
    val sampling: String,
    val capturedRecords: Int,
    val capturedErrors: Int,
    val unavailableProfiles: Int,
    val unknownServiceNames: Int,
    val totalServices: Int,
)

@Serializable
data class CaptureComparisonDto(
    val before: ComparisonCaptureDto,
    val after: ComparisonCaptureDto,
    val warnings: List<ComparisonWarningDto>,
    val textIncluded: Boolean,
    val totalServices: Int,
    val limit: Int,
    val truncated: Boolean,
    val services: List<ComparedServiceDto>,
    val basis: String = "captured-xlogs",
    val matching: String = "service-hash",
    val order: String = "service-hash-asc",
    val deltaDirection: String = "after-minus-before",
)

fun ComparisonWarning.toDto(): ComparisonWarningDto = ComparisonWarningDto.valueOf(name)

fun ComparisonWarningDto.toModel(): ComparisonWarning = ComparisonWarning.valueOf(name)

fun ComparisonCapture.toDto(): ComparisonCaptureDto = ComparisonCaptureDto(
    source.toDto(),
    query.toDto(),
    durationMs,
    captureExecutionComplete,
    lastFailure?.toDto(),
    textStored,
    upstreamCoverage,
    sampling,
    capturedRecords,
    capturedErrors,
    unavailableProfiles,
    unknownServiceNames,
    totalServices,
)

fun ComparisonCaptureDto.toModel(): ComparisonCapture = ComparisonCapture(
    source.toModel(),
    query.toModel(),
    durationMs,
    captureExecutionComplete,
    lastFailure?.toModel(),
    textStored,
    upstreamCoverage,
    sampling,
    capturedRecords,
    capturedErrors,
    unavailableProfiles,
    unknownServiceNames,
    totalServices,
)

fun CaptureComparison.toDto(): CaptureComparisonDto = CaptureComparisonDto(
    before.toDto(),
    after.toDto(),
    warnings.map { it.toDto() },
    textIncluded,
    totalServices,
    limit,
    truncated,
    services.map { it.toDto() },
    basis,
    matching,
    order,
    deltaDirection,
)

fun CaptureComparisonDto.toModel(): CaptureComparison = CaptureComparison(
    before.toModel(),
    after.toModel(),
    warnings.map { it.toModel() },
    textIncluded,
    totalServices,
    limit,
    truncated,
    services.map { it.toModel() },
    basis,
    matching,
    order,
    deltaDirection,
)
