package dev.scouterctl.adapters.serialization

import dev.scouterctl.core.CaptureManifest
import dev.scouterctl.core.CaptureMode
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.EvidenceManifest
import dev.scouterctl.core.LegacyProfiles
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.PageFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

private const val TRANSACTIONS = "scouterctl.capture/v1"
private const val READ_ONLY_PROFILES = "scouterctl.capture/v2"
private const val RESUMABLE_PROFILES = "scouterctl.capture/v3"

// A missing identifier lets the caller try the current bundle reader.
internal fun decodeLegacyTransactions(content: String): CaptureManifest? {
    val root = json.parseToJsonElement(content) as? JsonObject ?: unsupportedCapture()
    val schema = root["schemaVersion"] ?: return null
    if (schema != JsonPrimitive(TRANSACTIONS)) {
        throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Unsupported capture schema; expected $TRANSACTIONS")
    }
    rejectMixedHeader(root)
    return json.decodeFromJsonElement<CaptureManifestDto>(root).toModel()
}

internal fun decodeLegacyProfiles(root: JsonObject): EvidenceManifest {
    rejectMixedHeader(root)
    val schema = root["schemaVersion"]
    if (schema != JsonPrimitive(READ_ONLY_PROFILES) && schema != JsonPrimitive(RESUMABLE_PROFILES)) {
        throw OperationFailure(
            ErrorCode.INVALID_ARGUMENT,
            "Unsupported capture schema; expected $READ_ONLY_PROFILES or $RESUMABLE_PROFILES",
        )
    }
    return json.decodeFromJsonElement<EvidenceManifestDto>(root).toModel()
}

private fun rejectMixedHeader(root: JsonObject) {
    if ("options" in root || "checkpoint" in root) unsupportedCapture()
}

@Serializable
data class PageFileDto(val name: String, val sha256: String, val records: Int)

@Serializable
data class CaptureManifestDto(
    val schemaVersion: String,
    val source: ServerInfoDto,
    val endpoint: String,
    val query: QueryDto,
    val cursor: CursorDto = CursorDto(),
    val executionComplete: Boolean = false,
    val upstreamCoverage: String = "unknown",
    val sampling: String = "unknown",
    val timezoneVerification: String = "operator-declared",
    val files: List<PageFileDto> = emptyList(),
)

fun PageFile.toDto(): PageFileDto = PageFileDto(name, sha256, records)

fun PageFileDto.toModel(): PageFile = PageFile(name, sha256, records)

fun CaptureManifest.toDto(): CaptureManifestDto = CaptureManifestDto(
    TRANSACTIONS,
    source.toDto(),
    endpoint,
    query.toDto(),
    cursor.toDto(),
    executionComplete,
    upstreamCoverage,
    sampling,
    timezoneVerification,
    files.map { it.toDto() },
)

fun CaptureManifestDto.toModel(): CaptureManifest = CaptureManifest(
    source.toModel(),
    endpoint,
    query.toModel(),
    cursor.toModel(),
    executionComplete,
    upstreamCoverage,
    sampling,
    timezoneVerification,
    files.map { it.toModel() },
)

@Serializable
data class EvidenceManifestDto(
    val schemaVersion: String,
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

internal fun EvidenceManifest.toLegacyDto(): EvidenceManifestDto = EvidenceManifestDto(
    when (legacyProfiles) {
        LegacyProfiles.READ_ONLY -> READ_ONLY_PROFILES
        LegacyProfiles.RESUMABLE -> RESUMABLE_PROFILES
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
        READ_ONLY_PROFILES -> LegacyProfiles.READ_ONLY
        RESUMABLE_PROFILES -> LegacyProfiles.RESUMABLE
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
