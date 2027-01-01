package dev.scouterctl

import dev.scouterctl.adapters.files.CaptureStore
import dev.scouterctl.adapters.files.EvidenceStore
import dev.scouterctl.application.*
import dev.scouterctl.core.*
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import java.nio.file.Files

private data class FormatCase(
    val id: String, val transactions: Boolean, val profiles: Boolean, val search: Boolean,
    val resume: CaptureKind?, val metrics: Boolean,
)

private val formats = listOf(
    FormatCase("scouterctl.capture/v1", true, false, false, CaptureKind.TRANSACTIONS, false),
    FormatCase("scouterctl.capture/v2", false, true, true, null, false),
    FormatCase("scouterctl.capture/v3", false, true, true, CaptureKind.PROFILES, false),
    FormatCase("scouterctl.capture/v4", true, false, false, CaptureKind.TRANSACTIONS, true),
    FormatCase("scouterctl.capture/v5", false, true, true, CaptureKind.PROFILES, true),
    FormatCase("scouterctl.capture/v6", false, false, true, CaptureKind.SERVICE_NAMES, true),
)

private fun checkAccess(allowed: Boolean, action: () -> Unit) {
    if (allowed) action()
    else shouldThrow<OperationFailure> { action() }.code shouldBe ErrorCode.INVALID_ARGUMENT
}

class CapturePolicyTest : FunSpec({
    test("each supported format has an explicit policy and new writers select the expected versions") {
        CaptureFormat.entries.map { it.id }.sorted() shouldBe formats.map { it.id }.sorted()
        CaptureFormat.forNewCapture(CaptureKind.TRANSACTIONS).id shouldBe "scouterctl.capture/v4"
        CaptureFormat.forNewCapture(CaptureKind.PROFILES).id shouldBe "scouterctl.capture/v5"
        CaptureFormat.forNewCapture(CaptureKind.SERVICE_NAMES).id shouldBe "scouterctl.capture/v6"
        checkAccess(false) { CaptureFormat.fromId("scouterctl.capture/v999") }
        for (case in formats) {
            val format = CaptureFormat.fromId(case.id).policy
            format.hasMetrics shouldBe case.metrics
            for (kind in CaptureKind.entries) {
                format.canResumeAs(kind) shouldBe (case.resume == kind)
            }
        }
    }

    test("manifest copies preserve the original schema and apply its policy to incoming rows") {
        val row = portRow(1).copy(metrics = XLogMetrics(3, 13, 2, 17, 0))
        for (case in formats) {
            val policy = if (case.transactions) {
                CaptureManifest(case.id, portSource, "memory", portQuery).copy(executionComplete = true)
                    .also { it.schemaVersion shouldBe case.id }.policy
            } else {
                EvidenceManifest(case.id, portSource, "memory", portQuery, true).copy(executionComplete = true)
                    .also { it.schemaVersion shouldBe case.id }.policy
            }
            policy.forStorage(row) shouldBe if (case.metrics) row else row.copy(metrics = null)
            val absent = row.copy(metrics = null)
            policy.forStorage(absent) shouldBe absent
        }
    }

    for (case in formats) {
        test("reader and resume compatibility for ${case.id}") {
            val dir = tempdir().toPath()
            val transactions = CaptureStore(dir)
            val evidence = EvidenceStore(dir)
            val names = case.resume == CaptureKind.SERVICE_NAMES
            if (case.transactions) {
                transactions.save(CaptureManifest(case.id, portSource, "memory", portQuery, executionComplete = true))
            } else {
                evidence.save(EvidenceManifest(case.id, portSource, "memory", portQuery, names, executionComplete = true))
            }
            val file = dir.resolve("manifest.json")
            val original = Files.readString(file)
            checkAccess(case.transactions) { transactions.load().schemaVersion shouldBe case.id }
            checkAccess(case.profiles) { evidence.load().schemaVersion shouldBe case.id }
            checkAccess(case.search) { evidence.loadForSearch().schemaVersion shouldBe case.id }
            val source = MemorySource({ error("Completed captures must not request pages") })
            val options = CaptureOptions(true, 1, "memory")
            checkAccess(case.resume == CaptureKind.TRANSACTIONS) { capture(source, portQuery, options, transactions) }
            checkAccess(case.resume == CaptureKind.PROFILES) { captureEvidence(source, portQuery, options, evidence) }
            checkAccess(names) { captureEvidence(source, portQuery, options.copy(serviceNamesOnly = true), evidence) }
            Files.readString(file) shouldBe original
        }
    }
})
