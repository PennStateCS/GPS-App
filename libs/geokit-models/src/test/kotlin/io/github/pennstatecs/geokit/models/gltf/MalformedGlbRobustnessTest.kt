package io.github.pennstatecs.geokit.models.gltf

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Failure injection: deliberately malformed GLB files must be rejected cleanly.
 *
 * Skipped unless `BENCH_CORRUPT_DIR` is set. Fixtures come from
 * `scripts/bench/make_corrupt_glb.py`.
 *
 * "Cleanly" means all of:
 *  - the reader either throws, or returns a mesh whose declared counts match what it actually
 *    holds — never a half-built mesh presented as valid;
 *  - it does not hang (each file is given a hard timeout);
 *  - it does not exhaust memory on an absurd declared count (the limits exist for this);
 *  - it does not escape with an `Error` that normal `catch (Exception)` call sites would miss.
 *
 * That last point is the one worth testing: `ArFilamentRenderer.buildGeometry` catches
 * `OutOfMemoryError` explicitly but otherwise only `Exception`, so a reader that threw some other
 * `Error` on malformed input would crash the app rather than show a model-unavailable state.
 */
class MalformedGlbRobustnessTest {

    private data class Outcome(val name: String, val verdict: String, val detail: String)

    @Test
    fun malformedFilesAreRejectedCleanly() {
        val dir = System.getenv("BENCH_CORRUPT_DIR")
        assumeTrue("set BENCH_CORRUPT_DIR to run", dir != null)
        val files = File(dir!!).listFiles { f: File -> f.name.endsWith(".glb") }?.sortedBy { it.name }
            ?: emptyList()
        assumeTrue("no fixtures", files.isNotEmpty())

        val pool = Executors.newSingleThreadExecutor()
        val results = mutableListOf<Outcome>()
        try {
            for (f in files) {
                val bytes = f.readBytes()
                val task = pool.submit<Outcome> {
                    try {
                        // Same ceilings the app uses, so the limits are part of what is tested.
                        val mesh = GlbMeshReader.read(bytes, 200_000, 300_000)
                        val consistent = mesh.vertexCount >= 0 && mesh.triangleCount >= 0 &&
                            runCatching {
                                if (mesh.triangleCount > 0) mesh.triangle(mesh.triangleCount - 1)
                                if (mesh.vertexCount > 0) mesh.vertex(mesh.vertexCount - 1)
                                true
                            }.getOrDefault(false)
                        Outcome(f.name, if (consistent) "ACCEPTED_CONSISTENT" else "ACCEPTED_INCONSISTENT",
                            "v=${mesh.vertexCount} t=${mesh.triangleCount}")
                    } catch (e: OutOfMemoryError) {
                        Outcome(f.name, "OOM", e.javaClass.simpleName)
                    } catch (e: Exception) {
                        Outcome(f.name, "REJECTED_EXCEPTION", e.javaClass.simpleName)
                    } catch (t: Throwable) {
                        Outcome(f.name, "ERROR_ESCAPED", t.javaClass.simpleName)
                    }
                }
                val r = try {
                    task.get(20, TimeUnit.SECONDS)
                } catch (e: Exception) {
                    task.cancel(true); Outcome(f.name, "TIMEOUT", ">20s")
                }
                results += r
                println("  ${r.name.padEnd(38)} ${r.verdict.padEnd(22)} ${r.detail}")
            }
        } finally {
            pool.shutdownNow()
        }

        val bad = results.filter { it.verdict in setOf("ERROR_ESCAPED", "TIMEOUT", "ACCEPTED_INCONSISTENT", "OOM") }
        println("\n  ${results.size} fixtures: " +
            results.groupingBy { it.verdict }.eachCount().entries.joinToString(", ") { "${it.key}=${it.value}" })
        check(bad.isEmpty()) {
            "malformed GLB handled unsafely:\n" + bad.joinToString("\n") { "  ${it.name}: ${it.verdict} ${it.detail}" }
        }
    }
}
