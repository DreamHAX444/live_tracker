package com.livetracker.core.domain.architecture

import com.lemonappdev.konsist.api.Konsist
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Architectural guardrails (Phase 3f — Konsist 0.18.1; Spotless dropped in favor of ktlint-gradle).
 * Enforces docs/architecture.md §2 & §7–§8 and AGENTS.md non-negotiable rules.
 */
class ArchitectureRulesTest {
    private val repoRoot: File = findRepoRoot()
    private val projectFiles =
        Konsist
            .scopeFromProject()
            .files
            .filter { file ->
                val normalized = file.path.replace('\\', '/')
                !normalized.contains("/build/") && !normalized.contains("/.gradle/")
            }

    @Test
    fun `pure Kotlin modules core common and core domain never import Android Room Compose or Supabase`() {
        val forbiddenPrefixes =
            listOf(
                "android.",
                "androidx.",
                "io.github.jan.supabase.",
                "dagger.hilt.",
            )
        val violations =
            projectFiles
                .filter { file ->
                    val normalized = file.path.replace('\\', '/')
                    (normalized.contains("/core/common/src/main/") || normalized.contains("/core/domain/src/main/"))
                }.flatMap { file ->
                    file.imports
                        .filter { imp -> forbiddenPrefixes.any { prefix -> imp.name.startsWith(prefix) } }
                        .map { imp -> "${relativePath(file.path)}: forbidden import ${imp.name}" }
                }

        assertTrue(
            "Pure Kotlin module import violations:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun `only SupabaseClientFactory in core data supabase calls createSupabaseClient`() {
        val callPattern = Regex("""\bcreateSupabaseClient\s*\(""")
        val violations =
            projectFiles
                .filter { file ->
                    val normalized = file.path.replace('\\', '/')
                    normalized.contains("/src/main/") &&
                        !normalized.endsWith(
                            "/core/data-supabase/src/main/kotlin/" +
                                "com/livetracker/core/datasupabase/SupabaseClientFactory.kt",
                        )
                }.filter { file ->
                    callPattern.containsMatchIn(file.text)
                }.map { file -> relativePath(file.path) }

        assertTrue(
            "createSupabaseClient() must only be called in SupabaseClientFactory.kt. Violations:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun `feature modules never import other feature modules or app modules`() {
        val featureImportPattern = Regex("""^com\.livetracker\.(feature|tracker|controller)\.""")
        val featureSlugPattern = Regex("""/feature/([^/]+)/src/""")
        val violations =
            projectFiles
                .filter { file ->
                    val normalized = file.path.replace('\\', '/')
                    normalized.contains("/feature/") && normalized.contains("/src/")
                }.flatMap { file ->
                    val normalized = file.path.replace('\\', '/')
                    val ownSlug = featureSlugPattern.find(normalized)?.groupValues?.get(1)
                    val ownPrefix = ownSlug?.let { "com.livetracker.feature.$it." }
                    file.imports
                        .filter { imp ->
                            featureImportPattern.containsMatchIn(imp.name) &&
                                (ownPrefix == null || !imp.name.startsWith(ownPrefix))
                        }.map { imp -> "${relativePath(file.path)}: forbidden import ${imp.name}" }
                }

        assertTrue(
            "Feature module import violations:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun `feature build files depend on core modules only never other features or app modules`() {
        val projectDepPattern = Regex("""project\s*\(\s*":([^"]+)"\s*\)""")
        val featureBuildFiles =
            buildGradleFiles().filter { file ->
                val normalized = file.path.replace('\\', '/')
                normalized.contains("/feature/") && normalized.endsWith("/build.gradle.kts")
            }

        val violations =
            featureBuildFiles.flatMap { file ->
                projectDepPattern
                    .findAll(file.readText())
                    .map { match -> match.groupValues[1] }
                    .filter { module -> !module.startsWith("core:") }
                    .map { module -> "${relativePath(file.path)}: forbidden dependency :$module" }
            }

        assertTrue(
            "Feature build.gradle.kts must depend on :core:* only:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun `core data supabase and core data local remain Hilt free`() {
        val hiltImportPrefixes = listOf("dagger.hilt.", "javax.inject.", "jakarta.inject.")
        val importViolations =
            projectFiles
                .filter { file ->
                    val normalized = file.path.replace('\\', '/')
                    normalized.contains("/core/data-supabase/src/") || normalized.contains("/core/data-local/src/")
                }.flatMap { file ->
                    file.imports
                        .filter { imp -> hiltImportPrefixes.any { prefix -> imp.name.startsWith(prefix) } }
                        .map { imp -> "${relativePath(file.path)}: forbidden Hilt import ${imp.name}" }
                }

        val buildViolations =
            buildGradleFiles()
                .filter { file ->
                    val normalized = file.path.replace('\\', '/')
                    normalized.endsWith("/core/data-supabase/build.gradle.kts") ||
                        normalized.endsWith("/core/data-local/build.gradle.kts")
                }.filter { file ->
                    val content = file.readText()
                    content.contains("hilt") || content.contains("Hilt")
                }.map { file -> "${relativePath(file.path)}: references Hilt" }

        val allViolations = importViolations + buildViolations
        assertTrue(
            ":core:data-supabase and :core:data-local must remain Hilt-free:\n${allViolations.joinToString("\n")}",
            allViolations.isEmpty(),
        )
    }

    @Test
    fun `app tracker has no UI design system or feature dependency`() {
        val trackerBuild = File(repoRoot, "app-tracker/build.gradle.kts")
        val content = trackerBuild.readText()
        val forbidden = listOf(":core:design-system", ":feature:", "compose")
        val violations = forbidden.filter { token -> content.contains(token) }

        assertTrue(
            "app-tracker/build.gradle.kts must have no UI dependencies; found: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun `module build files declare no hardcoded library versions`() {
        val hardcodedCoordPattern =
            Regex(
                """(?:[A-Za-z0-9_]*[Ii]mplementation|api|compileOnly|runtimeOnly|ksp|kapt|""" +
                    """coreLibraryDesugaring|platform|enforcedPlatform)\s*\(\s*(?:platform\s*\(\s*)?""" +
                    """"[^":]+:[^":]+:[^"]+"\s*\)""",
            )
        val violations =
            buildGradleFiles()
                .filter { file ->
                    val normalized = file.path.replace('\\', '/')
                    !normalized.contains("/build-logic/")
                }.flatMap { file ->
                    hardcodedCoordPattern
                        .findAll(file.readText())
                        .map { match -> "${relativePath(file.path)}: ${match.value}" }
                }

        assertTrue(
            "All library versions must be pinned in gradle/libs.versions.toml only:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun `production code contains no empty catch blocks`() {
        val emptyCatchPattern = Regex("""\bcatch\s*\([^)]*\)\s*\{\s*\}""")
        val violations =
            projectFiles
                .filter { file ->
                    val normalized = file.path.replace('\\', '/')
                    normalized.contains("/src/main/")
                }.filter { file ->
                    emptyCatchPattern.containsMatchIn(file.text)
                }.map { file -> relativePath(file.path) }

        assertTrue(
            "Empty catch blocks are forbidden (AGENTS.md Rule #7):\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun `codebase never uses deprecated EncryptedSharedPreferences`() {
        val violations =
            projectFiles
                .filter { file ->
                    val normalized = file.path.replace('\\', '/')
                    normalized.contains("/src/main/")
                }.filter { file ->
                    val hasImport =
                        file.imports.any { imp -> imp.name.contains("EncryptedSharedPreferences") }
                    val codeOnly = stripKotlinComments(file.text)
                    hasImport || codeOnly.contains("EncryptedSharedPreferences")
                }.map { file -> relativePath(file.path) }

        assertTrue(
            "EncryptedSharedPreferences is forbidden (use Tink Aead DataStore):\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    private fun stripKotlinComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        while (i < source.length) {
            i =
                when {
                    source.startsWith("//", i) -> skipLineComment(source, i)
                    source.startsWith("/*", i) -> skipBlockComment(source, i)
                    source.startsWith("\"\"\"", i) -> copyRawString(source, i, out)
                    source[i] == '"' -> copyQuotedString(source, i, out)
                    else -> {
                        out.append(source[i])
                        i + 1
                    }
                }
        }
        return out.toString()
    }

    private fun skipLineComment(
        source: String,
        start: Int,
    ): Int {
        var i = start + 2
        while (i < source.length && source[i] != '\n') i++
        return i
    }

    private fun skipBlockComment(
        source: String,
        start: Int,
    ): Int {
        var i = start + 2
        var depth = 1
        while (i < source.length && depth > 0) {
            if (source.startsWith("/*", i)) {
                depth++
                i += 2
            } else if (source.startsWith("*/", i)) {
                depth--
                i += 2
            } else {
                i++
            }
        }
        return i
    }

    private fun copyRawString(
        source: String,
        start: Int,
        out: StringBuilder,
    ): Int {
        out.append("\"\"\"")
        var i = start + 3
        while (i < source.length && !source.startsWith("\"\"\"", i)) {
            out.append(source[i++])
        }
        if (i < source.length) {
            out.append("\"\"\"")
            i += 3
        }
        return i
    }

    private fun copyQuotedString(
        source: String,
        start: Int,
        out: StringBuilder,
    ): Int {
        out.append(source[start])
        var i = start + 1
        while (i < source.length) {
            val c = source[i++]
            out.append(c)
            if (c == '\\' && i < source.length) {
                out.append(source[i++])
            } else if (c == '"') {
                break
            }
        }
        return i
    }

    private fun buildGradleFiles(): List<File> =
        repoRoot
            .walkTopDown()
            .onEnter { dir -> dir.name != "build" && dir.name != ".gradle" && dir.name != ".git" }
            .filter { file -> file.isFile && file.name == "build.gradle.kts" }
            .toList()

    private fun relativePath(path: String): String {
        val rootPrefix = repoRoot.absolutePath.replace('\\', '/') + "/"
        return path.replace('\\', '/').removePrefix(rootPrefix)
    }

    private fun findRepoRoot(): File {
        var current: File? = File(".").canonicalFile
        while (current != null) {
            if (File(current, "settings.gradle.kts").exists()) {
                return current
            }
            current = current.parentFile
        }
        error("Could not locate repository root containing settings.gradle.kts")
    }
}
