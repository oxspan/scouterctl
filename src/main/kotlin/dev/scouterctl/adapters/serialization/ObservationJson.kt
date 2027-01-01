package dev.scouterctl.adapters.serialization

import dev.scouterctl.core.Cursor
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.ObjectRecord
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.Query
import dev.scouterctl.core.ServerInfo
import dev.scouterctl.core.XLogMetrics
import dev.scouterctl.core.XLogRecord
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

@Serializable
data class ServerInfoDto(
    val serverId: String,
    val version: String,
    val timezoneDisplayName: String,
    val group: String,
    val source: String = "collector-tcp",
    val effectivePermission: String = "unknown",
    val nativeTls: Boolean = false,
)

@Serializable
data class ObjectRecordDto(
    val serverId: String,
    val objHash: Int,
    val objName: String,
    val objType: String,
    val alive: Boolean,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class XLogRecordDto(
    val txid: String,
    val gxid: String,
    val caller: String,
    val endTime: Long,
    val objHash: Int,
    val serviceHash: Int,
    val elapsed: Int,
    val errorHash: Int,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val sqlCount: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val sqlTime: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val apicallCount: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val apicallTime: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val cpu: Int? = null,
)

@Serializable
data class CursorDto(val bucketTime: Long = 0, val txid: String = "0")

@Serializable
data class QueryDto(
    val date: String,
    val from: Long,
    val to: Long,
    val timezone: String,
    val objHash: Int,
    val pageSize: Int,
)

fun ServerInfo.toDto(): ServerInfoDto =
    ServerInfoDto(serverId, version, timezoneDisplayName, group, source, effectivePermission, nativeTls)

fun ServerInfoDto.toModel(): ServerInfo =
    ServerInfo(serverId, version, timezoneDisplayName, group, source, effectivePermission, nativeTls)

fun ObjectRecord.toDto(): ObjectRecordDto = ObjectRecordDto(serverId, objHash, objName, objType, alive)

fun ObjectRecordDto.toModel(): ObjectRecord = ObjectRecord(serverId, objHash, objName, objType, alive)

fun XLogRecord.toDto(): XLogRecordDto = XLogRecordDto(
    txid, gxid, caller, endTime, objHash, serviceHash, elapsed, errorHash,
    metrics?.sqlCount, metrics?.sqlTime, metrics?.apicallCount, metrics?.apicallTime, metrics?.cpu,
)

fun XLogRecordDto.toModel(): XLogRecord {
    val metrics = when {
        sqlCount == null && sqlTime == null && apicallCount == null && apicallTime == null && cpu == null -> null

        sqlCount != null && sqlTime != null && apicallCount != null && apicallTime != null && cpu != null ->
            XLogMetrics(sqlCount, sqlTime, apicallCount, apicallTime, cpu)

        else -> throw OperationFailure(ErrorCode.IO_ERROR, "Incomplete XLog metrics")
    }
    return XLogRecord(txid, gxid, caller, endTime, objHash, serviceHash, elapsed, errorHash, metrics)
}

fun Cursor.toDto(): CursorDto = CursorDto(bucketTime, txid)

fun CursorDto.toModel(): Cursor = Cursor(bucketTime, txid)

fun Query.toDto(): QueryDto = QueryDto(date, from, to, timezone, objHash, pageSize)

fun QueryDto.toModel(): Query = Query(date, from, to, timezone, objHash, pageSize)
