# Bluetooth GNSS integration — handoff & readiness determinations

Branch: `feature/gnss-bluetooth-integration`. Scope: add **Bluetooth Classic (RFCOMM/SPP) NMEA
position streaming** alongside the existing TCP transport, and clear the PR #53 follow-ups, verified
against real **Emlid Reach RS2** (fw 33.1) and **RS4 Pro** (fw 34.8) hardware on a Samsung SM-X940
tablet on 2026-12-05.

This is the single place that states, separately, how ready each capability is. It is deliberately
conservative: "VERIFIED" means it was exercised against real hardware or pinned by a regression test,
not merely code-reviewed. Nothing here is pushed or merged; the deliverable is a **draft** PR.

Supporting detail:
- Bluetooth transport: [`emlid-bluetooth-hardware-verification.md`](./emlid-bluetooth-hardware-verification.md)
- RS4 Pro (TCP) + management API + antenna: [`emlid-rs4-hardware-verification.md`](./emlid-rs4-hardware-verification.md)
- Transport contract/design: [`../development/gnss-transport-architecture.md`](../development/gnss-transport-architecture.md)

## What was built (additive; off-limits code untouched)

- `BluetoothRfcommNmeaSource` (app `gnss/bluetooth`) — a `NmeaSource` implementation over Android
  `BluetoothSocket` RFCOMM/SPP, with a bounded connect-retry, a no-data watchdog that closes the
  socket to unblock a stalled read, its own `ByteLineFramer` (CR/LF/lone-CR, bounded), and
  generation/GST-ticker/flush scaffolding mirrored from `TcpNmeaSource`.
- It reuses, unchanged, the off-limits `NmeaFuser`/parsers, `ReconnectingNmeaAdapter` (backoff loop),
  `ExternalAdapter` (profile stamping), `FixSwitchboard`, datum normalisation, tilt monitor and raw
  taps — so Bluetooth gets reconnection, health and provenance for free.
- Wiring: `ProviderChoice.EXTERNAL_BT`, a `FixSwitchboard` adapters-map entry, DataStore keys
  `external_bt_address`/`external_bt_name` with repo flows/setters, `GnssSourceCoordinator`
  BT activate/reconnect, and a `@ExternalBt*` Hilt binding set. Existing TCP keys/bindings untouched.
- Settings/permissions UI (transport picker, bonded-device selection, `BLUETOOTH_CONNECT` runtime
  request, minSdk-24 legacy permission handling) — **Part V, integration pending** (see §9).

## Readiness determinations

### 1. TCP positioning — ✅ VERIFIED
RS4 Pro TCP (port 9001) NMEA: 4321 sentences / 180 s with **0 checksum errors**, GGA steady 5 Hz,
multi-constellation (GPS+GLONASS+Galileo+BeiDou), RTK FLOAT throughout. Parsing/fusion pinned by
`EmlidRs4ProHardwareFixtureTest` against the sanitized real capture. The RS2 shares the identical TCP
`NmeaSource` path. **No change was made to the TCP source** — the Bluetooth work is purely additive.

### 2. Bluetooth positioning — ✅ VERIFIED (transport + production source); ⬜ in-app selection UX pending
On **both** units over Bluetooth Classic SPP (standard UUID `00001101-…`, secure RFCOMM):
- Transport discovery and a bounded **connect-retry** requirement (the first secure connect is
  intermittently refused — observed on the RS4 Pro — so the production transport retries regardless).
- Sustained streaming: RS2 ~1.7 Hz GGA, RS4 Pro ~5 Hz GGA + 5 Hz ETC, **0 checksum errors** over 90 s.
- The **production** `BluetoothRfcommNmeaSource` drove the real app wiring end-to-end and published
  valid fixes (`provider = EXTERNAL_BT`), at RTK FIX, on both units.
Outstanding: selecting Bluetooth + a paired receiver from the app's Settings and confirming a live
position on Home/Map (depends on Part V; part of the Part VII on-device matrix).

### 3. Emlid Reach RS2 compatibility — ✅ VERIFIED (Bluetooth)
RS2 (Reach6, fw 33.1): production BT source connected, published 3/3 valid fixes at RTK FIX (26
sats). Streaming integrity (0 bad checksums) confirmed at 15 s and 90 s. Emlid management API and the
socket.io correction surface are the same ones already validated for the Reach family.

### 4. Emlid Reach RS4 Pro compatibility — ✅ VERIFIED (TCP + Bluetooth)
RS4 Pro (Reach, fw 34.8, GNSS HPG_2.00): TCP + Bluetooth both verified; `/info` + `/battery` +
socket.io `navigation`/`stream_status` parse; model detection → `RS4_PRO`; EIO=3 socket.io pin holds.
Antenna phase-centre offset now set to **0.095 m** (L1 APC, Emlid RS4-family spec). The 5 Hz ETC tilt
sentence is present and decoded. ⚠ The antenna offset is a **behaviour change to field-confirm** (see
§7 and Finding F3).

### 5. Lifecycle reliability — 🟨 PARTIAL
Connect-retry, the no-data watchdog, the generation guard (stale callbacks never update a newer
session), replay-cache drop on stop, and fix publication are exercised by unit tests
(`ByteLineFramerTest`) and the production-source hardware test. **Not yet verified on-device:**
power-cycle / out-of-range reconnection, Wi-Fi-vs-BT independence under the app UI, background↔
foreground transitions, and app restart with a saved BT receiver. Tracked for the Part VII matrix.

### 6. RTK functionality — 🟨 PARTIAL
NTRIP corrections flow (~4.6 km baseline, age ~1 s). RTK **FLOAT** was sustained over TCP indoors;
RTK **FIX** was observed in the later Bluetooth production-source test on both units. **Not
characterised:** sustained outdoor open-sky FIX, time-to-fix, and FIX-quality GGA (quality 4) through
the full app capture workflow. Needs an outdoor session.

### 7. Tilt compensation — 🟨 PARTIAL
The RS4 Pro streams ETC at 5 Hz. With only FLOAT available indoors, tilt compensation did **not**
engage (the receiver requires FIX + aligned IMU + antenna height), so ETC stayed timestamp-only and
decoded to a well-formed `OFF` state — the app's handling of that state is verified live. The
**compensating** state (heading/tilt/accuracy populated) is covered only by the existing
`reach_nmea_withimu.txt` fixture; reproducing it live needs an outdoor RTK FIX with an aligned IMU.

### 8. Independent surveying accuracy — ⬜ NOT VERIFIED
Receiver-reported σ under FLOAT was ~1 cm horizontal / ~1.6 cm vertical, but **no independent
reference / known control point** was observed and no RTK FIX occupation was measured against a
benchmark. **No cm-level / survey-grade accuracy claim is made.** Requires the outdoor plan: occupy a
published control point and compare, plus stationary repeatability.

### 9. Merge readiness — 🟨 CODE-COMPLETE, all automated checks green; gated on on-device sign-off (draft PR only; do NOT merge)
- ✅ Libs verification green: `-p libs test` (all modules, incl. the architecture guard, numerical
  compatibility and goldens), local publish, and the outside-consumer check — **0 failures**.
- ✅ Python diagnostics tests: 43/43 (sanitizer non-reversibility + no-seed-leak included).
- ✅ Fixture privacy: the committed RS4 Pro fixture is now non-reversibly sanitized (0 real-coord
  leaks); its test is reference/bearing-independent.
- ✅ Part V (settings/permissions UI) merged into the integration branch (clean, disjoint files).
- ✅ App-half verification green on the merged tree: `:app:testDebugUnitTest` (0 failures),
  `:app:assembleDebug`, `:app:lintDebug` all pass.
- ⬜ On-device UX (Part VII matrix): in-app Bluetooth selection, UI-driven reconnection after a
  power-cycle / out-of-range, and tilt through the app with an outdoor RTK FIX — left to the operator
  (not driven blindly over adb); the core BT stream is already hardware-verified end-to-end.
- Process constraints (must hold): do **not** merge into `main`, do **not** force-push or rewrite
  shared history, do **not** disturb the Phase 2 placement branch / PR #52. NMEA parsing/fusion and
  the receiver connect loop stayed off-limits (additive work only).

## Going-public note (carried forward, not a merge blocker for this PR)
The geokit-gnss `reach_nmea_*` fixtures still contain apparent real site coordinates and should be
sanitized with the same tool before the repo goes public. Old PR/history refs that already hold the
previous reversible RS4 Pro fixture remain a history-scrub item (see `CLAUDE.local.md`). Neither is
fixed by a working-tree change on this branch.
