package dev.scouterctl.application

import dev.scouterctl.core.CaptureManifest
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.Query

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
        val rows = page.records.map { it.copy(metrics = null) }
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
