package com.greenart7c3.morganite.architecture

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.declaration.KoFileDeclaration
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchitectureTest {
    private fun KoFileDeclaration.relativePath(): String {
        val normalized = path.replace('\\', '/')
        return normalized.substringAfter("/com/greenart7c3/morganite/", normalized)
    }

    private fun assertRatchet(
        rule: String,
        actual: Set<String>,
        allowed: Set<String>,
    ) {
        val added = (actual - allowed).sorted()
        val fixed = (allowed - actual).sorted()
        assertTrue(
            "$rule\n" +
                "New violations (fix the code or move it to an allowed layer, do not extend the list):\n" +
                added.joinToString("\n"),
            added.isEmpty(),
        )
        assertTrue(
            "$rule\n" +
                "These allow-list entries no longer violate the rule, delete them:\n" +
                fixed.joinToString("\n"),
            fixed.isEmpty(),
        )
    }

    @Test
    fun `the ui package does not talk to the databases`() {
        val actual = appSources
            .filter { it.relativePath().startsWith("ui/") }
            .filterNot { it.relativePath().endsWith("ViewModel.kt") }
            .filter { file ->
                file.imports.any { it.name in databaseClasses } ||
                    databaseOrDaoCall.containsMatchIn(file.text)
            }
            .map { it.relativePath() }
            .toSet()

        assertRatchet(
            "ui/ files must load data through a ViewModel or repository interface, not a Room DAO:",
            actual,
            databaseInUi,
        )
    }

    @Test
    fun `Morganite container access can only shrink`() {
        val actual = appSources
            .filter { it.relativePath() != "Morganite.kt" }
            .filter { file ->
                file.imports.any { it.name == "com.greenart7c3.morganite.morganite" } ||
                    morganiteInstanceAccess.containsMatchIn(file.text) ||
                    containerCast.containsMatchIn(file.text) ||
                    (
                        file.packagee?.name == "com.greenart7c3.morganite" &&
                            unimportedMorganiteExtension.containsMatchIn(
                                file.text.lines().filterNot { it.startsWith("import ") }.joinToString("\n"),
                            )
                        )
            }
            .map { it.relativePath() }
            .toSet()

        assertRatchet(
            "Morganite.instance / Context.morganite hands out the whole container: pass narrow interfaces " +
                "(or CompositionLocals in composables) instead. Android entry points are the exception.",
            actual,
            containerAccessUsers,
        )
    }

    @Test
    fun `non-ui layers do not render Compose UI`() {
        val actual = appSources
            .filter { file ->
                val rel = file.relativePath()
                nonUiPackages.any { rel.startsWith(it) }
            }
            .filter { file -> file.imports.any { it.name.isComposeUiAndNotText() } }
            .map { it.relativePath() }
            .toSet()

        assertTrue(
            "Non-UI packages must not depend on Compose UI (androidx.compose.ui.text is data, not UI):\n" +
                actual.sorted().joinToString("\n"),
            actual.isEmpty(),
        )
    }

    @Test
    fun `ViewModels are named ViewModel`() {
        val misnamed = scope.classes()
            .filter { koClass -> koClass.hasParentWithName("ViewModel") || koClass.hasParentWithName("AndroidViewModel") }
            .filterNot { it.name.endsWith("ViewModel") }
            .map { "${it.containingFile.moduleName}/${it.containingFile.relativePath()}: ${it.name}" }

        assertTrue("ViewModel subclasses must end in ViewModel:\n" + misnamed.joinToString("\n"), misnamed.isEmpty())
    }

    private fun String.isComposeUiAndNotText(): Boolean = startsWith("androidx.compose.ui.") && !startsWith("androidx.compose.ui.text.")

    private companion object {
        val scope by lazy { Konsist.scopeFromProject() }

        val appSources by lazy {
            scope.files.filter { file ->
                val path = file.path.replace('\\', '/')
                val sourceSet = path.substringAfter("/src/", "").substringBefore('/')
                file.moduleName == "app" &&
                    sourceSet.isNotEmpty() &&
                    !sourceSet.startsWith("test") &&
                    !sourceSet.startsWith("androidTest")
            }
        }

        val nonUiPackages = listOf("blossom/", "data/", "logs/", "service/", "tor/")

        val databaseClasses = setOf(
            "com.greenart7c3.morganite.blossom.BlossomDatabase",
            "com.greenart7c3.morganite.blossom.UploadDao",
            "com.greenart7c3.morganite.logs.LogDatabase",
            "com.greenart7c3.morganite.logs.LogDao",
        )

        val databaseOrDaoCall = Regex("""\.(uploadDao|logDao)\(|\b(blossomDatabase|logDatabase)\b|\b(BlossomDatabase|LogDatabase)\.getInstance\(""")

        val morganiteInstanceAccess = Regex("""\bMorganite\.instance\b""")

        val containerCast = Regex("""\bas\??\s+(com\.greenart7c3\.morganite\.)?Morganite\b""")

        val unimportedMorganiteExtension = Regex("""(?<![\w-])morganite(?![\w-])""")

        val databaseInUi = setOf(
            "ui/files/FilesScreen.kt",
            "ui/logs/LogsScreen.kt",
        )

        val containerAccessUsers = setOf(
            "CustomHttpServer.kt",
            "MainActivity.kt",
            "ServerUtils.kt",
            "logs/MorganiteLog.kt",
            "tor/TorManager.kt",
            "ui/common/MorganiteComponents.kt",
            "ui/files/BlobPreviews.kt",
            "ui/files/FilesScreen.kt",
            "ui/home/HomeScreen.kt",
            "ui/logs/LogsScreen.kt",
            "ui/settings/SettingsScreen.kt",
        )
    }
}
