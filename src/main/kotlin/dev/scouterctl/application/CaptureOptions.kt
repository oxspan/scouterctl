package dev.scouterctl.application

import dev.scouterctl.core.CaptureMode
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.MAX_CAPTURE_PAGES
import dev.scouterctl.core.OperationFailure

data class CaptureOptions(
    val resume: Boolean,
    val maxPages: Int,
    val endpoint: String,
    val includeText: Boolean = false,
    val maxTotalPages: Int? = null,
    val cancelled: () -> Boolean = { false },
    val mode: CaptureMode = CaptureMode.PROFILES,
) {
    fun pageBudget(): Int {
        if (maxTotalPages != null && maxTotalPages !in maxPages..MAX_CAPTURE_PAGES) {
            throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Use max-total-pages between max-pages and 10000")
        }
        return maxTotalPages ?: maxPages
    }
}
