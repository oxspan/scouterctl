package dev.scouterctl.application

import dev.scouterctl.core.ActiveRequests
import dev.scouterctl.core.AgentConfiguration
import dev.scouterctl.core.AgentStatus
import dev.scouterctl.core.AgentThreadDump
import dev.scouterctl.core.CaptureManifest
import dev.scouterctl.core.CollectorStatus
import dev.scouterctl.core.CollectorTimezone
import dev.scouterctl.core.ContextConfig
import dev.scouterctl.core.CounterCaptureManifest
import dev.scouterctl.core.CounterChunkFile
import dev.scouterctl.core.CounterHistory
import dev.scouterctl.core.CounterHistoryQuery
import dev.scouterctl.core.CounterPoint
import dev.scouterctl.core.Cursor
import dev.scouterctl.core.EvidenceManifest
import dev.scouterctl.core.EvidencePage
import dev.scouterctl.core.EvidenceRecord
import dev.scouterctl.core.ObjectRecord
import dev.scouterctl.core.PageFile
import dev.scouterctl.core.ProfileRecord
import dev.scouterctl.core.Query
import dev.scouterctl.core.RealtimeCounters
import dev.scouterctl.core.RuntimeSetting
import dev.scouterctl.core.ServerInfo
import dev.scouterctl.core.XLogPage
import dev.scouterctl.core.XLogRecord
import java.time.LocalDate

interface ObservationSource :
    AgentObservations,
    XLogObservations,
    AutoCloseable {
    val info: ServerInfo
    fun timezone(): CollectorTimezone?
    fun status(): CollectorStatus
    fun settings(): List<RuntimeSetting>
}

interface XLogObservations {
    fun page(query: Query, cursor: Cursor, includeText: Boolean = false, storageDate: LocalDate? = null): XLogPage
    fun serviceNames(date: String, hashes: List<Int>): Map<Int, String>
    fun profile(
        date: String,
        txid: Long,
        includeText: Boolean = false,
        includeStepDetails: Boolean = false,
    ): ProfileRecord
}

interface CaptureRepository {
    fun loadLegacy(): CaptureManifest?
    fun save(manifest: CaptureManifest)
    fun writePage(index: Int, records: List<XLogRecord>): PageFile
    fun validate(manifest: CaptureManifest)
}

interface EvidenceRepository {
    fun <T> withWriter(resume: Boolean, action: () -> T): T {
        if (!resume) create()
        return action()
    }
    fun create()
    fun load(): EvidenceManifest
    fun loadTransactions(): EvidenceManifest = load()
    fun loadForSearch(): EvidenceManifest = load()
    fun save(manifest: EvidenceManifest)
    fun writePage(index: Int, records: List<EvidenceRecord>): EvidencePage
    fun readPage(manifest: EvidenceManifest, index: Int): List<EvidenceRecord>
    fun validate(manifest: EvidenceManifest) = forEachRecord(manifest) { }
    fun forEachRecord(manifest: EvidenceManifest, consume: (EvidenceRecord) -> Unit)
}

interface ContextRepository {
    fun read(): ContextConfig
    fun update(change: (ContextConfig) -> ContextConfig): ContextConfig
}

interface CounterCaptureRepository : AutoCloseable {
    fun create()
    fun load(): CounterCaptureManifest
    fun save(manifest: CounterCaptureManifest)
    fun writeChunk(index: Int, points: List<CounterPoint>): CounterChunkFile
    fun validate(manifest: CounterCaptureManifest)
}

interface AgentObservations {
    fun agentStatus(objHash: Int): AgentStatus
    fun agentSettings(objHash: Int): AgentConfiguration
    fun activeRequests(objHash: Int, includeText: Boolean = false): ActiveRequests
    fun threadDump(objHash: Int): AgentThreadDump
    fun counterHistory(query: CounterHistoryQuery): CounterHistory
    fun realtimeCounters(objHash: Int): RealtimeCounters
    fun objects(date: String? = null): List<ObjectRecord>
}
