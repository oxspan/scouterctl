package dev.scouterctl.cli

import dev.scouterctl.core.AgentStatus
import dev.scouterctl.core.AgentThreadDump
import dev.scouterctl.core.CollectorStatus
import dev.scouterctl.core.ComparisonOptions
import dev.scouterctl.core.CounterExportQuery
import dev.scouterctl.core.CounterHistory
import dev.scouterctl.core.CounterHistoryQuery
import dev.scouterctl.core.EvidenceFilter
import dev.scouterctl.core.Query
import dev.scouterctl.core.ServiceSummaryOptions
import java.nio.file.Path
import java.time.LocalDate

sealed interface CommandRequest
sealed interface ContextRequest : CommandRequest {
    data object ListContexts : ContextRequest
    data class Add(val name: String?, val host: String, val port: Int, val user: String?) : ContextRequest
    data class Use(val name: String?) : ContextRequest
}
sealed interface OfflineRequest : CommandRequest {
    data class Inspect(val directory: Path, val txid: Long, val includeText: Boolean, val groupSql: Boolean = false) : OfflineRequest
    data class Search(val directory: Path, val filter: EvidenceFilter, val includeText: Boolean) : OfflineRequest
    data class Summary(val directory: Path, val options: ServiceSummaryOptions) : OfflineRequest
    data class Compare(val before: Path, val after: Path, val options: ComparisonOptions) : OfflineRequest
}
sealed interface OnlineRequest : CommandRequest {
    data class Doctor(val login: Boolean) : OnlineRequest
    data object CollectorStatus : OnlineRequest
    data class CollectorConfig(val key: String?) : OnlineRequest
    data class AgentStatus(val objHash: Int) : OnlineRequest
    data class AgentConfig(val objHash: Int, val key: String?) : OnlineRequest
    data class AgentActiveRequests(val objHash: Int, val includeText: Boolean) : OnlineRequest
    data class AgentThreadDump(val objHash: Int) : OnlineRequest
    data class CounterExport(val query: CounterExportQuery, val directory: Path, val resume: Boolean, val maxChunks: Int) : OnlineRequest
    data class CounterHistory(val query: CounterHistoryQuery) : OnlineRequest
    data class Counters(val objHash: Int, val name: String?) : OnlineRequest
    data class Objects(val date: String?) : OnlineRequest
    data class Profile(val date: String, val txid: Long, val includeText: Boolean, val groupSql: Boolean = false) : OnlineRequest
    data class Search(
        val query: Query,
        val maxPages: Int,
        val includeText: Boolean = false,
        val storageDate: LocalDate? = null,
    ) : OnlineRequest
    data class Capture(
        val query: Query,
        val directory: Path,
        val resume: Boolean,
        val maxPages: Int,
        val includeProfiles: Boolean,
        val includeText: Boolean,
        val maxTotalPages: Int? = null,
        val includeServiceNames: Boolean = false,
    ) : OnlineRequest
}
