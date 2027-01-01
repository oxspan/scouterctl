package dev.scouterctl.application

import dev.scouterctl.core.CaptureMode
import dev.scouterctl.core.DictionaryText
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.EvidenceFilter
import dev.scouterctl.core.EvidenceManifest
import dev.scouterctl.core.EvidenceSearch
import dev.scouterctl.core.EvidenceSummary
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.ProfileAvailability
import dev.scouterctl.core.SearchRecord
import dev.scouterctl.core.XLogRecord
import java.util.PriorityQueue

internal const val MAX_RESULT_LIMIT = 1000

fun searchCapture(store: EvidenceRepository, filter: EvidenceFilter, includeText: Boolean): EvidenceSearch {
    filter.validate(includeText)
    val manifest = store.loadForSearch()
    if (includeText &&
        !manifest.textIncluded
    ) {
        throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Text was not stored in this capture")
    }
    val names = if (manifest.mode == CaptureMode.SERVICE_NAMES) resolveServiceNames(store, manifest) else null
    val order = compareByDescending<SearchRecord> { it.xlog.elapsed }
        .thenBy { it.xlog.endTime }.thenBy { it.xlog.txid.toLong() }
    val selected = PriorityQueue(filter.limit, order.reversed())
    var captured = 0
    var errors = 0
    var unavailable = 0
    var unknownNames = 0
    var matched = 0
    var matchedErrors = 0
    var elapsedTotal = 0L
    var maxElapsed: Int? = null
    store.forEachRecord(manifest) { record ->
        val row = record.xlog
        val service = if (names == null) {
            record.profile?.transaction?.service
        } else {
            DictionaryText(row.serviceHash, names[row.serviceHash])
        }
        captured++
        if (row.errorHash != 0) errors++
        if (record.profileStatus == ProfileAvailability.UNAVAILABLE) unavailable++
        if (service?.text == null) unknownNames++
        if (filter.matches(row, service)) {
            matched++
            if (row.errorHash != 0) matchedErrors++
            elapsedTotal += row.elapsed.toLong()
            maxElapsed = maxOf(maxElapsed ?: row.elapsed, row.elapsed)
            val candidate = SearchRecord(row, record.profileStatus, if (includeText) service else null)
            if (selected.size < filter.limit) {
                selected.add(candidate)
            } else if (order.compare(candidate, selected.peek()) < 0) {
                selected.poll()
                selected.add(candidate)
            }
        }
    }
    return EvidenceSearch(
        manifest.source, manifest.query, filter, manifest.executionComplete, manifest.lastFailure,
        manifest.textIncluded, includeText, manifest.upstreamCoverage, manifest.sampling,
        EvidenceSummary(captured, errors, unavailable, unknownNames, matched, matchedErrors, elapsedTotal, maxElapsed),
        selected.sortedWith(order), matched > selected.size,
    )
}

// A later page can invalidate a name used by an earlier match. Resolve before filtering or ranking.
private fun resolveServiceNames(store: EvidenceRepository, manifest: EvidenceManifest): Map<Int, String?> {
    val names = mutableMapOf<Int, String?>()
    for (index in manifest.pages.indices) {
        val seen = mutableSetOf<Int>()
        for (record in store.readPage(manifest, index)) {
            val hash = record.xlog.serviceHash
            if (!seen.add(hash) && record.serviceName == null) continue
            val name = record.serviceName?.takeUnless { it.isBlank() }
            if (hash !in names) {
                names[hash] = name
            } else if (names[hash] != name) {
                names[hash] = null
            }
        }
    }
    return names
}

private fun EvidenceFilter.validate(includeText: Boolean) {
    if (limit !in 1..MAX_RESULT_LIMIT || minElapsedMs < 0 || serviceName?.isBlank() == true) {
        throw OperationFailure(
            ErrorCode.INVALID_ARGUMENT,
            "Use limit 1..1000, nonnegative min-elapsed-ms and a nonblank service name",
        )
    }
    if (serviceName != null && !includeText) {
        throw OperationFailure(
            ErrorCode.INVALID_ARGUMENT,
            "--service-name requires --include-text; use --service-hash without text",
        )
    }
}

private fun EvidenceFilter.matches(row: XLogRecord, service: DictionaryText?): Boolean = row.elapsed >= minElapsedMs &&
    (!errorsOnly || row.errorHash != 0) &&
    (serviceHash == null || row.serviceHash == serviceHash) &&
    (serviceName == null || service?.text == serviceName)
