package dev.scouterctl.core

internal const val DEFAULT_COLLECTOR_PORT = 6100
internal const val DEFAULT_TIMEOUT_MS = 5000
private const val MAX_TIMEOUT_MS = 60000
internal const val MAX_PORT = 65535

data class Endpoint(val host: String, val port: Int, val user: String, val timeoutMs: Int) {
    init {
        if (host.isBlank() || host.any(Char::isWhitespace) || '/' in host) {
            throw OperationFailure(
                ErrorCode.INVALID_ARGUMENT,
                "--host must be a hostname or IP address, without a URL scheme or path",
            )
        }
        if (user.isBlank()) throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "--user must name a Collector account")
        if (port !in 1..MAX_PORT || timeoutMs !in 1..MAX_TIMEOUT_MS) {
            throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "Use --port 1..65535 and --timeout-ms 1..60000")
        }
    }
}
