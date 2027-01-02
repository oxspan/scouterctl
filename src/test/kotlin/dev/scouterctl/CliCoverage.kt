package dev.scouterctl

import java.nio.file.Path
import java.util.UUID

/** Explicit JVM arguments keep coverage instrumentation out of stdout/stderr. */
internal fun cliCoverageOptions(): List<String> {
    val configuredAgent = System.getProperty("coverage.agent") ?: return emptyList()
    val agent = Path.of("build/coverage-agent/jacocoagent.jar").toAbsolutePath()
    val directory = Path.of("build/jacoco").toAbsolutePath()
    require(fixturePath(configuredAgent) == agent && fixturePath(System.getProperty("coverage.directory")) == directory)
    require(listOf(agent, directory).none { ',' in it.toString() || '=' in it.toString() })
    val destination = directory.resolve("cli-${UUID.randomUUID()}.exec")
    return listOf("-javaagent:$agent=destfile=$destination,append=false,includes=dev.scouterctl.*")
}

internal fun cliJavaCommand(jar: String = cliFixtureJar(), jvmOptions: List<String> = emptyList()): List<String> =
    listOf(Path.of(System.getProperty("java.home"), "bin", "java").toString()) +
        cliCoverageOptions() + jvmOptions + listOf("-jar", jar)

/** The Gradle-generated command launcher reads JAVA_OPTS without printing it. */
internal fun MutableMap<String, String>.withCliCoverage() {
    val options = cliCoverageOptions()
    if (options.isNotEmpty()) {
        this["JAVA_OPTS"] = listOfNotNull(this["JAVA_OPTS"], options.joinToString(" ") { "\"$it\"" }).joinToString(" ")
    }
}
