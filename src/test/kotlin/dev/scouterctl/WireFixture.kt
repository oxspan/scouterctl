package dev.scouterctl

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import scouter.io.DataInputX
import scouter.io.DataOutputX
import scouter.lang.pack.MapPack
import scouter.lang.pack.ObjectPack
import scouter.lang.pack.Pack
import scouter.lang.pack.TextPack
import scouter.lang.pack.XLogPack
import scouter.lang.pack.XLogProfilePack
import scouter.lang.step.ApiCallStep
import scouter.lang.step.ApiCallStep2
import scouter.lang.step.HashedMessageStep
import scouter.lang.step.MessageStep
import scouter.lang.step.SocketStep
import scouter.lang.step.SqlStep3
import scouter.lang.step.Step
import scouter.lang.step.StepControl
import scouter.net.NetCafe
import scouter.net.RequestCmd
import scouter.net.TcpFlag
import java.io.EOFException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class Fault {
    ACTIVE_EMPTY,
    ACTIVE_PARTIAL,
    DIAGNOSTIC_ERROR,
    TIMEZONE_SEOUL,
    TIMEZONE_MISSING,
    TIMEZONE_INVALID,
    TIMEZONE_TYPE,
    TIMEZONE_TIME_TYPE,
    COUNTER_EXPORT,
    HISTORY_EMPTY,
    HISTORY_MALFORMED,
    HISTORY_TIME_TYPE,
    HISTORY_OUTSIDE,
    HISTORY_NAN,
    HISTORY_TARGET_DUPLICATE,
    COUNTER_MALFORMED,
    COUNTER_DUPLICATE,
    COUNTER_NAN,
    COUNTER_XML_DTD,
    COUNTER_EMPTY,
    COUNTER_CUSTOM,
    AGENT_OFFLINE,
    AGENT_NO_RESPONSE,
    AGENT_JVM_MALFORMED,
    AGENT_DUPLICATE,
    EMPTY_XLOG,
    EMPTY_CONTINUATION_ONCE,
    NONE,
    STATUS_MALFORMED,
    CONFIG_MALFORMED,
    CONFIG_DUPLICATE,
    CONFIG_INVALID_VISIBLE,
    CONFIG_INVALID_AGENT_TEXT,
    VERSION,
    AUTH,
    SESSION,
    MISSING_META,
    INVALID_META,
    STALLED_CURSOR,
    DISCONNECT,
    EMPTY_OBJECTS,
    SERVICE_ONLY,
    SERVICE_CONFLICT,
    SERVICE_DUPLICATE,
    STRUCTURAL_ONLY,
    MISSING_TEXT,
    EMPTY_TEXT,
    MANY_SQL,
    TEXT_WRONG_TYPE,
    TEXT_WRONG_HASH,
    TEXT_DUPLICATE,
    TEXT_PACK,
    TEXT_DISCONNECT,
    TEXT_SESSION,
    XLOG_MISSING,
    XLOG_WRONG_ID,
    PROFILE_NETWORK,
    PROFILE_TRUNCATED,
    PROFILE_OTHER_CONTROL,
    PROFILE_MANY_STEPS,
    PROFILE_REPEATED_SQL,
    PROFILE_MISSING,
    PROFILE_MISSING_ONCE,
    PROFILE_DISCONNECT,
    PROFILE_MALFORMED,
    TEXT_TIMEOUT,
}

class WireFixture(
    private val fault: Fault = Fault.NONE,
    private val expectedPassword: String? = null,
    private val collectorVersion: String = "2.21.3 test",
    private val xlogErrorHash: Int = 0,
    private val expectedXLogStorageDate: String = "20261101",
) : AutoCloseable {
    private val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
    val port: Int = server.localPort
    private val executor = Executors.newSingleThreadExecutor()
    private var sentEmptyContinuation = false
    private var serviceLookups = 0
    private var disconnected = false
    private var profileMissed = false
    private val releaseResponse = CountDownLatch(1)

    @Volatile private var state = FixtureState()

    internal fun diagnostics(): JsonObject {
        val observed = state
        return buildJsonObject {
            put("phase", observed.phase)
            put("command", observed.command)
            put("connections", observed.connections)
            put("requests", observed.requests)
            put("completedRequests", observed.completedRequests)
            put("responsePackets", observed.responsePackets)
            put("phaseElapsedMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - observed.changedAt))
            put("failure", observed.failure)
            put("listening", !server.isClosed)
        }
    }

    private fun phase(value: String) {
        state = state.copy(phase = value, changedAt = System.nanoTime())
    }
    private fun send(out: DataOutputX, pack: Pack) {
        phase("writing_packet")
        out.writeByte(TcpFlag.HasNEXT.toInt())
        out.writePack(pack)
        state = state.copy(responsePackets = state.responsePackets + 1)
    }

    private val future = executor.submit {
        try {
            serve()
        } catch (failure: Throwable) {
            state = state.copy(
                failure = when (failure) {
                    is SocketTimeoutException -> "socket_timeout"
                    is SocketException -> "socket_failure"
                    is EOFException -> "eof"
                    is IllegalStateException, is AssertionError -> "assertion"
                    else -> "other"
                },
            )
            phase("failed")
            throw failure
        }
    }

    private fun serve() {
        while (!server.isClosed) {
            phase("accepting")
            val socket = try {
                server.accept()
            } catch (_: SocketException) {
                break
            }
            state = state.copy(connections = state.connections + 1)
            socket.use {
                phase("reading_header")
                it.soTimeout = 5000
                val input = DataInputX(java.io.BufferedInputStream(it.getInputStream()))
                val output = DataOutputX(java.io.BufferedOutputStream(it.getOutputStream()))
                check(input.readInt() == NetCafe.TCP_CLIENT)
                serveCommands(input, output)
            }
        }
    }

    private fun serveCommands(input: DataInputX, output: DataOutputX) {
        try {
            val session = Session(input, output)
            while (session.respond()) {
                // Read the next command only after the response was flushed.
            }
        } catch (_: EOFException) {
            // Client closes its connection after each command invocation.
        }
    }

    private inner class Session(private val input: DataInputX, private val output: DataOutputX) {
        fun respond(): Boolean {
            phase("reading_command")
            val command = input.readText()
            state = state.copy(
                command = commandLabel(command),
                requests = state.requests + 1,
                responsePackets = 0,
            )
            phase("reading_request")
            input.readLong()
            if (command != RequestCmd.LOGIN && fault == Fault.SESSION) {
                output.writeByte(TcpFlag.INVALID_SESSION.toInt())
                output.flush()
                return false
            }
            val complete = when (command) {
                RequestCmd.TRANX_LOAD_TIME_GROUP_V2 -> sendPage()

                RequestCmd.TRANX_PROFILE -> sendProfile()

                RequestCmd.GET_TEXT_PACK -> sendDictionary()

                else -> {
                    respondToQuery(command)
                    true
                }
            }
            if (complete) {
                phase("flushing_response")
                output.writeByte(TcpFlag.NoNEXT.toInt())
                output.flush()
                state = state.copy(completedRequests = state.completedRequests + 1)
            }
            return complete
        }

        private fun commandLabel(command: String): String = when (command) {
            RequestCmd.LOGIN -> "login"
            RequestCmd.SERVER_STATUS -> "collector_status"
            RequestCmd.LIST_CONFIGURE_SERVER -> "collector_config"
            RequestCmd.LIST_CONFIGURE_WAS -> "agent_config"
            RequestCmd.OBJECT_ENV -> "agent_jvm"
            RequestCmd.OBJECT_LIST_REAL_TIME -> "objects"
            RequestCmd.TRANX_LOAD_TIME_GROUP_V2 -> "xlog_page"
            RequestCmd.TRANX_PROFILE -> "profile"
            RequestCmd.XLOG_READ_BY_TXID -> "xlog_context"
            RequestCmd.GET_TEXT_PACK -> "dictionary"
            else -> "unknown"
        }

        private fun respondToQuery(command: String) {
            when (command) {
                RequestCmd.LOGIN -> login()
                RequestCmd.SERVER_STATUS, RequestCmd.SERVER_ENV, RequestCmd.SERVER_TIME -> serverInfo(command)
                RequestCmd.GET_XML_COUNTER -> counterDefinitions()
                RequestCmd.OBJECT_LIST_LOAD_DATE -> historicalObjects()
                RequestCmd.COUNTER_PAST_TIME -> counterHistory()
                RequestCmd.COUNTER_REAL_TIME_OBJECT_ALL -> realtimeCounters()
                RequestCmd.LIST_CONFIGURE_SERVER, RequestCmd.LIST_CONFIGURE_WAS -> settings(command)
                RequestCmd.XLOG_READ_BY_TXID -> xlogContext()
                else -> agentQuery(command)
            }
        }

        private fun agentQuery(command: String) {
            when (command) {
                RequestCmd.OBJECT_ACTIVE_SERVICE_LIST -> activeServices()

                RequestCmd.OBJECT_THREAD_DUMP -> threadDump()

                RequestCmd.OBJECT_ENV -> environment()

                RequestCmd.OBJECT_LIST_REAL_TIME -> if (fault != Fault.EMPTY_OBJECTS) {
                    repeat(if (fault == Fault.AGENT_DUPLICATE) 2 else 1) {
                        send(
                            output,
                            ObjectPack().apply {
                                objHash = 42
                                objName = "/fixture"
                                objType = "java"
                                address = "private-address"
                                version = "2.8.1"
                                alive = fault != Fault.AGENT_OFFLINE
                            },
                        )
                    }
                }

                else -> error("Unexpected or unsafe command: $command")
            }
        }

        private fun serverInfo(command: String) {
            when (command) {
                RequestCmd.SERVER_STATUS -> send(
                    output,
                    MapPack().apply {
                        put("used", 1024L)
                        put("total", 4096L)
                        put("time", BASE_TIME)
                        if (fault == Fault.STATUS_MALFORMED) put("used", "private-status-value")
                    },
                )

                RequestCmd.SERVER_ENV -> send(
                    output,
                    MapPack().apply {
                        if (fault != Fault.TIMEZONE_MISSING) {
                            put(
                                "user.timezone",
                                when (fault) {
                                    Fault.TIMEZONE_SEOUL -> "Asia/Seoul"
                                    Fault.TIMEZONE_INVALID -> "private-invalid-zone"
                                    else -> "UTC"
                                },
                            )
                        }
                        if (fault == Fault.TIMEZONE_TYPE) put("user.timezone", 42L)
                        put("private.password", "private-zone-env-token")
                    },
                )

                RequestCmd.SERVER_TIME -> send(
                    output,
                    MapPack().apply {
                        put("time", BASE_TIME)
                        if (fault == Fault.TIMEZONE_TIME_TYPE) put("time", "private-time-value")
                    },
                )
            }
        }

        private fun login() {
            val request = input.readMapPack()
            val passwordMatches = expectedPassword == null ||
                request.getText("pass") == scouter.util.CipherUtil.sha256(expectedPassword)
            request.put("session", if (fault == Fault.AUTH || !passwordMatches) 0L else 123L)
            request.put("server_id", "fixture")
            request.put("type", "guest")
            request.put("version", if (fault == Fault.VERSION) "99.0.0 test" else collectorVersion)
            request.put("timezone", "Coordinated Universal Time")
            send(output, request)
        }

        private fun historicalObjects() {
            val storageDate = input.readMapPack().getText("date")
            if (fault != Fault.COUNTER_EXPORT) check(storageDate == "20260101")
            send(
                output,
                MapPack().apply {
                    val hashes = newList("objHash")
                    val names = newList("objName")
                    val types = newList("objType")
                    repeat(
                        if (fault == Fault.COUNTER_EXPORT && storageDate != "20260102") {
                            0
                        } else if (fault == Fault.HISTORY_TARGET_DUPLICATE) {
                            2
                        } else {
                            1
                        },
                    ) {
                        hashes.add(42L)
                        names.add("/historical-fixture")
                        types.add("java")
                    }
                },
            )
        }

        private fun counterHistory() {
            val request = input.readMapPack()
            check(request.getInt("objHash") == 42)
            if (fault != Fault.COUNTER_EXPORT) {
                check(request.getLong("stime") == 1767225600000L)
                check(request.getLong("etime") == 1767225659999L)
            }
            send(
                output,
                MapPack().apply {
                    val times = newList("time")
                    val values = newList("value")
                    if (fault == Fault.COUNTER_EXPORT) {
                        times.add(request.getLong("stime"))
                        values.add(9007199254740993L)
                        times.add(request.getLong("etime"))
                        values.add(0L)
                    } else if (fault != Fault.HISTORY_EMPTY && request.getText("counter") != "missing") {
                        times.add(1767225600000L)
                        values.add(9007199254740993L)
                        times.add(1767225610000L)
                        values.add(0L)
                        times.add(1767225630000L)
                        values.add("private-history-text")
                        times.add(1767225659999L)
                        values.add(scouter.lang.value.DoubleValue(2.5))
                        if (fault == Fault.HISTORY_MALFORMED) times.add(1767225601000L)
                        if (fault == Fault.HISTORY_TIME_TYPE) times.set(0, scouter.lang.value.TextValue("private-time"))
                        if (fault == Fault.HISTORY_OUTSIDE) {
                            times.set(0, scouter.lang.value.DecimalValue(1767225660000L))
                        }
                        if (fault == Fault.HISTORY_NAN) values.set(0, scouter.lang.value.DoubleValue(Double.NaN))
                    }
                },
            )
        }

        private fun realtimeCounters() {
            check(input.readMapPack().getInt("objHash") == 42)
            check(fault != Fault.AGENT_OFFLINE)
            send(
                output,
                MapPack().apply {
                    val keys = newList("counter")
                    val values = newList("value")
                    if (fault != Fault.COUNTER_EMPTY) {
                        keys.add("HeapUsed")
                        values.add(9007199254740993L)
                        keys.add("ProcCpu")
                        values.add(scouter.lang.value.FloatValue(0f))
                        keys.add("objHash")
                        values.add(42L)
                        keys.add("time")
                        values.add(BASE_TIME)
                        keys.add("pluginCounter")
                        values.add(scouter.lang.value.DoubleValue(2.5))
                        keys.add("pluginText")
                        values.add("private-counter-value")
                        if (fault == Fault.COUNTER_DUPLICATE) {
                            keys.add("HeapUsed")
                            values.add(7L)
                        }
                        if (fault == Fault.COUNTER_MALFORMED) keys.add("extra")
                        if (fault == Fault.COUNTER_NAN) values.set(1, scouter.lang.value.DoubleValue(Double.NaN))
                    }
                },
            )
        }

        private fun activeServices() {
            check(input.readMapPack().getInt("objHash") == 42)
            check(fault != Fault.AGENT_OFFLINE)
            send(
                output,
                MapPack().apply {
                    put("objHash", 42L)
                    if (fault != Fault.AGENT_NO_RESPONSE) {
                        val fields = listOf(
                            "id", "elapsed", "stat", "cpu", "txid", "service", "name", "ip", "sql", "login", "desc",
                        )
                            .associateWith { newList(it) }
                        if (fault != Fault.ACTIVE_EMPTY) {
                            fields.getValue("id").add(9007199254740993L)
                            fields.getValue("elapsed").add(1250L)
                            fields.getValue("stat").add("WAITING")
                            fields.getValue("cpu").add(37L)
                            fields.getValue("txid").add(scouter.util.Hexa32.toString32(Long.MIN_VALUE))
                            fields.getValue("service").add("/diagnostic/service")
                            fields.getValue("name").add("diagnostic-worker")
                            for (key in listOf("ip", "sql", "login", "desc")) fields.getValue(key).add("private-$key")
                        }
                        put("complete", fault != Fault.ACTIVE_PARTIAL)
                    }
                },
            )
        }

        private fun threadDump() {
            check(input.readMapPack().getInt("objHash") == 42)
            check(fault != Fault.AGENT_OFFLINE)
            if (fault != Fault.AGENT_NO_RESPONSE) {
                send(
                    output,
                    MapPack().apply {
                        if (fault == Fault.DIAGNOSTIC_ERROR) {
                            put("error", "private-attachment-error")
                        } else {
                            newList("threadDump").apply {
                                add("\"diagnostic-worker\" #42 WAITING")
                                add("    at java.lang.Object.wait(Native Method)")
                                add("    at example.Worker.await(Worker.java:12)")
                            }
                        }
                    },
                )
            }
        }

        private fun environment() {
            check(input.readMapPack().getInt("objHash") == 42)
            check(fault != Fault.AGENT_OFFLINE)
            if (fault != Fault.AGENT_NO_RESPONSE) {
                send(
                    output,
                    MapPack().apply {
                        put("java.version", "1.8.0_502")
                        put("java.vm.name", "OpenJDK 64-Bit Server VM")
                        put("os.name", "Linux")
                        put("os.arch", "amd64")
                        put("user.home", "/private/home")
                        put("work.dir", "/private/work")
                        put("secret.token", "private-token")
                        if (fault == Fault.AGENT_JVM_MALFORMED) put("java.version", 8L)
                    },
                )
            }
        }

        private fun settings(command: String) {
            val agent = command == RequestCmd.LIST_CONFIGURE_WAS
            if (agent) {
                check(input.readMapPack().getInt("objHash") == 42)
                check(fault != Fault.AGENT_OFFLINE)
            }
            if (!agent || fault != Fault.AGENT_NO_RESPONSE) {
                send(
                    output,
                    MapPack().apply {
                        settingKeys(agent)
                        settingValues(agent)
                        settingDefaults(agent)
                    },
                )
            }
        }

        private fun MapPack.settingKeys(agent: Boolean) {
            newList("key").apply {
                add("smtp_password")
                add(if (agent) "net_collector_tcp_port" else "net_tcp_listen_port")
                add("db_dir")
                if (fault == Fault.CONFIG_DUPLICATE) add("db_dir")
                if (agent) {
                    add("trace_sql_parameter_max_length")
                    add("profile_http_parameter_enabled")
                    add("profile_http_querystring_enabled")
                    add("net_collector_ip")
                    add("obj_name")
                    add("obj_type")
                }
            }
        }

        private fun MapPack.settingValues(agent: Boolean) {
            newList("value").apply {
                add("private-config-marker")
                add(6100L)
                add("/private/collector/data")
                if (fault == Fault.CONFIG_DUPLICATE) add("duplicate-private-marker")
                if (fault == Fault.CONFIG_INVALID_VISIBLE) {
                    set(1, scouter.lang.value.TextValue("private-visible-marker"))
                }
                if (agent) {
                    add(0L)
                    add(true)
                    add(true)
                    add("collector.example.test")
                    if (fault == Fault.CONFIG_INVALID_AGENT_TEXT) add(42L) else add("fixture")
                    add("java")
                }
            }
        }

        private fun MapPack.settingDefaults(agent: Boolean) {
            newList("default").apply {
                add("private-default-marker")
                add(6100L)
                if (fault != Fault.CONFIG_MALFORMED) add("/private/default")
                if (fault == Fault.CONFIG_DUPLICATE) add("duplicate-private-default")
                if (agent) {
                    add(20L)
                    add(false)
                    add(false)
                    add("127.0.0.1")
                    add("")
                    add("")
                }
            }
        }

        private fun xlogContext() {
            check(fault != Fault.STRUCTURAL_ONLY) { "Default profile must not fetch text context" }
            val request = input.readMapPack()
            check(request.getText("date") == "20261101")
            if (fault != Fault.XLOG_MISSING) {
                send(
                    output,
                    XLogPack().apply {
                        txid = if (fault == Fault.XLOG_WRONG_ID) 99L else request.getLong("txid")
                        service = 10
                        error = -789
                    },
                )
            }
        }

        private fun counterDefinitions() {
            send(
                output,
                MapPack().apply {
                    val xml = if (fault == Fault.COUNTER_XML_DTD) {
                        """<!DOCTYPE Counters [<!ENTITY secret SYSTEM "file:///private/counter-secret">]>""" +
                            "<Counters>&secret;</Counters>"
                    } else {
                        """<Counters><Familys><Family name="javaee"><Counter name="ProcCpu" disp="CPU" unit="%"/>
                    <Counter name="GcCount" unit="cnt"/><Counter name="HeapUsed" unit="MB"/></Family></Familys>
                    <Types><ObjectType name="java" family="javaee"/></Types></Counters>"""
                    }
                    put("default", scouter.lang.value.BlobValue(xml.toByteArray()))
                    if (fault == Fault.COUNTER_CUSTOM) {
                        val custom = """<Counters><Types><ObjectType name="java" family="javaee">""" +
                            """<Counter name="HeapUsed" disp="Custom heap" unit="bytes"/>""" +
                            "</ObjectType></Types></Counters>"
                        put("custom", scouter.lang.value.BlobValue(custom.toByteArray()))
                    }
                },
            )
        }

        private fun sendPage(): Boolean {
            val request = input.readMapPack()
            check(request.getText("date") == expectedXLogStorageDate)
            val txid = request.getLong("txid")
            val start = if (txid == 0L) 0 else ids.indexOf(txid) + 1
            check(start >= 0)
            if (start > 0) check(request.getLong("lastBucketTime") == BASE_TIME)
            if (fault == Fault.DISCONNECT && start > 0 && !disconnected) {
                disconnected = true
                return false
            }
            val empty = fault == Fault.EMPTY_XLOG ||
                (fault == Fault.EMPTY_CONTINUATION_ONCE && start > 0 && !sentEmptyContinuation)
            if (empty && start > 0) sentEmptyContinuation = true
            val end = if (empty) start else minOf(start + request.getInt("pageCount"), ids.size)
            sendRows(start, end)
            if (fault != Fault.MISSING_META) sendPageMetadata(empty, end)
            return true
        }

        private fun sendPageMetadata(empty: Boolean, end: Int) {
            val stalled = empty || fault == Fault.STALLED_CURSOR
            send(
                output,
                MapPack().apply {
                    put("hasMore", !empty && end < ids.size)
                    put("lastXLogTime", if (stalled) 0L else BASE_TIME)
                    put("lastTxid", if (stalled) 0L else ids[end - 1])
                    if (fault == Fault.INVALID_META) put("hasMore", "not-a-boolean")
                },
            )
        }

        private fun sendRows(start: Int, end: Int) {
            for (index in start until end) {
                send(
                    output,
                    XLogPack().apply {
                        this.txid = ids[index]
                        gxid = Long.MIN_VALUE + 1
                        caller = 9007199254740993L
                        sqlCount = 3
                        sqlTime = 13
                        apicallCount = 2
                        apicallTime = 17
                        cpu = if (index == 0) 7 else 0
                        objHash = 42
                        endTime = BASE_TIME + index
                        elapsed = 30
                        service = 10
                        if (index == 0) error = xlogErrorHash
                        text1 = "secret-token"
                        ipaddr = byteArrayOf(127, 0, 0, 1)
                    },
                )
            }
        }

        private fun sendProfile(): Boolean {
            check(fault != Fault.SERVICE_ONLY)
            val request = input.readMapPack()
            if (fault == Fault.PROFILE_DISCONNECT && request.getLong("txid") == ids.last() && !disconnected) {
                disconnected = true
                return false
            }
            val missing = request.getLong("txid") == ids[1] &&
                (fault == Fault.PROFILE_MISSING || (fault == Fault.PROFILE_MISSING_ONCE && !profileMissed))
            if (missing) {
                profileMissed = true
            } else {
                send(output, XLogProfilePack().apply { profile = profileBytes(request) })
            }
            return true
        }

        private fun sendDictionary(): Boolean {
            check(fault != Fault.STRUCTURAL_ONLY) { "Default profile must not query dictionaries" }
            val request = input.readMapPack()
            check(request.getText("date") == expectedXLogStorageDate)
            val type = request.getText("type")
            if (fault == Fault.SERVICE_ONLY) check(type == "service")
            val hashes = request.getList("hash")
            check(hashes.size() in 1..100)
            return when (fault) {
                Fault.TEXT_TIMEOUT -> {
                    phase("holding_response")
                    releaseResponse.await()
                    false
                }

                Fault.TEXT_DISCONNECT -> {
                    phase("closing_connection")
                    false
                }

                Fault.TEXT_SESSION -> {
                    output.writeByte(TcpFlag.INVALID_SESSION.toInt())
                    output.flush()
                    false
                }

                else -> {
                    if (fault == Fault.TEXT_PACK) send(output, MapPack()) else sendEntries(type, hashes)
                    true
                }
            }
        }

        private fun sendEntries(type: String, hashes: scouter.lang.value.ListValue) {
            for (i in 0 until hashes.size()) {
                val hash = hashes.getInt(i)
                val value = dictionaryValue(type, hash)
                val missingSql = fault == Fault.MISSING_TEXT && type == "sql" && hash == 456
                if (fault == Fault.EMPTY_TEXT || missingSql) {
                    continue
                }
                val pack = TextPack(
                    if (fault == Fault.TEXT_WRONG_TYPE) "method" else type,
                    if (fault == Fault.TEXT_WRONG_HASH) -999 else hash,
                    value,
                )
                send(output, pack)
                if (fault == Fault.TEXT_DUPLICATE) send(output, pack)
                if (fault == Fault.SERVICE_DUPLICATE) send(output, TextPack(type, hash, "/different"))
            }
        }

        private fun dictionaryValue(type: String, hash: Int): String = when (type) {
            "sql" -> if (fault == Fault.MANY_SQL) {
                "statement $hash"
            } else {
                when (hash) {
                    123 -> "select marker from fixture where id = ?"
                    456 -> "insert into fixture(id) values (?)"
                    else -> error("Unexpected SQL hash")
                }
            }

            "error" -> {
                check(hash == -789)
                "fixture duplicate key error"
            }

            "service" -> {
                check(hash == 10)
                if (fault == Fault.SERVICE_CONFLICT && serviceLookups++ > 0) "/other" else "/fixture<GET>"
            }

            else -> error("Unexpected dictionary type")
        }
    }

    private fun profileBytes(request: MapPack): ByteArray = when {
        fault == Fault.PROFILE_NETWORK -> networkProfile()
        fault == Fault.PROFILE_REPEATED_SQL -> repeatedSqlProfile()
        fault == Fault.PROFILE_TRUNCATED || fault == Fault.PROFILE_OTHER_CONTROL -> controlProfile()
        fault == Fault.PROFILE_MANY_STEPS -> manyStepsProfile()
        fault == Fault.PROFILE_MALFORMED && request.getLong("txid") == ids.last() -> byteArrayOf(127)
        fault == Fault.MANY_SQL -> manySqlProfile()
        else -> defaultProfile()
    }

    private fun networkProfile(): ByteArray = Step.toBytes(
        arrayOf(
            HashedMessageStep().apply {
                index = 0
                hash = 77
            },
            SqlStep3().apply {
                index = 1
                start_time = 350
                hash = 123
                elapsed = 7
            },
            SocketStep().apply {
                index = 2
                parent = 1
                start_time = 400
                elapsed = 25
                error = -510
                ipaddr = byteArrayOf(192.toByte(), 0, 2, 17)
                port = 443
            },
            ApiCallStep().apply {
                index = 3
                parent = 1
                start_time = 430
                elapsed = 180
                error = -519
                opt = 1
                address = "internal-target.example:9443"
            },
            ApiCallStep2().apply {
                index = 4
                parent = 1
                start_time = 650
                elapsed = 50
            },
            StepControl().apply {
                code = 7
                message = "private-control-message"
            },
        ),
    )

    private fun repeatedSqlProfile(): ByteArray = Step.toBytes(
        Array<Step>(3004) { number ->
            if (number < 4) {
                HashedMessageStep().apply {
                    index = number
                    hash = 77
                }
            } else {
                SqlStep3().apply {
                    index = number
                    hash = 123
                    elapsed = 2
                    error = if (number % 100 == 0) -789 else 0
                    param = "password=secret-token"
                }
            }
        },
    )

    private fun controlProfile(): ByteArray = Step.toBytes(
        arrayOf(
            SqlStep3().apply {
                index = 1
                hash = 123
                elapsed = 7
            },
            StepControl().apply {
                code = if (fault == Fault.PROFILE_TRUNCATED) 0 else 7
                message = " ** Profile Truncated ** "
            },
        ),
    )

    private fun manyStepsProfile(): ByteArray = Step.toBytes(
        Array(1001) { number ->
            SqlStep3().apply {
                index = number
                hash = 123
                elapsed = 1
            }
        },
    )

    private fun manySqlProfile(): ByteArray = Step.toBytes(
        Array(101) { number ->
            SqlStep3().apply {
                index = number
                hash = number
            }
        },
    )

    private fun defaultProfile(): ByteArray = Step.toBytes(
        arrayOf(
            MessageStep().apply {
                index = 1
                message = "password=secret-token"
            },
            SqlStep3().apply {
                index = 2
                hash = 123
                elapsed = 7
                error = 0
                updated = 1
                param = "password=secret-token"
            },
            SqlStep3().apply {
                index = 3
                hash = 456
                elapsed = 11
                error = -789
                updated = -3
                param = "password=secret-token"
            },
        ),
    )

    override fun close() {
        server.close()
        releaseResponse.countDown()
        try {
            future.get(10, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }
    }
    companion object {
        val ids = listOf(9223372036854775804L, 9223372036854775805L, 9223372036854775806L)
        const val BASE_TIME = 1793491200000L // 2026-11-01T00:00:00Z
    }
}

private data class FixtureState(
    val phase: String = "starting",
    val command: String = "none",
    val connections: Int = 0,
    val requests: Int = 0,
    val completedRequests: Int = 0,
    val responsePackets: Int = 0,
    val failure: String = "none",
    val changedAt: Long = System.nanoTime(),
)
