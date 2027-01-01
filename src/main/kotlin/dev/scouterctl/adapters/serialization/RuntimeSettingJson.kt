package dev.scouterctl.adapters.serialization

import dev.scouterctl.core.RuntimeSetting

fun RuntimeSetting.toDto(): RuntimeSettingDto = RuntimeSettingDto(key, value, defaultValue, redacted)
