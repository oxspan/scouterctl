package dev.scouterctl

import dev.scouterctl.application.ContextRepository
import dev.scouterctl.application.EvidenceRepository
import dev.scouterctl.application.ObservationSource
import dev.scouterctl.application.agentSettings
import dev.scouterctl.application.realtimeCounters
import dev.scouterctl.core.ActiveRequests
import dev.scouterctl.core.AgentConfiguration
import dev.scouterctl.core.AgentStatus
import dev.scouterctl.core.AgentThreadDump
import dev.scouterctl.core.CollectorStatus
import dev.scouterctl.core.CollectorTimezone
import dev.scouterctl.core.ContextConfig
import dev.scouterctl.core.CounterHistory
import dev.scouterctl.core.CounterHistoryQuery
import dev.scouterctl.core.Cursor
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.EvidenceManifest
import dev.scouterctl.core.EvidencePage
import dev.scouterctl.core.EvidenceRecord
import dev.scouterctl.core.ObjectRecord
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.ProfileAvailability
import dev.scouterctl.core.ProfileRecord
import dev.scouterctl.core.Query
import dev.scouterctl.core.RealtimeCounters
import dev.scouterctl.core.RuntimeSetting
import dev.scouterctl.core.ServerInfo
import dev.scouterctl.core.XLogPage
import dev.scouterctl.core.XLogRecord

internal val portSource = ServerInfo("memory", "2.21.3", "UTC", "test")
internal val portQuery = Query("20260101", 1767225600000, 1767225660000, "UTC", 1, 2)
internal fun portRow(id: Long, elapsed: Int = 1) =
    XLogRecord(id.toString(), "0", "0", portQuery.from + id, 1, 7, elapsed, 0)

internal class MemoryEvidence : EvidenceRepository {
    var manifest: EvidenceManifest? = null
    val records = mutableMapOf<Int, List<EvidenceRecord>>()
    var rejectSave = false
    var brokenPage: Int? = null

    override fun create() {
        check(manifest == null)
    }
    override fun load(): EvidenceManifest = checkNotNull(manifest)
    override fun save(manifest: EvidenceManifest) {
        check(!rejectSave) { "Unexpected checkpoint write" }
        manifest.pages.forEachIndexed { index, page ->
            check(records[index]?.size == page.records) { "Checkpoint references unwritten page" }
        }
        this.manifest = manifest
    }
    override fun writePage(index: Int, records: List<EvidenceRecord>): EvidencePage {
        this.records[index] = records.toList()
        return EvidencePage(
            "page-$index",
            "memory",
            records.size,
            records.count {
                it.profileStatus ==
                    ProfileAvailability.UNAVAILABLE
            },
        )
    }
    override fun readPage(manifest: EvidenceManifest, index: Int): List<EvidenceRecord> {
        if (index == brokenPage) throw OperationFailure(ErrorCode.IO_ERROR, "broken late page")
        return checkNotNull(records[index])
    }
    override fun forEachRecord(manifest: EvidenceManifest, consume: (EvidenceRecord) -> Unit) {
        manifest.pages.indices.forEach { index -> readPage(manifest, index).forEach(consume) }
    }
}

internal class MemorySource(
    private val fetch: (Cursor) -> XLogPage,
    private val profile: (Long) -> ProfileRecord = { ProfileRecord(it.toString(), emptyList()) },
) : ObservationSource {
    override val info = portSource
    override fun timezone(): CollectorTimezone? = null
    var closed = false
    override fun status() = CollectorStatus(1, 2, 3)
    override fun settings(): List<RuntimeSetting> = emptyList()
    override fun agentStatus(objHash: Int): AgentStatus =
        throw OperationFailure(ErrorCode.NOT_FOUND, "No Agent in memory fixture")
    override fun agentSettings(objHash: Int): AgentConfiguration =
        throw OperationFailure(ErrorCode.NOT_FOUND, "No Agent in memory fixture")
    override fun activeRequests(objHash: Int, includeText: Boolean): ActiveRequests =
        throw OperationFailure(ErrorCode.NOT_FOUND, "No Agent in memory fixture")
    override fun threadDump(objHash: Int): AgentThreadDump =
        throw OperationFailure(ErrorCode.NOT_FOUND, "No Agent in memory fixture")
    override fun counterHistory(query: CounterHistoryQuery): CounterHistory =
        throw OperationFailure(ErrorCode.NOT_FOUND, "No history in memory fixture")
    override fun realtimeCounters(objHash: Int): RealtimeCounters =
        throw OperationFailure(ErrorCode.NOT_FOUND, "No Agent in memory fixture")
    override fun objects(date: String?): List<ObjectRecord> = emptyList()
    override fun page(query: Query, cursor: Cursor, includeText: Boolean, storageDate: java.time.LocalDate?) =
        fetch(cursor)
    override fun serviceNames(date: String, hashes: List<Int>): Map<Int, String> = error("Unexpected name lookup")
    override fun profile(date: String, txid: Long, includeText: Boolean, includeStepDetails: Boolean) = profile(txid)
    override fun close() {
        closed = true
    }
}

internal class MemoryContexts(var config: ContextConfig = ContextConfig()) : ContextRepository {
    override fun read() = config
    override fun update(change: (ContextConfig) -> ContextConfig): ContextConfig = change(config).also { config = it }
}
