package dev.scouterctl.application

import dev.scouterctl.core.CaptureManifest
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.EvidenceManifest
import dev.scouterctl.core.LegacyProfiles
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.Query
import dev.scouterctl.core.XLogRecord

fun resumeLegacyCapture(
    source: ObservationSource,
    query: Query,
    request: CaptureOptions,
    store: CaptureRepository,
): CaptureManifest? {
    query.validate()
    var manifest = store.loadLegacy() ?: return null
    if (manifest.query != query || manifest.source != source.info || manifest.endpoint != request.endpoint) {
        throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Resume source or query differs from manifest")
    }
    store.validate(manifest)
    var remaining = request.maxPages
    while (remaining-- > 0 && !manifest.executionComplete) {
        val page = source.page(query, manifest.cursor)
        val rows = page.records.map { it.legacyRow() }
        val saved = store.writePage(manifest.files.size, rows)
        manifest = manifest.copy(
            cursor = page.cursor,
            executionComplete = !page.hasMore,
            files = manifest.files + saved,
        )
        store.save(manifest)
    }
    return manifest
}

internal fun EvidenceManifest.requireResumableProfiles() {
    if (legacyProfiles == LegacyProfiles.READ_ONLY) {
        throw OperationFailure(
            ErrorCode.INVALID_ARGUMENT,
            "This profile capture is read-only; preserve this capture and start a new directory",
        )
    }
}

internal fun EvidenceManifest.profileRow(row: XLogRecord): XLogRecord =
    if (legacyProfiles == null) row else row.legacyRow()

// Released transaction and profile readers reject the new metrics fields.
private fun XLogRecord.legacyRow(): XLogRecord = copy(metrics = null)
