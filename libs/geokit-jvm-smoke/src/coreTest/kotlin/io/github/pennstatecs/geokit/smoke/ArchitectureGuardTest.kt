package io.github.pennstatecs.geokit.smoke

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The frozen module rules (libs/ARCHITECTURE.md), checked on the production sources: no Android / app / DI / Room
 * imports anywhere, and only the allowed dependency directions between geokit modules
 * (core ← gnss ← receiver-emlid; ar and models depend on core only; gnss never names a vendor module).
 */
class ArchitectureGuardTest {

    private val libsDir: File = generateSequence(File(".").absoluteFile) { it.parentFile }
        .first { File(it, "geokit-core").isDirectory && File(it, "settings.gradle.kts").isFile }

    private fun imports(module: String): List<Pair<String, String>> =
        File(libsDir, "$module/src/main").walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            f.readLines().filter { it.startsWith("import ") }.map { f.name to it.removePrefix("import ").trim() }
        }.toList()

    private val modules = listOf("geokit-core", "geokit-gnss", "geokit-receiver-emlid", "geokit-ar", "geokit-models")
    private val geokit = "io.github.pennstatecs.geokit."

    @Test fun `no Android, app, DI or Room imports in any library`() {
        val forbidden = listOf("android.", "androidx.", "app.surrealar", "javax.inject", "dagger.", "com.google.android")
        val bad = modules.flatMap { m -> imports(m).filter { (_, i) -> forbidden.any { i.startsWith(it) } }.map { "$m: $it" } }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun `only the allowed dependency directions between modules`() {
        // Which other geokit packages each module may import (its own package root excluded).
        val roots = mapOf(
            "geokit-core" to "${geokit}", "geokit-gnss" to "${geokit}gnss.", "geokit-receiver-emlid" to "${geokit}receiver.emlid.",
            "geokit-ar" to "${geokit}ar.", "geokit-models" to "${geokit}models.",
        )
        fun owner(i: String): String = roots.entries.firstOrNull { (k, v) -> k != "geokit-core" && i.startsWith(v) }?.key ?: "geokit-core"
        val allowed = mapOf(
            "geokit-core" to setOf("geokit-core"),
            "geokit-gnss" to setOf("geokit-gnss", "geokit-core"),
            "geokit-receiver-emlid" to setOf("geokit-receiver-emlid", "geokit-gnss", "geokit-core"),
            "geokit-ar" to setOf("geokit-ar", "geokit-core"),
            "geokit-models" to setOf("geokit-models", "geokit-core"),
        )
        val bad = modules.flatMap { m ->
            imports(m).filter { (_, i) -> i.startsWith(geokit) }.filter { (_, i) -> owner(i) !in allowed.getValue(m) }.map { "$m: $it" }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun `geokit-gnss names no vendor`() {
        val vendorWords = Regex("""\b(Emlid|Reach|EBP|ETC)\b""")
        val bad = File(libsDir, "geokit-gnss/src/main").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> f.readLines().withIndex().filter { (_, l) -> !l.trimStart().startsWith("*") && !l.trimStart().startsWith("/*") && !l.trimStart().startsWith("//") && vendorWords.containsMatchIn(l) }
                .map { (n, l) -> "${f.name}:${n + 1}: ${l.trim()}" } }.toList()
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }
}
