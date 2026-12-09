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
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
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
