package dev.scouterctl.adapters.files

import dev.scouterctl.adapters.serialization.CounterCaptureManifestDto
import dev.scouterctl.adapters.serialization.CounterPointDto
import dev.scouterctl.adapters.serialization.json
import dev.scouterctl.adapters.serialization.requireCaptureSchema
import dev.scouterctl.adapters.serialization.toDto
import dev.scouterctl.adapters.serialization.toModel
import dev.scouterctl.application.CounterCaptureRepository
import dev.scouterctl.core.CounterCaptureManifest
import dev.scouterctl.core.CounterChunkFile
import dev.scouterctl.core.CounterPoint
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.MAX_CHUNK_RECORDS
import dev.scouterctl.core.OperationFailure
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.Locale

private const val MAX_FILE_BYTES = 16_777_216
private const val MAX_VALUE_LENGTH = 256

class CounterCaptureStore(private val directory: Path) : CounterCaptureRepository {
    private val files = CaptureFiles(directory, ::damaged)
    private var channel: FileChannel? = null

    override fun create(): Unit = fileOperation {
        Files.createDirectory(directory)
        lock()
    }

    override fun load(): CounterCaptureManifest = fileOperation {
        lock()
        val content = files.read("manifest.json", MAX_FILE_BYTES)
        requireCaptureSchema(content, "scouterctl.counter-capture/v1")
        decode<CounterCaptureManifestDto>(content).toModel()
    }

    override fun save(manifest: CounterCaptureManifest) = fileOperation {
        val content = json.encodeToString(manifest.toDto())
        if (content.toByteArray(Charsets.UTF_8).size > MAX_FILE_BYTES) {
            throw OperationFailure(ErrorCode.PARTIAL_RESULT, "Counter checkpoint exceeds 16 MiB")
        }
        files.write("manifest.json", content)
    }

    override fun writeChunk(index: Int, points: List<CounterPoint>): CounterChunkFile = fileOperation {
        val content = points.joinToString("") { json.encodeToString(it.toDto()) + "\n" }
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (points.size > MAX_CHUNK_RECORDS || bytes.size > MAX_FILE_BYTES) {
            throw OperationFailure(
                ErrorCode.PARTIAL_RESULT,
                "Counter chunk is too large; restart with smaller chunk-minutes",
            )
        }
        val name = "chunk-%06d.jsonl".format(Locale.ROOT, index + 1)
        files.write(name, content)
        CounterChunkFile(name, files.digest(bytes), points.size)
    }

    private fun validateValue(point: CounterPointDto) {
        when (point.availability) {
            "available" -> if (point.value == null || point.value.length > MAX_VALUE_LENGTH ||
                point.value.toBigDecimalOrNull() == null
            ) {
                damaged()
            }

            "unsupported" -> if (point.value != null) damaged()

            else -> damaged()
        }
    }

    override fun validate(manifest: CounterCaptureManifest): Unit = fileOperation {
        manifest.validate()
        manifest.chunks.forEachIndexed { index, chunk ->
            val file = chunk.file
            if (file.name != "chunk-%06d.jsonl".format(Locale.ROOT, index + 1) ||
                !file.sha256.matches(Regex("[0-9a-f]{64}"))
            ) {
                damaged()
            }
            val content = files.read(file.name, MAX_FILE_BYTES)
            if (files.digest(content.toByteArray(Charsets.UTF_8)) != file.sha256) damaged()
            val points = content.lineSequence().filter { it.isNotEmpty() }.map { decode<CounterPointDto>(it) }.toList()
            if (points.size != file.records) damaged()
            points.forEach { point ->
                if (point.time < chunk.query.from || point.time >= chunk.query.to) damaged()
                validateValue(point)
            }
        }
    }

    override fun close() {
        channel?.close()
        channel = null
    }

    private fun lock() {
        if (channel != null) return
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) damaged()
        val opened = FileChannel.open(directory.resolve(".lock"), CREATE, WRITE, NOFOLLOW_LINKS)
        try {
            if (opened.tryLock() == null) throw OperationFailure(ErrorCode.IO_ERROR, "Counter capture is in use")
            channel = opened
        } catch (_: OverlappingFileLockException) {
            throw OperationFailure(ErrorCode.IO_ERROR, "Counter capture is in use")
        } finally {
            if (channel !== opened) opened.close()
        }
    }

    private inline fun <reified T> decode(content: String): T = try {
        json.decodeFromString<T>(content)
    } catch (_: SerializationException) {
        damaged()
    }

    private fun damaged(): Nothing =
        throw OperationFailure(ErrorCode.IO_ERROR, "Counter capture integrity check failed")
}
