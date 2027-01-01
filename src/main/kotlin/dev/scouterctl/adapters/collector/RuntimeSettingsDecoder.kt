package dev.scouterctl.adapters.collector

import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.RuntimeSetting
import scouter.lang.pack.MapPack
import scouter.lang.pack.Pack
import scouter.lang.value.BooleanValue
import scouter.lang.value.DecimalValue
import scouter.lang.value.ListValue
import scouter.lang.value.TextValue
import scouter.lang.value.Value

private const val MAX_SETTINGS = 5000
private const val MAX_KEY_LENGTH = 256

internal fun decodeRuntimeSettings(
    response: List<Pack>,
    valueIsVisible: (String) -> Boolean,
    textValueIsVisible: (String) -> Boolean = { false },
): List<RuntimeSetting> {
    val pack = response.singleOrNull() as? MapPack
        ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Expected one runtime settings response")
    val keys = pack.items("key")
    val values = pack.items("value")
    val defaults = pack.items("default")
    if (keys.size() > MAX_SETTINGS || keys.size() != values.size() || keys.size() != defaults.size()) {
        throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Inconsistent runtime settings lists")
    }
    val seen = mutableSetOf<String>()
    return (0 until keys.size()).map { index ->
        val key = settingKey(keys.get(index), seen)
        if (valueIsVisible(key)) {
            val text = textValueIsVisible(key)
            RuntimeSetting(key, visibleValue(values.get(index), text), visibleValue(defaults.get(index), text), false)
        } else {
            RuntimeSetting(key, null, null, true)
        }
    }
}

private fun visibleValue(value: Value, text: Boolean): String {
    fun invalidValue(): Nothing = throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Invalid operational setting value")
    if (text) return (value as? TextValue)?.value ?: invalidValue()
    return when (value) {
        is DecimalValue -> value.value.toString()
        is BooleanValue -> value.value.toString()
        else -> invalidValue()
    }
}

private fun settingKey(value: Value?, seen: MutableSet<String>): String {
    val key = (value as? TextValue)?.value
        ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Invalid runtime setting key")
    if (key.isEmpty() || key.length > MAX_KEY_LENGTH || !seen.add(key)) {
        throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Invalid or duplicate runtime setting key")
    }
    return key
}

private fun MapPack.items(key: String): ListValue = get(key) as? ListValue
    ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Invalid runtime settings fields")
