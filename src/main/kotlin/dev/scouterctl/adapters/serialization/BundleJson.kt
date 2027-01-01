package dev.scouterctl.adapters.serialization

import dev.scouterctl.core.CaptureMode
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.EvidenceManifest
import dev.scouterctl.core.OperationFailure
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

// Required fields distinguish a new bundle from a damaged legacy manifest.
@Serializable
internal data class BundleOptionsDto(
    val includeProfiles: Boolean,
    val includeServiceNames: Boolean,
    val includeText: Boolean,
) {
    fun mode(): CaptureMode = when {
        includeProfiles && !includeServiceNames -> CaptureMode.PROFILES

        !includeProfiles && !includeText ->
            if (includeServiceNames) CaptureMode.SERVICE_NAMES else CaptureMode.TRANSACTIONS

        else -> throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Inconsistent capture options")
    }
}

@Serializable
internal data class CheckpointDto(val cursor: CursorDto, val executionComplete: Boolean, val lastFailure: ErrorCodeDto?)

@Serializable
internal data class BundleDto(
    val source: ServerInfoDto,
    val endpoint: String,
    val query: QueryDto,
    val options: BundleOptionsDto,
    val checkpoint: CheckpointDto,
    val pages: List<EvidencePageDto>,
    val upstreamCoverage: String,
    val sampling: String,
    val timezoneVerification: String,
) {
    fun toModel() = EvidenceManifest(
        source = source.toModel(), endpoint = endpoint, query = query.toModel(), mode = options.mode(),
        textIncluded = options.includeText || options.includeServiceNames, cursor = checkpoint.cursor.toModel(),
        executionComplete = checkpoint.executionComplete, lastFailure = checkpoint.lastFailure?.toModel(),
        pages = pages.map { it.toModel() }, upstreamCoverage = upstreamCoverage, sampling = sampling,
        timezoneVerification = timezoneVerification,
    )
}

internal fun EvidenceManifest.encodeManifest(): String {
    if (legacyProfiles != null) return json.encodeToString(toLegacyDto())
    val profiles = mode == CaptureMode.PROFILES
    return json.encodeToString(
        BundleDto(
            source.toDto(), endpoint, query.toDto(),
            BundleOptionsDto(profiles, mode == CaptureMode.SERVICE_NAMES, profiles && textIncluded),
            CheckpointDto(cursor.toDto(), executionComplete, lastFailure?.toDto()),
            pages.map { it.toDto() }, upstreamCoverage, sampling, timezoneVerification,
        ),
    )
}

internal fun decodeManifest(content: String): EvidenceManifest {
    val root = json.parseToJsonElement(content) as? JsonObject ?: unsupportedCapture()
    if ("schemaVersion" in root) {
        if ("options" in root || "checkpoint" in root) unsupportedCapture()
        requireCaptureSchema(content, "scouterctl.capture/v2", "scouterctl.capture/v3")
        return json.decodeFromJsonElement<EvidenceManifestDto>(root).toModel()
    }
    if ("options" !in root || "checkpoint" !in root) unsupportedCapture()
    return json.decodeFromJsonElement<BundleDto>(root).toModel()
}

internal fun unsupportedCapture(): Nothing =
    throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Unsupported capture schema or capture mode")
