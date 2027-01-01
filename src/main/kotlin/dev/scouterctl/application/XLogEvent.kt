package dev.scouterctl.application

import dev.scouterctl.core.DictionaryText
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
