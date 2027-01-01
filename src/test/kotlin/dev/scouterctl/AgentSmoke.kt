package dev.scouterctl

import dev.scouterctl.adapters.collector.CollectorSource
import dev.scouterctl.adapters.files.EvidenceStore
import dev.scouterctl.adapters.serialization.EvidenceRecordDto
import dev.scouterctl.adapters.serialization.XLogRecordDto
import dev.scouterctl.adapters.serialization.json
import dev.scouterctl.adapters.serialization.toDto
import dev.scouterctl.adapters.serialization.toModel
import dev.scouterctl.bootstrap.BuildInfo
import dev.scouterctl.core.AgentJvmAvailability
import dev.scouterctl.core.Cursor
import dev.scouterctl.core.Endpoint
import dev.scouterctl.core.Query
import dev.scouterctl.core.XLogRecord
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import scouter.util.CipherUtil
import scouter.util.HashUtil
import java.net.DatagramSocket
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.TimeUnit

/** End-to-end HTTP -> real javaagent -> Collector -> packaged CLI, without synthetic telemetry. */
fun main(args: Array<String>) {
    val upstream = Path.of(args.first()).toAbsolutePath().normalize()
    val options = args.drop(1)
    val hostCounters = options == listOf("--host-counters")
    val diagnostics = options == listOf("--diagnostics-only")
    val work = Files.createTempDirectory("scouterctl-agent-smoke-")
    Files.createDirectory(work.resolve("conf"))
    val port = ServerSocket(0).use { it.localPort }
    val udp = DatagramSocket(0).use { it.localPort }
    val password = UUID.randomUUID().toString()
    configureAgentFixture(work, port, udp, password, hostCounters)
    val java = Path.of(System.getProperty("java.home"), "bin/java").toString()
    val launcher = AgentCollector(work, upstream, java)
    var collector = launcher.start()
    var service: Process? = null
    var host: Process? = null
    println("Evidence: $work")
    try {
        val endpoint = Endpoint("127.0.0.1", port, "poc", 1500)
        awaitCollectorLogin("Collector login", endpoint, password)
        if (hostCounters) {
            host = startHost(work, port, udp, launcher.collectorJava)
        }
        service = startTestService(upstream, work, java, diagnostics)
        eventually("HTTP service startup") { Files.exists(work.resolve("http-port")) }
        val httpPort = Files.readString(work.resolve("http-port")).trim().toInt()
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build().use { http ->
            fun request(route: String) = HttpRequest.newBuilder(URI("http://127.0.0.1:$httpPort$route"))
                .timeout(Duration.ofSeconds(10)).GET().build()
            check(http.send(request("/health"), HttpResponse.BodyHandlers.ofString()).statusCode() == 200)
            val objectHash = discoverAgent(endpoint, password)
            when {
                hostCounters -> verifyHostCounters(work, endpoint, password, objectHash, httpPort)

                options == listOf("--counter-history-only") -> {
                    CounterHistoryCheck(work, endpoint, password, objectHash, httpPort).verify(
                        stopService = { stopFixtureProcess(checkNotNull(service)) },
                        stopCollector = { stopFixtureProcess(collector) },
                        startCollector = {
                            collector = launcher.start()
                            awaitCollectorLogin("Collector restart", endpoint, password)
                        },
                    )
                }

                options == listOf("--counter-only") -> {
                    verifyRealtimeCounters(work, endpoint, password, objectHash, httpPort)
                }

                options == listOf("--inspection-only") -> {
                    awaitAgentJvm(endpoint, password, objectHash)
                    verifyAgentInspection(work, endpoint, password, objectHash)
                }

                diagnostics -> verifyAgentDiagnostics(work, endpoint, password, objectHash, httpPort)

                else -> AgentTraffic(work, endpoint, password, objectHash).verify(http, ::request)
            }
        }
    } finally {
        stopAgentFixture(work, service, host, collector)
    }
}

private class AgentCollector(private val work: Path, upstream: Path, java: String) {
    val collectorJava = System.getenv("SCOUTER_COLLECTOR_JAVA") ?: java
    private val cp = System.getenv("SCOUTER_COLLECTOR_CLASSPATH") ?: listOf(
        upstream.resolve("scouter.server/target/scouter-server-2.21.3.jar"),
        upstream.resolve("scouter.common/target/scouter-common-2.21.3.jar"),
        upstream.resolve("scouter.server/target/lib/*"),
    ).joinToString(":")
    fun start() = ProcessBuilder(
        collectorJava,
        "-Xmx256m",
        "-Duser.timezone=UTC",
        "-cp",
        cp,
        "scouter.server.Main",
    ).directory(work.toFile())
        .redirectErrorStream(true)
        .redirectOutput(ProcessBuilder.Redirect.appendTo(work.resolve("collector.log").toFile()))
        .start()
}

private fun awaitCollectorLogin(label: String, endpoint: Endpoint, password: String) {
    eventually(label) {
        CollectorSource.connect(endpoint, password, BuildInfo.version).use {
            it.info.serverId == "scouterctl-agent-smoke"
        }
    }
}

internal fun eventually(label: String, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
    var lastFailure: Exception? = null
    while (System.nanoTime() < deadline) {
        try {
            if (predicate()) return
        } catch (error: Exception) {
            lastFailure = error
        }
        Thread.sleep(100)
    }
    throw IllegalStateException("Timed out waiting for $label", lastFailure)
}

private fun startHost(work: Path, port: Int, udp: Int, collectorJava: String): Process {
    val home = Files.createDirectory(work.resolve("host"))
    Files.writeString(
        home.resolve("host.conf"),
        """
        net_collector_ip=127.0.0.1
        net_collector_tcp_port=$port
        net_collector_udp_port=$udp
        obj_name=scouterctl-host-fixture
        counter_object_registry_path=${work.resolve("registry")}
        log_dir=${home.resolve("logs")}
        """.trimIndent(),
    )
    val hostJar =
        System.getenv("SCOUTER_HOST_JAR") ?: error("Set SCOUTER_HOST_JAR to the matching official Host Agent JAR")
    val hostJava = System.getenv("SCOUTER_HOST_JAVA") ?: collectorJava
    return ProcessBuilder(
        hostJava,
        "-Xmx128m",
        "-Duser.timezone=UTC",
        "-Dscouter.config=${home.resolve("host.conf")}",
        "-cp",
        hostJar,
        "scouter.boot.Boot",
        home.resolve("lib").toString(),
    )
        .directory(home.toFile()).redirectErrorStream(true).redirectOutput(work.resolve("host.log").toFile()).start()
}

private fun startTestService(upstream: Path, work: Path, java: String, diagnostics: Boolean): Process {
    val agentSource = System.getenv("SCOUTER_AGENT_JAR")?.let(Path::of)
        ?: upstream.resolve("scouter.agent.java/target/scouter.agent.jar")
    check(Files.isRegularFile(agentSource)) { "Build Java 21 agent first: $agentSource" }
    val agent = Files.copy(agentSource, work.resolve("scouter.agent.jar"))
    val serviceJava = System.getenv("SCOUTER_SERVICE_JAVA") ?: java
    val serviceClasspath = System.getenv("SCOUTER_SERVICE_CLASSPATH") ?: System.getProperty("java.class.path")
    return ProcessBuilder(
        serviceJava,
        "-Xmx128m",
        "-Duser.timezone=UTC",
        "-Djdk.attach.allowAttachSelf=$diagnostics",
        "-javaagent:$agent",
        "-Dscouter.config=${work.resolve("agent.conf")}", "-cp", serviceClasspath,
        "dev.scouterctl.fixture.TestServiceKt", work.resolve("http-port").toString(),
    )
        .directory(work.toFile()).redirectErrorStream(true).redirectOutput(work.resolve("service.log").toFile()).start()
}

private fun stopFixtureProcess(process: Process) {
    process.destroy()
    if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
    check(!process.isAlive) { "Fixture process did not stop" }
}

private fun discoverAgent(endpoint: Endpoint, password: String): Int {
    var objectHash = 0
    eventually("instrumented object discovery") {
        CollectorSource.connect(endpoint, password, BuildInfo.version).use { source ->
            source.objects().singleOrNull { it.objName.endsWith("/scouterctl-fixture") && it.alive }
                ?.also { objectHash = it.objHash } != null
        }
    }
    return objectHash
}

private class AgentTraffic(
    private val work: Path,
    private val endpoint: Endpoint,
    private val password: String,
    private val objectHash: Int,
) {
    fun verify(http: HttpClient, request: (String) -> HttpRequest) {
        val port = endpoint.port
        val from = System.currentTimeMillis()
        val expected = linkedMapOf("/poc/ok" to 18, "/poc/slow" to 6, "/poc/error" to 6, "/poc/sql" to 6)
        sendRequests(http, request, expected)
        val httpCompletedAt = System.currentTimeMillis() + 1
        val date = Instant.ofEpochMilli(from).atZone(ZoneOffset.UTC)
            .toLocalDate().format(DateTimeFormatter.BASIC_ISO_DATE)
        val to = awaitPersistence(date, from, httpCompletedAt)
        val cli = AgentCli(work, port, password)
        cli.run("doctor", listOf("doctor"))
        cli.run("objects", listOf("object", "list"))
        val window = listOf(
            "--date", date,
            "--from", Instant.ofEpochMilli(from).toString(),
            "--to", Instant.ofEpochMilli(to).toString(),
            "--timezone", "UTC", "--object-hash", objectHash.toString(), "--page-size", "5",
        )
        val events = cli.run("xlogs", listOf("xlog", "search") + window)
        val rows = events.filter { it["type"]?.jsonPrimitive?.content == "record" }
            .map { json.decodeFromJsonElement<XLogRecordDto>(it["data"]!!).toModel() }
        verifyAgentRows(rows, expected)
        val boundaryRows = verifyAgentWindows(cli, window, rows)
        verifyAgentProfiles(cli, date, expected.keys, rows)
        val captureArgs = listOf("capture", "--directory", work.resolve("capture").toString()) + window
        cli.run("capture-first", captureArgs + listOf("--max-pages", "2"), 8)
        cli.run("capture-resume", captureArgs + listOf("--resume", "--max-pages", "40"))
        val manifest = EvidenceStore(work.resolve("capture")).loadTransactions()
        val captured = manifest.pages.flatMap { Files.readAllLines(work.resolve("capture").resolve(it.name)) }
            .map { json.decodeFromString<EvidenceRecordDto>(it).toModel().xlog }
        check(manifest.executionComplete && captured == rows)
        AgentCli(work, port, "invalid-fixture-password").run("wrong-password", listOf("doctor"), 3)
        verifyPrivacy()
        Files.writeString(
            work.resolve("summary.json"),
            buildJsonObject {
                put("requests", 36)
                put("uniqueXLogs", rows.size)
                put("captured", captured.size)
                put("pages", manifest.pages.size)
                put("errors", rows.count { it.errorHash != 0 })
                put("methodAndJdbcProfiles", true)
                put("credentialsAndBindExcluded", true)
                put("receivedAfterHttpCompletion", rows.count { it.endTime >= httpCompletedAt })
                put("halfOpenBoundaryRecords", boundaryRows.size)
                put("emptyQueryComplete", true)
                put("agentJvm", Files.readString(work.resolve("http-port.java-version")))
                put("collectorVersion", manifest.source.version)
            }.toString(),
        )
        println(
            "PASS: 36 real HTTP requests, 36 unique XLogs, 6 errors, slow timings, " +
                "method/JDBC profiles, 8-page capture/resume, auth failure, redaction",
        )
    }

    private fun awaitPersistence(date: String, from: Long, httpCompletedAt: Long): Long {
        var to = httpCompletedAt
        eventually("all 36 agent-generated XLogs persisted") {
            to = System.currentTimeMillis() + 1
            CollectorSource.connect(endpoint, password, BuildInfo.version).use {
                val observed = it.page(Query(date, from, to, "UTC", objectHash, 100), Cursor()).records
                Files.writeString(
                    work.resolve("ingestion-observed.json"),
                    json.encodeToString(observed.map { it.toDto() }),
                )
                observed.size == 36
            }
        }
        return to
    }

    private fun sendRequests(http: HttpClient, request: (String) -> HttpRequest, expected: Map<String, Int>) {
        val requests = expected.flatMap { (route, count) -> List(count) { route } }.map { route ->
            route to http.sendAsync(request(route), HttpResponse.BodyHandlers.ofString())
        }
        requests.forEach { (route, response) ->
            val result = response.get(15, TimeUnit.SECONDS)
            val expectedStatus = if (route == "/poc/error") 500 else 200
            check(result.statusCode() == expectedStatus) { "Unexpected HTTP outcome for $route" }
        }
    }

    private fun verifyPrivacy() {
        val files = Files.list(work).use { paths -> paths.filter { it.toString().endsWith(".jsonl") }.toList() }
        check(
            files.all { file ->
                listOf(password, CipherUtil.sha256(password), "private-bind-marker", "fixture-error-marker")
                    .none { Files.readString(file).contains(it) }
            },
        )
    }
}

private fun verifyAgentRows(rows: List<XLogRecord>, expected: Map<String, Int>) {
    check(rows.size == 36 && rows.map { it.txid }.toSet().size == 36)
    expected.forEach { (route, count) ->
        check(rows.count { it.serviceHash == HashUtil.hash(route) } == count) { "Wrong count for $route" }
    }
    check(rows.filter { it.serviceHash == HashUtil.hash("/poc/slow") }.all { it.elapsed >= 180 })
    check(rows.all { (it.errorHash != 0) == (it.serviceHash == HashUtil.hash("/poc/error")) })
}

private fun verifyAgentWindows(cli: AgentCli, window: List<String>, rows: List<XLogRecord>): List<XLogRecord> {
    val boundary = rows.minOf { it.endTime }
    val boundaryWindow = window.toMutableList().apply {
        set(indexOf("--from") + 1, Instant.ofEpochMilli(boundary).toString())
        set(indexOf("--to") + 1, Instant.ofEpochMilli(boundary + 1).toString())
    }
    val boundaryRows = cli.run("xlogs-boundary", listOf("xlog", "search") + boundaryWindow)
        .filter { it["type"]?.jsonPrimitive?.content == "record" }
        .map { json.decodeFromJsonElement<XLogRecordDto>(it["data"]!!).toModel() }
    check(boundaryRows == rows.filter { it.endTime == boundary })
    val emptyWindow = window.toMutableList().apply { set(indexOf("--object-hash") + 1, "0") }
    val empty = cli.run("xlogs-empty", listOf("xlog", "search") + emptyWindow)
    check(empty.map { it["type"]!!.jsonPrimitive.content } == listOf("start", "complete"))
    return boundaryRows
}

private fun verifyAgentProfiles(cli: AgentCli, date: String, routes: Set<String>, rows: List<XLogRecord>) {
    for (route in routes) {
        val row = rows.first { it.serviceHash == HashUtil.hash(route) }
        val event = cli.run(
            "profile-${route.substringAfterLast('/')}",
            listOf("profile", "get", "--date", date, "--txid", row.txid),
        ).single()
        val profile = decodeLiveProfile(event["data"]!!)
        check(profile.steps.any { it.type.startsWith("METHOD") }) { "Missing method instrumentation: $route" }
        if (route ==
            "/poc/sql"
        ) {
            check(profile.steps.any { it.type.startsWith("SQL") }) { "Missing JDBC instrumentation" }
        }
    }
}

private fun stopAgentFixture(work: Path, service: Process?, host: Process?, collector: Process) {
    for (process in listOfNotNull(service, host, collector)) {
        process.destroy()
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            process.waitFor(5, TimeUnit.SECONDS)
        }
        check(!process.isAlive) { "Fixture process did not stop" }
    }
    Files.deleteIfExists(work.resolve("conf/account.xml"))
    Files.writeString(
        work.resolve("teardown.json"),
        buildJsonObject {
            put("collectorPid", collector.pid())
            put("collectorStopped", !collector.isAlive)
            put("servicePid", service?.pid())
            put("serviceStopped", service?.isAlive != true)
            put("hostPid", host?.pid())
            put("hostStopped", host?.isAlive != true)
        }.toString(),
    )
    println("Fixture processes stopped")
}

private fun awaitAgentJvm(endpoint: Endpoint, password: String, objectHash: Int) {
    eventually("Agent JVM response") {
        CollectorSource.connect(endpoint, password, BuildInfo.version).use {
            it.agentStatus(objectHash).jvmAvailability == AgentJvmAvailability.AVAILABLE
        }
    }
}

private fun configureAgentFixture(work: Path, port: Int, udp: Int, password: String, hostCounters: Boolean) {
    Files.writeString(
        work.resolve("conf/account.xml"),
        "<Accounts><Account id=\"poc\" pass=\"${CipherUtil.sha256(
            password,
        )}\" group=\"guest\"><Email></Email></Account></Accounts>",
    )
    Files.writeString(
        work.resolve("conf/scouter.conf"),
        """
        net_tcp_listen_ip=127.0.0.1
        net_tcp_listen_port=$port
        net_udp_listen_ip=127.0.0.1
        net_udp_listen_port=$udp
        net_http_server_enabled=false
        net_http_api_enabled=false
        server_id=scouterctl-agent-smoke
        db_dir=${work.resolve("database")}
        log_dir=${work.resolve("logs")}
        mgr_purge_enabled=false
        """.trimIndent(),
    )
    Files.writeString(
        work.resolve("agent.conf"),
        """
        net_collector_ip=127.0.0.1
        net_collector_tcp_port=$port
        net_collector_udp_port=$udp
        obj_name=scouterctl-fixture
        obj_host_name=scouterctl-test
        log_dir=${work.resolve("agent-logs")}
        hook_service_patterns=dev.scouterctl.fixture.TestService.execute
        hook_service_name_use_1st_string_enabled=true
        hook_method_patterns=dev.scouterctl.fixture.TestWork.work
        hook_jdbc_pstmt_classes=org.h2.jdbc.JdbcPreparedStatement
        hook_jdbc_stmt_classes=org.h2.jdbc.JdbcStatement
        hook_jdbc_rs_classes=org.h2.jdbc.JdbcResultSet
        trace_auto_service_enabled=false
        trace_sampling_enabled=false
        profile_step_max_count=1000
        """.trimIndent(),
    )
    if (hostCounters) {
        Files.createDirectory(work.resolve("registry"))
        Files.writeString(
            work.resolve("agent.conf"),
            "\ncounter_object_registry_path=${work.resolve("registry")}\n",
            java.nio.file.StandardOpenOption.APPEND,
        )
    }
}
