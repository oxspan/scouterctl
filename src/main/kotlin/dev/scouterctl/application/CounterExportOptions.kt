package dev.scouterctl.application

import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.MAX_COUNTER_CHUNKS
import dev.scouterctl.core.OperationFailure

data class CounterExportOptions(val resume: Boolean, val maxChunks: Int, val endpoint: String) {
    internal fun validate() {
        if (maxChunks !in 1..MAX_COUNTER_CHUNKS) {
            throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Use max-chunks 1..10000")
        }
    }
}
