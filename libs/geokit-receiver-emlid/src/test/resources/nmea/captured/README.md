# Captured (sanitized) Emlid Reach NMEA fixtures

Real receiver output captured from the Position streaming TCP server, then **sanitized** so no real
site coordinate is committed. Distinct from `../official/` (Emlid's published examples) and
`../synthetic/` (generated). Consumed by `EmlidRs4ProHardwareFixtureTest`.

| File | Receiver | Firmware | Captured | Window |
|---|---|---|---|---|
| `reach_rs4pro_capture_sanitized.nmea` | Emlid Reach **RS4 Pro** (`device.type = ReachRS4Pro`) | app 34.8 / GNSS HPG_2.00 | 2026-12-05 | ~25 s, 600 sentences |

## What the hardware emitted (structure preserved)

- TCP server on port 9001, format NMEA, talker **GN**, multi-constellation GPS+GLONASS+Galileo+BeiDou
  (talkers GN/GP/GL/GA/GB).
- Rates: GGA 5 Hz; GSA (×4 constellations), GSV, GST, RMC, VTG, ZDA, EBP 1 Hz; ETC 5 Hz.
- GGA fix quality **5 (RTK FLOAT)** throughout (NTRIP corrections via Reach, ~4.6 km baseline;
  no RTK FIX was available indoors).
- **GST** leaves the semi-major/minor/orientation fields empty and fills lat/lon/alt σ
  (`$GNGST,...,33.000,,,,0.010,0.010,0.016`) — the shape the fuser's lat/lon fallback handles.
- **EBP** is the RTK base position (no leading time field) — different from the rover fix.
- **ETC** is timestamp-only (`$GNETC,<time>,,,,,,,,`): tilt compensation was off. On this firmware
  tilt compensation (and therefore populated ETC) only engages with an **RTK FIX** + aligned IMU, so a
  populated/compensating ETC cannot be captured indoors. The compensating-state ETC path is covered by
  `../../../../../geokit-gnss/src/test/resources/nmea/reach_nmea_withimu.txt`.

## Sanitization (how the fixture was produced)

`tools/diagnostics/sanitize_capture.py` relocated every coordinate by a whole-degree offset
(latitude −2°, longitude +22°: a Pennsylvania site → generic Kansas farmland) and **recomputed every
checksum**. Only the degree digits of each lat/lon changed; the minutes and decimals (hence the
per-epoch jitter, precision and rover↔base geometry) are byte-for-byte the receiver's. No value was
invented and no state was fabricated. Do **not** regenerate this file from a raw capture of a different
site without re-sanitizing; raw captures (with the true position) must never be committed.
