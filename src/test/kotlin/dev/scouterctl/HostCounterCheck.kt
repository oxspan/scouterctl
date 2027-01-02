package dev.scouterctl

import dev.scouterctl.adapters.collector.CollectorSource
import dev.scouterctl.adapters.serialization.json
import dev.scouterctl.adapters.serialization.toDto
import dev.scouterctl.bootstrap.BuildInfo
import dev.scouterctl.core.CounterAvailability
import dev.scouterctl.core.Endpoint
import dev.scouterctl.core.RealtimeCounters
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal fun verifyHostCounters(work: Path, endpoint: Endpoint, password: String, javaHash: Int, httpPort: Int) {
    val hostHash = discoverHost(endpoint, password)
    fun read(hash: Int) =
        CollectorSource.connect(endpoint, password, BuildInfo.version).use { it.realtimeCounters(hash) }
    val configs = listOf("conf/scouter.conf", "conf/account.xml", "agent.conf", "host/host.conf").associateWith {
        Files.readAllBytes(work.resolve(it))
    }
    val cli = AgentCli(work, endpoint.port, password)
    cli.run("host-before", listOf("counter", "list", "--object-hash", hostHash.toString()))
    cli.run("process-before", listOf("counter", "get", "--object-hash", javaHash.toString(), "--counter", "ProcCpu"))
    val requireIo = System.getenv("SCOUTER_HOST_EXPECT_IO") != "false"
    val started = System.nanoTime()
    val running = AtomicBoolean(true)
    val requests = AtomicInteger()
    var observedHost = read(hostHash)
    var observedProcess = read(javaHash)
    var networkBytes = 0L
    withHostTraffic(httpPort, running, requests) { http ->
        writeDiskLoad(work)
        networkBytes = measureNetworkLoad(http)
        awaitHost("real Host and process samples") {
            observedHost = read(hostHash)
            observedProcess = read(javaHash)
            val info = CollectorSource.connect(endpoint, password, BuildInfo.version).use { it.info }
            Files.writeString(work.resolve("host-observed.json"), json.encodeToString(observedHost.toDto(info)))
            Files.writeString(
                work.resolve("process-observed.json"),
                json.encodeToString(observedProcess.toDto(info)),
            )
            samplesReady(observedHost, observedProcess, requireIo, networkBytes, started)
        }
        verifyHostSamples(observedHost, requireIo)
        cli.run("host-loaded", listOf("counter", "list", "--object-hash", hostHash.toString()))
        cli.run(
            "process-loaded",
            listOf("counter", "get", "--object-hash", javaHash.toString(), "--counter", "ProcCpu"),
        )
        verifyHostNative(work, endpoint, password, hostHash, javaHash)
    }
    for ((name, before) in configs) check(Files.readAllBytes(work.resolve(name)).contentEquals(before))
    check(requests.get() > 0)
    writeHostReport(
        work,
        endpoint,
        password,
        HostReport(
            hostHash,
            javaHash,
            requests.get(),
            networkBytes,
            observedHost,
            observedProcess,
            requireIo,
        ),
    )
}

private fun RealtimeCounters.number(name: String): Double =
    counters.singleOrNull { it.name == name }?.value?.toDoubleOrNull() ?: -1.0

private fun awaitHost(label: String, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
    while (System.nanoTime() < deadline) {
        if (predicate()) return
        Thread.sleep(200)
    }
    error("Timed out waiting for $label")
}

private fun generateSqlLoad(http: HttpClient, httpPort: Int, running: AtomicBoolean, requests: AtomicInteger) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(55)
    while (running.get() && System.nanoTime() < deadline) {
        val pending = List(16) {
            http.sendAsync(
                HttpRequest.newBuilder(URI("http://127.0.0.1:$httpPort/poc/sql"))
                    .timeout(Duration.ofSeconds(5)).GET().build(),
                HttpResponse.BodyHandlers.discarding(),
            )
        }
        for (future in pending) {
            check(future.get(8, TimeUnit.SECONDS).statusCode() == 200)
            requests.incrementAndGet()
        }
    }
}

private fun writeDiskLoad(work: Path) {
    val file = work.resolve("disk-load.bin")
    try {
        FileChannel.open(file, CREATE_NEW, WRITE).use { channel ->
            val buffer = ByteBuffer.wrap(ByteArray(64 * 1024) { (it % 251).toByte() })
            repeat(1024) {
                buffer.rewind()
                while (buffer.hasRemaining()) channel.write(buffer)
            }
            channel.force(true)
        }
    } finally {
        Files.deleteIfExists(file)
    }
}

private const val NETWORK_PROBE = "https://api.github.com/repos/scouter-project/scouter/releases/tags/v2.21.3"

internal fun networkProbeUri(configured: String): URI {
    require(configured == NETWORK_PROBE) { "Use the documented Scouter release URL for the host network probe" }
    return URI.create(NETWORK_PROBE)
}

private fun measureNetworkLoad(http: HttpClient): Long {
    var networkBytes = 0L
    val url = System.getenv("SCOUTER_HOST_NETWORK_URL") ?: return 0L
    val request = HttpRequest.newBuilder(networkProbeUri(url)).timeout(Duration.ofSeconds(15)).GET().build()
    val response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())
    response.body().use { input ->
        check(response.statusCode() == 200)
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            networkBytes += count
            check(networkBytes <= 64L * 1024 * 1024)
        }
    }
    return networkBytes
}

private fun samplesReady(
    observedHost: RealtimeCounters,
    observedProcess: RealtimeCounters,
    requireIo: Boolean,
    networkBytes: Long,
    started: Long,
): Boolean {
    val ioReady = if (requireIo) {
        observedHost.number("DiskWriteBytes") > 0 &&
            (networkBytes == 0L || observedHost.number("NetRxBytes") > 0)
    } else {
        System.nanoTime() - started >= TimeUnit.SECONDS.toNanos(25)
    }
    return observedProcess.number("ProcCpu") > 0 && observedHost.number("Cpu") >= 0 &&
        observedHost.number("MemU") > 0 && ioReady
}

private fun verifyHostSamples(observedHost: RealtimeCounters, requireIo: Boolean) {
    for (name in listOf("Cpu", "MemU", "DiskReadBytes", "DiskWriteBytes", "NetRxBytes", "NetTxBytes")) {
        val row = observedHost.counters.single { it.name == name }
        if (!requireIo && name in setOf("DiskReadBytes", "DiskWriteBytes", "NetRxBytes", "NetTxBytes")) {
            check(row.availability == CounterAvailability.UNAVAILABLE && row.value == null) {
                "Unexpected I/O sample $name"
            }
        } else {
            check(row.availability == CounterAvailability.AVAILABLE && row.value!!.toDouble() >= 0) {
                "Unavailable host counter $name"
            }
        }
    }
}

private data class HostReport(
    val hostHash: Int,
    val javaHash: Int,
    val requests: Int,
    val networkBytes: Long,
    val observedHost: RealtimeCounters,
    val observedProcess: RealtimeCounters,
    val requireIo: Boolean,
)

private fun writeHostReport(work: Path, endpoint: Endpoint, password: String, report: HostReport) {
    Files.writeString(
        work.resolve("host-summary.json"),
        buildJsonObject {
            put(
                "collectorVersion",
                CollectorSource.connect(endpoint, password, BuildInfo.version).use {
                    it.info.version
                },
            )
            put("agentJava", Files.readString(work.resolve("http-port.java-version")))
            put("hostHash", report.hostHash)
            put("javaHash", report.javaHash)
            put("httpRequests", report.requests)
            put("diskBytesWrittenAndSynced", 64 * 1024 * 1024)
            put("networkResponseBytes", report.networkBytes)
            put("configurationUnchanged", true)
            put("processCpu", report.observedProcess.number("ProcCpu"))
            put("ioAvailable", report.requireIo)
            put(
                "hostCounters",
                buildJsonObject {
                    for (name in listOf("Cpu", "MemU", "DiskReadBytes", "DiskWriteBytes", "NetRxBytes", "NetTxBytes")) {
                        val row = report.observedHost.counters.single { it.name == name }
                        put(
                            name,
                            buildJsonObject {
                                put("value", row.value)
                                put("unit", row.unit)
                                put("availability", row.availability.name.lowercase())
                            },
                        )
                    }
                },
            )
        }.toString(),
    )
    println(
        "PASS: Host/process CPU and memory; I/O availability=${report.requireIo}, actual load, unchanged configuration",
    )
}

private fun withHostTraffic(
    httpPort: Int,
    running: AtomicBoolean,
    requests: AtomicInteger,
    verify: (HttpClient) -> Unit,
) {
    HttpClient.newBuilder().connectTimeout(
        Duration.ofSeconds(5),
    ).followRedirects(HttpClient.Redirect.NEVER).build().use { http ->
        Executors.newSingleThreadExecutor().use { executor ->
            val task = executor.submit {
                generateSqlLoad(http, httpPort, running, requests)
            }
            try {
                verify(http)
            } finally {
                running.set(false)
                task.get(12, TimeUnit.SECONDS)
            }
        }
    }
}

private fun discoverHost(endpoint: Endpoint, password: String): Int {
    var hostHash = 0
    awaitHost("Host Agent discovery") {
        CollectorSource.connect(endpoint, password, BuildInfo.version).use { source ->
            source.objects().singleOrNull { it.objName == "/scouterctl-host-fixture" && it.alive }
                ?.also { hostHash = it.objHash } != null
        }
    }
    return hostHash
}
