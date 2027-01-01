package dev.scouterctl.application

import dev.scouterctl.core.CaptureMode
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.EvidenceManifest
import dev.scouterctl.core.EvidenceRecord
import dev.scouterctl.core.LegacyProfiles
import dev.scouterctl.core.MAX_CAPTURE_PAGES
import dev.scouterctl.core.MAX_PROFILE_PAGE_SIZE
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.ProfileAvailability
import dev.scouterctl.core.Query
import dev.scouterctl.core.UnexpectedFailure
import dev.scouterctl.core.XLogRecord

fun captureEvidence(
    source: ObservationSource,
    query: Query,
    request: CaptureOptions,
    store: EvidenceRepository,
): EvidenceManifest {
    query.validate()
    if (request.mode == CaptureMode.PROFILES &&
        query.pageSize > MAX_PROFILE_PAGE_SIZE
    ) {
        throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Profile capture page-size must be 1..100")
    }
    request.pageBudget()
    return store.withWriter(request.resume) { captureSession(source, query, request, store) }
}

private fun captureSession(
    source: ObservationSource,
    query: Query,
    request: CaptureOptions,
    store: EvidenceRepository,
): EvidenceManifest {
    val reader = EvidenceReader(source, query.date, request.includeText)
    val ids = mutableSetOf<String>()
    var manifest = openCapture(source, query, request, store)
    if (request.resume) store.forEachRecord(manifest) { ids.add(it.xlog.txid) }
    try {
        for (index in manifest.pages.indices) {
            checkCancellation(request)
            if (manifest.pages[index].unavailableProfiles == 0) continue
            manifest = retryUnavailableProfiles(store, manifest, index, reader, request)
            store.save(manifest)
        }
        if (manifest.executionComplete) {
            manifest = manifest.copy(lastFailure = null)
            store.save(manifest)
        } else {
            var remaining = request.pageBudget()
            while (remaining-- > 0 && !manifest.executionComplete) {
                checkCancellation(request)
                requirePageCapacity(manifest)
                val page = source.page(query, manifest.cursor)
                val records = reader.readPage(page.records, manifest, request, ids)
                checkCancellation(request)
                val saved = store.writePage(manifest.pages.size, records)
                manifest = manifest.copy(
                    pages = manifest.pages + saved,
                    cursor = page.cursor,
                    executionComplete = !page.hasMore,
                    lastFailure = null,
                )
                store.save(manifest)
            }
        }
        return manifest
    } catch (error: UnexpectedFailure) {
        throw error
    } catch (error: OperationFailure) {
        if (request.mode != CaptureMode.TRANSACTIONS) {
            store.save(manifest.copy(lastFailure = error.code))
        }
        throw error
    }
}

private fun openCapture(
    source: ObservationSource,
    query: Query,
    request: CaptureOptions,
    store: EvidenceRepository,
): EvidenceManifest {
    val storeText = request.includeText || request.mode == CaptureMode.SERVICE_NAMES
    return if (request.resume) {
        val existing = when (request.mode) {
            CaptureMode.TRANSACTIONS -> store.loadTransactions()
            CaptureMode.PROFILES -> store.load()
            CaptureMode.SERVICE_NAMES -> store.loadForSearch()
        }
        if (existing.mode !=
            request.mode
        ) {
            throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Resume requires the original capture options")
        }
        if (existing.legacyProfiles == LegacyProfiles.READ_ONLY) {
            throw OperationFailure(
                ErrorCode.INVALID_ARGUMENT,
                "This profile capture is read-only; preserve this capture and start a new directory",
            )
        }
        validateResume(existing, source, query, request, storeText)
        existing
    } else {
        EvidenceManifest(
            mode = request.mode,
            source = source.info,
            endpoint = request.endpoint,
            query = query,
            textIncluded = storeText,
        )
            .also(store::save)
    }
}

private fun validateResume(
    existing: EvidenceManifest,
    source: ObservationSource,
    query: Query,
    request: CaptureOptions,
    storeText: Boolean,
) {
    val sourceChanged = existing.source != source.info || existing.endpoint != request.endpoint
    if (sourceChanged || existing.query != query || existing.textIncluded != storeText) {
        val reason = if (request.mode == CaptureMode.TRANSACTIONS) {
            "Resume source or query differs from manifest"
        } else {
            "Resume source, query or text policy differs from manifest"
        }
        throw OperationFailure(ErrorCode.INVALID_ARGUMENT, reason)
    }
}

private fun retryUnavailableProfiles(
    store: EvidenceRepository,
    manifest: EvidenceManifest,
    index: Int,
    reader: EvidenceReader,
    request: CaptureOptions,
): EvidenceManifest {
    val records = store.readPage(manifest, index).map { record ->
        if (record.profileStatus == ProfileAvailability.UNAVAILABLE) {
            checkCancellation(request)
            reader.fetch(record.xlog)
        } else {
            record
        }
    }
    val updated = store.writePage(index, records)
    val pages = manifest.pages.toMutableList()
    pages[index] = updated
    return manifest.copy(pages = pages, lastFailure = null)
}

private fun checkCancellation(request: CaptureOptions) {
    if (request.cancelled()) {
        throw OperationFailure(
            ErrorCode.PARTIAL_RESULT,
            "Capture cancelled; resume from the last committed checkpoint with --resume",
        )
    }
}

private class EvidenceReader(
    private val source: ObservationSource,
    private val date: String,
    private val includeText: Boolean,
) {
    fun readPage(
        rows: List<XLogRecord>,
        manifest: EvidenceManifest,
        request: CaptureOptions,
        ids: MutableSet<String>,
    ): List<EvidenceRecord> {
        // Store one dictionary entry per hash on its first row in each checksummed page.
        val names = if (request.mode == CaptureMode.SERVICE_NAMES) {
            source.serviceNames(date, rows.map { it.serviceHash }).toMutableMap()
        } else {
            null
        }
        return rows.map { row ->
            checkCancellation(request)
            if (!ids.add(row.txid)) throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Duplicate transaction in capture")
            if (request.mode != CaptureMode.PROFILES) {
                EvidenceRecord(row, ProfileAvailability.NOT_REQUESTED, serviceName = names?.remove(row.serviceHash))
            } else {
                fetch(if (manifest.legacyProfiles == null) row else row.copy(metrics = null))
            }
        }
    }

    fun fetch(xlog: XLogRecord): EvidenceRecord = try {
        EvidenceRecord(xlog, ProfileAvailability.AVAILABLE, source.profile(date, xlog.txid.toLong(), includeText))
    } catch (error: OperationFailure) {
        if (error.code != ErrorCode.NOT_FOUND) throw error
        EvidenceRecord(xlog, ProfileAvailability.UNAVAILABLE)
    }
}

private fun requirePageCapacity(manifest: EvidenceManifest) {
    if (manifest.pages.size >= MAX_CAPTURE_PAGES) {
        throw OperationFailure(ErrorCode.PARTIAL_RESULT, "Evidence capture limit of 10000 pages reached")
    }
}
