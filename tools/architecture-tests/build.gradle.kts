plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.gradle.ktlint)
    alias(libs.plugins.detekt)
}

kotlin {
    jvmToolchain(21)
}

tasks.test {
    useJUnit()
    inputs.files(
        rootProject.fileTree(".") {
            include("**/src/**/*.kt")
            exclude("**/build/**")
        },
    ).withPropertyName("repoKotlinSources").withPathSensitivity(PathSensitivity.RELATIVE)
}

dependencies {
    testImplementation(libs.konsist)
    testImplementation(libs.junit)
}
