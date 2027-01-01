package dev.scouterctl

import dev.scouterctl.adapters.collector.CollectorSource
import dev.scouterctl.adapters.serialization.XLogRecordDto
import dev.scouterctl.adapters.serialization.json
import dev.scouterctl.adapters.serialization.toDto
import dev.scouterctl.adapters.serialization.toModel
import dev.scouterctl.bootstrap.BuildInfo
import dev.scouterctl.core.Cursor
import dev.scouterctl.core.Endpoint
import dev.scouterctl.core.ProfileRecord
import dev.scouterctl.core.Query
import dev.scouterctl.core.XLogRecord
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.apache.catalina.util.ServerInfo
import org.springframework.boot.SpringBootVersion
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

/** Spring MVC -> Servlet hook -> real JDBC instrumentation -> Collector -> packaged CLI. */
fun main(args: Array<String>) {
    val upstream = Path.of(args.first()).toAbsolutePath().normalize()
    val work = Files.createTempDirectory("scouterctl-spring-smoke-")
    val offline = SpringOfflineCheck(work)
    val comparison = SpringComparisonCheck(work)
    Files.createDirectory(work.resolve("conf"))
    val port = ServerSocket(0).use { it.localPort }
    val udp = DatagramSocket(0).use { it.localPort }
    val password = UUID.randomUUID().toString()
    configureSpringFixture(work, port, udp, password)
    val java = Path.of(System.getProperty("java.home"), "bin/java").toString()
    val startCollector = springCollectorLauncher(work, upstream, java)
    var collector = startCollector()
    var service: Process? = null
    println("Evidence: $work")
    try {
        val endpoint = Endpoint("127.0.0.1", port, "poc", 1500)
        awaitSpring("Collector login") {
            CollectorSource.connect(endpoint, password, BuildInfo.version).use {
                it.info.serverId ==
                    "scouterctl-spring-smoke"
            }
        }
        if ("--inspection-only" in args) {
            verifyCollectorInspection(work, endpoint, password)
            return
        }
        verifyInitialConnection(work, endpoint, password)
        service = startSpringService(upstream, java, work)
        awaitSpring("Spring Boot and database ready; see service.log") { Files.exists(work.resolve("http-port")) }
        val httpPort = Files.readString(work.resolve("http-port")).trim().toInt()
        val objectHash = discoverSpringAgent(endpoint, password)
        val observation = observeSpring(work, endpoint, password, httpPort, objectHash)
        val (cli, window, rows) = observation
        if (args.drop(1) == listOf("--recovery")) {
            SpringRecoveryCheck(work, port, password, httpPort, observation).verify(
                stopCollector = { stopSpringCollector(collector) },
                restartCollector = {
                    collector = startCollector()
                    awaitSpring("Collector login after restart") {
                        CollectorSource.connect(endpoint, password, BuildInfo.version).use {
                            it.info.serverId ==
                                "scouterctl-spring-smoke"
                        }
                    }
                },
            )
        }
        offline.capture(cli, window)
        comparison.capture(cli, httpPort, objectHash)
        verifySpringPrivacy(work, password)
        writeSpringReport(work, rows.size, observation.profileCount)
    } finally {
        stopSpringFixture(work, service, collector)
    }
    offline.verify()
    comparison.verify()
}

private fun awaitSpring(label: String, predicate: () -> Boolean) {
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

private fun exerciseRoutes(work: Path, httpPort: Int, expected: Map<String, Int>) {
    val outcomes = mutableListOf<JsonObject>()
    HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build().use { http ->
        expected.forEach { (route, status) ->
            repeat(3) {
                val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$httpPort$route"))
                    .timeout(Duration.ofSeconds(10)).GET().build()
                val response = http.send(request, HttpResponse.BodyHandlers.ofString())
                check(response.statusCode() == status) { "$route: HTTP ${response.statusCode()}, expected $status" }
                if (route == "/poc/sql") check(response.body() == "private-bind-marker")
                outcomes += buildJsonObject {
                    put("route", route)
                    put("status", response.statusCode())
                }
            }
        }
    }
    Files.writeString(work.resolve("http-outcomes.json"), json.encodeToString(outcomes))
}

private fun verifyProfiles(
    cli: AgentCli,
    date: String,
    expected: Map<String, Int>,
    rows: List<XLogRecord>,
): List<JsonObject> {
    val verified = mutableListOf<JsonObject>()
    val textCheck = SpringProfileTextCheck(cli, date)
    val transactionErrors = expected.mapValues { it.value == 500 } + ("/error" to false)
    transactionErrors.forEach { (route, expectedError) ->
        val serviceName = if (route == "/error") route else "$route<GET>"
        val matching = rows.filter { it.serviceHash == HashUtil.hash(serviceName) }
        val expectedCount = if (route == "/error") 6 else 3
        check(matching.size == expectedCount) { "Expected $expectedCount Servlet transactions for $route: $matching" }
        matching.forEachIndexed { index, row ->
            check((row.errorHash != 0) == expectedError) { "$route error flag: ${row.errorHash}" }
            val event = cli.run(
                "profile-${route.substringAfterLast('/')}-${index + 1}",
                listOf("profile", "get", "--date", date, "--txid", row.txid),
            ).single()
            val profile = decodeLiveProfile(event["data"]!!)
            check(profile.txid == row.txid && profile.steps.isNotEmpty())
            val sql = profile.steps.mapNotNull { it.sql }
            verifySpringSql(route, row, profile)
            verified += buildJsonObject {
                put("route", route)
                put("serviceName", serviceName)
                put("txid", row.txid)
                put("errorHash", row.errorHash)
                put("profileSteps", profile.steps.size)
                put("sqlSteps", sql.size)
                put("sqlErrors", sql.count { it.errorHash != 0 })
            }
            textCheck.verify(row, route)
        }
    }
    return verified
}

private fun verifySpringSql(route: String, row: XLogRecord, profile: ProfileRecord) {
    val sql = profile.steps.mapNotNull { it.sql }
    if (route == "/poc/ok" || route == "/error") {
        check(sql.isEmpty())
    } else {
        check(sql.size == 1) { "$route expected one SQL step: $profile" }
        val expectedSql = expectedSpringSql(route)
        check(sql.single().hash == HashUtil.hash(expectedSql)) { "$route SQL identity differs: $profile" }
        check(sql.single().elapsedMs >= 0)
        if (route == "/poc/slow-sql") check(sql.single().elapsedMs >= 300 && row.elapsed >= 300)
        check((sql.single().errorHash != 0) == (route == "/poc/sql-error")) {
            "$route SQL error flag differs: $profile"
        }
        if (route == "/poc/sql-error") {
            check(sql.single().errorHash == row.errorHash)
            check(sql.single().updated == -3)
        }
    }
}

private fun verifySpringPrivacy(work: Path, password: String) {
    Files.list(work).use { files ->
        files.filter { it.toString().endsWith(".jsonl") }.forEach { file ->
            val output = Files.readString(file)
            val excluded = listOf(password, CipherUtil.sha256(password)) +
                if (file.fileName.toString().startsWith("text-profile-")) {
                    emptyList()
                } else {
                    listOf("private-bind-marker", "private-application-error-marker")
                }
            check(
                excluded
                    .none { output.contains(it) },
            ) { "Sensitive marker in $file" }
        }
    }
}

private fun stopSpringFixture(work: Path, service: Process?, collector: Process) {
    for (process in listOfNotNull(service, collector)) {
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
        }.toString(),
    )
    println("Fixture processes stopped")
}

private fun discoverSpringAgent(endpoint: Endpoint, password: String): Int {
    var objectHash = 0
    awaitSpring("Spring agent discovery") {
        CollectorSource.connect(endpoint, password, BuildInfo.version).use { source ->
            source.objects().singleOrNull { it.objName.endsWith("/scouterctl-spring") && it.alive }
                ?.also { objectHash = it.objHash } != null
        }
    }
    return objectHash
}

private fun startSpringService(upstream: Path, java: String, work: Path): Process {
    val agent = upstream.resolve("scouter.agent.java/target/scouter.agent.jar")
    check(Files.isRegularFile(agent)) { "Build Java 21 agent first: $agent" }
    return ProcessBuilder(
        java, "-Xmx256m", "-Duser.timezone=UTC", "-javaagent:$agent",
        "-Dscouter.config=${work.resolve("agent.conf")}", "-cp", System.getProperty("java.class.path"),
        "dev.scouterctl.springfixture.SpringServiceKt", work.resolve("http-port").toString(),
    )
        .directory(work.toFile()).redirectErrorStream(true).redirectOutput(work.resolve("service.log").toFile()).start()
}

private fun springRows(cli: AgentCli, window: List<String>): List<XLogRecord> {
    val rows = cli.run("xlogs", listOf("xlog", "search") + window)
        .filter {
            it["type"]?.jsonPrimitive?.content == "record"
        }.map { json.decodeFromJsonElement<XLogRecordDto>(it["data"]!!).toModel() }
    check(rows.size == 21 && rows.map { it.txid }.toSet().size == 21)
    return rows
}

private fun writeSpringReport(work: Path, rowCount: Int, profileCount: Int) {
    Files.writeString(
        work.resolve("summary.json"),
        buildJsonObject {
            put("requests", 15)
            put("uniqueXLogs", rowCount)
            put("profiles", profileCount)
            put("errorDispatches", 6)
            put("applicationErrors", 3)
            put("sqlErrors", 3)
            put("sqlProfiles", 12)
            put("slowSqlProfiles", 3)
            put("servletAutomaticInstrumentation", true)
            put("customServiceHooks", false)
            put("credentialsExcluded", true)
            put("defaultFreeTextExcluded", true)
            put("textProfilesVerified", profileCount)
            put("sqlTextProfilesVerified", 12)
            put("springBoot", SpringBootVersion.getVersion())
            put("tomcat", ServerInfo.getServerNumber())
            put("agentJvm", System.getProperty("java.version"))
        }.toString(),
    )
    println(
        "PASS: 15 real Spring MVC requests, 21 Servlet XLogs/profiles, 12 " +
            "SQL texts including 3 slow queries, 3 application and 3 SQL errors",
    )
}

private fun observeSpring(
    work: Path,
    endpoint: Endpoint,
    password: String,
    httpPort: Int,
    objectHash: Int,
): SpringObservation {
    val expected =
        linkedMapOf(
            "/poc/ok" to 200,
            "/poc/sql" to 200,
            "/poc/app-error" to 500,
            "/poc/sql-error" to 500,
            "/poc/slow-sql" to 200,
        )
    val from = System.currentTimeMillis()
    exerciseRoutes(work, httpPort, expected)
    var to = System.currentTimeMillis() + 1
    val date = Instant.ofEpochMilli(
        from,
    ).atZone(ZoneOffset.UTC).toLocalDate().format(DateTimeFormatter.BASIC_ISO_DATE)
    awaitSpring("21 Servlet-generated XLogs including error dispatches persisted") {
        to = System.currentTimeMillis() + 1
        CollectorSource.connect(endpoint, password, BuildInfo.version).use {
            val observed = it.page(Query(date, from, to, "UTC", objectHash, 100), Cursor()).records
            Files.writeString(
                work.resolve("ingestion-observed.json"),
                json.encodeToString(
                    observed.map {
                        it.toDto()
                    },
                ),
            )
            observed.size == 21
        }
    }
    val cli = AgentCli(work, endpoint.port, password)
    cli.run("doctor", listOf("doctor"))
    cli.run("objects", listOf("object", "list"))
    val window = listOf(
        "--date", date, "--from",
        Instant.ofEpochMilli(
            from,
        ).toString(),
        "--to", Instant.ofEpochMilli(to).toString(),
        "--timezone", "UTC", "--object-hash", objectHash.toString(), "--page-size", "5",
    )
    val rows = springRows(cli, window)
    val verified = verifyProfiles(cli, date, expected, rows)
    Files.writeString(work.resolve("profile-checks.json"), json.encodeToString(verified))
    return SpringObservation(cli, window, rows, verified.size)
}

internal data class SpringObservation(
    val cli: AgentCli,
    val window: List<String>,
    val rows: List<XLogRecord>,
    val profileCount: Int,
)

private fun configureSpringFixture(work: Path, port: Int, udp: Int, password: String) {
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
        server_id=scouterctl-spring-smoke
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
        # Leave room for Scouter framing and UDP/IP headers on 1500-byte MTU networks.
        net_udp_packet_max_bytes=1400
        obj_name=scouterctl-spring
        obj_host_name=scouterctl-test
        log_dir=${work.resolve("agent-logs")}
        hook_jdbc_pstmt_classes=org.h2.jdbc.JdbcPreparedStatement
        hook_jdbc_stmt_classes=org.h2.jdbc.JdbcStatement
        hook_jdbc_rs_classes=org.h2.jdbc.JdbcResultSet
        _trace_auto_service_enabled=false
        xlog_sampling_enabled=false
        # Keep error text in one datagram so a lost fragment cannot discard the dictionary entry.
        profile_fullstack_max_lines=5
        profile_fullstack_service_error_enabled=true
        profile_fullstack_sql_error_enabled=true
        """.trimIndent(),
    )
}

private fun stopSpringCollector(collector: Process) {
    collector.destroy()
    if (!collector.waitFor(10, TimeUnit.SECONDS)) {
        collector.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
    }
    check(!collector.isAlive)
}

private fun springCollectorLauncher(work: Path, upstream: Path, java: String): () -> Process {
    val collectorJava = System.getenv("SCOUTER_COLLECTOR_JAVA") ?: java
    val cp = System.getenv("SCOUTER_COLLECTOR_CLASSPATH") ?: listOf(
        upstream.resolve("scouter.server/target/scouter-server-2.21.3.jar"),
        upstream.resolve("scouter.common/target/scouter-common-2.21.3.jar"),
        upstream.resolve("scouter.server/target/lib/*"),
    ).joinToString(":")
    var collectorStarts = 0
    fun startCollector(): Process =
        ProcessBuilder(collectorJava, "-Xmx256m", "-Duser.timezone=UTC", "-cp", cp, "scouter.server.Main")
            .directory(
                work.toFile(),
            ).redirectErrorStream(
                true,
            ).redirectOutput(work.resolve("collector-${++collectorStarts}.log").toFile()).start()
    return ::startCollector
}
