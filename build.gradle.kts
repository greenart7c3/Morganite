import dev.detekt.gradle.Detekt
import dev.detekt.gradle.DetektCreateBaselineTask
import kotlinx.kover.gradle.plugin.dsl.KoverProjectExtension
import kotlinx.kover.gradle.plugin.dsl.KoverReportFiltersConfig
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.gradle.ktlint) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kover)
}

fun gitHooksDir(root: File): File? {
    val dotGit = File(root, ".git")
    val gitDir = when {
        dotGit.isDirectory -> dotGit
        dotGit.isFile -> dotGit.readText().lineSequence()
            .firstOrNull { it.startsWith("gitdir:") }
            ?.removePrefix("gitdir:")?.trim()
            ?.let { root.resolve(it) }
            ?: return null
        else -> return null
    }
    val commonDir = File(gitDir, "commondir").takeIf { it.isFile }
        ?.let { gitDir.resolve(it.readText().trim()) }
        ?: gitDir
    return File(commonDir, "hooks").normalize()
}

val gitHooks = gitHooksDir(rootProject.rootDir)

tasks.register<Copy>("installGitHook") {
    description = "Installs the pre-commit and pre-push hooks from git-hooks/."
    from(File(rootProject.rootDir, "git-hooks/pre-commit"))
    from(File(rootProject.rootDir, "git-hooks/pre-push"))
    val hooks = gitHooks
    into(hooks ?: layout.buildDirectory.dir("tmp/no-git-hooks").get().asFile)
    onlyIf("this is a git checkout") { hooks != null }
    filePermissions {
        unix(0b111_101_101)
    }
}

val unusedCodeTool: Configuration = configurations.create("unusedCodeTool")

dependencies {
    unusedCodeTool(project(":unused-code"))
    kover(project(":app"))
}

val unusedCodeModules = listOf("app", "tools/architecture-tests", "tools/unused-code", "tools/detekt-rules")
val unusedCodeTokenDirs = listOf("tools/arti/src")
val composeDetektModules = setOf(":app")

val unusedCode = tasks.register<JavaExec>("unusedCode") {
    group = "verification"
    description = "Fails on non-private declarations nothing references and on unused catch parameters."
    classpath = unusedCodeTool
    mainClass.set("com.greenart7c3.morganite.tools.unused.MainKt")
    maxHeapSize = "512m"
    val root = rootDir
    args(listOf(root.absolutePath) + unusedCodeModules + "--" + unusedCodeTokenDirs)
    inputs.files(
        (unusedCodeModules + unusedCodeTokenDirs).map { dir ->
            fileTree(dir) {
                include("**/*.kt", "**/*.xml", "**/*.pro", "**/*.kts", "**/*.rs")
                exclude("**/build/**")
                exclude("**/detekt-baseline.xml")
            }
        },
    ).withPropertyName("sources").withPathSensitivity(PathSensitivity.RELATIVE)
    val marker = layout.buildDirectory.file("unused-code/ok")
    outputs.file(marker).withPropertyName("marker")
    outputs.cacheIf { true }
    doLast {
        marker.get().asFile.writeText("")
    }
}

tasks.register("detektAll") {
    group = "verification"
    description = "Checks the app and tool sources for complexity, Compose rules, comments, and unused code."
    dependsOn(
        ":app:detektDebug",
        ":app:detektDebugUnitTest",
        ":app:detektDebugAndroidTest",
        ":unused-code:detektMain",
        ":unused-code:detektTest",
        ":detekt-rules:detektMain",
        ":detekt-rules:detektTest",
        ":architecture-tests:detektMain",
        ":architecture-tests:detektTest",
    )
    dependsOn(unusedCode)
}

tasks.register("detektBaselineAll") {
    group = "verification"
    description = "Regenerates the detekt baselines of every module and source set."
    dependsOn(
        ":app:detektBaselineDebug",
        ":app:detektBaselineDebugUnitTest",
        ":app:detektBaselineDebugAndroidTest",
        ":unused-code:detektBaselineMain",
        ":unused-code:detektBaselineTest",
        ":detekt-rules:detektBaselineMain",
        ":detekt-rules:detektBaselineTest",
        ":architecture-tests:detektBaselineMain",
        ":architecture-tests:detektBaselineTest",
    )

    val modules = listOf(
        ":app" to "app",
        ":architecture-tests" to "tools/architecture-tests",
        ":unused-code" to "tools/unused-code",
        ":detekt-rules" to "tools/detekt-rules",
    )
    val taskBaselines = modules.map { (path, _) ->
        project(path).layout.buildDirectory.dir("detekt-baselines").get().asFile
    }
    val moduleBaselines = modules.map { (_, dir) -> File(rootDir, "$dir/detekt-baseline.xml") }
    inputs.files(taskBaselines).withPropertyName("taskBaselines")
    outputs.files(moduleBaselines).withPropertyName("moduleBaselines")

    doLast {
        val idPattern = Regex("<ID>(.*?)</ID>", RegexOption.DOT_MATCHES_ALL)
        modules.indices.forEach { index ->
            val taskDir = taskBaselines[index]
            val current = sortedSetOf<String>()
            val suppressed = sortedSetOf<String>()
            taskDir.listFiles { entry -> entry.isFile && entry.extension == "xml" }
                ?.sortedBy { it.name }
                ?.forEach { baselineTaskFile ->
                    val text = baselineTaskFile.readText()
                    val currentSection = text.substringAfter("<CurrentIssues>", "")
                        .substringBefore("</CurrentIssues>", "")
                    idPattern.findAll(currentSection).forEach { current += it.groupValues[1] }
                    val manual = text.substringAfter("<ManuallySuppressedIssues>", "")
                        .substringBefore("</ManuallySuppressedIssues>", "")
                    idPattern.findAll(manual).forEach { suppressed += it.groupValues[1] }
                }
            val out = moduleBaselines[index]
            out.parentFile.mkdirs()
            out.writeText(
                buildString {
                    append("<?xml version=\"1.0\" ?>\n")
                    append("<SmellBaseline>\n")
                    if (suppressed.isEmpty()) {
                        append("  <ManuallySuppressedIssues/>\n")
                    } else {
                        append("  <ManuallySuppressedIssues>\n")
                        suppressed.forEach { append("    <ID>$it</ID>\n") }
                        append("  </ManuallySuppressedIssues>\n")
                    }
                    append("  <CurrentIssues>\n")
                    current.forEach { append("    <ID>$it</ID>\n") }
                    append("  </CurrentIssues>\n")
                    append("</SmellBaseline>\n")
                },
            )
        }
    }
}

project(":app") {
    tasks.matching { it.name == "preBuild" }.configureEach {
        dependsOn(rootProject.tasks.named("installGitHook"))
    }
}

subprojects {
    plugins.withId("dev.detekt") {
        val baselineFile = project.layout.projectDirectory.file("detekt-baseline.xml")
        val usesMorganiteRules = project.path != ":detekt-rules"
        if (usesMorganiteRules) {
            dependencies.add("detektPlugins", project(":detekt-rules"))
        }
        extensions.configure<dev.detekt.gradle.extensions.DetektExtension> {
            source.setFrom("src")
            baseline.set(baselineFile)
            config.setFrom(
                listOfNotNull(
                    rootProject.file("config/detekt/detekt.yml"),
                    rootProject.file("config/detekt/compose.yml").takeIf { project.path in composeDetektModules },
                    rootProject.file("config/detekt/morganite.yml").takeIf { usesMorganiteRules },
                ),
            )
        }
        val generatedSources = project.layout.buildDirectory.get().asFile
        tasks.withType<Detekt>().configureEach {
            baseline.set(baselineFile)
            exclude { it.file.startsWith(generatedSources) }
        }
        tasks.withType<DetektCreateBaselineTask>().configureEach {
            baseline.set(project.layout.buildDirectory.file("detekt-baselines/$name.xml"))
            exclude { it.file.startsWith(generatedSources) }
        }
    }

    tasks.withType<KotlinCompile>().configureEach {
        compilerOptions {
            allWarningsAsErrors.set(true)
        }
    }
}

val koverRequested = gradle.startParameter.taskNames.any { it.contains("kover", ignoreCase = true) } ||
    providers.gradleProperty("enableKover").map { it.toBoolean() }.getOrElse(false)

fun KoverReportFiltersConfig.excludeGeneratedCode() {
    excludes {
        androidGeneratedClasses()
        classes(
            "*_Impl",
            "*_Impl\$*",
            "*BuildConfig*",
            "*ComposableSingletons*",
            "*Preview*",
        )
    }
}

subprojects {
    pluginManager.withPlugin("org.jetbrains.kotlinx.kover") {
        extensions.configure<KoverProjectExtension> {
            if (!koverRequested) {
                currentProject {
                    instrumentation {
                        disabledForAll = true
                    }
                }
            }
            reports {
                filters {
                    excludeGeneratedCode()
                }
            }
        }
    }
}

kover {
    reports {
        filters {
            excludeGeneratedCode()
        }
        total {
            html {
                onCheck = false
            }
            xml {
                onCheck = false
            }
        }
    }
}
