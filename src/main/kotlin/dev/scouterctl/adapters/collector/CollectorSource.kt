package dev.scouterctl.adapters.collector

import dev.scouterctl.application.AgentObservations
import dev.scouterctl.application.ObservationSource
import dev.scouterctl.application.collectorSettingValueIsVisible
import dev.scouterctl.core.ActiveRequests
import dev.scouterctl.core.AgentConfiguration
import dev.scouterctl.core.AgentStatus
import dev.scouterctl.core.AgentThreadDump
import dev.scouterctl.core.CollectorStatus
import dev.scouterctl.core.CollectorTimezone
import dev.scouterctl.core.CounterHistory
import dev.scouterctl.core.CounterHistoryQuery
import dev.scouterctl.core.CounterTarget
import dev.scouterctl.core.Cursor
import dev.scouterctl.core.DictionaryText
import dev.scouterctl.core.Endpoint
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.ObjectRecord
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.ProfileCompleteness
import dev.scouterctl.core.ProfileRecord
import dev.scouterctl.core.ProfileTransaction
import dev.scouterctl.core.Query
import dev.scouterctl.core.RealtimeCounters
import dev.scouterctl.core.RuntimeSetting
import dev.scouterctl.core.ServerInfo
import dev.scouterctl.core.XLogMetrics
import dev.scouterctl.core.XLogPage
import dev.scouterctl.core.XLogPageText
import dev.scouterctl.core.XLogRecord
import scouter.io.DataInputX
import scouter.io.DataOutputX
import scouter.lang.TextTypes
import scouter.lang.pack.MapPack
import scouter.lang.pack.ObjectPack
import scouter.lang.pack.Pack
import scouter.lang.pack.TextPack
import scouter.lang.pack.XLogPack
import scouter.lang.pack.XLogProfilePack
import scouter.lang.step.Step
import scouter.lang.step.StepControl
import scouter.lang.value.BooleanValue
import scouter.lang.value.DecimalValue
import scouter.net.NetCafe
import scouter.net.RequestCmd
import scouter.net.TcpFlag
import scouter.util.CipherUtil
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private const val SHORT_LENGTH_MARKER = 255
private const val INT_LENGTH_MARKER = 254
private const val MAX_BLOB_BYTES = 8_388_608
private const val MAX_RESPONSE_PACKS = 10001
private const val PROFILE_LIMIT = 1000L
private const val DICTIONARY_BATCH_SIZE = 100

class CollectorSource private constructor(private val transport: CollectorSession) :
    ObservationSource,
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
        fun connect(endpoint: Endpoint, password: String, clientVersion: String): CollectorSource = collectorOperation {
            val socket = Socket()
            var connected = false
            try {
                socket.connect(InetSocketAddress(endpoint.host, endpoint.port), endpoint.timeoutMs)
                socket.soTimeout = endpoint.timeoutMs
                val transport = CollectorSession(socket, clientVersion)
                transport.login(endpoint.user, password)
                val client = CollectorSource(transport)
                connected = true
                client
            } finally {
                if (!connected) socket.close()
            }
        }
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

    override fun page(query: Query, cursor: Cursor, includeText: Boolean, storageDate: LocalDate?): XLogPage =
        collectorOperation {
            query.validate()
            val partitionDate = storageDate?.format(DateTimeFormatter.BASIC_ISO_DATE) ?: query.date
            val request = MapPack().apply {
                put("date", partitionDate)
                put("stime", query.from)
                put("etime", query.to - 1)
                put("pageCount", query.pageSize.toLong())
                put("lastBucketTime", cursor.bucketTime)
                put("txid", cursor.txid.toLong())
                newList("objHash").add(query.objHash.toLong())
            }
            val packs = transport.exchange(RequestCmd.TRANX_LOAD_TIME_GROUP_V2, request)
            val meta = pageMetadata(packs)
            val records = packs.dropLast(1).map { decodeXLog(it, query) }
            if (records.size >
                query.pageSize
            ) {
                throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Page exceeds requested size")
            }
            val next = Cursor(meta.getLong("lastXLogTime"), meta.getLong("lastTxid").toString())
            val more = meta.getBoolean("hasMore")
            validateCursor(cursor, next, more, records.isEmpty())
            val text = if (includeText) {
                XLogPageText(
                    dictionary(partitionDate, TextTypes.SERVICE, records.map { it.serviceHash }),
                    dictionary(partitionDate, TextTypes.ERROR, records.map { it.errorHash }.filter { it != 0 }),
                )
            } else {
                null
            }
            XLogPage(records, next, more, text)
        }

    override fun profile(date: String, txid: Long, includeText: Boolean, includeStepDetails: Boolean): ProfileRecord =
        collectorOperation {
            val request = MapPack().apply {
                put("date", date)
                put("txid", txid)
                put("max", PROFILE_LIMIT)
            }
            val packs = transport.exchange(RequestCmd.TRANX_PROFILE, request)
            if (packs.isEmpty()) throw OperationFailure(ErrorCode.NOT_FOUND, "Profile unavailable")
            var truncated = false
            val steps = packs.flatMap {
                val p =
                    it as? XLogProfilePack ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Expected profile pack")
                (Step.toObjects(p.profile) ?: emptyArray()).map { step ->
                    if (step is StepControl && step.code == 0 &&
                        step.message == " ** Profile Truncated ** "
                    ) {
                        truncated = true
                    }
                    step.toProfileStep(includeStepDetails = includeStepDetails, includeText = includeText)
                }
            }
            val profile = ProfileRecord(
                txid.toString(),
                steps,
                completeness =
                if (truncated) ProfileCompleteness.TRUNCATED else ProfileCompleteness.UNKNOWN,
            )
            if (includeText) resolveText(date, profile) else profile
        }

    private fun resolveText(date: String, profile: ProfileRecord): ProfileRecord {
        val packs = transport.exchange(
            RequestCmd.XLOG_READ_BY_TXID,
            MapPack().apply {
                put("date", date)
                put("txid", profile.txid.toLong())
            },
        )
        val transaction = if (packs.isEmpty()) {
            null
        } else {
            val p = packs.singleOrNull() as? XLogPack
                ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Expected one transaction pack")
            if (p.txid.toString() != profile.txid) {
                throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Transaction identity differs from requested profile")
            }
            p
        }
        val sql = profile.steps.mapNotNull { it.sql }
        val statements = dictionary(date, TextTypes.SQL, sql.map { it.hash })
        val errors = dictionary(
            date,
            TextTypes.ERROR,
            (sql.map { it.errorHash } + listOfNotNull(transaction?.error)).filter { it != 0 },
        )
        val service = transaction?.let { dictionary(date, TextTypes.SERVICE, listOf(it.service)) }
        val targetNotice = if (profile.steps.any { it.details?.target != null }) {
            " Socket and API call targets are included when recorded and may contain sensitive addresses."
        } else {
            ""
        }
        return profile.copy(
            steps = profile.steps.map { step ->
                step.copy(
                    sql = step.sql?.let {
                        it.copy(
                            statement = DictionaryText(it.hash, statements[it.hash]),
                            error = if (it.errorHash == 0) null else DictionaryText(it.errorHash, errors[it.errorHash]),
                        )
                    },
                )
            },
            transaction = if (transaction == null) {
                ProfileTransaction("unavailable")
            } else {
                ProfileTransaction(
                    "available",
                    DictionaryText(transaction.service, service?.get(transaction.service)),
                    if (transaction.error == 0) null else DictionaryText(transaction.error, errors[transaction.error]),
                )
            },
            detail = "Service, SQL and error dictionary text included.$targetNotice Bind " +
                "fields and other free text omitted. Dictionary text may contain " +
                "sensitive values. Error text can include bound values or stored row " +
                "values.",
        )
    }

    override fun serviceNames(date: String, hashes: List<Int>): Map<Int, String> = collectorOperation {
        dictionary(date, TextTypes.SERVICE, hashes, omitConflicts = true)
    }

    private fun dictionary(
        date: String,
        type: String,
        hashes: List<Int>,
        omitConflicts: Boolean = false,
    ): Map<Int, String> {
        val conflicts = mutableSetOf<Int>()
        val result = mutableMapOf<Int, String>()
        hashes.distinct().chunked(DICTIONARY_BATCH_SIZE).forEach { batch ->
            val packs = transport.exchange(
                RequestCmd.GET_TEXT_PACK,
                MapPack().apply {
                    put("date", date)
                    put("type", type)
                    val requested = newList("hash")
                    batch.forEach { requested.add(it.toLong()) }
                },
            )
            packs.forEach {
                val p =
                    it as? TextPack ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Expected dictionary text pack")
                val invalidEntry = p.xtype != type || p.hash !in batch || p.text == null
                if (invalidEntry || (!omitConflicts && result.containsKey(p.hash))) {
                    throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Invalid dictionary response")
                }
                val previous = result.put(p.hash, p.text)
                if (previous != null && previous != p.text) conflicts.add(p.hash)
            }
        }
        conflicts.forEach(result::remove)
        return result
    }

    override fun close() = transport.close()
}

private class CollectorAgents(private val transport: CollectorSession) : AgentObservations {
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

private class CollectorSession(private val socket: Socket, private val clientVersion: String) : AutoCloseable {
    private val input = object : DataInputX(BufferedInputStream(socket.getInputStream())) {
        override fun readBlob(): ByteArray {
            val marker = readUnsignedByte()
            val length = when (marker) {
                SHORT_LENGTH_MARKER -> readUnsignedShort()
                INT_LENGTH_MARKER -> readInt()
                else -> marker
            }
            if (length !in
                0..MAX_BLOB_BYTES
            ) {
                throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Blob exceeds 8 MiB limit")
            }
            return read(length)
        }
    }
    private val output = DataOutputX(BufferedOutputStream(socket.getOutputStream()))
    private var session = 0L
    lateinit var info: ServerInfo
        private set
    fun login(user: String, password: String) {
        output.writeInt(NetCafe.TCP_CLIENT)
        output.flush()
        val request = MapPack().apply {
            put("id", user)
            put("pass", CipherUtil.sha256(password))
            put("version", "scouterctl/$clientVersion")
            put("hostname", "scouterctl")
            put("ip", socket.localAddress.hostAddress)
        }
        val reply = exchange(RequestCmd.LOGIN, request).singleOrNull() as? MapPack
            ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Expected one login response")
        session = reply.getLong("session")
        if (session == 0L) {
            throw OperationFailure(
                ErrorCode.AUTH_FAILED,
                "Collector authentication failed; check --user and " +
                    "SCOUTERCTL_PASSWORD with the Collector administrator",
            )
        }
        val version = reply.getText("version") ?: "unknown"
        requireSupportedCollector(version)
        info = ServerInfo(
            reply.getText("server_id") ?: "unknown",
            version,
            reply.getText("timezone") ?: "unknown",
            reply.getText("type") ?: "unknown",
        )
    }

    // Only typed read builders below may reach this private transport boundary.
    fun exchange(command: String, request: MapPack? = null): List<Pack> {
        output.writeText(command)
        output.writeLong(session)
        if (request != null) output.writePack(request)
        output.flush()
        val result = mutableListOf<Pack>()
        while (true) {
            when (input.readByte()) {
                TcpFlag.HasNEXT -> {
                    result.add(readResponsePack(result.size))
                }

                TcpFlag.NoNEXT -> return result

                TcpFlag.INVALID_SESSION -> throw OperationFailure(ErrorCode.AUTH_FAILED, "Collector session expired")

                else -> throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Unexpected response flag")
            }
        }
    }

    private fun readResponsePack(count: Int): Pack {
        if (count >=
            MAX_RESPONSE_PACKS
        ) {
            throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Response pack limit exceeded")
        }
        return input.readPack() ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Missing pack")
    }

    override fun close() = collectorOperation {
        socket.close()
    }
}

private fun pageMetadata(packs: List<Pack>): MapPack {
    val meta = packs.lastOrNull() as? MapPack
        ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "XLog page metadata missing")
    if (meta.get("hasMore") !is BooleanValue || meta.get("lastXLogTime") !is DecimalValue ||
        meta.get("lastTxid") !is DecimalValue
    ) {
        throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Invalid XLog page metadata")
    }
    return meta
}

private fun decodeXLog(pack: Pack, query: Query): XLogRecord {
    val p = pack as? XLogPack ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Expected XLog pack")
    if (p.objHash != query.objHash || p.endTime !in query.from until query.to) {
        throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "XLog outside requested scope")
    }
    return XLogRecord(
        p.txid.toString(), p.gxid.toString(), p.caller.toString(), p.endTime,
        p.objHash, p.service, p.elapsed, p.error,
        XLogMetrics(p.sqlCount, p.sqlTime, p.apicallCount, p.apicallTime, p.cpu),
    )
}

private fun validateCursor(cursor: Cursor, next: Cursor, more: Boolean, empty: Boolean) {
    val missingCursor = next.bucketTime == 0L || next.txid == "0"
    val stalled = missingCursor || next == cursor
    if (more && (empty || stalled)) {
        throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Non-advancing XLog cursor")
    }
    if (empty && cursor != Cursor() && next == Cursor()) {
        throw OperationFailure(
            ErrorCode.PROTOCOL_ERROR,
            "Collector ended XLog results unexpectedly after reporting more records",
        )
    }
}
