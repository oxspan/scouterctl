package dev.scouterctl.cli

import dev.scouterctl.adapters.serialization.CounterDefinitionDto
import dev.scouterctl.adapters.serialization.CounterHistoryQueryDto
import dev.scouterctl.adapters.serialization.CounterTargetDto
import dev.scouterctl.adapters.serialization.CursorDto
import dev.scouterctl.adapters.serialization.ErrorCodeDto
import dev.scouterctl.adapters.serialization.QueryDto
import dev.scouterctl.adapters.serialization.ServerInfoDto
import dev.scouterctl.adapters.serialization.toDto
import dev.scouterctl.core.CaptureManifest
import dev.scouterctl.core.ContextConfig
import dev.scouterctl.core.CounterCaptureManifest
import dev.scouterctl.core.EvidenceManifest
import kotlinx.serialization.Serializable

// Public 1.x payloads are mapped directly from core values. A new checkpoint field
// must never become public simply because the file serializer started writing it.
@Serializable
internal data class FileResponse(val name: String, val sha256: String, val records: Int)

@Serializable
internal data class CaptureResponse(
    val schemaVersion: String,
    val source: ServerInfoDto,
    val endpoint: String,
    val query: QueryDto,
    val cursor: CursorDto,
    val executionComplete: Boolean,
    val upstreamCoverage: String,
    val sampling: String,
    val timezoneVerification: String,
    val files: List<FileResponse>,
)

internal fun CaptureManifest.toResponse() = CaptureResponse(
    "scouterctl.capture/v1", source.toDto(), endpoint, query.toDto(), cursor.toDto(), executionComplete,
    upstreamCoverage, sampling, timezoneVerification, files.map { FileResponse(it.name, it.sha256, it.records) },
)

// The public result still has the released files/pages shape, independent of the on-disk bundle.
internal fun EvidenceManifest.toTransactionResponse() = CaptureResponse(
    "scouterctl.capture/v1", source.toDto(), endpoint, query.toDto(), cursor.toDto(), executionComplete,
    upstreamCoverage, sampling, timezoneVerification, pages.map { FileResponse(it.name, it.sha256, it.records) },
)

@Serializable
internal data class EvidencePageResponse(
    val name: String,
    val sha256: String,
    val records: Int,
    val unavailableProfiles: Int,
)

@Serializable
internal data class EvidenceResponse(
    val schemaVersion: String,
    val source: ServerInfoDto,
    val endpoint: String,
    val query: QueryDto,
    val textIncluded: Boolean,
    val cursor: CursorDto,
    val executionComplete: Boolean,
    val pages: List<EvidencePageResponse>,
    val lastFailure: ErrorCodeDto?,
    val upstreamCoverage: String,
    val sampling: String,
    val timezoneVerification: String,
)

internal fun EvidenceManifest.toResponse() = EvidenceResponse(
    "scouterctl.capture/v3", source.toDto(), endpoint, query.toDto(), textIncluded, cursor.toDto(), executionComplete,
    pages.map { EvidencePageResponse(it.name, it.sha256, it.records, it.unavailableProfiles) },
    lastFailure?.toDto(), upstreamCoverage, sampling, timezoneVerification,
)

@Serializable
internal data class CounterExportQueryResponse(
    val from: Long,
    val to: Long,
    val timezone: String,
    val objHash: Int,
    val counter: String,
    val chunkMinutes: Int,
)

@Serializable
internal data class CounterChunkResponse(
    val query: CounterHistoryQueryDto,
    val target: CounterTargetDto?,
    val counter: CounterDefinitionDto?,
    val status: String,
    val file: FileResponse,
)

@Serializable
internal data class CounterExportResponse(
    val schemaVersion: String,
    val source: ServerInfoDto,
    val endpoint: String,
    val query: CounterExportQueryResponse,
    val chunks: List<CounterChunkResponse>,
    val executionComplete: Boolean,
    val resolution: String = "stored-realtime",
    val intervalMs: Long? = null,
    val missingValues: String = "omitted",
    val metadataScope: String = "current-collector-definition",
    val timezoneVerification: String = "operator-declared",
    val upstreamCoverage: String = "unknown",
    val sampling: String = "unknown",
)

internal fun CounterCaptureManifest.toResponse() = CounterExportResponse(
    schemaVersion,
    source.toDto(),
    endpoint,
    CounterExportQueryResponse(query.from, query.to, query.timezone, query.objHash, query.counter, query.chunkMinutes),
    chunks.map { chunk ->
        CounterChunkResponse(
            chunk.query.toDto(),
            chunk.target?.toDto(),
            chunk.counter?.toDto(),
            chunk.status.name.lowercase(),
            FileResponse(chunk.file.name, chunk.file.sha256, chunk.file.records),
        )
    },
    executionComplete,
)

@Serializable
internal data class ConnectionResponse(val host: String, val port: Int, val user: String)

@Serializable
internal data class ContextResponse(
    val schemaVersion: String,
    val current: String?,
    val contexts: Map<String, ConnectionResponse>,
)

internal fun ContextConfig.toResponse() = ContextResponse(
    schemaVersion,
    current,
    contexts.mapValues { (_, connection) ->
        ConnectionResponse(connection.host, connection.port, connection.user)
    },
)
