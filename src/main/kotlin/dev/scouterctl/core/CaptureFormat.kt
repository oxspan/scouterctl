package dev.scouterctl.core

// Format numbers identify layouts. They do not imply a compatibility ordering.
internal enum class CaptureFormat(
    val id: String,
    kind: CaptureKind,
    hasMetrics: Boolean,
    resumable: Boolean,
) {
    V1("scouterctl.capture/v1", CaptureKind.TRANSACTIONS, hasMetrics = false, resumable = true),
    V2("scouterctl.capture/v2", CaptureKind.PROFILES, hasMetrics = false, resumable = false),
    V3("scouterctl.capture/v3", CaptureKind.PROFILES, hasMetrics = false, resumable = true),
    V4("scouterctl.capture/v4", CaptureKind.TRANSACTIONS, hasMetrics = true, resumable = true),
    V5("scouterctl.capture/v5", CaptureKind.PROFILES, hasMetrics = true, resumable = true),
    V6("scouterctl.capture/v6", CaptureKind.SERVICE_NAMES, hasMetrics = true, resumable = true);

    val policy = CapturePolicy(kind, hasMetrics, resumable)

    companion object {
        fun forNewCapture(kind: CaptureKind): CaptureFormat = when (kind) {
            CaptureKind.TRANSACTIONS -> V4
            CaptureKind.PROFILES -> V5
            CaptureKind.SERVICE_NAMES -> V6
        }

        fun resumableVersions(kind: CaptureKind): String = entries.filter { it.policy.canResumeAs(kind) }
            .joinToString(" or ") { it.id.substringAfterLast('/') }

        fun fromId(id: String): CaptureFormat = entries.firstOrNull { it.id == id }
            ?: throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Unsupported capture schema")
    }
}
