package dev.scouterctl.cli

import dev.scouterctl.adapters.serialization.json
import dev.scouterctl.adapters.serialization.toDto
import dev.scouterctl.adapters.serialization.toLiveJson
import dev.scouterctl.adapters.serialization.toSettingsDto
import dev.scouterctl.application.CaptureOptions
import dev.scouterctl.application.CaptureRepository
import dev.scouterctl.application.ContextRepository
import dev.scouterctl.application.Contexts
import dev.scouterctl.application.CounterCaptureRepository
import dev.scouterctl.application.CounterExportOptions
import dev.scouterctl.application.EndpointOptions
import dev.scouterctl.application.EvidenceRepository
import dev.scouterctl.application.ObservationSource
import dev.scouterctl.application.agentSettings
import dev.scouterctl.application.captureEvidence
import dev.scouterctl.application.collectorSettings
import dev.scouterctl.application.exportCounters
import dev.scouterctl.application.realtimeCounters
import dev.scouterctl.application.resolveEndpoint
import dev.scouterctl.application.resumeLegacyCapture
import dev.scouterctl.application.streamCounterHistory
import dev.scouterctl.application.streamXLogs
import dev.scouterctl.application.summarizeSql
import dev.scouterctl.application.validateCollectorTimezone
import dev.scouterctl.core.CaptureMode
import dev.scouterctl.core.Endpoint
import dev.scouterctl.core.ProfileCompleteness
import dev.scouterctl.core.QueryTimezoneCheck
import kotlinx.serialization.json.encodeToJsonElement
import java.nio.file.Path

class CaptureStores(
    val captures: (Path) -> CaptureRepository,
    val evidence: (Path) -> EvidenceRepository,
    val counterCaptures: (Path) -> CounterCaptureRepository,
)

class OnlineCommands(
    private val contexts: () -> ContextRepository,
    private val source: (Endpoint, String) -> ObservationSource,
    private val stores: CaptureStores,
    private val password: PasswordInput,
    private val output: JsonOutput,
) {
    fun execute(request: OnlineRequest, connection: ConnectionOptions): Int {
        val endpoint = EndpointOptions(
            connection.host,
            connection.port,
            connection.user,
            connection.context,
            connection.timeoutMs,
        ).resolveEndpoint { Contexts(contexts()) }
        val secret = password.read(
            connection.interactive,
            connection.noInput,
            request is OnlineRequest.Doctor && request.login,
        )
        return source(endpoint, secret).use { observation ->
            executeConnected(request, endpoint, observation)
        }
    }

    private fun executeConnected(request: OnlineRequest, endpoint: Endpoint, observation: ObservationSource): Int {
        val timezoneCheck = validateTimezone(request, observation)
        return when (request) {
            is OnlineRequest.Doctor -> output.result(observation.info.toLiveJson(observation.timezone()))

            is OnlineRequest.Inspection -> inspect(observation, request)

            is OnlineRequest.CounterExport -> stores.counterCaptures(request.directory).use { store ->
                val manifest = exportCounters(
                    observation,
                    request.query,
                    CounterExportOptions(request.resume, request.maxChunks, "${endpoint.host}:${endpoint.port}"),
                    store,
                )
                output.result(
                    json.encodeToJsonElement(manifest.toResponse()),
                    manifest.executionComplete,
                    timezoneCheck = timezoneCheck,
                )
            }

            is OnlineRequest.CounterHistory -> {
                streamCounterHistory(observation, request.query) { output.counterHistoryEvent(it, timezoneCheck) }
                0
            }

            is OnlineRequest.Counters -> output.result(
                json.encodeToJsonElement(
                    realtimeCounters(observation, request.objHash, request.name).toDto(observation.info),
                ),
            )

            is OnlineRequest.Objects -> output.result(
                json.encodeToJsonElement(
                    observation.objects(request.date).map {
                        it.toDto()
                    },
                ),
            )

            is OnlineRequest.Profile -> profile(observation, request)

            is OnlineRequest.Search -> {
                observation.streamXLogs(
                    request.query,
                    request.maxPages,
                    request.includeText,
                    request.storageDate,
                ) {
                    output.event(it, timezoneCheck)
                }
                0
            }

            is OnlineRequest.Capture -> capture(observation, endpoint, request, timezoneCheck)
        }
    }

    private fun validateTimezone(request: OnlineRequest, observation: ObservationSource): QueryTimezoneCheck? =
        when (request) {
            is OnlineRequest.Search -> validateCollectorTimezone(
                request.query.timezone,
                request.query.from,
                request.query.to,
                observation.timezone(),
            )

            is OnlineRequest.Capture -> validateCollectorTimezone(
                request.query.timezone,
                request.query.from,
                request.query.to,
                observation.timezone(),
            )

            is OnlineRequest.CounterHistory -> validateCollectorTimezone(
                request.query.timezone,
                request.query.from,
                request.query.to,
                observation.timezone(),
            )

            is OnlineRequest.CounterExport -> validateCollectorTimezone(
                request.query.timezone,
                request.query.from,
                request.query.to,
                observation.timezone(),
            )

            else -> null
        }

    private fun inspect(observation: ObservationSource, request: OnlineRequest.Inspection): Int = when (request) {
        OnlineRequest.CollectorStatus -> output.result(
            observation.status().toLiveJson(observation.info, observation.timezone()),
        )

        is OnlineRequest.CollectorConfig -> output.result(
            json.encodeToJsonElement(collectorSettings(observation, request.key).toSettingsDto(observation.info)),
        )

        is OnlineRequest.AgentStatus -> output.result(
            json.encodeToJsonElement(observation.agentStatus(request.objHash).toDto(observation.info)),
        )

        is OnlineRequest.AgentConfig -> output.result(
            json.encodeToJsonElement(agentSettings(observation, request.objHash, request.key).toDto(observation.info)),
        )

        is OnlineRequest.AgentActiveRequests -> {
            val snapshot = observation.activeRequests(request.objHash, request.includeText)
            output.result(json.encodeToJsonElement(snapshot.toDto(observation.info)), snapshot.complete)
        }

        is OnlineRequest.AgentThreadDump -> output.result(
            json.encodeToJsonElement(observation.threadDump(request.objHash).toDto(observation.info)),
        )
    }

    private fun profile(source: ObservationSource, request: OnlineRequest.Profile): Int {
        val profile = source.profile(request.date, request.txid, request.includeText, includeStepDetails = true)
        val data = if (request.groupSql) {
            json.encodeToJsonElement(
                summarizeSql(profile, request.includeText).toDto(),
            )
        } else {
            profile.toLiveJson()
        }
        return output.result(data, profile.completeness != ProfileCompleteness.TRUNCATED)
    }

    private fun capture(
        source: ObservationSource,
        endpoint: Endpoint,
        request: OnlineRequest.Capture,
        timezoneCheck: QueryTimezoneCheck?,
    ): Int {
        val mode = when {
            request.includeProfiles -> CaptureMode.PROFILES
            request.includeServiceNames -> CaptureMode.SERVICE_NAMES
            else -> CaptureMode.TRANSACTIONS
        }
        val manifest = CaptureCancellation().use { cancellation ->
            val options = CaptureOptions(
                request.resume,
                request.maxPages,
                "${endpoint.host}:${endpoint.port}",
                request.includeText,
                request.maxTotalPages,
                cancellation::cancelled,
                mode,
            )
            if (request.resume && mode == CaptureMode.TRANSACTIONS) {
                resumeLegacyCapture(source, request.query, options, stores.captures(request.directory))?.let { legacy ->
                    return output.result(
                        json.encodeToJsonElement(legacy.toResponse()),
                        legacy.executionComplete,
                        xlogCapture = true,
                        timezoneCheck = timezoneCheck,
                    )
                }
            }
            captureEvidence(source, request.query, options, stores.evidence(request.directory))
        }
        val data = if (mode == CaptureMode.TRANSACTIONS) {
            json.encodeToJsonElement(manifest.toTransactionResponse())
        } else {
            json.encodeToJsonElement(manifest.toResponse())
        }
        return output.result(data, manifest.complete, xlogCapture = true, timezoneCheck = timezoneCheck)
    }
}
