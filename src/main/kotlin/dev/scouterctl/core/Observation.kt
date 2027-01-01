package dev.scouterctl.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal const val MAX_PROFILE_PAGE_SIZE = 100
internal const val MAX_CAPTURE_PAGES = 10000
private const val MAX_PAGE_SIZE = 5000

data class ServerInfo(
    val serverId: String,
    val version: String,
    val timezoneDisplayName: String,
    val group: String,
    val source: String = "collector-tcp",
    val effectivePermission: String = "unknown",
    val nativeTls: Boolean = false,
)

data class ObjectRecord(
    val serverId: String,
    val objHash: Int,
    val objName: String,
    val objType: String,
    val alive: Boolean,
)

data class XLogMetrics(val sqlCount: Int, val sqlTime: Int, val apicallCount: Int, val apicallTime: Int, val cpu: Int)

data class XLogRecord(
    val txid: String,
    val gxid: String,
    val caller: String,
    val endTime: Long,
    val objHash: Int,
    val serviceHash: Int,
    val elapsed: Int,
    val errorHash: Int,
    val metrics: XLogMetrics? = null,
)

data class SqlProfile(
    val hash: Int,
    val elapsedMs: Int,
    val errorHash: Int,
    val updated: Int? = null,
    val statement: DictionaryText? = null,
    val error: DictionaryText? = null,
)

data class DictionaryText(val hash: Int, val text: String? = null) {
    var status: String = if (text == null) "unresolved" else "resolved"
        internal set
}

data class ProfileTransaction(
    val status: String,
    val service: DictionaryText? = null,
    val error: DictionaryText? = null,
)

data class ProfileTarget(val address: String?, val port: Int? = null)

data class ProfileStepDetails(
    val startTimeMs: Int,
    val parent: Int,
    val elapsedMs: Int? = null,
    val errorHash: Int? = null,
    val target: ProfileTarget? = null,
)

data class ProfileStep(
    val type: String,
    val order: Int,
    val sql: SqlProfile? = null,
    val details: ProfileStepDetails? = null,
)

enum class ProfileCompleteness { UNKNOWN, TRUNCATED }

data class ProfileRecord(
    val txid: String,
    val steps: List<ProfileStep>,
    val detail: String = "structural-only; free text and binds omitted",
    val transaction: ProfileTransaction? = null,
    val completeness: ProfileCompleteness = ProfileCompleteness.UNKNOWN,
)

data class Cursor(val bucketTime: Long = 0, val txid: String = "0")

data class Query(
    val date: String,
    val from: Long,
    val to: Long,
    val timezone: String,
    val objHash: Int,
    val pageSize: Int,
) {
    fun validate() {
        try {
            require(date.matches(Regex("[0-9]{8}")))
            val day = LocalDate.parse(date, DateTimeFormatter.BASIC_ISO_DATE)
            val zone = ZoneId.of(timezone)
            require(from < to && pageSize in 1..MAX_PAGE_SIZE)
            require(Instant.ofEpochMilli(from).atZone(zone).toLocalDate() == day)
            require(Instant.ofEpochMilli(to - 1).atZone(zone).toLocalDate() == day)
        } catch (_: IllegalArgumentException) {
            throw OperationFailure(
                ErrorCode.INVALID_ARGUMENT,
                "Use one collector-local day, from < to, and page-size 1..5000",
            )
        } catch (_: java.time.DateTimeException) {
            throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Invalid date, timezone or time window")
        }
    }
}

data class XLogPageText(val services: Map<Int, String>, val errors: Map<Int, String>)

data class XLogPage(
    val records: List<XLogRecord>,
    val cursor: Cursor,
    val hasMore: Boolean,
    val text: XLogPageText? = null,
)
