package dev.scouterctl.cli

import dev.scouterctl.adapters.serialization.json
import dev.scouterctl.adapters.serialization.toDto
import dev.scouterctl.adapters.serialization.toJson
import dev.scouterctl.application.CounterHistoryEvent
import dev.scouterctl.application.XLogEvent
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.QueryTimezoneCheck
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.io.PrintStream
import java.net.SocketException
import java.net.SocketTimeoutException
import java.time.format.DateTimeFormatter

private const val STORAGE_DATE_UNVERIFIED = "unverified"

class JsonOutput(private val stream: PrintStream) {
    fun run(operation: () -> Int): Int {
        try {
            return operation()
        } catch (error: OperationFailure) {
            return failure(error)
        } catch (_: SocketTimeoutException) {
            return failure(
                OperationFailure(
                    ErrorCode.CONNECTION_FAILED,
                    "Collector timeout; check TCP access and --timeout-ms; upstream cancellation is not guaranteed",
                ),
            )
        } catch (_: SocketException) {
            return failure(
                OperationFailure(
                    ErrorCode.CONNECTION_FAILED,
                    "Collector connection failed; check --host, --port and TCP access",
                ),
            )
        } catch (_: IOException) {
            return failure(OperationFailure(ErrorCode.IO_ERROR, "Transport or artifact I/O failed"))
        } catch (_: IllegalArgumentException) {
            return failure(OperationFailure(ErrorCode.INVALID_ARGUMENT, "Invalid argument or manifest"))
        } catch (_: java.time.DateTimeException) {
            return failure(OperationFailure(ErrorCode.INVALID_ARGUMENT, "Invalid date or timestamp"))
        } catch (_: Exception) {
            return failure(OperationFailure(ErrorCode.PROTOCOL_ERROR, "Response could not be decoded"))
        }
    }
    fun result(
        data: JsonElement,
        complete: Boolean = true,
        xlogCapture: Boolean = false,
        timezoneCheck: QueryTimezoneCheck? = null,
    ): Int {
        emit(
            buildJsonObject {
                put("schemaVersion", "scouterctl.result/v1")
                put("ok", true)
                put("data", data)
                put("executionComplete", complete)
                if (xlogCapture) put("storageDateVerification", STORAGE_DATE_UNVERIFIED)
                putTimezoneCheck(timezoneCheck)
            },
        )
        return if (complete) 0 else 8
    }

    fun event(event: XLogEvent, timezoneCheck: QueryTimezoneCheck? = null) = when (event) {
        is XLogEvent.Start -> emit(
            buildJsonObject {
                put("type", "start")
                put("schemaVersion", "scouterctl.stream/v1")
                put("source", json.encodeToJsonElement(event.source.toDto()))
                put("query", json.encodeToJsonElement(event.query.toDto()))
                event.storageDate?.let { put("storageDate", it.format(DateTimeFormatter.BASIC_ISO_DATE)) }
                put("storageDateVerification", STORAGE_DATE_UNVERIFIED)
                putTimezoneCheck(timezoneCheck)
            },
        )

        is XLogEvent.Record -> emit(
            buildJsonObject {
                put("type", "record")
                val record = json.encodeToJsonElement(event.value.toDto()).jsonObject
                val data = event.text?.let { text ->
                    buildJsonObject {
                        record.forEach { (key, value) -> put(key, value) }
                        put("service", json.encodeToJsonElement(text.service.toDto()))
                        put("error", json.encodeToJsonElement(text.error?.toDto()))
                    }
                } ?: record
                put("data", data)
            },
        )

        XLogEvent.Complete -> emit(
            buildJsonObject {
                put("type", "complete")
                put("executionComplete", true)
                put("upstreamCoverage", "unknown")
                put("sampling", "unknown")
                putTimezoneCheck(timezoneCheck)
            },
        )
    }

    fun counterHistoryEvent(event: CounterHistoryEvent, timezoneCheck: QueryTimezoneCheck? = null) = when (event) {
        is CounterHistoryEvent.Start -> emit(
            buildJsonObject {
                put("type", "start")
                put("schemaVersion", "scouterctl.counter-stream/v1")
                put("source", json.encodeToJsonElement(event.source.toDto()))
                put("query", json.encodeToJsonElement(event.query.toDto()))
                put("target", json.encodeToJsonElement(event.target.toDto()))
                put("counter", json.encodeToJsonElement(event.counter.toDto()))
                put("resolution", "stored-realtime")
                put("intervalMs", JsonNull)
                put("missingValues", "omitted")
                put("metadataScope", "current-collector-definition")
                putTimezoneCheck(timezoneCheck)
            },
        )

        is CounterHistoryEvent.Record -> emit(
            buildJsonObject {
                put("type", "record")
                put("data", json.encodeToJsonElement(event.point.toDto()))
            },
        )

        is CounterHistoryEvent.Complete -> emit(
            buildJsonObject {
                put("type", "complete")
                put("executionComplete", true)
                put("records", event.records)
                put("upstreamCoverage", "unknown")
                put("sampling", "unknown")
                putTimezoneCheck(timezoneCheck)
            },
        )
    }

    private fun JsonObjectBuilder.putTimezoneCheck(check: QueryTimezoneCheck?) {
        if (check != null) {
            put("timezoneCheck", check.toJson())
            put("storageDateVerification", STORAGE_DATE_UNVERIFIED)
        }
    }

    private fun emit(value: JsonElement) {
        stream.println(value)
        if (stream.checkError()) throw OperationFailure(ErrorCode.IO_ERROR, "Output stream failed")
    }

    fun failure(error: OperationFailure): Int {
        stream.println(
            buildJsonObject {
                put("schemaVersion", "scouterctl.error/v1")
                put("type", "error")
                put("ok", false)
                putJsonObject("error") {
                    put("code", error.code.name)
                    put("message", error.message)
                }
            },
        )
        return error.code.exitCode()
    }
}

internal fun ErrorCode.exitCode(): Int = when (this) {
    ErrorCode.INVALID_ARGUMENT -> 2
    ErrorCode.AUTH_FAILED -> 3
    ErrorCode.CONNECTION_FAILED -> 5
    ErrorCode.PROTOCOL_ERROR -> 6
    ErrorCode.NOT_FOUND -> 7
    ErrorCode.PARTIAL_RESULT -> 8
    ErrorCode.VERSION_MISMATCH -> 9
    ErrorCode.IO_ERROR -> 10
}
