package dev.scouterctl

import dev.scouterctl.adapters.serialization.EvidenceSearchDto
import dev.scouterctl.adapters.serialization.json
import dev.scouterctl.adapters.serialization.toModel
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import java.nio.file.Files

class ServiceNameCaptureTest :
    FunSpec({
        for (fault in listOf(Fault.SERVICE_ONLY, Fault.EMPTY_TEXT, Fault.SERVICE_CONFLICT, Fault.SERVICE_DUPLICATE)) {
            test("transaction-only service names survive resume and offline lookup with $fault") {
                val work = tempdir().toPath()
                val dir = work.resolve("capture")
                val cli = ContractCli(work)
                val args = listOf(
                    "capture",
                    "--directory",
                    dir.toString(),
                    "--max-pages",
                    "1",
                    "--include-service-names",
                ) + evidenceWindow
                WireFixture(fault, xlogErrorHash = -789).use { server ->
                    cli.run(server, args).exit shouldBe 8
                    cli.run(server, (args - "--include-service-names") + "--resume").exit shouldBe 2
                    cli.run(server, args + "--resume").exit shouldBe 0
                }
                val search = listOf("inspect", "search", "--directory", dir.toString())
                val hidden = runOfflineCli(work, search)
                hidden.exit shouldBe 0
                hidden.output shouldNotContain "/fixture"
                val exact = search + listOf("--service-name", "/fixture<GET>")
                runOfflineCli(work, exact).exit shouldBe 2
                val result = runOfflineCli(work, exact + "--include-text")
                result.exit shouldBe 0
                val data = json.decodeFromJsonElement<EvidenceSearchDto>(result.data()).toModel()
                val expected = if (fault == Fault.SERVICE_ONLY) 3 else 0
                data.summary.matchedRecords shouldBe expected
                data.summary.unknownServiceNames shouldBe 3 - expected
                data.summary.unavailableProfiles shouldBe 0
                data.records.map { it.service?.text } shouldBe List(expected) { "/fixture<GET>" }
                val partial = runOfflineCli(work, search + listOf("--service-name", "/fixture", "--include-text"))
                partial.data()["records"]!!.jsonArray.size shouldBe 0
            }
        }
        test("service-only capture rejects profile and general text flags") {
            val cli = ContractCli(tempdir().toPath())
            for (option in listOf("--include-profiles", "--include-text")) {
                cli.run(
                    listOf("capture", "--directory", "out", "--include-service-names", option) + evidenceWindow,
                ).exit shouldBe
                    2
            }
        }
    })
