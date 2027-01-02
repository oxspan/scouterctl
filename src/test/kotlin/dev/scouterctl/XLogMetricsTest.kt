package dev.scouterctl

import dev.scouterctl.adapters.files.CaptureStore
import dev.scouterctl.adapters.files.EvidenceStore
import dev.scouterctl.adapters.serialization.XLogRecordDto
import dev.scouterctl.adapters.serialization.json
import dev.scouterctl.adapters.serialization.toDto
import dev.scouterctl.adapters.serialization.toLegacyDto
import dev.scouterctl.adapters.serialization.toModel
import dev.scouterctl.application.CaptureOptions
import dev.scouterctl.application.captureEvidence
import dev.scouterctl.application.resumeLegacyCapture
import dev.scouterctl.core.CaptureManifest
import dev.scouterctl.core.Cursor
import dev.scouterctl.core.EvidenceManifest
import dev.scouterctl.core.LegacyProfiles
import dev.scouterctl.core.XLogMetrics
import dev.scouterctl.core.XLogPage
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files

class XLogMetricsTest :
    FunSpec({
        val fields = listOf("sqlCount", "sqlTime", "apicallCount", "apicallTime", "cpu")
        fun verify(row: JsonObject, cpu: Int) {
            fields.map { row[it] } shouldBe listOf(3, 13, 2, 17, cpu).map(::JsonPrimitive)
            val decoded = json.decodeFromJsonElement<XLogRecordDto>(row).toModel()
            json.encodeToJsonElement(decoded.toDto()) shouldBe row
        }

        test("search preserves distinct XLog metrics and measured zero") {
            WireFixture().use { server ->
                val result = ContractCli(tempdir().toPath()).run(server, listOf("xlog", "search") + evidenceWindow)
                result.exit shouldBe 0
                verify(result.events[1]["data"]!!.jsonObject, 7)
                verify(result.events[2]["data"]!!.jsonObject, 0)
            }
        }

        test("resuming v1 and v3 keeps new pages readable by legacy readers without synthesizing zeros") {
            val work = tempdir().toPath()
            val source = MemorySource({
                XLogPage(
                    listOf(portRow(1).copy(metrics = XLogMetrics(3, 13, 2, 17, 0))),
                    Cursor(portQuery.from + 1, "1"),
                    false,
                )
            })
            val options = CaptureOptions(true, 1, "memory")
            val transactions = CaptureStore(work.resolve("transactions"))
            transactions.create()
            transactions.save(CaptureManifest(source = portSource, endpoint = "memory", query = portQuery))
            val v1 = checkNotNull(resumeLegacyCapture(source, portQuery, options, transactions))
            v1.toDto().schemaVersion shouldBe "scouterctl.capture/v1"
            val row = Files.readString(work.resolve("transactions").resolve(v1.files.single().name))
            json.decodeFromString<XLogRecordDto>(row).toModel().metrics shouldBe null
            val profiles = EvidenceStore(work.resolve("profiles"))
            profiles.create()
            profiles.save(
                EvidenceManifest(
                    legacyProfiles = LegacyProfiles.RESUMABLE,
                    source = portSource,
                    endpoint = "memory",
                    query = portQuery,
                    textIncluded = false,
                ),
            )
            val v3 = captureEvidence(source, portQuery, options, profiles)
            v3.toLegacyDto().schemaVersion shouldBe "scouterctl.capture/v3"
            profiles.readPage(v3, 0).single().xlog.metrics shouldBe null
            val profile = Files.readString(work.resolve("profiles").resolve(v3.pages.single().name))
            for (field in fields) {
                row.contains(field) shouldBe false
                profile.contains(field) shouldBe false
            }
        }

        for (profiles in listOf(false, true)) {
            test("new captures retain numeric metrics across resume with profiles=$profiles") {
                val work = tempdir().toPath()
                val dir = work.resolve("capture")
                val cli = ContractCli(work)
                val args = listOf("capture", "--directory", dir.toString(), "--max-pages", "1") + evidenceWindow +
                    if (profiles) listOf("--include-profiles") else emptyList()
                WireFixture().use { server ->
                    cli.run(server, args).exit shouldBe 8
                    cli.run(server, args + "--resume").exit shouldBe 0
                    val store = EvidenceStore(dir)
                    val manifest = if (profiles) store.load() else store.loadTransactions()
                    val rows = manifest.pages.flatMap { Files.readAllLines(dir.resolve(it.name)) }
                        .map { json.parseToJsonElement(it).jsonObject.getValue("xlog").jsonObject }
                    rows.size shouldBe 3
                    verify(rows.first(), 7)
                    verify(rows.last(), 0)
                }
            }
        }
    })
