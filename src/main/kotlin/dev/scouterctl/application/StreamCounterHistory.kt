package dev.scouterctl.application

import dev.scouterctl.core.CounterHistoryQuery

fun streamCounterHistory(
    source: ObservationSource,
    query: CounterHistoryQuery,
    consume: (CounterHistoryEvent) -> Unit,
) {
    query.validate()
    val history = source.counterHistory(query)
    consume(CounterHistoryEvent.Start(source.info, query, history.target, history.counter))
    history.points.forEach { consume(CounterHistoryEvent.Record(it)) }
    consume(CounterHistoryEvent.Complete(history.points.size))
}
