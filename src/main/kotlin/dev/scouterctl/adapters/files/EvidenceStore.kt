package dev.scouterctl.adapters.files

import com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE
import com.sun.nio.file.ExtendedOpenOption.NOSHARE_READ
import com.sun.nio.file.ExtendedOpenOption.NOSHARE_WRITE
import dev.scouterctl.adapters.serialization.EvidenceRecordDto
import dev.scouterctl.adapters.serialization.decodeManifest
import dev.scouterctl.adapters.serialization.encodeManifest
import dev.scouterctl.adapters.serialization.json
import dev.scouterctl.adapters.serialization.toDto
import dev.scouterctl.adapters.serialization.toModel
import dev.scouterctl.adapters.serialization.unsupportedCapture
import dev.scouterctl.application.EvidenceRepository
import dev.scouterctl.core.CaptureMode
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.EvidenceManifest
import dev.scouterctl.core.EvidencePage
import dev.scouterctl.core.EvidenceRecord
import dev.scouterctl.core.MAX_CAPTURE_PAGES
import dev.scouterctl.core.MAX_PROFILE_PAGE_SIZE
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.ProfileAvailability
import kotlinx.serialization.encodeToString
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE

private const val MAX_MANIFEST_BYTES = 8_388_608
private const val MAX_PAGE_BYTES = 16_777_216

class EvidenceStore(private val directory: Path) : EvidenceRepository {
    private val files = CaptureFiles(directory, ::damaged)
    private var writing = false
    private var expectedManifest: String? = null

    override fun <T> withWriter(resume: Boolean, action: () -> T): T = fileOperation {
        if (resume) requireCaptureDirectory(directory) else create()
        val windows = System.getProperty("os.name").startsWith("Windows")
        val options = mutableSetOf<OpenOption>(CREATE, WRITE, NOFOLLOW_LINKS)
        if (windows) options.addAll(listOf(NOSHARE_READ, NOSHARE_WRITE, NOSHARE_DELETE))
        val opened = try {
            FileChannel.open(directory.resolve(".writer.lock"), options)
        } catch (_: FileSystemException) {
            writerUnavailable()
        }
        opened.use { channel ->
            if (!windows) {
                try {
                    if (channel.tryLock() == null) writerUnavailable()
                } catch (_: OverlappingFileLockException) {
                    writerUnavailable()
                }
            }
            writing = true
            expectedManifest = null
            try {
                action()
            } finally {
                writing = false
                expectedManifest = null
            }
        }
    }

    override fun create() = createCaptureDirectory(directory)

    override fun load() = loadManifest(setOf(CaptureMode.PROFILES))
    override fun loadForSearch() = loadManifest(setOf(CaptureMode.PROFILES, CaptureMode.SERVICE_NAMES))
    override fun loadTransactions() = loadManifest(setOf(CaptureMode.TRANSACTIONS))

    private fun loadManifest(allowed: Set<CaptureMode>): EvidenceManifest = fileOperation {
        requireCaptureDirectory(directory)
        val content = files.read("manifest.json", MAX_MANIFEST_BYTES)
        if (writing) expectedManifest = content
        val manifest = decodeManifest(content)
        if (manifest.mode !in allowed) unsupportedCapture()
        manifest.query.validate()
        if (manifest.mode == CaptureMode.PROFILES) {
            if (manifest.query.pageSize > MAX_PROFILE_PAGE_SIZE) damaged()
        } else if (manifest.pages.any { it.unavailableProfiles != 0 }) {
            damaged()
        }
        if (manifest.pages.size > MAX_CAPTURE_PAGES) damaged()
        if (manifest.cursor.txid.toLongOrNull() == null || manifest.cursor.bucketTime < 0) damaged()
        manifest
    }

    override fun save(manifest: EvidenceManifest) = fileOperation(checkpointDirectory = directory) {
        if (writing) {
            val exists = Files.exists(directory.resolve("manifest.json"), NOFOLLOW_LINKS)
            val changed = if (expectedManifest == null) {
                exists
            } else {
                !exists || files.read("manifest.json", MAX_MANIFEST_BYTES) != expectedManifest
            }
            if (changed) {
                throw OperationFailure(
                    ErrorCode.IO_ERROR,
                    "Capture checkpoint changed during this invocation; stop other " +
                        "writers and validate before resuming",
                )
            }
        }
        val content = manifest.encodeManifest()
        if (content.toByteArray(Charsets.UTF_8).size > MAX_MANIFEST_BYTES) {
            throw OperationFailure(ErrorCode.PARTIAL_RESULT, "Capture checkpoint exceeds 8 MiB")
        }
        files.write("manifest.json", content)
        if (writing) expectedManifest = content
    }

    override fun writePage(index: Int, records: List<EvidenceRecord>): EvidencePage =
        fileOperation(checkpointDirectory = directory) {
            val content = records.joinToString("") { json.encodeToString(it.toDto()) + "\n" }
            val bytes = content.toByteArray(Charsets.UTF_8)
            if (bytes.size >
                MAX_PAGE_BYTES
            ) {
                throw OperationFailure(
                    ErrorCode.PARTIAL_RESULT,
                    "Evidence page exceeds 16 MiB; use a smaller page-size",
                )
            }
            val hash = files.digest(bytes)
            val name = "page-%06d-%s.jsonl".format(index + 1, hash)
            files.write(name, content)
            EvidencePage(
                name,
                hash,
                records.size,
                records.count {
                    it.profileStatus == ProfileAvailability.UNAVAILABLE
                },
            )
        }

    override fun readPage(manifest: EvidenceManifest, index: Int): List<EvidenceRecord> = fileOperation {
        val page = manifest.pages[index]
        if (!page.sha256.matches(Regex("[0-9a-f]{64}")) ||
            page.name != "page-%06d-%s.jsonl".format(index + 1, page.sha256)
        ) {
            damaged()
        }
        val content = files.read(page.name, MAX_PAGE_BYTES)
        if (files.digest(content.toByteArray(Charsets.UTF_8)) != page.sha256) damaged()
        val records = content.lineSequence().filter {
            it.isNotEmpty()
        }.map { json.decodeFromString<EvidenceRecordDto>(it).toModel() }.toList()
        if (records.size != page.records || records.size > manifest.query.pageSize ||
            records.count { it.profileStatus == ProfileAvailability.UNAVAILABLE } != page.unavailableProfiles
        ) {
            damaged()
        }
        records.forEach { validateRecord(manifest, it) }
        records
    }

    override fun forEachRecord(manifest: EvidenceManifest, consume: (EvidenceRecord) -> Unit) = fileOperation {
        val ids = mutableSetOf<String>()
        manifest.pages.indices.forEach { index ->
            readPage(manifest, index).forEach {
                if (!ids.add(it.xlog.txid)) damaged()
                consume(it)
            }
        }
    }
}

private fun validateRecord(manifest: EvidenceManifest, record: EvidenceRecord) {
    val xlog = record.xlog
    if (xlog.txid.toLongOrNull() == null || xlog.objHash != manifest.query.objHash ||
        xlog.endTime !in manifest.query.from until manifest.query.to
    ) {
        damaged()
    }
    val withoutProfiles = manifest.mode != CaptureMode.PROFILES
    if (withoutProfiles != (record.profileStatus == ProfileAvailability.NOT_REQUESTED)) damaged()
    if (manifest.mode != CaptureMode.SERVICE_NAMES && record.serviceName != null) damaged()
    when (record.profileStatus) {
        ProfileAvailability.AVAILABLE -> if (record.profile == null || record.profile.txid != xlog.txid) damaged()
        ProfileAvailability.NOT_REQUESTED, ProfileAvailability.UNAVAILABLE -> if (record.profile != null) damaged()
    }
}

private fun damaged(): Nothing =
    throw OperationFailure(ErrorCode.IO_ERROR, "Capture integrity or record validation failed")
private fun writerUnavailable(): Nothing = throw OperationFailure(
    ErrorCode.IO_ERROR,
    "Profile capture writer lock is unavailable; stop other writers and check write permissions",
)
