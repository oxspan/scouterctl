package dev.scouterctl.adapters.serialization

import dev.scouterctl.core.DictionaryText
import dev.scouterctl.core.ProfileCompleteness
import dev.scouterctl.core.ProfileRecord
import dev.scouterctl.core.ProfileStep
import dev.scouterctl.core.ProfileTransaction
import dev.scouterctl.core.SqlProfile
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SqlProfileDto(
    val hash: Int,
    val elapsedMs: Int,
    val errorHash: Int,
    val updated: Int? = null,
    val statement: DictionaryTextDto? = null,
    val error: DictionaryTextDto? = null,
)

@Serializable
data class DictionaryTextDto(val hash: Int, val text: String? = null) {
    var status: String = if (text == null) "unresolved" else "resolved"
        internal set
}

@Serializable
data class ProfileTransactionDto(
    val status: String,
    val service: DictionaryTextDto? = null,
    val error: DictionaryTextDto? = null,
)

@Serializable
data class ProfileStepDto(val type: String, val order: Int, val sql: SqlProfileDto? = null)

@Serializable
enum class ProfileCompletenessDto {
    @SerialName("unknown")
    UNKNOWN,

    @SerialName("truncated")
    TRUNCATED,
}

@Serializable
data class ProfileRecordDto(
    val txid: String,
    val steps: List<ProfileStepDto>,
    val detail: String = "structural-only; free text and binds omitted",
    val transaction: ProfileTransactionDto? = null,
    val completeness: ProfileCompletenessDto = ProfileCompletenessDto.UNKNOWN,
)

fun SqlProfile.toDto(): SqlProfileDto =
    SqlProfileDto(hash, elapsedMs, errorHash, updated, statement?.toDto(), error?.toDto())

fun SqlProfileDto.toModel(): SqlProfile =
    SqlProfile(hash, elapsedMs, errorHash, updated, statement?.toModel(), error?.toModel())

fun DictionaryText.toDto(): DictionaryTextDto = DictionaryTextDto(hash, text).also { it.status = status }

fun DictionaryTextDto.toModel(): DictionaryText = DictionaryText(hash, text).also { it.status = status }

fun ProfileTransaction.toDto(): ProfileTransactionDto = ProfileTransactionDto(status, service?.toDto(), error?.toDto())

fun ProfileTransactionDto.toModel(): ProfileTransaction =
    ProfileTransaction(status, service?.toModel(), error?.toModel())

fun ProfileStep.toDto(): ProfileStepDto = ProfileStepDto(type, order, sql?.toDto())

fun ProfileStepDto.toModel(): ProfileStep = ProfileStep(type, order, sql?.toModel())

fun ProfileRecord.toDto(): ProfileRecordDto = ProfileRecordDto(
    txid,
    steps.map { it.toDto() },
    detail,
    transaction?.toDto(),
    when (completeness) {
        ProfileCompleteness.UNKNOWN -> ProfileCompletenessDto.UNKNOWN
        ProfileCompleteness.TRUNCATED -> ProfileCompletenessDto.TRUNCATED
    },
)

fun ProfileRecordDto.toModel(): ProfileRecord = ProfileRecord(
    txid,
    steps.map { it.toModel() },
    detail,
    transaction?.toModel(),
    when (completeness) {
        ProfileCompletenessDto.UNKNOWN -> ProfileCompleteness.UNKNOWN
        ProfileCompletenessDto.TRUNCATED -> ProfileCompleteness.TRUNCATED
    },
)
