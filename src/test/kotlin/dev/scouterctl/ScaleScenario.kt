package dev.scouterctl

import kotlinx.serialization.Serializable

@Serializable
internal data class ScaleScenario(
    val name: String,
    val records: Int,
    val services: Int,
    val afterOffset: Int = 0,
    val oversizedSide: String? = null,
    val corruptLastPage: Boolean = false,
) {
    val expectedExit: Int get() = when {
        corruptLastPage -> 10
        oversizedSide != null -> 8
        else -> 0
    }
}

internal val scaleScenarios = listOf(
    ScaleScenario("records-1000", 1000, 100),
    ScaleScenario("records-10000", 10000, 100),
    ScaleScenario("records-100000", 100000, 100),
    ScaleScenario("services-1000", 10000, 1000),
    ScaleScenario("union-2000", 10000, 1000, afterOffset = 1000),
    ScaleScenario("before-1001", 1001, 1000, oversizedSide = "before"),
    ScaleScenario("after-1001", 1001, 1000, oversizedSide = "after"),
    ScaleScenario("corrupt-last-page", 100000, 100, corruptLastPage = true),
)
