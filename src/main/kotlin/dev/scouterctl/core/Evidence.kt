package dev.scouterctl.core

enum class ProfileAvailability { AVAILABLE, UNAVAILABLE, NOT_REQUESTED }

data class EvidenceRecord(val xlog: XLogRecord, val profileStatus: ProfileAvailability, val profile: ProfileRecord? = null,
    val serviceName: String? = null)

data class EvidencePage(val name: String, val sha256: String, val records: Int, val unavailableProfiles: Int)

data class EvidenceManifest(
    val schemaVersion: String = CaptureFormat.V3.id,
    val source: ServerInfo, val endpoint: String, val query: Query, val textIncluded: Boolean,
    val cursor: Cursor = Cursor(), val executionComplete: Boolean = false,
    val pages: List<EvidencePage> = emptyList(), val lastFailure: ErrorCode? = null,
    val upstreamCoverage: String = "unknown", val sampling: String = "unknown",
    val timezoneVerification: String = "operator-declared",
) {
    val policy = CaptureFormat.fromId(schemaVersion).policy
    val complete: Boolean get() = executionComplete && pages.all { it.unavailableProfiles == 0 } && lastFailure == null

    fun requireResumeAs(kind: CaptureKind) {
        if (policy.canResumeAs(kind)) return
        val message = if (kind == CaptureKind.SERVICE_NAMES) "Resume requires a service-name capture"
        else {
            val versions = CaptureFormat.resumableVersions(CaptureKind.PROFILES)
            "Resume requires a $versions profile capture; preserve this capture and start a new directory"
        }
        throw OperationFailure(ErrorCode.INVALID_ARGUMENT, message)
    }

    companion object {
        fun create(kind: CaptureKind, source: ServerInfo, endpoint: String, query: Query, textIncluded: Boolean): EvidenceManifest {
            require(kind == CaptureKind.PROFILES || kind == CaptureKind.SERVICE_NAMES)
            return EvidenceManifest(CaptureFormat.forNewCapture(kind).id, source, endpoint, query, textIncluded)
        }
    }
}

data class Inspection(
    val source: ServerInfo, val query: Query, val captureExecutionComplete: Boolean,
    val unavailableProfiles: Int, val textStored: Boolean, val textIncluded: Boolean,
    val record: EvidenceRecord, val upstreamCoverage: String, val sampling: String,
)
