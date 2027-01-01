package dev.scouterctl.adapters.files

import dev.scouterctl.adapters.serialization.CaptureManifestDto
import dev.scouterctl.adapters.serialization.json
import dev.scouterctl.adapters.serialization.requireCaptureSchema
import dev.scouterctl.adapters.serialization.toDto
import dev.scouterctl.adapters.serialization.toModel
import dev.scouterctl.adapters.serialization.unsupportedCapture
import dev.scouterctl.application.CaptureRepository
import dev.scouterctl.core.CaptureManifest
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.PageFile
import dev.scouterctl.core.XLogRecord
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

class CaptureStore(private val directory: Path) : CaptureRepository {
    fun create() = createCaptureDirectory(directory)
    override fun loadLegacy(): CaptureManifest? = fileOperation {
        requireCaptureDirectory(directory)
        val path = directory.resolve("manifest.json")
        val content = Files.newInputStream(path, java.nio.file.LinkOption.NOFOLLOW_LINKS).bufferedReader().use {
            it.readText()
        }
        val root = json.parseToJsonElement(content) as? JsonObject ?: unsupportedCapture()
        if ("schemaVersion" !in root) return@fileOperation null
        requireCaptureSchema(content, "scouterctl.capture/v1")
        json.decodeFromString<CaptureManifestDto>(content).toModel()
    }
    override fun save(manifest: CaptureManifest) = fileOperation(checkpointDirectory = directory) {
        atomicWrite(directory.resolve("manifest.json"), json.encodeToString(manifest.toDto()))
    }
    override fun validate(manifest: CaptureManifest) = fileOperation {
        manifest.files.forEachIndexed { index, entry ->
            if (entry.name != "page-%06d.jsonl".format(index + 1) ||
                digest(Files.readAllBytes(directory.resolve(entry.name))) != entry.sha256
            ) {
                throw OperationFailure(ErrorCode.IO_ERROR, "Capture file integrity check failed")
            }
        }
    }
    override fun writePage(index: Int, records: List<XLogRecord>): PageFile =
        fileOperation(checkpointDirectory = directory) {
            val name = "page-%06d.jsonl".format(index + 1)
            val content = records.joinToString("") { json.encodeToString(it.toDto()) + "\n" }
            atomicWrite(directory.resolve(name), content)
            PageFile(name, digest(content.toByteArray(Charsets.UTF_8)), records.size)
        }
    private fun atomicWrite(path: Path, content: String) {
        val partial = path.resolveSibling(path.fileName.toString() + ".partial")
        Files.writeString(partial, content)
        replaceAtomically(partial, path)
    }
    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }
}
