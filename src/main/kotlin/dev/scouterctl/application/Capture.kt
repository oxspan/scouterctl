package dev.scouterctl.application

import dev.scouterctl.core.CaptureManifest
import dev.scouterctl.core.CaptureMode
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.Query

data class CaptureOptions(
    val resume: Boolean,
    val maxPages: Int,
    val endpoint: String,
    val includeText: Boolean = false,
    val maxTotalPages: Int? = null,
    val cancelled: () -> Boolean = { false },
    val mode: CaptureMode = CaptureMode.PROFILES,
) {
    fun pageBudget(): Int {
        if (maxTotalPages != null && maxTotalPages !in maxPages..10000) {
            throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Use max-total-pages between max-pages and 10000")
        }
        return maxTotalPages ?: maxPages
    }
}

fun resumeLegacyCapture(source: ObservationSource, query: Query, request: CaptureOptions, store: CaptureRepository): CaptureManifest? {
    query.validate()
    var manifest = store.loadLegacy() ?: return null
    if (manifest.query != query || manifest.source != source.info || manifest.endpoint != request.endpoint) {
        throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Resume source or query differs from manifest")
    }
    store.validate(manifest)
    if (manifest.executionComplete) return manifest
    repeat(request.maxPages) {
        val page = source.page(query, manifest.cursor)
        val rows = page.records.map { it.copy(metrics = null) }
        val saved = store.writePage(manifest.files.size, rows)
        manifest = manifest.copy(
            cursor = page.cursor,
            executionComplete = !page.hasMore,
            files = manifest.files + saved,
        )
        store.save(manifest)
        if (manifest.executionComplete) return manifest
    }
    return manifest
}
