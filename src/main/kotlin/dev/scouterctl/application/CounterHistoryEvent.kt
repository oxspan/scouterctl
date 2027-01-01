package dev.scouterctl.application

import dev.scouterctl.core.CounterDefinition
import dev.scouterctl.core.CounterHistoryQuery
import dev.scouterctl.core.CounterPoint
import dev.scouterctl.core.CounterTarget
import dev.scouterctl.core.ServerInfo

sealed interface CounterHistoryEvent {
    data class Start(
        val source: ServerInfo,
        val query: CounterHistoryQuery,
        val target: CounterTarget,
        val counter: CounterDefinition,
    ) : CounterHistoryEvent
    data class Record(val point: CounterPoint) : CounterHistoryEvent
    data class Complete(val records: Int) : CounterHistoryEvent
}
