package dev.scouterctl.cli

import dev.scouterctl.adapters.serialization.json
import dev.scouterctl.application.ContextRepository
import dev.scouterctl.application.Contexts
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.SavedConnection
import kotlinx.serialization.json.encodeToJsonElement

class ContextCommands(private val repository: () -> ContextRepository, private val output: JsonOutput) {
    fun execute(request: ContextRequest): Int {
        val contexts = Contexts(repository())
        val config = when (request) {
            ContextRequest.ListContexts -> contexts.read()

            is ContextRequest.Add -> contexts.add(
                required(request.name, "--name"),
                SavedConnection(request.host, request.port, required(request.user, "--user")),
            )

            is ContextRequest.Use -> contexts.use(required(request.name, "--name"))
        }
        return output.result(json.encodeToJsonElement(config.toResponse()))
    }
}

private fun <T> required(value: T?, option: String): T = value
    ?: throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Missing $option")
