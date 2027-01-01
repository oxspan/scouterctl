package dev.scouterctl

import dev.scouterctl.bootstrap.BuildInfo
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class CommandArchiveSafetyTest :
    FunSpec({
        test("installation directories use release versions with three numeric components") {
            checkedPackageVersion("0.10.21") shouldBe "0.10.21"
            for (invalid in listOf("", "01.2.3", "1.2", "release/1.2.3", "1.2.3/config")) {
                shouldThrow<IllegalArgumentException> { checkedPackageVersion(invalid) }
            }
        }

        test("lifecycle rejects a previous package with a non-release version") {
            val candidate = Path.of(System.getProperty("cli.distribution"))
            val libraries = ZipFile(candidate.toFile()).use { zip ->
                zip.entries().asSequence().filter { !it.isDirectory && "/lib/" in it.name }
                    .map { it.name.substringAfter("/lib/") }.toSet()
            }
            val previous = tempdir().toPath().resolve("previous.zip")
            ZipOutputStream(Files.newOutputStream(previous)).use { zip ->
                zip.putNextEntry(ZipEntry("scouterctl-preview/version.txt"))
                zip.write("preview".toByteArray())
                zip.closeEntry()
            }

            shouldThrow<IllegalArgumentException> {
                verifyInstallLifecycle(candidate, previous, BuildInfo.version, libraries)
            }.message shouldBe "Expected a major.minor.patch package version"
        }

        for (unsafe in listOf("/escape", "C:/escape", "../escape", "nested/../../escape", "nested\\escape")) {
            test("package validation rejects unsafe relative archive member $unsafe before installation") {
                val original = Path.of(System.getProperty("cli.distribution"))
                val damaged = tempdir().toPath().resolve("package.zip")
                val libraries = ZipFile(original.toFile()).use { zip ->
                    val entries = zip.entries().asSequence().toList()
                    ZipOutputStream(Files.newOutputStream(damaged)).use { output ->
                        for (entry in entries) {
                            output.putNextEntry(ZipEntry(entry.name))
                            if (!entry.isDirectory) zip.getInputStream(entry).use { it.copyTo(output) }
                            output.closeEntry()
                        }
                        output.putNextEntry(ZipEntry("scouterctl-${BuildInfo.version}/$unsafe"))
                        output.write("unexpected outside file".toByteArray())
                        output.closeEntry()
                    }
                    entries.filter {
                        !it.isDirectory && "/lib/" in it.name
                    }.map { it.name.substringAfter("/lib/") }.toSet()
                }

                shouldThrow<IllegalStateException> {
                    readCommandArchive(damaged, BuildInfo.version, libraries)
                }.message shouldBe "Unsafe package entry"
            }
        }
    })
