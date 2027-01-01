package dev.scouterctl.application

import dev.scouterctl.core.Cursor
import dev.scouterctl.core.DictionaryText
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.Query
import dev.scouterctl.core.ServerInfo
import dev.scouterctl.core.XLogRecord
import java.time.LocalDate

sealed interface XLogEvent {
    data class Start(val source: ServerInfo, val query: Query, val storageDate: LocalDate?) : XLogEvent
    data class Record(val value: XLogRecord, val text: Text?) : XLogEvent
    data class Text(val service: DictionaryText, val error: DictionaryText?)
    data object Complete : XLogEvent
}

fun streamXLogs(
    source: ObservationSource,
    query: Query,
    maxPages: Int,
    includeText: Boolean,
    storageDate: LocalDate? = null,
    consume: (XLogEvent) -> Unit,
) {
    consume(XLogEvent.Start(source.info, query, storageDate))
    var cursor = Cursor()
    repeat(maxPages) {
        val page = source.page(query, cursor, includeText, storageDate)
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
