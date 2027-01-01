package dev.scouterctl.application

import dev.scouterctl.core.*

fun captureEvidence(source: ObservationSource, query: Query, request: CaptureOptions, store: EvidenceRepository): EvidenceManifest {
    query.validate()
    if (!request.serviceNamesOnly && query.pageSize > 100) throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Profile capture page-size must be 1..100")
    request.pageBudget()
    return store.withWriter(request.resume) { captureSession(source, query, request, store) }
}

private fun captureSession(source: ObservationSource, query: Query, request: CaptureOptions, store: EvidenceRepository): EvidenceManifest {
    val reader = EvidenceReader(source, query.date, request.includeText)
    val ids = mutableSetOf<String>()
    val storeText = request.includeText || request.serviceNamesOnly
    val kind = if (request.serviceNamesOnly) CaptureKind.SERVICE_NAMES else CaptureKind.PROFILES
    var manifest = if (request.resume) {
        val existing = if (request.serviceNamesOnly) store.loadForSearch() else store.load()
        existing.requireResumeAs(kind)
        if (existing.source != source.info || existing.query != query || existing.endpoint != request.endpoint || existing.textIncluded != storeText) {
            throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Resume source, query or text policy differs from manifest")
        }
        store.forEachRecord(existing) { record -> ids.add(record.xlog.txid) }
        existing
    } else {
        EvidenceManifest.create(kind, source.info, request.endpoint, query, storeText)
            .also(store::save)
    }
    try {
        for (index in manifest.pages.indices) {
            checkCancellation(request)
            if (manifest.pages[index].unavailableProfiles == 0) continue
            val records = store.readPage(manifest, index).map { record ->
                if (record.profileStatus == ProfileAvailability.UNAVAILABLE) {
                    checkCancellation(request)
                    reader.fetch(record.xlog)
                }
                else record
            }
            val updated = store.writePage(index, records)
            manifest = manifest.copy(pages = manifest.pages.mapIndexed { i, page -> if (i == index) updated else page }, lastFailure = null)
            store.save(manifest)
        }
        if (manifest.executionComplete) {
            manifest = manifest.copy(lastFailure = null)
            store.save(manifest)
            return manifest
        }
        repeat(request.pageBudget()) {
            checkCancellation(request)
            if (manifest.pages.size >= 10000) throw OperationFailure(ErrorCode.PARTIAL_RESULT, "Evidence capture limit of 10000 pages reached")
            val page = source.page(query, manifest.cursor)
            // Store one dictionary entry per hash on its first row in each checksummed page.
            val names = if (request.serviceNamesOnly) {
                source.serviceNames(query.date, page.records.map { it.serviceHash }).toMutableMap()
            } else null
            val records = page.records.map { incoming ->
                checkCancellation(request)
                val row = manifest.policy.forStorage(incoming)
                if (!ids.add(row.txid)) throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Duplicate transaction in capture")
                if (names != null) EvidenceRecord(row, ProfileAvailability.NOT_REQUESTED, serviceName = names.remove(row.serviceHash))
                else reader.fetch(row)
            }
            checkCancellation(request)
            val saved = store.writePage(manifest.pages.size, records)
            manifest = manifest.copy(pages = manifest.pages + saved, cursor = page.cursor,
                executionComplete = !page.hasMore, lastFailure = null)
            store.save(manifest)
            if (!page.hasMore) return manifest
        }
        return manifest
    } catch (error: OperationFailure) {
        if (error !is UnexpectedFailure) store.save(manifest.copy(lastFailure = error.code))
        throw error

    }
}

private fun checkCancellation(request: CaptureOptions) {
    if (request.cancelled()) throw OperationFailure(ErrorCode.PARTIAL_RESULT, "Capture cancelled; resume from the last committed checkpoint with --resume")
}

private class EvidenceReader(private val source: ObservationSource, private val date: String, private val includeText: Boolean) {
    fun fetch(xlog: XLogRecord): EvidenceRecord {
        return try {
            EvidenceRecord(xlog, ProfileAvailability.AVAILABLE, source.profile(date, xlog.txid.toLong(), includeText))
        } catch (error: OperationFailure) {
            if (error.code != ErrorCode.NOT_FOUND) throw error
            EvidenceRecord(xlog, ProfileAvailability.UNAVAILABLE)
        }
    }
}
