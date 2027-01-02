package dev.scouterctl.adapters.collector

import dev.scouterctl.application.AgentObservations
import dev.scouterctl.application.ObservationSource
import dev.scouterctl.application.XLogObservations
import dev.scouterctl.application.collectorSettingValueIsVisible
import dev.scouterctl.core.CollectorStatus
import dev.scouterctl.core.CollectorTimezone
import dev.scouterctl.core.Endpoint
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.RuntimeSetting
import dev.scouterctl.core.ServerInfo
import scouter.lang.pack.MapPack
import scouter.lang.value.DecimalValue
import scouter.net.RequestCmd

class CollectorSource private constructor(private val transport: CollectorSession) :
    ObservationSource,
    XLogObservations by CollectorXLogs(transport),
    AgentObservations by CollectorAgents(transport) {
    override val info: ServerInfo get() = transport.info
    private val reportedTimezone by lazy {
        collectorOperation {
            decodeCollectorTimezone(
                transport.exchange(RequestCmd.SERVER_ENV),
                transport.exchange(RequestCmd.SERVER_TIME),
            )
        }
    }

    override fun timezone(): CollectorTimezone? = reportedTimezone

    companion object {
        fun connect(endpoint: Endpoint, password: String, clientVersion: String): CollectorSource =
            CollectorSource(CollectorSession.connect(endpoint, password, clientVersion))
    }

    override fun status(): CollectorStatus = collectorOperation {
        val pack = transport.exchange(RequestCmd.SERVER_STATUS).singleOrNull() as? MapPack
            ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Expected one Collector status response")
        fun number(key: String): Long = (pack.get(key) as? DecimalValue)?.value
            ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Invalid Collector status fields")
        val status = CollectorStatus(number("used"), number("total"), number("time"))
        if (status.usedHeapBytes < 0 || status.committedHeapBytes < status.usedHeapBytes ||
            status.serverTimeEpochMs < 0
        ) {
            throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Invalid Collector status values")
        }
        status
    }

    override fun settings(): List<RuntimeSetting> = collectorOperation {
        decodeRuntimeSettings(transport.exchange(RequestCmd.LIST_CONFIGURE_SERVER), ::collectorSettingValueIsVisible)
    }

    override fun close() = transport.close()
}
