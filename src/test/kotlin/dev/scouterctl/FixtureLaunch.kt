package dev.scouterctl

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.jar.JarFile

// Smoke tests run operator-selected, trusted builds. Reject options and ambiguous paths before launching a JVM.
internal fun fixturePath(raw: String): Path {
    require(raw.isNotBlank() && raw.none { it.isISOControl() || it == '"' }) { "Invalid fixture path" }
    val path = Path.of(raw)
    require(path.isAbsolute && path == path.normalize()) { "Expected an absolute fixture path without traversal" }
    return path.toRealPath()
}

internal fun fixtureJava(raw: String): String {
    val java = fixturePath(raw)
    require(java.fileName.toString() in setOf("java", "java.exe") && java.parent.fileName.toString() == "bin")
    require(Files.isRegularFile(java) && Files.isExecutable(java)) { "Expected a Java executable" }
    return java.toString()
}

internal fun fixtureJar(raw: String, entry: String): Path {
    val jar = fixturePath(raw)
    require(Files.isRegularFile(jar) && jar.fileName.toString().endsWith(".jar"))
    JarFile(jar.toFile()).use {
        require(it.getJarEntry(entry) != null) { "Missing fixture entry $entry" }
    }
    return jar
}

internal fun cliFixtureJar(): String {
    val jar = fixtureJar(System.getProperty("cli.jar"), "dev/scouterctl/MainKt.class")
    JarFile(jar.toFile()).use {
        require(it.manifest?.mainAttributes?.getValue("Main-Class") == "dev.scouterctl.MainKt")
    }
    return jar.toString()
}

internal fun fixtureClasspath(raw: String): String {
    val entries = raw.split(File.pathSeparator).mapNotNull { entry ->
        val wildcard = entry.endsWith("${File.separator}*")
        val value = if (wildcard) entry.dropLast(2) else entry
        require(value.isNotEmpty() && Path.of(value).isAbsolute) { "Expected absolute classpath entries" }
        // Gradle includes output directories for source sets that have no sources.
        if (Files.notExists(Path.of(value))) return@mapNotNull null
        val path = fixturePath(value)
        require(File.pathSeparatorChar !in path.toString())
        require(Files.isDirectory(path) || (!wildcard && Files.isRegularFile(path) && path.toString().endsWith(".jar")))
        if (wildcard) path.toString() + File.separator + "*" else path.toString()
    }
    require(entries.isNotEmpty()) { "No usable fixture classpath entries" }
    return entries.joinToString(File.pathSeparator)
}

internal fun collectorClasspath(root: Path): String {
    val configured = System.getenv("SCOUTER_COLLECTOR_CLASSPATH")
    return fixtureClasspath(
        configured ?: listOf(
            root.resolve("scouter.server/target/scouter-server-2.21.3.jar"),
            root.resolve("scouter.common/target/scouter-common-2.21.3.jar"),
            root.resolve("scouter.server/target/lib").toString() + File.separator + "*",
        ).joinToString(File.pathSeparator),
    )
}

internal fun stageJavaAgent(source: String, work: Path): Path {
    val selected = Path.of(source)
    require(selected.isAbsolute && selected == selected.normalize())
    val directory = requireNotNull(selected.parent).toRealPath()
    val jar = Files.list(directory).use { entries ->
        entries.filter { it.fileName == selected.fileName && Files.isRegularFile(it, NOFOLLOW_LINKS) }
            .findFirst().orElseThrow { IllegalArgumentException("Expected a regular Java Agent JAR") }
    }
    val agent = work.resolve("scouter.agent.jar")
    Files.newInputStream(jar, NOFOLLOW_LINKS).use { Files.copy(it, agent) }
    JarFile(agent.toFile()).use {
        require(it.manifest?.mainAttributes?.getValue("Premain-Class") == "scouter.agent.JavaAgent")
        require(it.getJarEntry("scouter/agent/JavaAgent.class") != null)
    }
    return agent
}
