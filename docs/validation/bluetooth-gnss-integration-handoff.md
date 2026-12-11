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

### 5. Lifecycle reliability — 🟨 PARTIAL (hardened 2026-12-05; see the production-hardening pass below)
Connect-retry, the connect/no-data watchdogs, the generation guard (stale callbacks never update a
newer session), replay-cache drop on stop, and fix publication are now exercised by **deterministic
concurrency tests** (`BluetoothRfcommNmeaSourceLifecycleTest`, over the new `RfcommTransport` seam)
in addition to `ByteLineFramerTest` and the production-source hardware test. The hardening pass
corrected two connect-path defects: an in-flight connect is now **immediately cancellable** by
`stop()` and by job cancellation (the socket is published before the blocking connect), and the
connect watchdog is a structured coroutine child that terminates the instant connect returns (no
lingering/accumulating watchdogs). A **saved Bluetooth receiver is now restored on cold start** (it
previously fell silently to the device GNSS). **Still operator-pending on-device:** power-cycle /
out-of-range reconnection through the app UI, Wi-Fi-vs-BT independence under the UI, background↔
foreground transitions, and app restart with a saved BT receiver actually driving a live position.
See the on-device operator acceptance checklist.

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

### 9. Merge readiness — 🟨 MERGE-READY WITH DOCUMENTED NONBLOCKING LIMITATIONS, pending on-device operator acceptance (draft PR only; do NOT merge)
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
  the receiver connect loop stayed off-limits (additive work only; see the 2026-12-11 pass for the one
  operator-authorized exception).

## Production-hardening pass (2026-12-05)

A focused hardening pass on the Bluetooth integration. All changes are additive to the app-side BT
code or to provider-aware app glue; **NMEA parsing/fusion, the geokit connect loop, and GNSS math
were not touched**, and TCP positioning is unchanged. All automated checks are green (app unit tests,
`-p libs test`, `:app:lintDebug`, `:app:assembleDebug`).

### P0 — connection lifecycle integrity (fixed + regression-covered)
- **Cold-start restoration.** `GnssSourceCoordinator.restoreSavedSourceOnStartup` honoured only a
  saved TCP endpoint, so a user whose saved External receiver is Bluetooth fell silently to the
  device GNSS after every restart. `SourceRoutingDecisions.resolveStartupProvider` now takes the
  saved transport + BT address and resolves a saved Bluetooth receiver to `EXTERNAL_BT`
  (`startup-restore-bt`), never to a stale TCP endpoint, and never to the internal GNSS when BT is
  selected. (`SourceRoutingDecisionsTest`, `GnssSourceCoordinatorTest`, `GnssSourceCoordinatorJvmTest`.)
- **In-flight connect is cancellable.** Each attempt's socket is published to `activeSocket` *before*
  the blocking connect, and a cancellation `closer` closes it, so `stop()` and job cancellation abort
  a hung connect at once (previously `activeSocket` was set only after a successful connect, so only
  the connect watchdog — up to 8 s — could end a hang).
- **Connect watchdog corrected.** The per-attempt raw thread polling wall-clock time (which lingered
  to its deadline on immediate failure and could accumulate across retries) is replaced by a
  structured coroutine child with a monotonic deadline, cancelled the instant connect returns. A
  stop/source-switch now also breaks the bounded inner retry promptly.
- **Test seam.** The one Android dependency (resolving the paired device and opening
  `BluetoothSocket` RFCOMM) is behind an injectable `RfcommTransport`/`RfcommConnection`; production
  uses `AndroidRfcommTransport`, tests inject a fake. This makes the connect/read/cancel lifecycle
  deterministically testable off-radio (`BluetoothRfcommNmeaSourceLifecycleTest`: stop/scope-cancel
  aborting an in-flight connect; the connect watchdog firing per attempt and a fast connect
  proceeding well within it; the no-data watchdog dropping a silent link; a valid GGA fused and
  published as an `EXTERNAL_BT` fix).

### P1 — application integration (fixed)
Every `EXTERNAL_TCP`/`ProviderChoice`/`ExternalConnectionType` consumer was audited. Fixed so a
streaming Bluetooth receiver is a first-class external source:
- Home field status link state (was UNAVAILABLE while a BT receiver streamed).
- `LiveSourceRules` no longer reports a live BT session as `ExternalNotActive`.
- Toolbar status-token reset no longer treats a switch to BT as a switch to internal GNSS.
- The Add-Coordinate dialog no longer flashes "waiting for external receiver data" on a live BT capture.
- **Capture provenance (fixed under scoped approval).** A Bluetooth capture now records its real
  transport — `Provider.EXTERNAL_BT` (stored token `external-bt`), not `EXTERNAL_TCP`. The active
  provider that stamped the averaged fixes is threaded through `CaptureViewModel`'s capture snapshot
  and `AddCoordinateDialogFragment`; a null/older snapshot still maps to `EXTERNAL_TCP`, so existing
  TCP captures are unchanged. The datum is unaffected (`storedDatumEpsg` ignores the transport).
  This touched the off-limits coordinate-capture workflow and was done under an explicit scoped
  approval; covered by `CaptureViewModelTest` (a TCP provenance assertion plus a new BT case).

### P1 — surveying correctness: antenna phase-centre offset (decision: KEEP, no change)
Audited the RS4 Pro `phaseCenterOffsetM = 0.095` for a double-correction. **Verdict: keep as-applied.**
The RS4 Pro L1 offset is 0.095 m (ARP→L1 APC, per Emlid's published specs). Emlid's *non-compensated*
NMEA stream is at the antenna phase centre and is **not** pole/PCO-reduced (Emlid Flow applies the
offset, not the firmware; Emlid Studio requires it entered manually; third-party NMEA consumers must
add the ARP offset themselves; the live hardware test observed an antenna-referenced GGA). So the
app subtracting `poleHeight + 0.095` once is the documented-correct reduction, not a double. The only
catastrophic case — a receiver streaming tilt-compensated pole-tip positions — is already guarded
(`EmlidPositionReference.classify` fails closed to UNKNOWN; `externalAntennaOffsetM` returns 0.0 for
POLE_TIP; UNKNOWN epochs are excluded / require explicit "save as unconfirmed"). The residual — the
APC-vs-ARP semantics rest on convergent evidence, not one verbatim Emlid statement, and are not
benchmark-confirmed — is the already-tracked Finding F3 (outdoor known-control-point check).

### Documented nonblocking limitations (no functional impact on BT positioning)
- **Emlid receiver status over BT.** Battery / device-info / corrections come from Emlid's HTTP +
  socket.io API over IP; a BT-only receiver has no host, so those are unavailable over BT. Inherent to
  Emlid's management design, not a transport defect — positioning, RTK and tilt (ETC) all work over BT.
  The 2026-12-06 pass made this explicit and safe: a BT session runs no HTTP management device (so the
  saved TCP host is never polled as if it were the BT receiver), and a management-side failure can no
  longer tear down the position stream (see below).

## Follow-up BT backend pass (2026-12-06)

Backend correctness follow-ups to the production-hardening pass; additive, off-limits code (NMEA
parsing/fusion, the geokit connect loop, GNSS math) untouched, TCP unchanged. Verified by targeted and
full app unit suites + `:app:assembleDebug` / `:app:compileReleaseKotlin` / `:app:lintDebug`.

- **Raw NMEA recording over BT — FIXED (§9).** `RawNmeaRecorder.watchSource` now takes both external
  links and gates availability/teardown on the *active* transport's link, so a Bluetooth recording
  tracks the Bluetooth adapter, not the idle TCP adapter. A new `RawNmeaOrigin.EXTERNAL_BT` gives BT
  recordings correct provenance (companion JSON `connectionType: "Bluetooth"`); each external source
  taps under its own origin. (`RawNmeaRecorderTest` BT cases, `RawNmeaTapsTest`.)
- **GNSS diagnostic feed over BT — FIXED (§10).** `GnssFeedLogger`'s conn-id, link data-arrival and
  `RECEIVER_LINK` state now follow the active external transport (the BT adapter while BT is active),
  reusing the existing `ReceiverLinkTracker` / `DiagnosticsService` infrastructure — no parallel BT
  logger. (The live NMEA-rate chip already worked for BT via the shared `recordLine` tap.)
- **Receiver management identity over BT — HARDENED (§11).** A BT session never associates the saved
  TCP host with the receiver (it runs `GenericNmeaDevice`, no HTTP `/info` probe). Device `start()`/
  `stop()` failures are caught, so a management-side failure cannot cancel the device manager or the
  position stream. (`ReceiverDeviceManagerTest`.)
- **Bluetooth connection state is real, not inferred — FIXED (§15/§22).** The Bluetooth adapter's real
  `ConnectionState` is threaded into the receiver selection state (`btLink`). The receiver card and the
  Bluetooth picker show "Connected" only when the link is genuinely CONNECTED, and "Connecting" while
  reconnecting — never a misleading "Connected" derived solely from `EXTERNAL_BT` being the *selected*
  provider. (`ReceiverCardPresenterTest` BT cases.)
- **Unified receiver picker — BUILT and on-device verified (§12–§28).** The "Choose receiver" sheet
  (`ReceiverPickerSheet`) now gives TCP and Bluetooth equal prominence via a Material 3 segmented
  control; the paired Bluetooth devices are listed inline (`BluetoothPickerSection`), the former
  `BluetoothReceiverDialog` is removed, and the rows are a pure, tested model (`ReceiverPickerRows`,
  `ReceiverPickerRowsTest`). Switching the transport tab is presentation-only and does not disconnect.
  On-device verified 2026-12-06 (SM-X940): the sheet opened on the saved Bluetooth transport, Reach6 read
  "Connected" inline, a TCP↔Bluetooth tab round-trip held the live BT link at RTK Float with no drop, and
  the TCP entry correctly read "Selected · not connected". The toggle also carries a "connected" a11y
  label. The BT live-source attribution (§22) was subsequently resolved — see the measurement-integrity
  pass below.

## Measurement-integrity pass (2026-12-06)

Independent-review follow-ups focused on capture/measurement integrity for the Bluetooth transport.
Additive app-side work; NMEA parsing/fusion, the geokit connect loop and GNSS math untouched; TCP
captures unchanged. The capture-workflow touches were made under the standing scoped approval for the
BT measurement-integrity work. Verified by targeted + full app unit suites, `:app:assembleDebug`,
`:app:compileReleaseKotlin` and `:app:lintDebug` — all green.

- **§4 Attribution is per selected receiver + session.** The receiver card and details are fed the
  *attributed, fenced* live fix (`ReceiverConnectionController.liveSource`) instead of the raw
  switchboard fix, so a fix held from a previously selected receiver is never shown under the one now
  selected; the fence re-arms on a transport switch and on a BT (re)connect. The card/details presenters
  were tightened from `provider != INTERNAL` to the exact transport (`EXTERNAL_TCP` / `EXTERNAL_BT`),
  which also excludes a `REPLAY` fix.
- **§5 No cross-device antenna inheritance; default-offset + acknowledge.** An unconfirmed Bluetooth
  model (no per-MAC confirmed profile) never inherits whatever profile another receiver left active.
  Capture falls back to the app default profile (Emlid Reach RS2+, 0.134 m phase-centre), the antenna
  reduction uses that default, and saving requires an explicit acknowledgment. A confirmed device
  restores its remembered per-MAC profile. The decision keys on the authoritative
  `boundExternalProvider` (the transport that actually averaged the fixes) evaluated at save time, and
  fails closed (an unreadable address/profile on a bound-BT occupation is treated as unconfirmed).
- **§6 One transport per averaged capture.** An occupation binds to the first accepted external
  transport; the other transport is never averaged into the same capture — a mid-average switch to the
  other transport (TCP↔BT) or to a different paired BT MAC stops the occupation rather than mixing
  sources. Closes the TCP↔BT race independent of the live `activeProvider` watcher.
- **Independent-review follow-ups (7).** Capture provenance/label keyed on `boundExternalProvider` (no
  TCP mislabel of a BT capture); the default antenna reduction enforced for an unconfirmed BT occupation
  *before* the pole-tip branch; the unconfirmed decision fails closed; the global TCP receiver profile is
  never clobbered by an unconfirmed-BT connect (safety lives in the capture path); the receiver-switch
  watch runs for both transports when the saved connection type is unreadable; a replayed (`REPLAY`) fix
  tears down the mock-location provider rather than freezing the last real position; and the BT link
  observer fences the held fix on (re)connect, mirroring the TCP observer.

### §22 BT live-source attribution — RESOLVED
`LiveSource.resolve` now has a dedicated `ProviderChoice.EXTERNAL_BT` branch
(`receiver/selection/LiveSource.kt`): because a BT session only ever connects to the one saved device,
attribution is by the BT link plus an `EXTERNAL_BT` fix rather than a TCP host/port target, so a live BT
session is attributed as External/Bluetooth and not "transitioning". This was the one UX item the
2026-12-06 backend pass left open.

## On-device verification on the keyed build (2026-12-06)

The full P0 build (with the real Maps key) was installed on the SM-X940 and exercised by the operator;
confirmations below are from the operator plus read-only logcat/screenshot (no coordinates recorded here).

- **Home map renders.** Real Google tiles load on the Home card (`MAP_LOADED map=home`, no placeholder
  auth timeout). An earlier blank map was traced to a key-less debug build (placeholder API key), not a
  code defect — the signing SHA-1 already matches the Maps key's restriction, and the keyed build
  renders.
- **Live Bluetooth attribution.** A live BT fix is attributed as `EXTERNAL_BT` on Home
  (`Home map first fix applied provider=EXTERNAL_BT status=FLOAT`, hAcc ~1.5 cm, 30 sats); the toolbar
  and Field Status show a live external RS4 Pro at RTK Float (sats, HDOP, NMEA rate, published-fix rate),
  not "Connecting…". Confirms §4/§22 end-to-end on real hardware.
- **Unconfirmed-model surfacing.** With an unconfirmed BT model, Coordinate Settings shows the height as
  *receiver (model unknown)* — the §5 default-offset path. **Still operator-pending:** the explicit
  capture → Save → "receiver model not confirmed" acknowledgment dialog, the power-cycle / out-of-range
  UI reconnection, outdoor sustained RTK FIX + tilt, and the surveying-accuracy control-point check.

## On-device operator acceptance checklist (Part VII — operator, not driven blindly over adb)

Run on the Samsung SM-X940 with a paired Emlid Reach (RS2 and/or RS4 Pro), app installed from
`:app:assembleDebug`. Instrumentation tests directly constructing the source do **not** satisfy these
— they require real in-app operation. Record pass/fail + notes against each.

1. **In-app selection.** Settings → Receiver → Bluetooth transport → pick the paired receiver; grant
   `BLUETOOTH_CONNECT` when prompted. Confirm a live position appears on Home and Map, source shows
   External/Bluetooth, link reads connected (not "waiting"/"unavailable").
2. **Cold-start restoration (P0).** Fully quit and relaunch the app with the BT receiver saved as the
   selected source. Confirm it reconnects to the **Bluetooth** receiver automatically (no reopening
   Settings) and does **not** fall back to tablet GNSS or to an old TCP endpoint.
3. **Stop / switch mid-connect (P0).** While the receiver is powered off or out of range (so connect
   is retrying), switch the source to Device GNSS (and to a TCP receiver). Confirm the switch takes
   effect promptly (no multi-second hang) and no stale BT fixes appear afterward.
4. **Power-cycle / out-of-range reconnection.** With a live BT position, power-cycle the receiver (or
   walk out of range and back). Confirm the no-data watchdog drops the link and the adapter
   reconnects and resumes a live position without an app restart.
5. **Background↔foreground.** Background the app for several minutes with BT live, then return.
   Confirm the position resumes correctly.
6. **TCP regression.** Repeat 1–2 for a TCP (Wi-Fi) receiver to confirm the TCP path is unchanged.
7. **Outdoor RTK FIX + tilt (ties to §6/§7/§8).** Outdoors with corrections: confirm sustained RTK
   FIX (GGA quality 4), time-to-fix, a full capture at FIX, and — on the RS4 Pro with an aligned IMU —
   the tilt (ETC) compensating state through the app.
8. **Surveying accuracy (§8).** Occupy a published control point at RTK FIX and compare; record
   stationary repeatability. No cm-level claim until this is done.

## Final Bluetooth corrections (2026-12-11)

A focused final correction pass on the areas an end-to-end review still flagged. Additive; off-limits code
untouched except one explicitly operator-authorized one-line fix (last bullet). **Automated verification
only** — the UI changes still want an on-device operator look (see the hardware-verification doc).

- **Connection-state presentation (card + details).** `ReceiverCardPresenter.btConnection()` collapsed an
  active-but-reconnecting Bluetooth link (and a down/errored one) into "Connecting". It now mirrors the
  canonical mapping already used by the picker (`ReceiverPickerRows.btStatus`) and the TCP card path
  (`activeLink`): Selected / Connecting / Reconnecting / Connected / Unavailable. The card and the
  receiver-details chip (`connectionFor`) now read the same state as the picker and the toolbar for either
  transport, and the §15 guarantee is preserved (a reconnecting link is Reconnecting — never a misleading
  Connected or streaming). Regression tests updated/added in `ReceiverCardPresenterTest`.
- **Receiver picker refinements (`BluetoothPickerSection`).** (a) "Pair another receiver" (opens Android
  Bluetooth settings) is always offered from the paired list, not only when nothing is paired; the bonded
  list already refreshes on return (`onResume`). (b) The row subtitle is no longer the raw MAC — it shows the
  model the operator confirmed for that device, else "Paired", with a short masked suffix (last two octets)
  added only to disambiguate same-named devices; this also closes a full-MAC display/accessibility leak.
  (c) "Show all paired devices" is reversible via "Show receivers only". The pure subtitle/address logic is
  unit-tested in `ReceiverPickerRows`; the unified picker, Material 3, theming and tablet layout are
  unchanged, and switching/browsing a transport still never disconnects the active receiver.
- **No-valid-NMEA deadline parity (TCP).** `TcpNmeaSource` refreshed its dead-link deadline on any
  `$`-prefixed line without checking the checksum, so a continuous bad-checksum or garbage-`$` stream could
  hold a dead TCP link open indefinitely. It now refreshes only on a checksum-VALID sentence
  (`NmeaFraming.check == VALID`), matching the Bluetooth read loop; a malformed/bad-checksum `$`-line is still
  delivered downstream (raw recording, stats) exactly as before — only the health decision changed. This
  brings the code in line with what architecture §3b already described. New regression test in
  `TcpNmeaSourceLifecycleTest`; the existing TCP test fixtures were given their real NMEA checksums.
- **Bluetooth connect-cancel cleanup race (one-line, operator-authorized 2026-12-11).** The in-flight-connect
  cancellation closer in `BluetoothRfcommNmeaSource` launched non-atomically, so a fast `stop()`/scope cancel
  under load could cancel it before its body ran, skip the `finally`, and leave the connecting socket (and its
  blocked thread) unclosed — a rare leak that made `BluetoothRfcommNmeaSourceLifecycleTest`'s cancel test
  flaky (~1 in 3). It is now launched with `CoroutineStart.ATOMIC` so the `finally`/`owner.close()` always
  runs. This touches the receiver-connect loop (normally off-limits) and was changed only with explicit
  operator approval for this minimal fix.

Automated verification: `:libs:geokit-gnss:test` and `:app:testDebugUnitTest` green (2633 tests), including the
new/updated regressions above; the previously-flaky BT cancel test is now deterministic across repeated runs.
Not re-verified on hardware this pass.

## Final handoff determination

**MERGE-READY WITH DOCUMENTED NONBLOCKING LIMITATIONS — pending on-device operator acceptance; still a draft PR, do NOT merge.**
- The code is complete and hardened: P0 connection-lifecycle integrity is fixed and regression-covered,
  P1 application integration treats Bluetooth as a first-class external source, and the antenna offset
  is audited (keep, no change). All automated checks are green.
- The 2026-12-06 backend pass fixed the previously-documented BT limitations that were correctness
  issues: Raw-NMEA recording over BT (§9), the GNSS diagnostic feed over BT (§10), and the misleading
  BT connection state in the receiver card/picker (§15). Receiver management over BT is hardened (§11):
  no TCP-endpoint association, and a management failure can't tear down positioning. The earlier
  capture-provenance mislabel was fixed under scoped approval (BT captures record `EXTERNAL_BT`).
- Field-critical BT model/antenna-offset safeguard (2026-12-06, scoped approval): because a BT-only
  receiver can't self-identify (no IP host for Emlid HTTP identity), the app no longer silently applies
  whatever profile another receiver left active. The confirmed model is remembered **per device, keyed
  by MAC** (`external_bt_profiles`, mirroring the TCP per-host memory) and restored on every reconnect;
  a device with no confirmed model is shown as **unconfirmed** — the card warns ("Set model" opens a
  chooser), and the receiver-details Profile/phase-centre-offset rows read *Model unknown* rather than a
  misleading "earlier report"/Default. Captures stay allowed (warn-and-remember, not block). This closes
  the RS2+-over-BT-gets-RS4's-95 mm-offset hole. The only remaining inherent BT limitation is live
  battery/corrections status, which genuinely need the Emlid HTTP IP channel a BT-only receiver lacks.
- The 2026-12-06 measurement-integrity pass (independent-review follow-ups) tightened capture integrity
  for Bluetooth: attribution is per selected receiver + session (§4, fenced `liveSource`), an unconfirmed
  BT model never inherits another device's antenna profile and falls back to the default offset with an
  explicit acknowledgment (§5), and an averaged capture binds to a single transport — no TCP↔BT mixing
  (§6), plus the seven independent-review follow-ups. The unified receiver picker (§12–§28) is built and
  on-device verified (2026-12-06), and the BT live-source attribution (§22) is now resolved
  (`LiveSource.resolve` has a dedicated `EXTERNAL_BT` branch). No spec-requested UX item remains open.
- The 2026-12-11 final correction pass (section above) completed the remaining BT connection-state mapping
  (card/details Reconnecting vs Connecting) and receiver-picker refinements, brought the TCP no-valid-NMEA
  deadline to checksum parity with Bluetooth, and fixed a rare BT connect-cancel socket-leak race (one-line,
  operator-authorized). All automated checks remain green; these UI changes are not yet re-verified on hardware.
- On-device on the keyed P0 build (2026-12-06, SM-X940): the Home map renders with the real Maps key
  (`MAP_LOADED`), and a live Bluetooth fix is attributed as `EXTERNAL_BT` on Home with a live external
  RS4 Pro toolbar/Field Status at RTK Float. Still operator-pending: the explicit §5 capture→Save
  acknowledgment dialog, UI reconnection after power-cycle/out-of-range, and outdoor sustained RTK FIX +
  tilt + the surveying-accuracy control-point check.
- Merge is gated only on the on-device operator acceptance checklist (and, for a cm-level accuracy
  claim, the outdoor control-point check). These need the physical receivers + tablet and an operator;
  they were not driven blindly over adb.
- Process constraints held throughout: no merge, no force-push / history rewrite, Phase 2 / PR #52
  untouched, and NMEA parsing/fusion + the receiver connect loop stayed off-limits (additive work only),
  except one explicitly operator-authorized one-line Bluetooth cancellation-cleanup fix on 2026-12-11.

## Going-public note (carried forward, not a merge blocker for this PR)
The geokit-gnss `reach_nmea_*` fixtures still contain apparent real site coordinates and should be
sanitized with the same tool before the repo goes public. Old PR/history refs that already hold the
previous reversible RS4 Pro fixture remain a history-scrub item (see `CLAUDE.local.md`). Neither is
fixed by a working-tree change on this branch.
