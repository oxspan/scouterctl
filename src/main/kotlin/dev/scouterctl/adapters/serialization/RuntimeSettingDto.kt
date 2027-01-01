package dev.scouterctl.adapters.serialization

import kotlinx.serialization.Serializable

@Serializable
data class RuntimeSettingDto(val key: String, val value: String?, val defaultValue: String?, val redacted: Boolean)
