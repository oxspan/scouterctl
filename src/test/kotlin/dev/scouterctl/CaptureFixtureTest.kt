package dev.scouterctl

import dev.scouterctl.adapters.files.CaptureStore
import dev.scouterctl.adapters.files.EvidenceStore
import dev.scouterctl.application.CaptureOptions
import dev.scouterctl.application.captureEvidence
import dev.scouterctl.application.resumeLegacyCapture
import dev.scouterctl.core.Cursor
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.ProfileCompleteness
import dev.scouterctl.core.XLogMetrics
import dev.scouterctl.core.XLogPage
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path

// Copy independent wire fixtures. Never build the input with the serializers under test.
private fun installBundle(directory: Path, version: String, index: String): JsonObject {
    fun copy(name: String) {
        val resource = "/captures/$version/$name"
        checkNotNull(CaptureFixtureTest::class.java.getResourceAsStream(resource)) { resource }.use {
            Files.copy(it, directory.resolve(name))
        }
    }
    copy("manifest.json")
    val manifest = directory.manifestJson()
    val page = manifest.getValue(index).jsonArray.single().jsonObject
    copy(page.getValue("name").jsonPrimitive.content)
    return manifest
}

private fun Path.manifestJson() = Json.parseToJsonElement(Files.readString(resolve("manifest.json"))).jsonObject

private fun expectedSecondRow(original: JsonObject): JsonObject {
    val id = "txid" to JsonPrimitive("2")
    val xlog = original["xlog"]?.jsonObject ?: original
    val updated = JsonObject(xlog + id + ("endTime" to JsonPrimitive(1767225600002L)))
    if ("xlog" !in original) return updated
    val row = original + ("xlog" to updated)
    val profile = original["profile"] as? JsonObject
    return if (profile == null) JsonObject(row) else JsonObject(row + ("profile" to JsonObject(profile + id)))
}

class CaptureFixtureTest :
    FunSpec({
        for (version in listOf("v1", "v2", "v3")) {
            test("$version checkpoint retains its original page and wire contract across resume") {
                val dir = tempdir().toPath()
                val transactions = version == "v1"
                val index = if (transactions) "files" else "pages"
                val original = installBundle(dir, version, index)
                val manifestBytes = Files.readAllBytes(dir.resolve("manifest.json"))
                val first = original.getValue(index).jsonArray.single().jsonObject
                val path = dir.resolve(first.getValue("name").jsonPrimitive.content)
                val bytes = Files.readAllBytes(path)
                val store = EvidenceStore(dir)
                if (!transactions) {
                    val loaded = store.load()
                    val record = store.readPage(loaded, 0).single()
                    record.xlog.txid shouldBe "1"
                    record.xlog.metrics shouldBe null
                    record.profile?.completeness shouldBe ProfileCompleteness.UNKNOWN
                }
                Files.readAllBytes(dir.resolve("manifest.json")) shouldBe manifestBytes
                val source = MemorySource({ cursor ->
                    cursor shouldBe Cursor(1767225600001, "1")
                    val row = portRow(2).copy(metrics = XLogMetrics(3, 13, 2, 17, 0))
                    XLogPage(listOf(row), Cursor(1767225600002, "2"), false)
                })
                val options = CaptureOptions(true, 1, "memory")
                when {
                    transactions -> resumeLegacyCapture(source, portQuery, options, CaptureStore(dir))

                    version == "v2" -> {
                        shouldThrow<OperationFailure> { captureEvidence(source, portQuery, options, store) }
                            .code shouldBe ErrorCode.INVALID_ARGUMENT
                        Files.readAllBytes(dir.resolve("manifest.json")) shouldBe manifestBytes
                        Files.list(dir).use { files ->
                            files.filter { it.toString().endsWith(".jsonl") }.count()
                        } shouldBe
                            1L
                    }

                    else -> captureEvidence(source, portQuery, options, store)
                }
                Files.readAllBytes(path) shouldBe bytes
                if (version == "v2") return@test

                val updated = dir.manifestJson()
                val pages = updated.getValue(index).jsonArray
                pages.size shouldBe 2
                pages.first() shouldBe first
                val second = pages.last().jsonObject
                val next = Files.readAllBytes(dir.resolve(second.getValue("name").jsonPrimitive.content))
                val hash = sha256(next)
                val name = if (transactions) "page-000002.jsonl" else "page-000002-$hash.jsonl"
                second shouldBe
                    JsonObject(first + mapOf("name" to JsonPrimitive(name), "sha256" to JsonPrimitive(hash)))
                updated shouldBe JsonObject(
                    original + mapOf(
                        index to pages,
                        "executionComplete" to JsonPrimitive(true),
                        "cursor" to Json.parseToJsonElement("""{"bucketTime":1767225600002,"txid":"2"}"""),
                    ),
                )
                val firstRow = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
                Json.parseToJsonElement(next.decodeToString()) shouldBe expectedSecondRow(firstRow)
            }
        }
    })
