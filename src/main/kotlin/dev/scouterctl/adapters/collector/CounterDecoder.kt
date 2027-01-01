package dev.scouterctl.adapters.collector

import dev.scouterctl.core.AgentIdentity
import dev.scouterctl.core.CounterAvailability
import dev.scouterctl.core.CounterReading
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.MAX_COUNTER_NAME_LENGTH
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.RealtimeCounters
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler
import scouter.lang.counters.CounterEngine
import scouter.lang.pack.MapPack
import scouter.lang.pack.Pack
import scouter.lang.value.BlobValue
import scouter.lang.value.DecimalValue
import scouter.lang.value.DoubleValue
import scouter.lang.value.FloatValue
import scouter.lang.value.ListValue
import scouter.lang.value.TextValue
import scouter.lang.value.Value
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

private const val MAX_COUNTERS = 5000
private const val MAX_DEFINITION_BYTES = 1_048_576

internal fun decodeCounters(agent: AgentIdentity, metadata: List<Pack>, response: List<Pack>): RealtimeCounters {
    val engine = decodeCounterEngine(metadata)
    val values = if (agent.alive) decodeCounterValues(response) else emptyMap()
    // Realtime samples include object identity and sample time alongside plugin counters.
    val names = engine.getCounterSet(agent.objType) + (values.keys - setOf("objHash", "time"))
    if (names.size > MAX_COUNTERS) invalidCounters()
    return RealtimeCounters(
        agent,
        names.map { name ->
            if (name.isBlank() || name.length > MAX_COUNTER_NAME_LENGTH ||
                name.any(Char::isISOControl)
            ) {
                invalidCounters()
            }
            val raw = values[name]
            val number = decodeCounterNumber(raw)
            val known = engine.isCounterOf(name, agent.objType)
            CounterReading(
                name,
                if (known) engine.getCounterDisplayName(agent.objType, name) else null,
                if (known) engine.getCounterUnit(agent.objType, name) else null,
                number,
                when {
                    raw == null -> CounterAvailability.UNAVAILABLE
                    number != null -> CounterAvailability.AVAILABLE
                    else -> CounterAvailability.UNSUPPORTED
                },
            )
        },
    )
}

internal fun decodeCounterEngine(metadata: List<Pack>): CounterEngine {
    val definition = metadata.singleOrNull() as? MapPack ?: invalidCounters()
    val engine = CounterEngine()
    for (field in listOf("default", "custom")) {
        val value = definition.get(field)
        if (value == null && field == "custom") continue
        val bytes = (value as? BlobValue)?.value ?: invalidCounters()
        if (field == "default" || bytes.isNotEmpty()) {
            validateCounterXml(bytes)
            if (!engine.parse(bytes)) invalidCounters()
        }
    }
    return engine
}

internal fun decodeCounterNumber(raw: Value?): String? = when (raw) {
    is DecimalValue -> raw.value.toString()
    is FloatValue -> raw.value.takeIf { it.isFinite() }?.toString() ?: invalidCounters()
    is DoubleValue -> raw.value.takeIf { it.isFinite() }?.toString() ?: invalidCounters()
    else -> null
}

private fun decodeCounterValues(response: List<Pack>): Map<String, Value> {
    val pack = response.singleOrNull() as? MapPack ?: invalidCounters()
    val keys = pack.get("counter") as? ListValue ?: invalidCounters()
    val values = pack.get("value") as? ListValue ?: invalidCounters()
    if (keys.size() > MAX_COUNTERS || keys.size() != values.size()) invalidCounters()
    val result = mutableMapOf<String, Value>()
    for (index in 0 until keys.size()) {
        val name = (keys.get(index) as? TextValue)?.value ?: invalidCounters()
        if (result.put(name, values.get(index)) != null) invalidCounters()
    }
    return result
}

private fun validateCounterXml(bytes: ByteArray) {
    if (bytes.isEmpty() || bytes.size > MAX_DEFINITION_BYTES) invalidCounters()
    // The pinned Scouter parser does not disable DTDs; validate the same bytes before it sees them.
    val factory = DocumentBuilderFactory.newInstance().apply {
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        isXIncludeAware = false
        isExpandEntityReferences = false
    }
    val builder = factory.newDocumentBuilder().apply {
        setErrorHandler(object : DefaultHandler() {
            override fun error(error: SAXParseException): Nothing = throw error
            override fun fatalError(error: SAXParseException): Nothing = throw error
        })
    }
    val document = try {
        bytes.inputStream().use { builder.parse(it) }
    } catch (_: SAXException) {
        invalidCounters()
    }
    if (document.documentElement.tagName != "Counters") invalidCounters()
}

private fun invalidCounters(): Nothing = throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Invalid counter response")
