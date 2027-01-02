package dev.scouterctl

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files

class CliOutputContractTest :
    FunSpec({
        test("single-result envelopes distinguish available data from complete execution") {
            val cli = ContractCli(tempdir().toPath())
            val empty = cli.run(listOf("context", "list"))
            empty.exit shouldBe 0
            empty.stderr shouldBe ""
            empty.events.single().let { result ->
                result["schemaVersion"] shouldBe JsonPrimitive("scouterctl.result/v1")
                result["ok"] shouldBe JsonPrimitive(true)
                result["executionComplete"] shouldBe JsonPrimitive(true)
                result["data"] shouldBe Json.parseToJsonElement(
                    """{"schemaVersion":"scouterctl.contexts/v1","current":null,"contexts":{}}""",
                )
            }
            WireFixture(Fault.PROFILE_TRUNCATED).use { source ->
                val partial = cli.run(
                    source,
                    listOf("profile", "get", "--date", "20261101", "--txid", WireFixture.ids.first().toString()),
                )
                partial.exit shouldBe 8
                partial.stderr shouldBe ""
                partial.events.single().let { result ->
                    result["schemaVersion"] shouldBe JsonPrimitive("scouterctl.result/v1")
                    result["ok"] shouldBe JsonPrimitive(true)
                    result["executionComplete"] shouldBe JsonPrimitive(false)
                    result["data"]!!.jsonObject["txid"] shouldBe JsonPrimitive(WireFixture.ids.first().toString())
                    result["data"]!!.jsonObject["completeness"] shouldBe JsonPrimitive("truncated")
                    result.containsKey("error") shouldBe false
                }
            }
        }

        test("object list with a storage date returns the recorded objects in the usual result shape") {
            val cli = ContractCli(tempdir().toPath())
            WireFixture().use { source ->
                val result = cli.run(source, listOf("object", "list", "--date", "20260101"))
                result.exit shouldBe 0
                result.stderr shouldBe ""
                result.events.single()["data"] shouldBe Json.parseToJsonElement(
                    """[{"serverId":"fixture","objHash":42,"objName":"/historical-fixture",""" +
                        """"objType":"java","alive":false}]""",
                )
            }
        }

        test("object list rejects invalid storage dates before connecting") {
            val cli = ContractCli(tempdir().toPath())
            WireFixture(Fault.AUTH).use { source ->
                for (date in listOf("2026-01-01", "20260229")) {
                    val result = cli.run(source, listOf("object", "list", "--date", date))
                    result.exit shouldBe 2
                    result.events.single()["error"]!!.jsonObject["code"] shouldBe JsonPrimitive("INVALID_ARGUMENT")
                }
            }
        }

        test("XLog capture reports the unverified date outside the persisted manifest") {
            val root = tempdir().toPath()
            val cli = ContractCli(root)
            val window = listOf(
                "--date", "20261101", "--from", "2026-11-01T00:00:00Z",
                "--to", "2026-11-01T00:01:00Z", "--timezone", "UTC", "--object-hash", "42",
            )
            WireFixture().use { source ->
                for (includeProfiles in listOf(false, true)) {
                    val destination = root.resolve(if (includeProfiles) "profiles" else "xlogs")
                    val capture = listOf("capture", "--directory", destination.toString()) + window
                    val result = cli.run(source, if (includeProfiles) capture + "--include-profiles" else capture)
                    result.exit shouldBe 0
                    result.events.single()["storageDateVerification"] shouldBe JsonPrimitive("unverified")
                    val manifest = Json.parseToJsonElement(
                        Files.readString(destination.resolve("manifest.json")),
                    ).jsonObject
                    result.data()["schemaVersion"] shouldBe
                        JsonPrimitive(if (includeProfiles) "scouterctl.capture/v3" else "scouterctl.capture/v1")
                    manifest.containsKey("schemaVersion") shouldBe false
                    for (key in listOf(
                        "source",
                        "query",
                        "endpoint",
                        "sampling",
                        "upstreamCoverage",
                        "timezoneVerification",
                    )) {
                        result.data().getValue(key) shouldBe manifest.getValue(key)
                    }
                    val checkpoint = manifest.getValue("checkpoint").jsonObject
                    result.data().getValue("cursor") shouldBe checkpoint.getValue("cursor")
                    result.data().getValue("executionComplete") shouldBe checkpoint.getValue("executionComplete")
                    val pages = manifest.getValue("pages").jsonArray
                    if (includeProfiles) {
                        result.data()["pages"] shouldBe pages
                        result.data()["lastFailure"] shouldBe checkpoint["lastFailure"]
                        result.data()["textIncluded"] shouldBe JsonPrimitive(false)
                    } else {
                        result.data()["files"] shouldBe
                            JsonArray(pages.map { JsonObject(it.jsonObject - "unavailableProfiles") })
                    }
                    manifest.containsKey("storageDateVerification") shouldBe false
                }
            }
        }

        test("parser and command failures use the same machine-readable error envelope") {
            val cli = ContractCli(tempdir().toPath())
            for (args in listOf(listOf("doctor", "--unknown-option"), listOf("raw", "call"))) {
                val result = cli.run(args)
                result.exit shouldBe 2
                result.stderr shouldBe ""
                result.events.single().let { error ->
                    error["schemaVersion"] shouldBe JsonPrimitive("scouterctl.error/v1")
                    error["type"] shouldBe JsonPrimitive("error")
                    error["ok"] shouldBe JsonPrimitive(false)
                    error["error"]!!.jsonObject["code"] shouldBe JsonPrimitive("INVALID_ARGUMENT")
                    error["error"]!!.jsonObject["message"]!!.jsonPrimitive.isString shouldBe true
                    error.containsKey("data") shouldBe false
                }
            }
        }

        test("stream completion and partial termination have distinct terminal contracts") {
            val cli = ContractCli(tempdir().toPath())
            val query = listOf(
                "xlog", "search", "--date", "20261101", "--from", "2026-11-01T00:00:00Z",
                "--to", "2026-11-01T00:01:00Z", "--timezone", "UTC", "--object-hash", "42", "--page-size", "2",
            )
            WireFixture().use { source ->
                for (limited in listOf(false, true)) {
                    val result = cli.run(source, query + if (limited) listOf("--max-pages", "1") else emptyList())
                    result.exit shouldBe if (limited) 8 else 0
                    result.stderr shouldBe ""
                    result.events.first()["schemaVersion"] shouldBe JsonPrimitive("scouterctl.stream/v1")
                    result.events.first()["type"] shouldBe JsonPrimitive("start")
                    result.events.first()["storageDateVerification"] shouldBe JsonPrimitive("unverified")
                    val records = result.events.drop(1).dropLast(1)
                    records.size shouldBe if (limited) 2 else 3
                    records.forEachIndexed { index, record ->
                        record["type"] shouldBe JsonPrimitive("record")
                        record["data"]!!.jsonObject["txid"] shouldBe JsonPrimitive(WireFixture.ids[index].toString())
                    }
                    result.events.last().let { terminal ->
                        if (limited) {
                            terminal["schemaVersion"] shouldBe JsonPrimitive("scouterctl.error/v1")
                            terminal["type"] shouldBe JsonPrimitive("error")
                            terminal["ok"] shouldBe JsonPrimitive(false)
                            terminal["error"]!!.jsonObject["code"] shouldBe JsonPrimitive("PARTIAL_RESULT")
                        } else {
                            terminal["type"] shouldBe JsonPrimitive("complete")
                            terminal["executionComplete"] shouldBe JsonPrimitive(true)
                            terminal["upstreamCoverage"] shouldBe JsonPrimitive("unknown")
                            terminal["sampling"] shouldBe JsonPrimitive("unknown")
                        }
                    }
                }
            }
        }
    })
