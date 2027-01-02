package dev.scouterctl.core

enum class ErrorCode {
    INVALID_ARGUMENT,
    AUTH_FAILED,
    CONNECTION_FAILED,
    PROTOCOL_ERROR,
    NOT_FOUND,
    PARTIAL_RESULT,
    VERSION_MISMATCH,
    IO_ERROR,
}

open class OperationFailure(val code: ErrorCode, message: String) : RuntimeException(message)

class UnexpectedFailure(code: ErrorCode, message: String) : OperationFailure(code, message) {
    companion object {
        fun invalidArgument() = UnexpectedFailure(ErrorCode.INVALID_ARGUMENT, "Invalid argument or manifest")
        fun invalidDate() = UnexpectedFailure(ErrorCode.INVALID_ARGUMENT, "Invalid date or timestamp")
        fun decoding() = UnexpectedFailure(ErrorCode.PROTOCOL_ERROR, "Response could not be decoded")
    }
}
