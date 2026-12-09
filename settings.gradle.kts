pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
    id("com.vitorpamplona.magpie") version "0.2.3"
}

magpie {
    frozenLock.set(
        providers.gradleProperty("magpie.frozenLock")
            .orElse(providers.environmentVariable("CI"))
            .map { it.toBoolean() }
            .orElse(false),
    )
    group("com.vitorpamplona.crypto")
    group("com.vitorpamplona.schnorr256k1")
    group("com.vitorpamplona.negentropy")
    group("com.vitorpamplona.quartz")
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Morganite"
include(":app")
include(":unused-code")
project(":unused-code").projectDir = file("tools/unused-code")
include(":detekt-rules")
project(":detekt-rules").projectDir = file("tools/detekt-rules")
include(":architecture-tests")
project(":architecture-tests").projectDir = file("tools/architecture-tests")
