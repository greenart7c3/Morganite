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
            .filter { file ->
                file.imports.any { databaseImport.matches(it.name) } ||
                    databaseOrDaoCall.containsMatchIn(file.text)
            }
            .map { it.relativePath() }
            .toSet()

        assertRatchet(
            "ui/ files must load data through narrow data/ interfaces and models, not Room databases, DAOs, or entities:",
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
                                file.text.lines()
                                    .filterNot { it.startsWith("import ") || it.startsWith("package ") }
                                    .joinToString("\n"),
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
            .filterNot { file ->
                val rel = file.relativePath()
                rel.startsWith("ui/") || rel == "MainActivity.kt"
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

    @Test
    fun `OkHttp clients are built only in TorHttpClients with PrivateAddressGuard`() {
        val builders = appSources
            .filter { file -> okHttpBuilder.containsMatchIn(file.text) }
            .map { it.relativePath() }
            .toSet()

        assertRatchet(
            "Construct OkHttpClient only in TorHttpClients so Tor routing and PrivateAddressGuard cannot be bypassed:",
            builders,
            setOf("TorHttpClients.kt"),
        )

        val relayClientUsers = appSources
            .filter { file -> relayClientCall.containsMatchIn(file.text) }
            .map { it.relativePath() }
            .toSet()

        assertRatchet(
            "Unfiltered relayClient() may only be used for Nostr relay lookups, not blob fetches:",
            relayClientUsers,
            setOf("AuthorServerLookup.kt", "TorHttpClients.kt"),
        )

        val torHttpClients = appSources.single { it.relativePath() == "TorHttpClients.kt" }
        val blobFetchClient = torHttpClients.functions(includeNested = true).single { it.name == "blobFetchClient" }
        assertTrue(
            "TorHttpClients.blobFetchClient must install PrivateAddressGuard as a network interceptor",
            privateAddressGuardInstall.containsMatchIn(blobFetchClient.text),
        )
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

        val databaseImport = Regex(
            """^com\.greenart7c3\.morganite\..*(Database|Dao|Entity)$|^com\.greenart7c3\.morganite\.logs\.LogEntry$""",
        )

        val databaseOrDaoCall = Regex(
            """\.\w+Dao\(|\b\w*Database\.getInstance\(|\b(blossomDatabase|logDatabase)\b""",
        )

        val morganiteInstanceAccess = Regex("""\bMorganite\.instance\b""")

        val containerCast = Regex("""\bas\??\s+(com\.greenart7c3\.morganite\.)?Morganite\b""")

        val unimportedMorganiteExtension = Regex("""(?<![\w-])morganite(?![\w-])""")

        val okHttpBuilder = Regex("""\bOkHttpClient(\.Builder)?\(|\.newBuilder\(""")

        val relayClientCall = Regex("""\brelayClient\(""")

        val privateAddressGuardInstall = Regex("""addNetworkInterceptor\(\s*PrivateAddressGuard\s*\)""")

        val databaseInUi = emptySet<String>()

        val containerAccessUsers = setOf(
            "MainActivity.kt",
        )
    }
}
