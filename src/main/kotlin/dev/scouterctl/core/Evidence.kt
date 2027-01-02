package dev.scouterctl.core

enum class LegacyProfiles { READ_ONLY, RESUMABLE }

enum class CaptureMode { TRANSACTIONS, PROFILES, SERVICE_NAMES }

enum class ProfileAvailability { AVAILABLE, UNAVAILABLE, NOT_REQUESTED }

data class EvidenceRecord(
    val xlog: XLogRecord,
    val profileStatus: ProfileAvailability,
    val profile: ProfileRecord? = null,
    val serviceName: String? = null,
)

data class EvidencePage(val name: String, val sha256: String, val records: Int, val unavailableProfiles: Int)

data class EvidenceManifest(
    val source: ServerInfo,
    val endpoint: String,
    val query: Query,
    val textIncluded: Boolean,
    val mode: CaptureMode = CaptureMode.PROFILES,
    val legacyProfiles: LegacyProfiles? = null,
    val cursor: Cursor = Cursor(),
    val executionComplete: Boolean = false,
    val pages: List<EvidencePage> = emptyList(),
    val lastFailure: ErrorCode? = null,
    val upstreamCoverage: String = "unknown",
    val sampling: String = "unknown",
    val timezoneVerification: String = "operator-declared",
) {
    val complete: Boolean get() = executionComplete && pages.all { it.unavailableProfiles == 0 } && lastFailure == null
}

data class Inspection(
    val source: ServerInfo,
    val query: Query,
    val captureExecutionComplete: Boolean,
    val unavailableProfiles: Int,
    val textStored: Boolean,
    val textIncluded: Boolean,
    val record: EvidenceRecord,
    val upstreamCoverage: String,
    val sampling: String,
)
