package dev.scouterctl.adapters.files

import dev.scouterctl.adapters.serialization.decodeLegacyTransactions
import dev.scouterctl.adapters.serialization.json
import dev.scouterctl.adapters.serialization.toDto
import dev.scouterctl.application.CaptureRepository
import dev.scouterctl.core.CaptureManifest
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.PageFile
import dev.scouterctl.core.XLogRecord
import kotlinx.serialization.encodeToString
import java.nio.file.Files
import java.nio.file.Path

class CaptureStore(private val directory: Path) : CaptureRepository {
    private val files = CaptureFiles(directory, ::damaged)

    fun create() = createCaptureDirectory(directory)
    override fun loadLegacy(): CaptureManifest? = fileOperation {
        requireCaptureDirectory(directory)
        val path = directory.resolve("manifest.json")
        val content = Files.newInputStream(path, java.nio.file.LinkOption.NOFOLLOW_LINKS).bufferedReader().use {
            it.readText()
        }
        decodeLegacyTransactions(content)
    }
    override fun save(manifest: CaptureManifest) = fileOperation(checkpointDirectory = directory) {
        files.write("manifest.json", json.encodeToString(manifest.toDto()))
    }
    override fun validate(manifest: CaptureManifest) = fileOperation {
        manifest.files.forEachIndexed { index, entry ->
            if (entry.name != "page-%06d.jsonl".format(index + 1) ||
                files.fileDigest(entry.name) != entry.sha256
            ) {
                damaged()
            }
        }
    }
    override fun writePage(index: Int, records: List<XLogRecord>): PageFile =
        fileOperation(checkpointDirectory = directory) {
            val name = "page-%06d.jsonl".format(index + 1)
            val content = records.joinToString("") { json.encodeToString(it.toDto()) + "\n" }
            files.write(name, content)
            PageFile(name, files.digest(content.toByteArray(Charsets.UTF_8)), records.size)
        }

    private fun damaged(): Nothing = throw OperationFailure(ErrorCode.IO_ERROR, "Capture file integrity check failed")
}
