package dev.scouterctl

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import java.io.File
import java.nio.file.Files

class FixtureLaunchTest :
    FunSpec({
        test("only the documented HTTPS endpoint can generate host network traffic") {
            val url = "https://api.github.com/repos/scouter-project/scouter/releases/tags/v2.21.3"
            networkProbeUri(url).toString() shouldBe url
            for (value in listOf("http://localhost", "$url?other", "$url/..", "file:///tmp/test")) {
                shouldThrow<IllegalArgumentException> { networkProbeUri(value) }
            }
        }
        test("fixture launches reject options and ambiguous paths") {
            val dir = tempdir().toPath()
            for (value in listOf("-version", "@args", "relative.jar", "$dir\n", dir.resolve("../other").toString())) {
                shouldThrow<IllegalArgumentException> { fixturePath(value) }
            }
            shouldThrow<IllegalArgumentException> { fixtureJava(cliFixtureJar()) }
            shouldThrow<IllegalArgumentException> { fixtureJar(cliFixtureJar(), "scouter/agent/JavaAgent.class") }
            shouldThrow<IllegalArgumentException> { fixtureClasspath(dir.toString() + File.pathSeparator) }
            val wildcard = dir.toString() + File.separator + "*"
            fixtureClasspath(wildcard) shouldBe dir.toRealPath().toString() + File.separator + "*"
        }
        test("agent staging rejects symbolic links before copying") {
            val dir = tempdir().toPath()
            val file = Files.writeString(dir.resolve("original.jar"), "not an agent")
            val linked = Files.createSymbolicLink(dir.resolve("linked.jar"), file)
            shouldThrow<IllegalArgumentException> { stageJavaAgent(linked.toString(), dir) }
            Files.exists(dir.resolve("scouter.agent.jar")) shouldBe false
        }
        test("release checksum checks refuse a linked input even with matching bytes") {
            val dir = tempdir().toPath()
            val file = Files.writeString(dir.resolve("input.jar"), "contents")
            val digest = sha256(Files.readAllBytes(file))
            Files.writeString(dir.resolve("SHA256SUMS"), "$digest  input.jar\n")
            verifySums(dir, setOf("input.jar"))
            val original = Files.move(file, dir.resolve("original.jar"))
            Files.createSymbolicLink(file, original)
            shouldThrow<IllegalStateException> { verifySums(dir, setOf("input.jar")) }
        }
    })
