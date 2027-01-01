package dev.scouterctl.adapters.serialization

import dev.scouterctl.core.CaptureMode
import dev.scouterctl.core.EvidenceManifest
import dev.scouterctl.core.EvidencePage
import dev.scouterctl.core.EvidenceRecord
import dev.scouterctl.core.Inspection
import dev.scouterctl.core.LegacyProfiles
import dev.scouterctl.core.ProfileAvailability
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class ProfileAvailabilityDto {
    @SerialName("available")
    AVAILABLE,

    @SerialName("unavailable")
    UNAVAILABLE,

    @SerialName("not-requested")
    NOT_REQUESTED,
}

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
data class EvidenceRecordDto(
    val xlog: XLogRecordDto,
    val profileStatus: ProfileAvailabilityDto,
    val profile: ProfileRecordDto? = null,
    @kotlinx.serialization.EncodeDefault(
        kotlinx.serialization.EncodeDefault.Mode.NEVER,
    ) val serviceName: String? = null,
)

@Serializable
data class EvidencePageDto(val name: String, val sha256: String, val records: Int, val unavailableProfiles: Int)

@Serializable
data class EvidenceManifestDto(
    val schemaVersion: String = "scouterctl.capture/v3",
    val source: ServerInfoDto,
    val endpoint: String,
    val query: QueryDto,
    val textIncluded: Boolean,
    val cursor: CursorDto = CursorDto(),
    val executionComplete: Boolean = false,
    val pages: List<EvidencePageDto> = emptyList(),
    val lastFailure: ErrorCodeDto? = null,
    val upstreamCoverage: String = "unknown",
    val sampling: String = "unknown",
    val timezoneVerification: String = "operator-declared",
)

@Serializable
data class InspectionDto(
    val source: ServerInfoDto,
    val query: QueryDto,
    val captureExecutionComplete: Boolean,
    val unavailableProfiles: Int,
    val textStored: Boolean,
    val textIncluded: Boolean,
    val record: EvidenceRecordDto,
    val upstreamCoverage: String,
    val sampling: String,
)

fun ProfileAvailability.toDto(): ProfileAvailabilityDto = ProfileAvailabilityDto.valueOf(name)

fun ProfileAvailabilityDto.toModel(): ProfileAvailability = ProfileAvailability.valueOf(name)

fun EvidenceRecord.toDto(): EvidenceRecordDto =
    EvidenceRecordDto(xlog.toDto(), profileStatus.toDto(), profile?.toDto(), serviceName)

fun EvidenceRecordDto.toModel(): EvidenceRecord =
    EvidenceRecord(xlog.toModel(), profileStatus.toModel(), profile?.toModel(), serviceName)

fun EvidencePage.toDto(): EvidencePageDto = EvidencePageDto(name, sha256, records, unavailableProfiles)

fun EvidencePageDto.toModel(): EvidencePage = EvidencePage(name, sha256, records, unavailableProfiles)

internal fun EvidenceManifest.toLegacyDto(): EvidenceManifestDto = EvidenceManifestDto(
    when (legacyProfiles) {
        LegacyProfiles.READ_ONLY -> "scouterctl.capture/v2"
        LegacyProfiles.RESUMABLE -> "scouterctl.capture/v3"
        null -> error("Current bundles must use the common manifest")
    },
    source.toDto(),
    endpoint,
    query.toDto(),
    textIncluded,
    cursor.toDto(),
    executionComplete,
    pages.map { it.toDto() },
    lastFailure?.toDto(),
    upstreamCoverage,
    sampling,
    timezoneVerification,
)

fun EvidenceManifestDto.toModel(): EvidenceManifest = EvidenceManifest(
    source.toModel(),
    endpoint,
    query.toModel(),
    textIncluded,
    CaptureMode.PROFILES,
    when (schemaVersion) {
        "scouterctl.capture/v2" -> LegacyProfiles.READ_ONLY
        "scouterctl.capture/v3" -> LegacyProfiles.RESUMABLE
        else -> unsupportedCapture()
    },
    cursor.toModel(),
    executionComplete,
    pages.map { it.toModel() },
    lastFailure?.toModel(),
    upstreamCoverage,
    sampling,
    timezoneVerification,
)

fun Inspection.toDto(): InspectionDto = InspectionDto(
    source.toDto(),
    query.toDto(),
    captureExecutionComplete,
    unavailableProfiles,
    textStored,
    textIncluded,
    record.toDto(),
    upstreamCoverage,
    sampling,
)

fun InspectionDto.toModel(): Inspection = Inspection(
    source.toModel(),
    query.toModel(),
    captureExecutionComplete,
    unavailableProfiles,
    textStored,
    textIncluded,
    record.toModel(),
    upstreamCoverage,
    sampling,
)
