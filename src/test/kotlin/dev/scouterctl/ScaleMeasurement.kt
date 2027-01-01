package dev.scouterctl

import kotlinx.serialization.Serializable

@Serializable
internal data class ScaleMeasurement(val exit: Int, val elapsedMs: Long, val peakBytes: Long, val memorySource: String)
