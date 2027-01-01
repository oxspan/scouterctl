// Isolate CLI dependencies from the application and Gradle's Kotlin compiler.
val ktlintCli = configurations.create("ktlintCli") { isCanBeConsumed = false }

dependencies {
    add(ktlintCli.name, "com.pinterest.ktlint:ktlint-cli:1.8.0:all") { isTransitive = false }
}

val kotlinFiles = listOf("src/**/*.kt", "*.gradle.kts", "gradle/*.gradle.kts")

fun registerKtlint(name: String, format: Boolean) = tasks.register<JavaExec>(name) {
    group = if (format) "formatting" else "verification"
    description = if (format) "Format Kotlin sources and build scripts." else "Check Kotlin formatting."
    classpath = ktlintCli
    mainClass.set("com.pinterest.ktlint.Main")
    args("--baseline=config/ktlint/baseline.xml")
    if (format) args("--format")
    args(kotlinFiles)
}

registerKtlint("ktlintCheck", false)
registerKtlint("ktlintFormat", true)

val detektCli = configurations.create("detektCli") { isCanBeConsumed = false }

dependencies {
    add(detektCli.name, "io.gitlab.arturbosch.detekt:detekt-cli:1.23.8:all") { isTransitive = false }
}

fun registerDetekt(name: String, createBaseline: Boolean) = tasks.register<JavaExec>(name) {
    group = "verification"
    description = if (createBaseline) "Regenerate the Detekt baseline for review." else "Check Kotlin sources for new Detekt findings."
    classpath = detektCli
    mainClass.set("io.gitlab.arturbosch.detekt.cli.Main")
    args("--input", "src", "--baseline", "config/detekt/baseline.xml")
    if (createBaseline) args("--create-baseline")
}

registerDetekt("detekt", false)
registerDetekt("detektBaseline", true)

tasks.named("check") {
    dependsOn("ktlintCheck", "detekt")
}
