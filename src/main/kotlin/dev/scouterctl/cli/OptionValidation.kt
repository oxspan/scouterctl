package dev.scouterctl.cli

import dev.scouterctl.core.CaptureMode
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.MAX_CAPTURE_PAGES
import dev.scouterctl.core.OperationFailure

internal fun Cli.captureMode(): CaptureMode = when {
    includeProfiles -> CaptureMode.PROFILES
    includeServiceNames -> CaptureMode.SERVICE_NAMES
    else -> CaptureMode.TRANSACTIONS
}

internal fun Cli.validateCaptureOptions(command: String) {
    val transactionsOnly = command == "capture" && !includeProfiles && !includeText
    if (includeServiceNames && !transactionsOnly) {
        invalid("--include-service-names requires capture without --include-profiles or --include-text")
    }
    if (storageDate != null && command != "xlog search") invalid("--storage-date requires xlog search")
    if (maxTotalPages != null && (command != "capture" || !includeProfiles)) {
        invalid("--max-total-pages requires capture --include-profiles")
    }
    if (maxTotalPages != null && maxTotalPages !in maxPages..MAX_CAPTURE_PAGES) {
        invalid("Use --max-total-pages between --max-pages and $MAX_CAPTURE_PAGES")
    }
    if (spec.commandLine().parseResult.hasMatchedOption("--group-sql") && command !in setOf("profile get", "inspect")) {
        invalid("--group-sql requires profile get or inspect")
    }
}

internal fun Cli.validateGeneralOptions(command: String) {
    val supported = setOf(
        "doctor",
        "auth login",
        "object list",
        "xlog search",
        "profile get",
        "capture",
        "inspect",
        "inspect search",
    )
    if (command !in supported) invalid("Unknown command")
    if (command == "auth login") {
        allowedOptions()
    }
    if (command != "inspect search") rejectSearchFilters()
    if (includeProfiles && command != "capture") invalid("--include-profiles requires capture")
    val supportsText = command in setOf("xlog search", "profile get", "inspect", "inspect search") ||
        (command == "capture" && includeProfiles)
    if (includeText && !supportsText) {
        invalid("--include-text requires xlog search, profile get, inspect or capture --include-profiles")
    }
}

private fun Cli.rejectSearchFilters() {
    val serviceFilter = serviceHash != null || serviceName != null
    val rowFilter = limit != null || minElapsedMs != null || errorsOnly
    if (rowFilter || serviceFilter) {
        val filters = setOf("--limit", "--min-elapsed-ms", "--errors-only", "--service-hash", "--service-name")
        val option = spec.commandLine().parseResult.matchedOptions().first { it.longestName() in filters }.longestName()
        invalid("$option requires inspect search")
    }
}

internal fun Cli.allowedOptions() {
    val allowed = commandGuides.getValue(words.joinToString(" ")).allowed
    spec.commandLine().parseResult.matchedOptions().firstOrNull { it.longestName() !in allowed }?.let {
        invalid("Option ${it.longestName()} is not supported by this command; use --help")
    }
}
internal fun invalid(message: String): Nothing = throw OperationFailure(ErrorCode.INVALID_ARGUMENT, message)
internal fun <T> required(value: T?, name: String): T = value ?: invalid("Missing $name")
