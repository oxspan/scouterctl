package dev.scouterctl.adapters.serialization

import dev.scouterctl.core.CounterCaptureManifest
import dev.scouterctl.core.CounterChunk
import dev.scouterctl.core.CounterChunkFile
import dev.scouterctl.core.CounterChunkStatus
import dev.scouterctl.core.CounterDefinition
import dev.scouterctl.core.CounterExportQuery
import dev.scouterctl.core.CounterHistoryQuery
import dev.scouterctl.core.CounterTarget
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

private const val COUNTER_SCHEMA = "scouterctl.counter-capture/v1"

@Serializable
data class CounterExportQueryDto(
    val from: Long,
    val to: Long,
    val timezone: String,
    val objHash: Int,
    val counter: String,
    val chunkMinutes: Int,
)

@Serializable
data class CounterChunkFileDto(val name: String, val sha256: String, val records: Int)

@Serializable
data class CounterChunkDto(
    val query: CounterHistoryQueryDto,
    val target: CounterTargetDto?,
    val counter: CounterDefinitionDto?,
    val status: String,
    val file: CounterChunkFileDto,
)

@Serializable
data class CounterCaptureManifestDto(
    val schemaVersion: String,
    val source: ServerInfoDto,
    val endpoint: String,
    val query: CounterExportQueryDto,
    val chunks: List<CounterChunkDto>,
    val executionComplete: Boolean,
    val resolution: String = "stored-realtime",
    val intervalMs: Long? = null,
    val missingValues: String = "omitted",
    val metadataScope: String = "current-collector-definition",
    val timezoneVerification: String = "operator-declared",
    val upstreamCoverage: String = "unknown",
    val sampling: String = "unknown",
)

fun CounterCaptureManifest.toDto() = CounterCaptureManifestDto(
    COUNTER_SCHEMA,
    source.toDto(),
    endpoint,
    CounterExportQueryDto(query.from, query.to, query.timezone, query.objHash, query.counter, query.chunkMinutes),
    chunks.map {
        CounterChunkDto(
            it.query.toDto(),
            it.target?.toDto(),
            it.counter?.toDto(),
            it.status.name.lowercase(),
            CounterChunkFileDto(it.file.name, it.file.sha256, it.file.records),
        )
    },
    executionComplete,
)

internal fun decodeCounterManifest(content: String): CounterCaptureManifest {
    val root = json.parseToJsonElement(content) as? JsonObject
    if (root?.get("schemaVersion") != JsonPrimitive(COUNTER_SCHEMA)) {
        throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Unsupported capture schema; expected $COUNTER_SCHEMA")
    }
    val manifest = try {
        json.decodeFromJsonElement<CounterCaptureManifestDto>(root)
    } catch (_: SerializationException) {
        throw OperationFailure(ErrorCode.IO_ERROR, "Counter capture integrity check failed")
    }
    return manifest.toModel()
}

private fun CounterCaptureManifestDto.toModel(): CounterCaptureManifest {
    val storedSamples = resolution == "stored-realtime" && intervalMs == null && missingValues == "omitted"
    val declaredSource = metadataScope == "current-collector-definition" && timezoneVerification == "operator-declared"
    val unknownCoverage = upstreamCoverage == "unknown" && sampling == "unknown"
    if (!storedSamples || !declaredSource || !unknownCoverage) {
        throw OperationFailure(ErrorCode.IO_ERROR, "Invalid counter capture metadata")
    }
    return CounterCaptureManifest(
        source.toModel(),
        endpoint,
        CounterExportQuery(query.from, query.to, query.timezone, query.objHash, query.counter, query.chunkMinutes),
        chunks.map { chunk ->
            val q = chunk.query
            CounterChunk(
                CounterHistoryQuery(q.date, q.from, q.to, q.timezone, q.objHash, q.counter),
                chunk.target?.let { CounterTarget(it.objHash, it.objName, it.objType) },
                chunk.counter?.let { CounterDefinition(it.name, it.displayName, it.unit) },
                when (chunk.status) {
                    "available" -> CounterChunkStatus.AVAILABLE
                    "object_unavailable" -> CounterChunkStatus.OBJECT_UNAVAILABLE
                    else -> throw OperationFailure(ErrorCode.IO_ERROR, "Invalid counter chunk status")
                },
                CounterChunkFile(chunk.file.name, chunk.file.sha256, chunk.file.records),
            )
        },
        executionComplete,
    )
}
