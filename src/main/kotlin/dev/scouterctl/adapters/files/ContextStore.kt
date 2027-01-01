package dev.scouterctl.adapters.files

import dev.scouterctl.adapters.serialization.ContextConfigDto
import dev.scouterctl.adapters.serialization.json
import dev.scouterctl.adapters.serialization.toDto
import dev.scouterctl.adapters.serialization.toModel
import dev.scouterctl.application.ContextRepository
import dev.scouterctl.core.ContextConfig
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions

class ContextStore(private val path: Path) : ContextRepository {
    override fun read(): ContextConfig = fileOperation {
        val text = try {
            Files.readString(path)
        } catch (_: NoSuchFileException) {
            return@fileOperation ContextConfig()
        }
        try {
            json.decodeFromString<ContextConfigDto>(text).toModel().also { it.validate() }
        } catch (_: SerializationException) {
            throw OperationFailure(
                ErrorCode.INVALID_ARGUMENT,
                "Invalid context config; repair it or select another SCOUTERCTL_CONFIG file",
            )
        }
    }

    override fun update(change: (ContextConfig) -> ContextConfig): ContextConfig = fileOperation {
        val parent = path.toAbsolutePath().parent
        Files.createDirectories(parent)
        FileChannel.open(path.resolveSibling("${path.fileName}.lock"), CREATE, WRITE).use { channel ->
            val lock =
                channel.tryLock()
                    ?: throw OperationFailure(ErrorCode.IO_ERROR, "Context config is busy; retry the command")
            lock.use {
                val updated = change(read())
                updated.validate()
                val temporary = if (Files.getFileStore(parent).supportsFileAttributeView("posix")) {
                    val permissions = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
                    Files.createTempFile(parent, ".scouterctl-", ".tmp", permissions)
                } else {
                    Files.createTempFile(parent, ".scouterctl-", ".tmp")
                }
                try {
                    Files.writeString(temporary, json.encodeToString(updated.toDto()) + "\n")
                    replaceAtomically(temporary, path)
                } finally {
                    Files.deleteIfExists(temporary)
                }
                return@fileOperation updated
            }
        }
    }
}
