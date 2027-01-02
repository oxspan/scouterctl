package dev.scouterctl

import dev.scouterctl.adapters.files.EvidenceStore
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.EvidenceManifest
import dev.scouterctl.core.OperationFailure
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files

class UnifiedCaptureTest :
    FunSpec({
        test("missing, contradictory and unsupported options cannot turn an invalid header into a checkpoint") {
            val dir = tempdir().toPath()
            val store = EvidenceStore(dir)
            store.save(
                EvidenceManifest(source = portSource, endpoint = "memory", query = portQuery, textIncluded = true),
            )
            val file = dir.resolve("manifest.json")
            val root = Json.parseToJsonElement(Files.readString(file)).jsonObject
            val options = root.getValue("options").jsonObject
            options["includeText"] shouldBe JsonPrimitive(true)
            store.load().textIncluded shouldBe true
            fun withOptions(fields: Map<String, JsonElement>) = root + ("options" to JsonObject(fields))
            for (invalid in listOf(
                root - "checkpoint",
                root - "options",
                root + ("schemaVersion" to JsonNull),
                root + ("schemaVersion" to JsonPrimitive("scouterctl.capture/v3")),
                withOptions(options - "includeText"),
                withOptions(options + ("unknown" to JsonPrimitive(true))),
                withOptions(options + ("includeProfiles" to JsonPrimitive(false))),
                withOptions(options + ("includeServiceNames" to JsonPrimitive(true))),
            )) {
                val content = JsonObject(invalid).toString()
                Files.writeString(file, content)
                shouldThrow<OperationFailure> { store.load() }.code shouldBe ErrorCode.INVALID_ARGUMENT
                Files.readString(file) shouldBe content
            }
        }

        test("all new modes use the same versionless checkpoint and row layout across resume") {
            val root = tempdir().toPath()
            val cli = ContractCli(root)
            WireFixture().use { server ->
                for ((name, flags) in listOf(
                    "transactions" to emptyList(),
                    "profiles" to listOf("--include-profiles"),
                    "names" to listOf("--include-service-names"),
                )) {
                    val dir = root.resolve(name)
                    val args =
                        listOf("capture", "--directory", dir.toString(), "--max-pages", "1") + evidenceWindow + flags
                    val first = cli.run(server, args)
                    first.exit shouldBe 8
                    val responseSchema = if (name ==
                        "transactions"
                    ) {
                        "scouterctl.capture/v1"
                    } else {
                        "scouterctl.capture/v3"
                    }
                    first.data()["schemaVersion"] shouldBe JsonPrimitive(responseSchema)
                    val file = dir.resolve("manifest.json")
                    val before = Files.readString(file)
                    val other = if (flags.isEmpty()) listOf("--include-profiles") else emptyList()
                    cli.run(
                        server,
                        listOf("capture", "--resume", "--directory", dir.toString()) + evidenceWindow + other,
                    ).exit shouldBe
                        2
                    Files.readString(file) shouldBe before
                    val resumed = cli.run(server, args + "--resume")
                    resumed.exit shouldBe 0
                    resumed.data()["schemaVersion"] shouldBe JsonPrimitive(responseSchema)
                    for (raw in listOf(before, Files.readString(file))) {
                        val manifest = Json.parseToJsonElement(raw).jsonObject
                        manifest.keys shouldBe setOf(
                            "source", "endpoint", "query", "options", "checkpoint", "pages",
                            "upstreamCoverage", "sampling", "timezoneVerification",
                        )
                        val options = manifest.getValue("options").jsonObject
                        options["includeProfiles"] shouldBe JsonPrimitive(name == "profiles")
                        options["includeServiceNames"] shouldBe JsonPrimitive(name == "names")
                        options["includeText"] shouldBe JsonPrimitive(false)
                        manifest.getValue("checkpoint").jsonObject["executionComplete"] shouldBe
                            JsonPrimitive(raw != before)
                        val pages = manifest.getValue("pages").jsonArray
                        pages.size shouldBe if (raw == before) 1 else 2
                        val path = dir.resolve(pages.first().jsonObject.getValue("name").jsonPrimitive.content)
                        val row = Json.parseToJsonElement(Files.readAllLines(path).first()).jsonObject
                        row.containsKey("schemaVersion") shouldBe false
                        row.getValue("xlog").jsonObject["cpu"] shouldBe JsonPrimitive(7)
                        row["profileStatus"] shouldBe
                            JsonPrimitive(if (name == "profiles") "available" else "not-requested")
                        row.containsKey("serviceName") shouldBe (name == "names")
                    }
                }
            }
        }
    })
