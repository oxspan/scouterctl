package dev.scouterctl.adapters.collector

import dev.scouterctl.core.ActiveRequest
import dev.scouterctl.core.ActiveRequests
import dev.scouterctl.core.AgentIdentity
import dev.scouterctl.core.AgentThreadDump
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import scouter.lang.pack.MapPack
import scouter.lang.pack.Pack
import scouter.lang.value.BooleanValue
import scouter.lang.value.DecimalValue
import scouter.lang.value.ListValue
import scouter.lang.value.NullValue
import scouter.lang.value.TextValue
import scouter.util.Hexa32

private const val MAX_DUMP_LINES = 100000
private const val MAX_DUMP_CHARACTERS = 8_388_608

private const val MAX_ACTIVE_REQUESTS = 10000

internal fun decodeActiveRequests(agent: AgentIdentity, response: List<Pack>, includeText: Boolean): ActiveRequests {
    val pack = diagnosticPack(response, "Active requests")
    val returnedHash = (pack.get("objHash") as? DecimalValue)?.value
        ?: invalidDiagnostics("Missing active-request Agent identity")
    if (returnedHash != agent.objHash.toLong()) invalidDiagnostics("Active-request Agent identity differs")
    if (pack.get("id") == null && pack.size() == 1) unavailableDiagnostics("Active requests")
    val columns = ActiveRequestColumns(pack)
    val complete = (pack.get("complete") as? BooleanValue)?.value
        ?: invalidDiagnostics("Missing active-request completion flag")
    return ActiveRequests(agent, columns.decode(includeText), complete, includeText)
}

internal fun decodeThreadDump(agent: AgentIdentity, response: List<Pack>): AgentThreadDump {
    val pack = diagnosticPack(response, "Thread dump")
    val error = pack.get("error")
    if (error != null) {
        if (error !is TextValue) invalidDiagnostics("Invalid thread-dump error")
        throw OperationFailure(
            ErrorCode.NOT_FOUND,
            "Agent could not produce a thread dump; check Agent JVM attachment support and logs",
        )
    }
    val lines = pack.get("threadDump") as? ListValue ?: invalidDiagnostics("Invalid thread-dump response")
    if (lines.size() == 0) unavailableDiagnostics("Thread dump")
    if (lines.size() > MAX_DUMP_LINES) invalidDiagnostics("Thread dump exceeds 100000 lines")
    var characters = 0L
    val decoded = (0 until lines.size()).map { index ->
        val line = (lines.get(index) as? TextValue)?.value ?: invalidDiagnostics("Invalid thread-dump line")
        characters += line.length
        if (characters > MAX_DUMP_CHARACTERS) invalidDiagnostics("Thread dump exceeds 8388608 characters")
        line
    }
    return AgentThreadDump(agent, decoded)
}

private val threadStates = setOf("NEW", "RUNNABLE", "BLOCKED", "WAITING", "TIMED_WAITING", "TERMINATED", "n/a")

private fun diagnosticPack(response: List<Pack>, label: String): MapPack {
    if (response.isEmpty()) unavailableDiagnostics(label)
    return response.singleOrNull() as? MapPack ?: invalidDiagnostics("Expected one $label response")
}

private fun unavailableDiagnostics(label: String): Nothing = throw OperationFailure(
    ErrorCode.NOT_FOUND,
    "$label unavailable; the Agent may not support this diagnostic or may have disconnected",
)

private fun invalidDiagnostics(message: String): Nothing = throw OperationFailure(ErrorCode.PROTOCOL_ERROR, message)

private fun transactionId(rawTxid: String): Long {
    val txid = try {
        Hexa32.toLong32(rawTxid)
    } catch (_: NumberFormatException) {
        invalidDiagnostics("Invalid active-request transaction ID")
    }
    if (rawTxid.isEmpty() || Hexa32.toString32(txid) != rawTxid) {
        invalidDiagnostics("Invalid or duplicate active-request transaction ID")
    }
    return txid
}

private fun isDeferred(id: Long, state: String, cpu: Long, name: String?): Boolean {
    val noThread = id == 0L && state == "n/a" && cpu == 0L
    return noThread && name == "[No Thread] wait on deferred queue"
}

// A deferred entry may replace the live context because Scouter reads the deferred queue last.
private fun checkDuplicate(previouslyDeferred: Boolean?, deferred: Boolean) {
    if (previouslyDeferred != null && (previouslyDeferred || !deferred)) {
        invalidDiagnostics("Invalid or duplicate active-request transaction ID")
    }
}

private class ActiveRequestColumns(private val pack: MapPack) {
    private fun column(name: String): ListValue = pack.get(name) as? ListValue
        ?: invalidDiagnostics("Invalid active-request columns")
    private val ids = column("id")
    private val elapsed = column("elapsed")
    private val states = column("stat")
    private val transactions = column("txid")
    private val cpus = column("cpu")
    private val services = column("service")
    private val names = column("name")
    private val size = ids.size()

    init {
        val fields = listOf(elapsed, states, transactions, cpus, services, names)
        if (size > MAX_ACTIVE_REQUESTS || fields.any { it.size() != size }) {
            invalidDiagnostics("Inconsistent or excessive active-request rows")
        }
    }

    fun decode(includeText: Boolean): List<ActiveRequest> {
        val deferredByTransaction = mutableMapOf<Long, Boolean>()
        val requests = (0 until size).associate { index -> request(index, includeText, deferredByTransaction) }
        return requests.values.sortedWith(compareByDescending<ActiveRequest> { it.elapsedMs }.thenBy { it.txid })
    }

    private fun request(
        index: Int,
        includeText: Boolean,
        deferredByTransaction: MutableMap<Long, Boolean>,
    ): Pair<Long, ActiveRequest> {
        val id = number(ids, index)
        val duration = number(elapsed, index)
        val cpu = number(cpus, index)
        val state = optionalText(states, index) ?: invalidDiagnostics("Invalid active-request text")
        val invalidTiming = duration < 0 || cpu < -1
        if (id < 0 || invalidTiming || state !in threadStates) invalidDiagnostics("Invalid active-request values")
        val rawTxid = optionalText(transactions, index) ?: invalidDiagnostics("Invalid active-request text")
        val txid = transactionId(rawTxid)
        val service = optionalText(services, index)
        val name = optionalText(names, index)
        val deferred = isDeferred(id, state, cpu, name)
        checkDuplicate(deferredByTransaction.put(txid, deferred), deferred)
        return txid to ActiveRequest(
            txid.toString(),
            id.toString(),
            state,
            duration,
            cpu.takeIf { it >= 0 }?.toString(),
            service.takeIf { includeText },
            name.takeIf { includeText },
        )
    }

    private fun number(column: ListValue, index: Int): Long = (column.get(index) as? DecimalValue)?.value
        ?: invalidDiagnostics("Invalid active-request number")
    private fun optionalText(column: ListValue, index: Int): String? = when (val value = column.get(index)) {
        is NullValue -> null
        is TextValue -> value.value
        else -> invalidDiagnostics("Invalid active-request text")
    }
}
