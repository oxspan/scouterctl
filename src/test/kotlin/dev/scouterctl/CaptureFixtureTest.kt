package dev.scouterctl

import dev.scouterctl.adapters.files.CaptureStore
import dev.scouterctl.adapters.files.EvidenceStore
import dev.scouterctl.application.*
import dev.scouterctl.core.*
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.*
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
    val profile = original["profile"] as? JsonObject ?: return JsonObject(row)
    return JsonObject(row + ("profile" to JsonObject(profile + id)))
}

// Recompute the page reference so a checksum mismatch cannot mask a decoder regression.
private fun loadV5Row(dir: Path, change: (JsonObject) -> JsonObject): EvidenceRecord {
    val manifest = installBundle(dir, "v5", "pages")
    val page = manifest.getValue("pages").jsonArray.single().jsonObject
    val file = dir.resolve(page.getValue("name").jsonPrimitive.content)
    val row = Json.parseToJsonElement(Files.readString(file)).jsonObject
    val updated = JsonObject(row + ("xlog" to change(row.getValue("xlog").jsonObject)))
    val bytes = "$updated\n".encodeToByteArray()
    val hash = sha256(bytes)
    val name = "page-000001-$hash.jsonl"
    val reference = JsonObject(page + mapOf("name" to JsonPrimitive(name), "sha256" to JsonPrimitive(hash)))
    Files.write(dir.resolve(name), bytes)
    val checkpoint = JsonObject(manifest + ("pages" to JsonArray(listOf(reference))))
    Files.writeString(dir.resolve("manifest.json"), checkpoint.toString())
    val store = EvidenceStore(dir)
    return store.readPage(store.load(), 0).single()
}

class CaptureFixtureTest : FunSpec({
    test("v5 accepts absent metrics without manufacturing measured zeros") {
        val metrics = setOf("sqlCount", "sqlTime", "apicallCount", "apicallTime", "cpu")
        val row = loadV5Row(tempdir().toPath()) { JsonObject(it - metrics) }
        row.xlog.metrics shouldBe null
    }

    test("v5 rejects incomplete metrics even with a matching checksum") {
        val dir = tempdir().toPath()
        shouldThrow<OperationFailure> { loadV5Row(dir) { JsonObject(it - "cpu") } }.code shouldBe ErrorCode.IO_ERROR
    }

    test("v5 stored XLogs reject unknown fields even if CLI consumers tolerate additions") {
        val dir = tempdir().toPath()
        shouldThrow<OperationFailure> {
            loadV5Row(dir) { JsonObject(it + ("futureField" to JsonPrimitive(1))) }
        }.code shouldBe ErrorCode.INVALID_ARGUMENT
    }

    for (version in listOf("v1", "v2", "v3", "v4", "v5", "v6")) {
        test("$version checkpoint retains its original page and wire contract across resume") {
            val dir = tempdir().toPath()
            val transactions = version in listOf("v1", "v4")
            val names = version == "v6"
            val index = if (transactions) "files" else "pages"
            val original = installBundle(dir, version, index)
            val manifestBytes = Files.readAllBytes(dir.resolve("manifest.json"))
            val first = original.getValue(index).jsonArray.single().jsonObject
            val path = dir.resolve(first.getValue("name").jsonPrimitive.content)
            val bytes = Files.readAllBytes(path)
            val store = EvidenceStore(dir)
            if (!transactions) {
                val loaded = if (names) store.loadForSearch() else store.load()
                val record = store.readPage(loaded, 0).single()
                record.xlog.txid shouldBe "1"
                record.xlog.metrics?.cpu shouldBe if (version in listOf("v5", "v6")) 0 else null
                if (names) record.serviceName shouldBe "example"
                else record.profile?.completeness shouldBe ProfileCompleteness.UNKNOWN
            }
            Files.readAllBytes(dir.resolve("manifest.json")) shouldBe manifestBytes
            val source = object : ObservationSource by MemorySource({ cursor ->
                cursor shouldBe Cursor(1767225600001, "1")
                val row = portRow(2).copy(metrics = XLogMetrics(3, 13, 2, 17, 0))
                XLogPage(listOf(row), Cursor(1767225600002, "2"), false)
            }) {
                override fun serviceNames(date: String, hashes: List<Int>) = mapOf(7 to "example")
            }
            val options = CaptureOptions(true, 1, "memory", serviceNamesOnly = names)
            when {
                transactions -> capture(source, portQuery, options, CaptureStore(dir))
                version == "v2" -> {
                    shouldThrow<OperationFailure> { captureEvidence(source, portQuery, options, store) }
                        .code shouldBe ErrorCode.INVALID_ARGUMENT
                    Files.readAllBytes(dir.resolve("manifest.json")) shouldBe manifestBytes
                    Files.list(dir).use { files -> files.filter { it.toString().endsWith(".jsonl") }.count() } shouldBe 1L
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
            second shouldBe JsonObject(first + mapOf("name" to JsonPrimitive(name), "sha256" to JsonPrimitive(hash)))
            updated shouldBe JsonObject(original + mapOf(
                index to pages, "executionComplete" to JsonPrimitive(true),
                "cursor" to Json.parseToJsonElement("""{"bucketTime":1767225600002,"txid":"2"}"""),
            ))
            val firstRow = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
            Json.parseToJsonElement(next.decodeToString()) shouldBe expectedSecondRow(firstRow)
        }
    }
})
