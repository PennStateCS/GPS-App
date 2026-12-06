# Emlid Reach RS4 Pro — hardware verification of SurReal AR's GNSS integration

**Status:** live-hardware verification performed 2026-12-05 (TCP); extended 2026-12-05 with a
**Bluetooth** transport and the RS4 Pro antenna phase-centre offset. Indoor / RTK-FLOAT only; see
[Remaining limitations](#remaining-limitations) for what still needs an outdoor open-sky session.

> **Bluetooth:** this report covers the **TCP (port 9001)** transport. The Bluetooth Classic
> RFCOMM/SPP transport added alongside it is verified separately — against **both** the RS4 Pro and an
> RS2 — in [`emlid-bluetooth-hardware-verification.md`](./emlid-bluetooth-hardware-verification.md),
> including the production `BluetoothRfcommNmeaSource` publishing RTK-FIX fixes end-to-end. Positioning
> is transport-agnostic below the source seam (same `NmeaFuser`), so §4–§5 below hold for both
> transports; only the link layer differs.

This report records a hands-on verification of SurReal AR's GNSS receiver integration against a **real
Emlid Reach RS4 Pro**, not a code review. Communication was established with the live receiver, real
positioning data was captured, the app's parsers/services were exercised against that data, and the
justified corrections below were implemented and tested.

Privacy: the operator's real position, the RTK base position, the receiver serial/IMEI and the exact LAN
address are **not** committed. The one committed capture
(`libs/geokit-receiver-emlid/src/test/resources/nmea/captured/reach_rs4pro_capture_sanitized.nmea`) is
relocated to a private synthetic reference by a **non-reversible** transform (local-ENU + seed rotation
+ re-anchor) with recomputed checksums — metre structure preserved, absolute position and bearing
randomized (see that folder's `README.md`).

---

## 1. Hardware environment

| Item | Value |
|---|---|
| Receiver | Emlid Reach **RS4 Pro** (`/info` `device.type = ReachRS4Pro`, `device.name = Reach`) |
| Firmware (app / Reach Panel) | **34.8** (`version_full 34.8-r2`), API 12.7 |
| GNSS receiver firmware | `HPG_2.00` (u-blox high-precision) |
| Web server | nginx/1.24.0 ("Reach Panel" SPA) |
| Network | RS4 Pro on the tablet/PC Wi-Fi subnet (`192.168.X.X/24`); L3 reachable (ping ~8 ms) |
| Open TCP ports | 22 (SSH), 80 (Reach Panel + API + socket.io), 2000 & 9000 (binary; base/raw — not NMEA), **9001 (NMEA position streaming)** |
| Position streaming | TCP server, port 9001, format NMEA, talker GN |
| RTK corrections | NTRIP via Reach, ~4.6 km baseline, age ~1 s → **FLOAT** solution (no FIX indoors) |
| Tilt / IMU | available; tilt compensation **does not engage without an RTK FIX** (see §6) |
| Tested code | branch `feature/emlid-rs4-hardware-validation`, cut from `main` @ `923538f1` |
| Build/test host | Windows 11, PowerShell, AGP 9.5.1 / Gradle 9.6.0 / Kotlin 2.4.21, JVM 17 |

Tooling added for this work (stdlib Python, no hard-coded host/credentials):
`libs/geokit-receiver-emlid/tools/diagnostics/rs4_nmea_probe.py` (live NMEA diagnostic) and
`sanitize_capture.py` (capture → committable fixture).

---

## 2. Network connectivity — VERIFIED

- RS4 Pro is reachable at the operator-provided address on the shared /24; 0% ping loss.
- Port scan found 22/80/2000/9000/9001 open. **9001** carries NMEA; **2000/9000** carry binary
  (base output / raw — not the position stream). The app only needs 80 (management) and 9001 (NMEA).
- The app's discovery (`ReachNetworkScan`) HTTP-sweeps the /24 on port 80 and recognises a "Reach page".
  Replicating its exact request against the real device confirmed it is recognised — but by a one-line
  margin; see Finding F1.

## 3. Reach Panel / management API — VERIFIED (independently of the app)

The Panel is reachable at `http://<receiver>/` independently of SurReal AR. The REST/socket.io surface
the app uses was probed directly:

| App call | Real RS4 Pro result | Verdict |
|---|---|---|
| `GET /info` (device info — primary) | 200 JSON: `device.{name,type,serial_number,local_address,self_tests}`, `firmware.version`, `gnss_receiver.firmware_version`, `storage.{total,free}` | parsed correctly by `ReachDeviceService` |
| `GET /status` (device-info / battery fallback) | **404** | harmless — only a fallback; see Finding F2 |
| `GET /battery` (battery — primary) | 200 JSON: `state_of_charge`, `charger_status`, `voltage`, `current`, `temperature`, `otg` | parsed correctly by `ReachBatteryService` |
| Model detection | `device.type="ReachRS4Pro"` → `EmlidReachModel.fromReportedModel` → **`RS4_PRO`** (hasImu=true) | correct (the `reach(?=rs)` token split handles the glued name) |
| socket.io `broadcast` (corrections) | `EIO=3` handshake OK; `navigation` + `stream_status` broadcasts present | parsed correctly by `ReachCorrectionsService`; see §5 |

**Model note:** the borrowed unit is an RS4 **Pro**. `EmlidReachModel.RS4_PRO.phaseCenterOffsetM` is now
**0.095 m** (L1 antenna phase-centre, per Emlid's published RS4-family spec), applied by the app profile
for height reduction; see Finding F3 (resolved) for the sourcing and the field-confirmation caveat.

## 4. Position-streaming NMEA — VERIFIED

Captured 30 s and 180 s samples from port 9001.

- **4321 sentences over 180 s, 0 bad checksums.** GGA a steady **5.01 Hz**; max inter-sentence gap 406 ms.
- Message set & rates match the Panel config exactly: GGA 5 Hz; GSA (×4 constellations), GSV, GST, RMC,
  VTG, ZDA, EBP 1 Hz; ETC 5 Hz.
- Talkers: GN (fused) + GP/GL/GA/GB → **GPS + GLONASS + Galileo + BeiDou**.
- GGA fix quality **5 (RTK FLOAT)** for the whole window (NTRIP corrections, ~4.6 km baseline).
- Real sentence shapes captured and checked against the parsers:
  - `GGA`: 14 fields incl. diff-age and station id — parsed by `GgaParser`.
  - `GST`: `…,32.000,,,,0.010,0.010,0.016` — **semi-major/minor/orientation empty**, lat/lon/alt σ filled.
  - `EBP`: `$GNEBP,<lat>,N,<lon>,W,374.038,M` — the **base** position (no time field), ≠ rover.
  - `ETC`: `$GNETC,<time>,,,,,,,,` — timestamp only (tilt off; see §6).

> Note on the SM-X940 "no GST" quirk: that applies to the tablet's **internal** GNSS. The **external
> RS4 Pro stream does provide GST at 1 Hz**, so receiver-reported accuracy is available over TCP.

## 5. SurReal AR receiver compatibility — VERIFIED (protocol/parse level)

Every assumption the app makes about the RS4 Pro was checked against the live device:

- **NMEA parsing** (geokit-gnss + Emlid EBP/ETC): the real RS4 Pro output replays cleanly through
  `NmeaFuser` with `EmlidNmea.parsers`. GST accuracy, multi-constellation GSA/GSV aggregation, EBP
  base-position parsing and timestamp-only ETC all behave as intended — pinned by the new
  `EmlidRs4ProHardwareFixtureTest` against the sanitized real capture.
- **GST error-ellipse empty on RS4 Pro:** `NmeaFuser.horizontalAccuracyFromGst` already prefers the
  error-ellipse axes and **falls back to the lat/lon σ** that the RS4 (RS2+/RS4/RS4 Pro) actually sends —
  so a receiver-reported hAcc (68 % radius) is produced, not a DOP estimate. Verified on the real shape.
- **Management API:** `/info` + `/battery` are the app's primary endpoints and both exist; `RtkStatus`,
  model detection and battery parse match the live JSON.
- **Corrections (socket.io):** the real `navigation` payload has `aod`, `solution` ("float"),
  `baseline` (metres, 4594.75), `satellites.base` (25) and `base_position.coordinates` — exactly the
  fields `parseNavigation` reads. `stream_status.correction_input[0].state="active"` with a full
  multi-constellation RTCM3 MSM7 stream (1005/1008/1019/1020/1033/1042/1046/1077/1087/1097/1127) — read
  correctly by `parseStreamStatus` (channel → "RTCM"). The `observations` broadcast is present but
  (correctly) unused.
- **socket.io client pin holds:** the RS4 Pro (fw 34.8) still serves **Engine.IO v3 (`EIO=3`)**, matching
  the pinned `socket.io-client 1.0.1`. The "do not upgrade" pin in `gradle/libs.versions.toml` is
  confirmed on real RS4 Pro hardware.

## 6. RTK & tilt — PARTIALLY VERIFIED

- **RTK corrections are flowing** (NTRIP via Reach, age ~1 s, 25 base sats, 4.6 km baseline) and the
  receiver holds a **FLOAT** solution. **No RTK FIX was achieved indoors.**
- **Tilt compensation:** with the operator present, tilt was enabled and Position streaming 2 set to
  "Compensate receiver position". The Panel states compensation engages only when **"Reach has FIX
  solution, IMU sensors are enabled and aligned, and antenna height is provided"**. Because only FLOAT
  was available, compensation never engaged: **ETC stayed timestamp-only (`state = OFF`) and GGA stayed
  antenna-referenced**. This confirms the app's handling of the "tilt configured but not engaged" state
  (decoded as `EtcStateCode.OFF`, well-formed, not an error) on live hardware. The **compensating**-state
  ETC path (state 30 with heading/tilt/accuracy) is covered by the existing real capture
  `geokit-gnss/.../nmea/reach_nmea_withimu.txt`; reproducing it live needs an outdoor FIX.

## 7. Surveying accuracy — NOT VERIFIED (by design, indoors)

Receiver-reported σ (GST / Panel) was ~0.010 m H, ~0.016 m V under FLOAT, but **no independent
reference** was observed and no RTK FIX was obtained. No cm-level/survey-grade accuracy claim is made.
See the outdoor plan in §11.

---

## Findings & corrections

### F1 — Discovery recognises the Reach page by a single-line margin *(corrected)*

- **Severity:** medium (robustness; discovery can silently fail on a firmware/proxy change).
- **Observed:** replaying `ReachNetworkScan.validateHttpService`'s exact `GET /` against the RS4 Pro, the
  response is 8 header lines + 1 blank line, and the entire Panel HTML (`<title>Reach Panel</title>`)
  arrives on **line 10** — the last line the old code read (`while (lineCount < 10)`).
- **Expected:** discovery should recognise the device regardless of how many HTTP headers precede the
  body.
- **Root cause:** a fixed 10-line read cap, written when responses were assumed to be multi-line HTML.
  The Reach Panel serves single-line HTML after the headers, so one extra header (ETag, Last-Modified, a
  proxy header…) would push the body to line 11 and break discovery.
- **Correction:** replaced the line cap with a byte-bounded scan (`MAX_SCAN_CHARS = 16 KiB`, extracted as
  `scanReachIndicators`), in `ReachNetworkScan.kt`. Pure discovery code — not NMEA parsing or the connect
  loop.
- **Regression test:** `ReachNetworkScanTest` (incl. a case with 20 extra headers that the old code
  failed); the existing `ReachNetworkScanSweepTest` case that pinned the 10-line cap was updated to the
  new byte-bounded contract (indicator found beyond line 10, still bounded by `MAX_SCAN_CHARS`).
- **Hardware verification:** the real response shape was replicated live (body confirmed on line 10); the
  fix is verified against that captured header set and the extra-header regression case.

### F2 — `GET /status` returns 404 on RS4 Pro firmware *(documented; no code change needed)*

- **Severity:** informational.
- **Observed:** `/status` → HTTP 404 on fw 34.8.
- **Expected/actual impact:** none — `ReachDeviceService` and `ReachBatteryService` try `/info` and
  `/battery` first (both present and correct); `/status` is only a legacy fallback. The fallback is now
  dead on RS4-class firmware but is harmless and still useful for older Reach units.
- **Correction:** none. Documented here so a future reader does not mistake the 404 for a defect.

### F3 — RS4 Pro antenna phase-centre offset *(resolved; set to 0.095 m — field-confirm)*

- **Severity:** low (data completeness; affects height reduction only when the profile offset is used).
- **Observed (then):** the unit is an RS4 **Pro**; `EmlidReachModel.RS4_PRO.phaseCenterOffsetM` was
  `null`, so the app required the user to enter the antenna height.
- **Resolution:** Emlid's published RS4-family spec gives an **L1 antenna phase-centre offset of 95 mm**,
  shared by the RS4 and RS4 Pro (same antenna assembly). `EmlidReachModel.RS4_PRO.phaseCenterOffsetM` is
  now **0.095 m**; `ExternalReceiverProfile.REACH_RS4_PRO` surfaces it (`offsetFromProfile = true`) and
  `AntennaSetupTest` pins it.
- **⚠ Behaviour change to field-confirm:** RS4 Pro captures now apply a **9.5 cm** phase-centre offset in
  height reduction where they previously applied **0**. The value is well-sourced (Emlid spec, L1 = 95 mm,
  matches the RS4), but the NGS ANTEX raw was not independently retrieved. Confirm the reduced height
  against a known benchmark outdoors before relying on it for levelling-grade work; see the outdoor plan.

### Observation — committed NMEA fixtures contain real site coordinates *(partially addressed)*

Relevant to the "going public" checklist:

- **RS4 Pro capture** (`.../nmea/captured/reach_rs4pro_capture_sanitized.nmea`): the earlier version used
  a reversible whole-degree offset. It has been **re-sanitized with the non-reversible tool** (commit on
  this branch) — no real site coordinate remains, and the test is reference/bearing-independent.
- **Still open:** the geokit-gnss fixtures (`geokit-gnss/.../nmea/reach_nmea_capture.txt`,
  `reach_nmea_rs2_capture.txt`, `reach_nmea_withimu.txt`) still contain what appear to be the operator's
  real site / base coordinates. They are off-limits precision fixtures and were **not** modified here, but
  they would become public with the repo. Recommend sanitizing them (same tool) before publishing. This
  is tracked as a going-public item (see `CLAUDE.local.md`); old PR/history refs that already contain the
  reversible RS4 Pro data are a separate history-scrub item, not fixed by a working-tree change.

---

## Remaining limitations

- **Indoor only / RTK FLOAT:** no RTK FIX obtained, so FIX-quality GGA (quality 4), tilt-compensated
  position, and populated ETC could not be exercised live.
- **Tilt:** verified only in the OFF/not-engaged state on this unit; compensating state remains
  fixture-covered, not live-verified on this unit.
- **Accuracy:** no independent reference; no survey-grade accuracy claim.
- **Tablet app end-to-end:** connecting SurReal AR on the SM-X940 to the RS4 Pro and confirming live
  on-screen observations, capture gating, and lifecycle transitions was not completed in this session
  (see §11).
- **Receiver lifecycle / `ReceiverDeviceManagerTest`:** not reproduced against hardware in this session;
  note that the Emlid device-lifecycle test's determinism fix (the `newScope` seam) lives on
  `feature/ar-phase2-advanced-placement-integration`, not on `main`/this branch.

---

## Determinations (handoff)

1. **Network connectivity:** ✅ VERIFIED — reachable on the shared subnet; 9001 NMEA + 80 management open.
2. **Position-streaming compatibility (TCP):** ✅ VERIFIED — TCP 9001 NMEA, GN, full message set, 0
   checksum errors, 5 Hz GGA, multi-constellation. (Bluetooth SPP transport: ✅ VERIFIED separately on
   both RS2 and RS4 Pro — see the BT doc.)
3. **Emlid management-API compatibility:** ✅ VERIFIED — `/info` + `/battery` + socket.io `navigation` /
   `stream_status` all parse; model = RS4_PRO; EIO=3 pin holds. (`/status` 404 is a harmless fallback.)
4. **SurReal AR receiver compatibility:** ✅ VERIFIED at protocol/parse level against real output
   (pinned by `EmlidRs4ProHardwareFixtureTest`); production **BluetoothRfcommNmeaSource** also VERIFIED
   end-to-end on both units (BT doc). ⬜ Full app-on-tablet UI flow (Settings → Home/Map) outstanding.
5. **Receiver lifecycle reliability:** ⬜ NOT VERIFIED on hardware this session (TCP); BT connect-retry
   and fix publication exercised by the production-source test, but power-cycle/out-of-range reconnection
   through the app UI is still outstanding.
6. **RTK functionality:** 🟨 PARTIAL — corrections flow and FLOAT achieved over TCP indoors; **RTK FIX
   was observed** in the later Bluetooth production-source test on both units (provider=EXTERNAL_BT,
   rtk=FIX). Sustained outdoor FIX with tilt compensation engaged remains in the outdoor plan.
7. **Antenna phase-centre offset:** ✅ SET to 0.095 m (L1 APC, Emlid RS4-family spec; `RS4_PRO`,
   `AntennaSetupTest`). ⚠ Behaviour change — **field-confirm** against a benchmark before levelling-grade
   use (Finding F3).
8. **Surveying-accuracy validation:** ⬜ NOT VERIFIED — no independent reference; **no cm-level claim**.

---

## Operator action items & outdoor/RTK verification plan

**Emlid Flow / Panel (as needed):**
- To reproduce tilt compensation: take the unit outdoors to open sky, achieve an **RTK FIX**, ensure the
  IMU is aligned and the antenna height is set, then set Position streaming → "Compensate receiver
  position". ETC should progress SETUP → ALIGNMENT (move the pole) → COMPENSATING.
- Optional: confirm the RS4 Pro's published antenna phase-centre offset (for Finding F3).

**Outdoor verification (operator to run; keep repeatability separate from absolute accuracy):**
1. Open-sky setup on a tripod/pole with known antenna height; confirm corrections and time-to-FIX.
2. With an **RTK FIX**, re-capture NMEA and confirm GGA quality 4, GST σ at cm level, and (with
   compensation on) populated ETC state transitions.
3. Occupy a **known control point**; compare SurReal AR's reading to the published coordinate (absolute
   accuracy) — do not claim cm accuracy without this independent reference.
4. Stationary repeatability: repeated single captures + an averaged capture at one point (precision).
5. Connect SurReal AR to the RS4 Pro (Emlid mode, then Generic NMEA); verify live observations match the
   raw stream, capture is blocked/qualified without a valid fix, and it never silently falls back to the
   tablet's internal GNSS while the external receiver is selected.
6. Lifecycle: connect/disconnect/reconnect, mode switches, background/foreground, app restart, and a
   Wi-Fi drop/rejoin — watch for duplicate observers/sockets, stale-as-current positions, and resource
   growth.
