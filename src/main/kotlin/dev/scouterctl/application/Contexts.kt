package dev.scouterctl.application

import dev.scouterctl.core.ContextConfig
import dev.scouterctl.core.DEFAULT_COLLECTOR_PORT
import dev.scouterctl.core.DEFAULT_TIMEOUT_MS
import dev.scouterctl.core.Endpoint
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.SavedConnection
import dev.scouterctl.core.validateContextName

class Contexts(private val repository: ContextRepository) {
    fun read(): ContextConfig = repository.read()
    fun selected(name: String?): SavedConnection? {
        val config = repository.read()
        val selected = name ?: config.current ?: return null
        validateContextName(selected)
        return config.contexts[selected]
            ?: throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Unknown context; use context list or context add")
    }

    fun add(name: String, connection: SavedConnection): ContextConfig {
        validateContextName(name)
        connection.endpoint(DEFAULT_TIMEOUT_MS)
        return repository.update { config ->
            if (name in
                config.contexts
            ) {
                throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Context already exists; choose another name")
            }
            config.copy(contexts = config.contexts + (name to connection))
        }
    }

    fun use(name: String): ContextConfig {
        validateContextName(name)
        return repository.update { config ->
            if (name !in
                config.contexts
            ) {
                throw OperationFailure(
                    ErrorCode.INVALID_ARGUMENT,
                    "Unknown context; use context list or context add",
                )
            }
            config.copy(current = name)
        }
    }
}

data class EndpointOptions(
    val host: String?,
    val port: Int?,
    val user: String?,
    val context: String?,
    val timeoutMs: Int,
)

fun EndpointOptions.resolveEndpoint(contexts: () -> Contexts): Endpoint {
    val explicit = host != null && port != null && user != null
    val saved = if (context == null && explicit) null else contexts().selected(context)
    return Endpoint(
        host ?: saved?.host ?: "127.0.0.1",
        port ?: saved?.port ?: DEFAULT_COLLECTOR_PORT,
        user ?: saved?.user ?: throw OperationFailure(
            ErrorCode.INVALID_ARGUMENT,
            "Missing --user; select a context or provide a Collector account",
        ),
        timeoutMs,
    )
}
