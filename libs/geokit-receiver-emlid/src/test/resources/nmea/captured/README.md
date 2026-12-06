# Captured (sanitized) Emlid Reach NMEA fixtures

Real receiver output captured from the Position streaming TCP server, then **sanitized** so no real
site coordinate is committed. Distinct from `../official/` (Emlid's published examples) and
`../synthetic/` (generated). Consumed by `EmlidRs4ProHardwareFixtureTest`.

| File | Receiver | Firmware | Captured | Window |
|---|---|---|---|---|
| `reach_rs4pro_capture_sanitized.nmea` | Emlid Reach **RS4 Pro** (`device.type = ReachRS4Pro`) | app 34.8 / GNSS HPG_2.00 | 2026-12-05 | ~30 s, 721 sentences |

## What the hardware emitted (structure preserved)

- TCP server on port 9001, format NMEA, talker **GN**, multi-constellation GPS+GLONASS+Galileo+BeiDou
  (talkers GN/GP/GL/GA/GB).
- Rates: GGA 5 Hz; GSA (×4 constellations), GSV, GST, RMC, VTG, ZDA, EBP 1 Hz; ETC 5 Hz.
- GGA fix quality **5 (RTK FLOAT)** throughout (NTRIP corrections via Reach, ~4.6 km baseline;
  no RTK FIX was available indoors).
- **GST** leaves the semi-major/minor/orientation fields empty and fills lat/lon/alt σ
  (`$GNGST,...,32.000,,,,0.010,0.010,0.016`) — the shape the fuser's lat/lon fallback handles.
- **EBP** is the RTK base position (no leading time field) — different from the rover fix.
- **ETC** is timestamp-only (`$GNETC,<time>,,,,,,,,`): tilt compensation was off. On this firmware
  tilt compensation (and therefore populated ETC) only engages with an **RTK FIX** + aligned IMU, so a
  populated/compensating ETC cannot be captured indoors. The compensating-state ETC path is covered by
  `../../../../../geokit-gnss/src/test/resources/nmea/reach_nmea_withimu.txt`.

## Sanitization (how the fixture was produced)

`tools/diagnostics/sanitize_capture.py` relocated the whole observation cloud to an **unrelated
synthetic reference** and **recomputed every checksum**. The relocation is **not reversible**: it (1)
converts every coordinate to a local East/North/Up vector in metres about the capture's first fix,
(2) rotates that cloud about the vertical axis by an angle derived from a private `--seed`, (3)
re-plants it at a private `--ref-lat/--ref-lon`, and (4) shifts all timestamps to a fixed synthetic
start and replaces all dates. Reversing it would need three secrets that are **never written
anywhere** — the original anchor (known only from the uncommitted raw capture), the rotation seed and
the synthetic reference — so none of them appears in this README, in the test, or in the tool's
output.

What this **preserves** (the structure a regression test needs): per-epoch rover jitter, the decimal
precision of every field, the rover↔base baseline **length** (~4.6 km) and height offset, and the
relative timing of every sentence. What it **changes on purpose**: the absolute position, the absolute
**bearing/orientation** of the cloud (so azimuths in the fixture are *not* the real ones — a test must
not assert a compass direction between points), and all absolute times/dates/heights. No value was
invented and no state was fabricated.

To regenerate (e.g. from a fresh raw capture): run the tool with your own private `--ref-lat`,
`--ref-lon` and `--seed`, replace this file, and keep the resulting structure within
`EmlidRs4ProHardwareFixtureTest`'s tolerances (that test is written to be reference- and
bearing-independent, so any private reference/seed works). **Raw captures (with the true position) and
the `--ref`/`--seed` values must never be committed.**
