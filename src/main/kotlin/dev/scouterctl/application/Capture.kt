package dev.scouterctl.application

import dev.scouterctl.core.*

data class CaptureOptions(val resume: Boolean, val maxPages: Int, val endpoint: String,
    val includeText: Boolean = false, val maxTotalPages: Int? = null,
    val cancelled: () -> Boolean = { false }, val serviceNamesOnly: Boolean = false) {
    fun pageBudget(): Int {
        if (maxTotalPages != null && maxTotalPages !in maxPages..10000) {
            throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Use max-total-pages between max-pages and 10000")
        }
        return maxTotalPages ?: maxPages
    }
}

fun capture(source: ObservationSource, query: Query, request: CaptureOptions, store: CaptureRepository): CaptureManifest {
    query.validate()
    var manifest = if (request.resume) {
        val loaded = store.load()
        if (loaded.schemaVersion !in setOf("scouterctl.capture/v1", XLOG_METRICS_SCHEMA) || loaded.query != query ||
            loaded.source != source.info || loaded.endpoint != request.endpoint) {
            throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Resume source or query differs from manifest")
        }
        store.validate(loaded)
        loaded
    } else {
        store.create()
        CaptureManifest(schemaVersion = XLOG_METRICS_SCHEMA, source = source.info, endpoint = request.endpoint, query = query).also(store::save)
    }
    if (manifest.executionComplete) return manifest
    repeat(request.maxPages) {
        val page = source.page(query, manifest.cursor)
        val rows = if (manifest.schemaVersion == XLOG_METRICS_SCHEMA) page.records else page.records.map { it.copy(metrics = null) }
        val saved = store.writePage(manifest.files.size, rows)
        manifest = manifest.copy(cursor = page.cursor, executionComplete = !page.hasMore,
            files = manifest.files + saved)
        store.save(manifest)
        if (manifest.executionComplete) return manifest
    }
    return manifest
}
