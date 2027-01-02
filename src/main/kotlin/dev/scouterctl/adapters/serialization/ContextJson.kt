package dev.scouterctl.adapters.serialization

import dev.scouterctl.core.ContextConfig
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.SavedConnection
import kotlinx.serialization.Serializable

private const val CONTEXT_SCHEMA = "scouterctl.contexts/v1"

@Serializable
data class SavedConnectionDto(val host: String, val port: Int, val user: String)

@Serializable
data class ContextConfigDto(
    val schemaVersion: String = CONTEXT_SCHEMA,
    val current: String? = null,
    val contexts: Map<String, SavedConnectionDto> = emptyMap(),
)

fun SavedConnection.toDto(): SavedConnectionDto = SavedConnectionDto(host, port, user)

fun SavedConnectionDto.toModel(): SavedConnection = SavedConnection(host, port, user)

fun ContextConfig.toDto(): ContextConfigDto = ContextConfigDto(
    current = current,
    contexts = contexts.mapValues { (_, value) -> value.toDto() },
)

fun ContextConfigDto.toModel(): ContextConfig {
    if (schemaVersion != CONTEXT_SCHEMA) {
        throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Unsupported or inconsistent context config")
    }
    return ContextConfig(current, contexts.mapValues { (_, value) -> value.toModel() })
}
