package dev.scouterctl.core

enum class CaptureKind { TRANSACTIONS, PROFILES, SERVICE_NAMES }

enum class CaptureRead { TRANSACTIONS, PROFILES, SEARCH }

class CapturePolicy internal constructor(
    val kind: CaptureKind,
    val hasMetrics: Boolean,
    private val resumable: Boolean,
) {
    fun canResumeAs(requested: CaptureKind): Boolean = resumable && kind == requested

    fun supports(read: CaptureRead): Boolean = when (read) {
        CaptureRead.TRANSACTIONS -> kind == CaptureKind.TRANSACTIONS
        CaptureRead.PROFILES -> kind == CaptureKind.PROFILES
        CaptureRead.SEARCH -> kind == CaptureKind.PROFILES || kind == CaptureKind.SERVICE_NAMES
    }

    fun forStorage(rows: List<XLogRecord>): List<XLogRecord> = if (hasMetrics) rows else rows.map(::forStorage)

    fun forStorage(row: XLogRecord): XLogRecord = if (hasMetrics) row else row.copy(metrics = null)
}
