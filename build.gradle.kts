plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.detekt) apply false
}

// Static analysis, the same for every module: detekt's defaults with config/detekt/detekt.yml over them, no baseline.
// `./gradlew detekt` (and so `check`) also runs checkSourceFiles, which holds the two limits detekt cannot.
subprojects {
    apply(plugin = "io.gitlab.arturbosch.detekt")
    extensions.configure<io.gitlab.arturbosch.detekt.extensions.DetektExtension> {
        buildUponDefaultConfig = true
        config.setFrom(rootProject.file("config/detekt/detekt.yml"))
        // Every source set, the app's debug one included.
        source.setFrom("src")
    }

    val checkSourceFiles = tasks.register("checkSourceFiles") {
        group = "verification"
        description = "Fails on a Kotlin file over the line limit (400, tests 600) and on print() in place of a log."
        val sources = fileTree("src") { include("**/*.kt") }
        val root = rootDir
        inputs.files(sources)
        doLast {
            val problems = sources.files.sorted().flatMap { file -> sourceFileProblems(file, file.relativeTo(root).path) }
            if (problems.isNotEmpty()) throw GradleException(problems.joinToString("\n", prefix = "Source file limits:\n"))
        }
    }
    tasks.named("detekt") { dependsOn(checkSourceFiles) }
}

val maximumFileLines = 400
val maximumTestFileLines = 600

// What detekt would need resolved types to see: output that goes round android.util.Log and the `log` a class is given.
val printCall = Regex("""(?<![\w.`])print(ln)?\(|\bSystem\.(out|err)\b""")

fun sourceFileProblems(file: File, path: String): List<String> {
    val lines = file.readLines()
    val isTest = "/src/test/" in "/$path"
    val limit = if (isTest) maximumTestFileLines else maximumFileLines
    val tooLong = if (lines.size > limit) listOf("$path has ${lines.size} lines; the limit is $limit") else emptyList()
    val prints = if (isTest) emptyList() else lines.withIndex()
        .filter { (_, line) -> !line.trimStart().startsWith("//") && !line.trimStart().startsWith("*") && printCall.containsMatchIn(line) }
        .map { (index, _) -> "$path:${index + 1} prints; log through android.util.Log in the app, or the `log` the class is given" }
    return tooLong + prints
}
