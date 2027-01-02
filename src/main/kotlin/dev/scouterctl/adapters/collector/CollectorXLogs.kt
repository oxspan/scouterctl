package dev.scouterctl.adapters.collector

import dev.scouterctl.application.XLogObservations
import dev.scouterctl.core.Cursor
import dev.scouterctl.core.DictionaryText
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.ProfileCompleteness
import dev.scouterctl.core.ProfileRecord
import dev.scouterctl.core.ProfileTransaction
import dev.scouterctl.core.Query
import dev.scouterctl.core.XLogMetrics
import dev.scouterctl.core.XLogPage
import dev.scouterctl.core.XLogPageText
import dev.scouterctl.core.XLogRecord
import scouter.lang.TextTypes
import scouter.lang.pack.MapPack
import scouter.lang.pack.Pack
import scouter.lang.pack.TextPack
import scouter.lang.pack.XLogPack
import scouter.lang.pack.XLogProfilePack
import scouter.lang.step.Step
import scouter.lang.step.StepControl
import scouter.lang.value.BooleanValue
import scouter.lang.value.DecimalValue
import scouter.net.RequestCmd
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private const val PROFILE_LIMIT = 1000L
private const val DICTIONARY_BATCH_SIZE = 100

internal class CollectorXLogs(private val transport: CollectorSession) : XLogObservations {
    override fun page(query: Query, cursor: Cursor, includeText: Boolean, storageDate: LocalDate?): XLogPage =
        collectorOperation {
            query.validate()
            val partitionDate = storageDate?.format(DateTimeFormatter.BASIC_ISO_DATE) ?: query.date
            val request = MapPack().apply {
                put("date", partitionDate)
                put("stime", query.from)
                put("etime", query.to - 1)
                put("pageCount", query.pageSize.toLong())
                put("lastBucketTime", cursor.bucketTime)
                put("txid", cursor.txid.toLong())
                newList("objHash").add(query.objHash.toLong())
            }
            val packs = transport.exchange(RequestCmd.TRANX_LOAD_TIME_GROUP_V2, request)
            val meta = pageMetadata(packs)
            val records = packs.dropLast(1).map { decodeXLog(it, query) }
            if (records.size >
                query.pageSize
            ) {
                throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Page exceeds requested size")
            }
            val next = Cursor(meta.getLong("lastXLogTime"), meta.getLong("lastTxid").toString())
            val more = meta.getBoolean("hasMore")
            validateCursor(cursor, next, more, records.isEmpty())
            val text = if (includeText) {
                XLogPageText(
                    dictionary(partitionDate, TextTypes.SERVICE, records.map { it.serviceHash }),
                    dictionary(partitionDate, TextTypes.ERROR, records.map { it.errorHash }.filter { it != 0 }),
                )
            } else {
                null
            }
            XLogPage(records, next, more, text)
        }

    override fun profile(date: String, txid: Long, includeText: Boolean, includeStepDetails: Boolean): ProfileRecord =
        collectorOperation {
            val request = MapPack().apply {
                put("date", date)
                put("txid", txid)
                put("max", PROFILE_LIMIT)
            }
            val packs = transport.exchange(RequestCmd.TRANX_PROFILE, request)
            if (packs.isEmpty()) throw OperationFailure(ErrorCode.NOT_FOUND, "Profile unavailable")
            var truncated = false
            val steps = packs.flatMap {
                val p =
                    it as? XLogProfilePack ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Expected profile pack")
                (Step.toObjects(p.profile) ?: emptyArray()).map { step ->
                    if (step is StepControl && step.code == 0 &&
                        step.message == " ** Profile Truncated ** "
                    ) {
                        truncated = true
                    }
                    step.toProfileStep(includeStepDetails = includeStepDetails, includeText = includeText)
                }
            }
            val profile = ProfileRecord(
                txid.toString(),
                steps,
                completeness =
                if (truncated) ProfileCompleteness.TRUNCATED else ProfileCompleteness.UNKNOWN,
            )
            if (includeText) resolveText(date, profile) else profile
        }

    private fun resolveText(date: String, profile: ProfileRecord): ProfileRecord {
        val packs = transport.exchange(
            RequestCmd.XLOG_READ_BY_TXID,
            MapPack().apply {
                put("date", date)
                put("txid", profile.txid.toLong())
            },
        )
        val transaction = if (packs.isEmpty()) {
            null
        } else {
            val p = packs.singleOrNull() as? XLogPack
                ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Expected one transaction pack")
            if (p.txid.toString() != profile.txid) {
                throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Transaction identity differs from requested profile")
            }
            p
        }
        val sql = profile.steps.mapNotNull { it.sql }
        val statements = dictionary(date, TextTypes.SQL, sql.map { it.hash })
        val errors = dictionary(
            date,
            TextTypes.ERROR,
            (sql.map { it.errorHash } + listOfNotNull(transaction?.error)).filter { it != 0 },
        )
        val service = transaction?.let { dictionary(date, TextTypes.SERVICE, listOf(it.service)) }
        val targetNotice = if (profile.steps.any { it.details?.target != null }) {
            " Socket and API call targets are included when recorded and may contain sensitive addresses."
        } else {
            ""
        }
        return profile.copy(
            steps = profile.steps.map { step ->
                step.copy(
                    sql = step.sql?.let {
                        it.copy(
                            statement = DictionaryText(it.hash, statements[it.hash]),
                            error = if (it.errorHash == 0) null else DictionaryText(it.errorHash, errors[it.errorHash]),
                        )
                    },
                )
            },
            transaction = if (transaction == null) {
                ProfileTransaction("unavailable")
            } else {
                ProfileTransaction(
                    "available",
                    DictionaryText(transaction.service, service?.get(transaction.service)),
                    if (transaction.error == 0) null else DictionaryText(transaction.error, errors[transaction.error]),
                )
            },
            detail = "Service, SQL and error dictionary text included.$targetNotice Bind " +
                "fields and other free text omitted. Dictionary text may contain " +
                "sensitive values. Error text can include bound values or stored row " +
                "values.",
        )
    }

    override fun serviceNames(date: String, hashes: List<Int>): Map<Int, String> = collectorOperation {
        dictionary(date, TextTypes.SERVICE, hashes, omitConflicts = true)
    }

    private fun dictionary(
        date: String,
        type: String,
        hashes: List<Int>,
        omitConflicts: Boolean = false,
    ): Map<Int, String> {
        val conflicts = mutableSetOf<Int>()
        val result = mutableMapOf<Int, String>()
        hashes.distinct().chunked(DICTIONARY_BATCH_SIZE).forEach { batch ->
            val packs = transport.exchange(
                RequestCmd.GET_TEXT_PACK,
                MapPack().apply {
                    put("date", date)
                    put("type", type)
                    val requested = newList("hash")
                    batch.forEach { requested.add(it.toLong()) }
                },
            )
            packs.forEach {
                val p =
                    it as? TextPack ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Expected dictionary text pack")
                val invalidEntry = p.xtype != type || p.hash !in batch || p.text == null
                if (invalidEntry || (!omitConflicts && result.containsKey(p.hash))) {
                    throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Invalid dictionary response")
                }
                val previous = result.put(p.hash, p.text)
                if (previous != null && previous != p.text) conflicts.add(p.hash)
            }
        }
        conflicts.forEach(result::remove)
        return result
    }
}

private fun pageMetadata(packs: List<Pack>): MapPack {
    val meta = packs.lastOrNull() as? MapPack
        ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "XLog page metadata missing")
    if (meta.get("hasMore") !is BooleanValue || meta.get("lastXLogTime") !is DecimalValue ||
        meta.get("lastTxid") !is DecimalValue
    ) {
        throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Invalid XLog page metadata")
    }
    return meta
}

private fun decodeXLog(pack: Pack, query: Query): XLogRecord {
    val p = pack as? XLogPack ?: throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Expected XLog pack")
    if (p.objHash != query.objHash || p.endTime !in query.from until query.to) {
        throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "XLog outside requested scope")
    }
    return XLogRecord(
        p.txid.toString(), p.gxid.toString(), p.caller.toString(), p.endTime,
        p.objHash, p.service, p.elapsed, p.error,
        XLogMetrics(p.sqlCount, p.sqlTime, p.apicallCount, p.apicallTime, p.cpu),
    )
}

private fun validateCursor(cursor: Cursor, next: Cursor, more: Boolean, empty: Boolean) {
    val missingCursor = next.bucketTime == 0L || next.txid == "0"
    val stalled = missingCursor || next == cursor
    if (more && (empty || stalled)) {
        throw OperationFailure(ErrorCode.PROTOCOL_ERROR, "Non-advancing XLog cursor")
    }
    if (empty && cursor != Cursor() && next == Cursor()) {
        throw OperationFailure(
            ErrorCode.PROTOCOL_ERROR,
            "Collector ended XLog results unexpectedly after reporting more records",
        )
    }
}
