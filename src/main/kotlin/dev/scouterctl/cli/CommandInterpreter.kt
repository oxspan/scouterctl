package dev.scouterctl.cli

import dev.scouterctl.core.ComparisonOptions
import dev.scouterctl.core.DEFAULT_COLLECTOR_PORT
import dev.scouterctl.core.EvidenceFilter
import dev.scouterctl.core.MAX_PROFILE_PAGE_SIZE
import dev.scouterctl.core.Query
import dev.scouterctl.core.ServiceSort
import dev.scouterctl.core.ServiceSummaryOptions
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

private const val DEFAULT_RESULT_LIMIT = 20
private const val DEFAULT_PROFILE_PAGE_SIZE = 25
private const val DEFAULT_PAGE_SIZE = 1000

internal fun Cli.interpret(): CommandRequest {
    val command = words.joinToString(" ")
    validateCaptureOptions(command)
    if (command in setOf("context add", "context list", "context use")) return contextRequest(command)
    if (name != null) invalid("--name requires context add/use")
    return when (command) {
        "agent active-requests", "agent thread-dump" -> diagnosticRequest(command)

        "inspect compare" -> {
            allowedOptions()
            OfflineRequest.Compare(
                required(before, "--before"),
                required(after, "--after"),
                ComparisonOptions(limit ?: DEFAULT_RESULT_LIMIT, includeText),
            )
        }

        else -> counterRequest(command) ?: generalRequest(command)
    }
}

private fun Cli.diagnosticRequest(command: String): OnlineRequest.Inspection {
    allowedOptions()
    val hash = required(objHash, "--object-hash")
    if (hash == 0) invalid("Diagnostics require a nonzero --object-hash")
    return when (command) {
        "agent active-requests" -> OnlineRequest.AgentActiveRequests(hash, includeText)
        else -> OnlineRequest.AgentThreadDump(hash)
    }
}

private fun Cli.inspectionRequest(command: String): OnlineRequest.Inspection {
    allowedOptions()
    settingKey?.let {
        if (!it.matches(Regex("[A-Za-z_][A-Za-z0-9_.-]{0,255}"))) invalid("Use a setting name for --key")
    }
    return when (command) {
        "collector status" -> OnlineRequest.CollectorStatus
        "collector config" -> OnlineRequest.CollectorConfig(settingKey)
        "agent status" -> OnlineRequest.AgentStatus(required(objHash, "--object-hash"))
        else -> OnlineRequest.AgentConfig(required(objHash, "--object-hash"), settingKey)
    }
}

private fun Cli.generalRequest(command: String): CommandRequest {
    if (command in setOf("collector status", "collector config", "agent status", "agent config")) {
        return inspectionRequest(command)
    }
    if (settingKey != null) invalid("--key requires collector config or agent config")
    if (before != null || after != null) invalid("--before and --after require inspect compare")
    return if (command == "inspect summary") {
        allowedOptions()
        OfflineRequest.Summary(
            required(directory, "--directory"),
            ServiceSummaryOptions(
                limit ?: DEFAULT_RESULT_LIMIT,
                ServiceSort.parse(summarySort ?: "errors"),
                includeText,
            ),
        )
    } else {
        if (summarySort != null) invalid("--sort requires inspect summary")
        validateGeneralOptions(command)
        when (command) {
            "inspect search", "inspect" -> offlineRequest(command)
            else -> onlineRequest(command)
        }
    }
}

private fun Cli.offlineRequest(command: String): OfflineRequest = when (command) {
    "inspect search" -> {
        if (resume || txid != null) invalid("inspect search does not accept --resume or --txid")
        OfflineRequest.Search(
            required(directory, "--directory"),
            EvidenceFilter(limit ?: DEFAULT_RESULT_LIMIT, minElapsedMs ?: 0, errorsOnly, serviceHash, serviceName),
            includeText,
        )
    }

    else -> {
        if (resume) invalid("--resume requires capture")
        OfflineRequest.Inspect(required(directory, "--directory"), required(txid, "--txid"), includeText, groupSql)
    }
}

private fun Cli.contextRequest(command: String): ContextRequest {
    allowedOptions()
    return when (command) {
        "context add" -> ContextRequest.Add(
            name,
            connection.host ?: "127.0.0.1",
            connection.port ?: DEFAULT_COLLECTOR_PORT,
            connection.user,
        )

        "context use" -> ContextRequest.Use(name)

        else -> ContextRequest.ListContexts
    }
}

private fun Cli.onlineRequest(command: String): OnlineRequest {
    if (maxPages !in 1..MAX_PAGES_PER_RUN) invalid("Use --max-pages 1..40")
    val query = if (command in setOf("xlog search", "capture")) query() else null
    if (command == "profile get") {
        validateStorageDate(required(date, "--date"))
        required(txid, "--txid")
    }
    if (command == "capture") required(directory, "--directory")
    if (includeProfiles &&
        required(query, "query").pageSize > MAX_PROFILE_PAGE_SIZE
    ) {
        invalid("Profile capture page-size must be 1..100")
    }
    return when (command) {
        "doctor", "auth login" -> OnlineRequest.Doctor(command == "auth login")

        "object list" -> OnlineRequest.Objects(date?.also(::validateStorageDate))

        "profile get" -> OnlineRequest.Profile(
            required(date, "--date"),
            required(txid, "--txid"),
            includeText,
            groupSql,
        )

        "xlog search" -> OnlineRequest.Search(
            required(query, "query"),
            maxPages,
            includeText,
            storageDate?.let(::parseXLogStorageDate),
        )

        "capture" -> OnlineRequest.Capture(
            required(query, "query"),
            required(directory, "--directory"),
            resume,
            maxPages,
            includeProfiles,
            includeText,
            maxTotalPages,
            includeServiceNames,
        )

        else -> invalid("Unknown command")
    }
}

private fun validateStorageDate(date: String) {
    if (!date.matches(Regex("[0-9]{8}"))) invalid("Use an 8-digit storage date")
    LocalDate.parse(date, DateTimeFormatter.BASIC_ISO_DATE)
}

private fun parseXLogStorageDate(date: String): LocalDate {
    if (!date.matches(Regex("[0-9]{8}"))) invalid("--storage-date requires a date in YYYYMMDD format")
    return try {
        LocalDate.parse(date, DateTimeFormatter.BASIC_ISO_DATE)
    } catch (_: DateTimeParseException) {
        invalid("--storage-date requires a valid calendar date")
    }
}

private fun Cli.query(): Query = Query(
    required(date, "--date"),
    Instant.parse(required(from, "--from")).toEpochMilli(),
    Instant.parse(required(to, "--to")).toEpochMilli(),
    required(timezone, "--timezone"),
    required(objHash, "--object-hash"),
    pageSize ?: if (includeProfiles) DEFAULT_PROFILE_PAGE_SIZE else DEFAULT_PAGE_SIZE,
).also { it.validate() }
