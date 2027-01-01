package dev.scouterctl.cli

import dev.scouterctl.core.CounterExportQuery
import dev.scouterctl.core.CounterHistoryQuery
import dev.scouterctl.core.MAX_COUNTER_CHUNKS
import dev.scouterctl.core.MAX_COUNTER_NAME_LENGTH
import java.time.Instant

private const val DEFAULT_MAX_CHUNKS = 24
private const val DEFAULT_CHUNK_MINUTES = 60

internal fun Cli.counterRequest(command: String): OnlineRequest? {
    if (command == "counter export") return counterExportRequest()
    if (chunkMinutes != null || maxChunks != null) invalid("--chunk-minutes and --max-chunks require counter export")
    return when (command) {
        "counter history" -> counterHistoryRequest()

        "counter list", "counter get" -> realtimeCounterRequest(command)

        else -> {
            if (counterName != null) invalid("--counter requires counter get, counter history or counter export")
            null
        }
    }
}

private fun Cli.realtimeCounterRequest(command: String): OnlineRequest.Counters {
    allowedOptions()
    val counter = if (command == "counter get") required(counterName, "--counter") else null
    counter?.let {
        if (it.isBlank() || it.length > MAX_COUNTER_NAME_LENGTH || it.any(Char::isISOControl)) {
            invalid("Invalid counter name")
        }
    }
    return OnlineRequest.Counters(required(objHash, "--object-hash"), counter)
}

private fun Cli.counterExportRequest(): OnlineRequest.CounterExport {
    allowedOptions()
    val budget = maxChunks ?: DEFAULT_MAX_CHUNKS
    if (budget !in 1..MAX_COUNTER_CHUNKS) invalid("Use max-chunks 1..$MAX_COUNTER_CHUNKS")
    val query = CounterExportQuery(
        Instant.parse(required(from, "--from")).toEpochMilli(),
        Instant.parse(required(to, "--to")).toEpochMilli(),
        required(timezone, "--timezone"),
        required(objHash, "--object-hash"),
        required(counterName, "--counter"),
        chunkMinutes ?: DEFAULT_CHUNK_MINUTES,
    )
    query.windows()
    return OnlineRequest.CounterExport(query, required(directory, "--directory"), resume, budget)
}

private fun Cli.counterHistoryRequest(): OnlineRequest.CounterHistory {
    allowedOptions()
    return OnlineRequest.CounterHistory(
        CounterHistoryQuery(
            required(date, "--date"),
            Instant.parse(required(from, "--from")).toEpochMilli(),
            Instant.parse(required(to, "--to")).toEpochMilli(),
            required(timezone, "--timezone"),
            required(objHash, "--object-hash"),
            required(counterName, "--counter"),
        ).also { it.validate() },
    )
}
