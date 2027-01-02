package dev.scouterctl.adapters.collector

import dev.scouterctl.application.AgentObservations
import dev.scouterctl.core.ActiveRequests
import dev.scouterctl.core.AgentConfiguration
import dev.scouterctl.core.AgentStatus
import dev.scouterctl.core.AgentThreadDump
import dev.scouterctl.core.CounterHistory
import dev.scouterctl.core.CounterHistoryQuery
import dev.scouterctl.core.CounterTarget
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.ObjectRecord
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.RealtimeCounters
import scouter.lang.pack.MapPack
import scouter.lang.pack.ObjectPack
import scouter.net.RequestCmd

internal class CollectorAgents(private val transport: CollectorSession) : AgentObservations {
    private val agents = AgentRequests(transport::exchange)

    override fun agentStatus(objHash: Int): AgentStatus = collectorOperation { agents.status(objHash) }

    override fun agentSettings(objHash: Int): AgentConfiguration = collectorOperation { agents.settings(objHash) }

    override fun activeRequests(objHash: Int, includeText: Boolean): ActiveRequests = collectorOperation {
        agents.activeRequests(objHash, includeText)
    }

    override fun threadDump(objHash: Int): AgentThreadDump = collectorOperation { agents.threadDump(objHash) }

    override fun counterHistory(query: CounterHistoryQuery): CounterHistory = collectorOperation {
        val target = decodeCounterTarget(query.objHash, datedObjects(query.date))
        val metadata = transport.exchange(RequestCmd.GET_XML_COUNTER)
        val response = transport.exchange(
            RequestCmd.COUNTER_PAST_TIME,
            MapPack().apply {
                put("objHash", query.objHash.toLong())
                put("counter", query.counter)
                put("stime", query.from)
                put("etime", query.to - 1)
            },
        )
        decodeCounterHistory(query, target, metadata, response)
    }

    override fun realtimeCounters(objHash: Int): RealtimeCounters = collectorOperation {
        val agent = agents.identity(objHash)
        val metadata = transport.exchange(RequestCmd.GET_XML_COUNTER)
        val values = if (agent.alive) {
            transport.exchange(
                RequestCmd.COUNTER_REAL_TIME_OBJECT_ALL,
                MapPack().apply { put("objHash", objHash.toLong()) },
            )
        } else {
            emptyList()
        }
        decodeCounters(agent, metadata, values)
    }

    private fun datedObjects(date: String): List<CounterTarget> = decodeDatedObjects(
        transport.exchange(
            RequestCmd.OBJECT_LIST_LOAD_DATE,
            MapPack().apply {
                put("date", date)
            },
        ),
    )

    override fun objects(date: String?): List<ObjectRecord> = collectorOperation {
        if (date != null) {
            return@collectorOperation datedObjects(date).map {
                ObjectRecord(transport.info.serverId, it.objHash, it.objName, it.objType, alive = false)
            }
        }
        transport.exchange(RequestCmd.OBJECT_LIST_REAL_TIME).map {
            val p = it as? ObjectPack ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Expected object pack")
            ObjectRecord(transport.info.serverId, p.objHash, p.objName ?: "", p.objType ?: "", p.alive)
        }
    }
}
