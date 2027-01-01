package dev.scouterctl.application

import dev.scouterctl.core.Cursor
import dev.scouterctl.core.DictionaryText
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.Query
import java.time.LocalDate

fun ObservationSource.streamXLogs(
    query: Query,
    maxPages: Int,
    includeText: Boolean,
    storageDate: LocalDate? = null,
    consume: (XLogEvent) -> Unit,
) {
    consume(XLogEvent.Start(info, query, storageDate))
    var cursor = Cursor()
    repeat(maxPages) {
        val page = page(query, cursor, includeText, storageDate)
        page.records.forEach { row ->
            val text = page.text?.let {
                XLogEvent.Text(
                    DictionaryText(row.serviceHash, it.services[row.serviceHash]),
                    if (row.errorHash == 0) null else DictionaryText(row.errorHash, it.errors[row.errorHash]),
                )
            }
            consume(XLogEvent.Record(row, text))
        }
        cursor = page.cursor
        if (!page.hasMore) {
            consume(XLogEvent.Complete)
            return
        }
    }
    val hint = if (storageDate == null) {
        "use capture for resumable extraction"
    } else {
        "narrow the search window or adjust --page-size and --max-pages"
    }
    throw OperationFailure(ErrorCode.PARTIAL_RESULT, "Page budget reached; $hint")
}
