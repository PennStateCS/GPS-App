package io.github.pennstatecs.geokit.gnss.bench

import io.github.pennstatecs.geokit.gnss.bus.adapters.NmeaFuser
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * NMEA parse + fuse throughput, and robustness against a hostile stream.
 *
 * Skipped unless `BENCH_GNSS_OUT` names an output CSV, so ordinary runs and CI are unaffected.
 * Pure JVM: this measures the library pipeline, not the Android app, and desktop throughput is not
 * device throughput — it establishes headroom relative to the ~45 sentences/s a real receiver
 * produces, which is the question worth answering.
 */
class NmeaThroughputBenchmark {

    private fun checksum(body: String): String {
        var c = 0
        for (ch in body) c = c xor ch.code
        return "%02X".format(c)
    }

    private fun sentence(body: String) = "\$$body*${checksum(body)}"

    /** One epoch of a realistic Emlid-like stream: GGA + GSA + 3x GSV + RMC + GST + ZDA. */
    private fun epoch(i: Int): List<String> {
        val t = 120000 + i
        val hh = (t / 10000) % 24; val mm = (t / 100) % 60; val ss = t % 60
        val time = "%02d%02d%02d.00".format(hh, mm, ss)
        val lat = 4120.8692 + (i % 100) * 1e-5
        val lon = 7601.3569 + (i % 97) * 1e-5
        return listOf(
            sentence("GNGGA,$time,%.4f,N,%.4f,W,4,24,0.7,399.350,M,-33.800,M,1.0,1116".format(lat, lon)),
            sentence("GNGSA,A,3,01,02,03,04,05,06,07,08,09,10,11,12,1.2,0.7,0.9"),
            sentence("GPGSV,3,1,11,01,45,100,45,02,30,120,42,03,60,200,48,04,20,300,38"),
            sentence("GPGSV,3,2,11,05,55,150,44,06,25,080,40,07,70,250,50,08,35,320,39"),
            sentence("GPGSV,3,3,11,09,15,030,35,10,80,180,52,11,40,220,43"),
            sentence("GNRMC,$time,A,%.4f,N,%.4f,W,0.02,54.7,291126,,,R".format(lat, lon)),
            sentence("GNGST,$time,0.1,0.030,0.020,45.0,0.020,0.030,0.040"),
            sentence("GNZDA,$time,29,11,2026,00,00"),
        )
    }

    private fun newFuser(onFix: (Fix) -> Unit) = NmeaFuser(
        provider = Provider.EXTERNAL_TCP,
        registry = DefaultNmeaRegistry.create(verifyChecksum = true),
        onFix = onFix,
        onGsv = { },
    )

    @Test
    fun throughputAndRobustness() {
        val outPath = System.getenv("BENCH_GNSS_OUT")
        assumeTrue("set BENCH_GNSS_OUT to run", outPath != null)
        val out = File(outPath!!)
        out.parentFile?.mkdirs()

        val lines = StringBuilder()
        lines.append("case,sentences,epochs,fixes,wall_ms,sentences_per_sec,us_per_sentence\n")

        fun measure(name: String, stream: List<String>, warm: Boolean = true): Triple<Int, Long, Int> {
            if (warm) {   // warm the JIT on a throwaway fuser
                val w = newFuser { }
                repeat(3) { stream.forEach(w::accept) }
            }
            var fixes = 0
            val f = newFuser { fixes++ }
            val t0 = System.nanoTime()
            for (s in stream) f.accept(s)
            f.flush()
            val ns = System.nanoTime() - t0
            return Triple(fixes, ns / 1_000_000, stream.size)
        }

        // --- Throughput at increasing stream sizes (8 sentences per epoch) --------------
        for (epochs in listOf(1_000, 5_000, 20_000, 50_000)) {
            val stream = (0 until epochs).flatMap { epoch(it) }
            val (fixes, ms, n) = measure("bulk_$epochs", stream)
            val persec = if (ms > 0) n * 1000.0 / ms else Double.NaN
            lines.append("bulk,$n,$epochs,$fixes,$ms,${"%.0f".format(persec)}," +
                "${"%.2f".format(if (n > 0) ms * 1000.0 / n else 0.0)}\n")
            println("  bulk $epochs epochs: $n sentences -> $fixes fixes in ${ms}ms " +
                "= ${"%.0f".format(persec)} sentences/s")
        }

        // --- Hostile stream: malformed, bad checksum, truncated, duplicated, reordered ---
        val base = (0 until 5_000).flatMap { epoch(it) }
        val hostile = buildList {
            base.forEachIndexed { i, s ->
                add(s)
                when (i % 7) {
                    0 -> add(s)                                   // exact duplicate
                    1 -> add(s.dropLast(2) + "ZZ")                // bad checksum
                    2 -> add(s.take(s.length / 2))                // truncated
                    3 -> add("")                                  // empty
                    4 -> add("not an nmea sentence at all")       // garbage
                    5 -> add("\$GNGGA,,,,,,,,,,,,,*00")           // empty fields
                    else -> {}
                }
            }
        }
        var hostileFixes = 0
        val hf = newFuser { hostileFixes++ }
        val t0 = System.nanoTime()
        var threw = 0
        for (s in hostile) {
            try { hf.accept(s) } catch (e: Exception) { threw++ }
        }
        hf.flush()
        val hms = (System.nanoTime() - t0) / 1_000_000
        lines.append("hostile,${hostile.size},5000,$hostileFixes,$hms," +
            "${"%.0f".format(hostile.size * 1000.0 / maxOf(hms, 1))},\n")
        println("  hostile: ${hostile.size} sentences (${hostile.size - base.size} injected bad) " +
            "-> $hostileFixes fixes in ${hms}ms, exceptions=$threw")

        out.writeText(lines.toString())
        println("gnss benchmark written to ${out.absolutePath}")

        // The pipeline must survive a hostile stream without throwing and still produce fixes
        // from the valid sentences interleaved with the bad ones.
        check(threw == 0) { "fuser threw on $threw malformed sentences; it must absorb them" }
        check(hostileFixes > 0) { "no fixes produced from a stream containing valid epochs" }
    }
}
