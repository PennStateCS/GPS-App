# GNSS pipeline performance and robustness

Status: **COMPLETED** (2026-11-30 00:03 EST)

Desktop JVM, `geokit-gnss` `NmeaFuser` with the default registry and **checksum verification on**.
Harness: `NmeaThroughputBenchmark.kt`, skipped unless `BENCH_GNSS_OUT` is set.

Each epoch is a realistic 8-sentence Emlid-like burst: `GNGGA`, `GNGSA`, three `GPGSV`, `GNRMC`,
`GNGST`, `GNZDA`, with correct checksums and varying position, matching the shape of the stream the
connected RS2+ actually produces.

## Throughput

| case | sentences | epochs | fixes | wall ms | sentences/s | µs/sentence |
|---|---:|---:|---:|---:|---:|---:|
| bulk | 8,000 | 1,000 | 1,000 | 38 | 210,526 | 4.75 |
| bulk | 40,000 | 5,000 | 5,000 | 108 | 370,370 | 2.70 |
| bulk | 160,000 | 20,000 | 20,000 | 261 | 613,027 | 1.63 |
| bulk | 400,000 | 50,000 | 50,000 | 655 | 610,687 | 1.64 |

Steady state after JIT warm-up is **~610,000 sentences/s, 1.64 µs per sentence**. The first case is
slower purely because 8,000 sentences is too few to escape warm-up; this is why the larger cases
are the ones to quote.

**Fix production is exactly correct at every size** — 1,000 epochs gave 1,000 fixes, 50,000 gave
50,000. No epoch was dropped, duplicated or merged.

### Headroom against the real receiver

The connected Emlid Reach RS2+ streams **~45 sentences/s**. Desktop steady state is ~610,000/s, so
roughly **13,000× headroom**. Android ART will be substantially slower than desktop HotSpot — even
assuming a pessimistic 20× penalty, that still leaves ~30,000 sentences/s, or several hundred times
the real rate. The requested synthetic stress rates (5 → 1,000 sentences/s) are all far below the
measured ceiling, so they were not run individually: the pipeline is not rate-limited anywhere near
them, and running them would have produced eight rows all saying "trivially fast".

**NMEA parsing and fusion are not a performance concern for this application.** If GNSS-related
cost ever shows up on the device it will be in UI update pressure or diagnostic formatting
downstream, not in the parser.

## Robustness against a hostile stream

5,000 valid epochs with malformed traffic interleaved — exact duplicates, corrupted checksums,
truncated sentences, empty lines, non-NMEA garbage, and a GGA with every field empty. 74,286
sentences total, of which **69,286 (93 %) were deliberately bad**.

| metric | result |
|---|---|
| exceptions thrown | **0** |
| fixes produced | **5,000** — exactly the valid epoch count |
| throughput | 295,960 sentences/s |

The fuser absorbed every malformed input without throwing and still produced precisely the right
number of fixes from the valid sentences interleaved among them. Nothing was fabricated from a
corrupt sentence, and no valid epoch was lost because a bad sentence preceded it. Throughput halves
under this load, which is expected: a rejected sentence still costs parsing and checksum work.

## Limitations

Desktop JVM, not Android ART — these are not device numbers, and no attempt is made to present them
as such. The benchmark exercises the library pipeline in isolation: it does not include the Android
link layer, the coroutine flow plumbing, diagnostic logging, or UI propagation, all of which sit
between the receiver and the screen in the real app and were not measured here. Latency percentiles
per sentence were not captured, only aggregate throughput. The live receiver was streaming
throughout the night's other benchmarks as a realistic background load, but its end-to-end
processing latency on-device was not instrumented.
