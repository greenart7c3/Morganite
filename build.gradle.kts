import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.gradle.ktlint) version (libs.versions.ktlint) apply false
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

project(":app") {
    tasks.matching { it.name == "preBuild" }.configureEach {
        dependsOn(rootProject.tasks.named("installGitHook"))
    }
}

subprojects {
    tasks.withType<KotlinCompile>().configureEach {
        compilerOptions {
            allWarningsAsErrors.set(true)
        }
    }
}
