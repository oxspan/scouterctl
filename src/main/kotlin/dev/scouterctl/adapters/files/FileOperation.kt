package dev.scouterctl.adapters.files

import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import dev.scouterctl.core.UnexpectedFailure
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path

internal inline fun <T> fileOperation(checkpointDirectory: Path? = null, block: () -> T): T = try {
    block()
} catch (error: OperationFailure) {
    throw error
} catch (error: IOException) {
    val category = when (error) {
        is AccessDeniedException -> "AccessDeniedException"
        is NoSuchFileException -> "NoSuchFileException"
        is FileAlreadyExistsException -> "FileAlreadyExistsException"
        is AtomicMoveNotSupportedException -> "AtomicMoveNotSupportedException"
        is FileSystemException -> "FileSystemException"
        else -> "IOException"
    }
    val hint = if (checkpointDirectory != null &&
        Files.isRegularFile(checkpointDirectory.resolve("manifest.json"), NOFOLLOW_LINKS)
    ) {
        ". After resolving the file error, retry the same capture with --resume"
    } else {
        ""
    }
    throw OperationFailure(
        ErrorCode.IO_ERROR,
        "Local file I/O failed ($category); check the path, permissions and available disk space$hint",
    )
} catch (_: IllegalArgumentException) {
    throw UnexpectedFailure(ErrorCode.INVALID_ARGUMENT, "Invalid argument or manifest")
} catch (_: java.time.DateTimeException) {
    throw UnexpectedFailure(ErrorCode.INVALID_ARGUMENT, "Invalid date or timestamp")
} catch (_: Exception) {
    throw UnexpectedFailure(ErrorCode.PROTOCOL_ERROR, "Response could not be decoded")
}
