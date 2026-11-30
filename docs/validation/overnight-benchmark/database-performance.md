# Database performance against record count

Status: **COMPLETED_WITH_FINDINGS** (2026-11-30 00:17 EST)

Robolectric + Room in-memory SQLite on the JVM, `DatabaseScaleBenchmark.kt`, skipped unless
`BENCH_DB_OUT` is set. **The device database was never touched** — the benchmark builds its own
in-memory instance.

Robolectric SQLite is not Android's SQLite, so absolute times will differ on the tablet. What
transfers is the **shape of each curve**, which is what exposes a missing index or a full scan.

| records | insert ms | insert/s | getAll ms | observe first ms | bbox ms | bbox rows | nearest ms | count ms | countByModel ms | getById ms | toDomain ms |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 100 | 2939 | 34 | 30.0 | 8.7 | 13.4 | 0 | 20.3 | 2.86 | 2.08 | 2.22 | 3.9 |
| 1,000 | 15 | 58,505 | 14.5 | 14.1 | 12.4 | 0 | 19.7 | 1.35 | 0.90 | 0.75 | 2.0 |
| 10,000 | 117 | 76,881 | 126.9 | 113.3 | 112.1 | 4,001 | 138.2 | 1.37 | 1.71 | 1.12 | 6.3 |
| 50,000 | 390 | 102,521 | 1057.6 | 1153.6 | 1045.7 | 16,166 | 1143.4 | 1.02 | 5.00 | 1.05 | 17.1 |

The 100-record insert figure (2939 ms, 34/s) is database creation and first write, not per-record
cost — disregard it. Steady-state insert reaches ~100,000 rows/s.

## Finding N-9 — the list, bounds and nearest queries are O(n) and reach ~1 s at 50,000 points

**Medium severity, forward-looking.** The device currently holds **6** coordinates, so this is not
a present problem; it is a scaling cliff.

- `getAllCoordinatesList`, `observeAll` and `getWithinBBox` all grow linearly: 10 k → 50 k (5×
  the rows) costs 8.3× the time. At 50,000 records each is **~1 second**.
- `getNearest` is the worst at **1143 ms**, because it is built on the same full scan.
- Indexed lookups are flat and fast: `getById` ~1 ms and `count` ~1 ms at every size, so the
  primary key index is doing its job.
- `countByModelId` grows gently (1.7 → 5.0 ms). It cannot use an index — the query is
  `modelId = :id OR icon = 'model:' || :id` — but it stays cheap.
- Entity→domain mapping is modest (17 ms for 50,000 rows) and is not the bottleneck.

`getWithinBBox` being a full scan is **deliberate and documented** in the DAO: *"Full scan is
intentional until a normalized spatial index exists: filtering raw mixed-datum coordinates in SQL
can exclude valid candidates before transformation."* That is a correctness-over-speed decision and
a good one — mixed-datum rows genuinely cannot be filtered safely in SQL. The cost of that decision
is now quantified.

**Practical reading.** A job of a few thousand points is comfortable (~130 ms at 10 k). Tens of
thousands would make the coordinate list and map load visibly slow, and because `observeAll` is a
`Flow` that re-emits on **every** table change, each insert during a capture session would pay that
cost again.

**Recommended, in order:** (1) do nothing yet — 6 records; (2) if large jobs become real, add a
bounded/paged query for the list UI rather than loading every row; (3) consider a normalized
WGS84 shadow column with an index for bounds queries, which would let SQL filter without the
mixed-datum hazard the comment describes; (4) measure on-device before acting — these are
Robolectric numbers.

## Not covered

CSV export/import, backup and restore, thumbnail loading, model deletion, orphan sweeping and
query-plan inspection (`EXPLAIN QUERY PLAN`) were not run. Device-side SQLite was not measured.
The outstanding physical-storage validation of `ModelFileCleaner`/`ModelOrphanSweeper` remains
open — it needs the device filesystem, and B-1 did not block it, but time went to higher-priority
work.
