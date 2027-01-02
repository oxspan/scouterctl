package dev.scouterctl.adapters.files

import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

internal class CaptureFiles(private val directory: Path, private val damaged: () -> Nothing) {
    fun read(name: String, limit: Int): String {
        val file = directory.resolve(name)
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) damaged()
        return Files.newInputStream(file, NOFOLLOW_LINKS).use {
            val bytes = it.readNBytes(limit + 1)
            if (bytes.size > limit) damaged()
            bytes.toString(Charsets.UTF_8)
        }
    }

    fun write(name: String, content: String) {
        val partial = directory.resolve("$name.partial")
        Files.newOutputStream(partial, CREATE, TRUNCATE_EXISTING, WRITE, NOFOLLOW_LINKS).use {
            it.write(content.toByteArray(Charsets.UTF_8))
        }
        replaceAtomically(partial, directory.resolve(name))
    }

    fun fileDigest(name: String): String {
        val file = directory.resolve(name)
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) damaged()
        val hash = MessageDigest.getInstance("SHA-256")
        DigestInputStream(Files.newInputStream(file, NOFOLLOW_LINKS), hash).use {
            it.transferTo(OutputStream.nullOutputStream())
        }
        return HexFormat.of().formatHex(hash.digest())
    }

    fun digest(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
}
