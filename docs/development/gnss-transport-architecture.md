# GNSS position-stream transport architecture (TCP and Bluetooth)

Status: developer design note for `feature/gnss-bluetooth-integration`. Scope: how an external
Emlid Reach receiver's NMEA **position stream** reaches the app over either TCP or Bluetooth
Classic (RFCOMM/SPP), without touching the off-limits NMEA parsing/fusion or the receiver
connect loop.

## 1. The seam already exists: `NmeaSource`

The live GNSS pipeline is already transport-agnostic. The contract is
`io.github.pennstatecs.geokit.gnss.bus.adapters.NmeaSource` (geokit-gnss), whose KDoc explicitly
anticipates this work: *"To add support for a new transport (e.g. u-blox over Bluetooth),
implement this interface and hand the instance to the host's source adapter (which owns
reconnection)."*

Two implementations already prove the seam is real, not TCP-shaped:

| Impl | Module | Transport |
|------|--------|-----------|
| `TcpNmeaSource` | geokit-gnss (pure JVM) | `java.net.Socket` TCP |
| `InternalNmeaSource` | app | Android `LocationManager` NMEA listener |
| **`BluetoothRfcommNmeaSource`** (new) | **app** | Android `BluetoothSocket` RFCOMM/SPP |

Each source **owns its own `NmeaFuser`** and feeds it one line at a time through the single public
entry seam `NmeaFuser.accept(line, arrivalMonotonicMs, connectionGeneration)`. Everything from
`accept(...)` inward — sentence parsing, fusion, GST hold, fix emission — is the untouchable
parsing/fusion domain and is identical for every transport.

```
            open/read bytes          frame CR/LF              fuse (OFF-LIMITS)
 transport ───────────────▶ lines ───────────────▶ NmeaFuser.accept() ──▶ Fix / GsvMessage
  (TCP | BT | internal)                                                         │
                                                                                ▼
                        ReconnectingNmeaAdapter  ◀── parsedFixes()/gsvStream()/rawNmeaEvents()
                        (backoff, health, sky)       isConnectionActive()
                                 │
                         ExternalAdapter (stamps receiver profile label + accuracy class)
                                 │
                           FixSwitchboard  (bound by ProviderChoice)
```

## 2. Why Bluetooth lives in the app, not the library

`geokit-gnss` is pure Kotlin/JVM (`explicitApi()`, no Android). Android `BluetoothSocket` /
`BluetoothDevice` / `BLUETOOTH_CONNECT` cannot live there. So, exactly like `InternalNmeaSource`,
`BluetoothRfcommNmeaSource` is an **app-module** `NmeaSource` (package
`app.surrealar.gnss.bluetooth`). It reuses, unchanged:

- `ReconnectingNmeaAdapter` (the off-limits connect/backoff loop) — generic over a `NmeaSource`
  instance; it just re-calls `start()`/`stop()` and reads the flows, so BT gets backoff, jitter,
  connect-timeout, no-data health and `reconnectNow` **for free**.
- `ExternalAdapter` (profile label/accuracy-class stamping).
- `FixSwitchboard`, datum normalisation, tilt monitor, raw-NMEA taps, `SatelliteInventory`.
- All of `NmeaFuser` and the `NmeaRegistry` (`LiveNmeaRegistry.create()`).

`BoundedNmeaLines` is `internal` to geokit-gnss, so the app frames its own CR/LF lines (a small
bounded accumulator with the same semantics: LF/CRLF/lone-CR terminate; oversized records are
discarded and counted).

## 3. TCP vs Bluetooth: what differs in the source

| Concern | `TcpNmeaSource` (TCP) | `BluetoothRfcommNmeaSource` (BT) |
|---|---|---|
| Open | `Socket.connect(host:port)`, single attempt | `createRfcommSocketToServiceRecord(SPP_UUID)` + `connect()`, **bounded retry** (see §4), behind the injectable `RfcommTransport` seam |
| Endpoint re-resolved per attempt | `suspend () -> Pair<host,port>?` | `RfcommTransport.prepare()` (device MAC/address, resolved from `suspend () -> String?`) |
| Read-stall detection | `Socket.soTimeout` → `SocketTimeoutException` | `BluetoothSocket` stream has **no read timeout**; a watchdog coroutine closes the socket after `noDataTimeoutMs`, which unblocks the blocked `read()` |
| Connect timeout | `Socket.connect(timeoutMs)` | structured coroutine child (monotonic `connectTimeoutMs`) that closes the socket, cancelled the instant connect returns — no lingering/accumulating watchdogs |
| Cancellation of a blocked **connect or read** | child coroutine closes socket on cancel | same pattern, but the attempt's socket is held by a **per-session `SocketOwner`** (adopted **before** the blocking connect), so `stop()` and job cancellation abort an in-flight connect, not only a blocked read — and a superseded session's cleanup can only ever close its **own** socket, never a newer session's (see §3a) |
| Stream validity | `soTimeout`/read error ends the read | a **checksum-valid** NMEA sentence (via geokit's `NmeaFraming.check`) refreshes the health clock; a continuous stream of garbage or bad-checksum `$`-lines is dropped as "no valid NMEA", while valid no-fix NMEA keeps the link healthy (see §3b) |
| Permission | none | `BLUETOOTH_CONNECT` (API 31+) / legacy `BLUETOOTH` (API 24–30), checked in `RfcommTransport`; missing → attempt ends, adapter retries |
| Fix provenance / generation guard | identical | identical (copied bit-for-bit) |

Everything else — generation bookkeeping, the GST hold ticker (`flushIfStale`), the fuser `onFix`
provenance stamping, raw taps, the final `flush()` on disconnect, dropping the replay cache on
`stop()` — is mirrored exactly so a dropped BT link behaves like a dropped TCP link.

The one Android dependency — resolving the paired device and opening `BluetoothSocket`s — is behind
the `RfcommTransport` / `RfcommConnection` seam. Production uses `AndroidRfcommTransport`; tests
inject a fake, which makes the connect / read / cancel lifecycle deterministically testable off-radio
(`BluetoothRfcommNmeaSourceLifecycleTest`). `RfcommTransport.prepare()` returns the pre-connect skip
reasons (no device / no permission / BT off / bad device), which the source maps to its diagnostic
lines; the primary constructor takes a transport, and a secondary (context) constructor builds the
Android one so the DI wiring and the hardware test are unchanged.

### 3a. Session-owned socket lifecycle (no cross-session close)

Each `start()` creates a fresh `SocketOwner` bound to that connection generation and stores it in
`currentOwner`. The connect/read coroutine and its single cancellation closer reference **their own**
owner — never a shared field. An attempt's socket is `adopt()`ed by the owner *before* the blocking
`connect()`, so `stop()` (`currentOwner.close()`) and job cancellation (the closer calls
`owner.close()`) both abort an in-flight connect. `adopt()` is atomic with the owner's closed flag, so
if a concurrent `stop()`/new `start()` closed the owner between the generation check and taking
ownership, the fresh socket is closed immediately instead of leaking. Because cleanup always targets
the session's **own** owner, a superseded session whose cancellation runs late can only ever close its
own (already-closed) socket — it can never close the socket of a newer session, even under rapid
receiver switching. `SocketOwner.close()` is idempotent. The closer is launched with
`CoroutineStart.ATOMIC`, so its `finally` (the `owner.close()`) runs even when the parent is cancelled
before the child is dispatched — a very fast `stop()`/scope cancel under load can no longer skip the
cleanup and leak the in-flight `connect()`'s socket (and the thread blocked in it).

### 3b. Stream-validity tiers (a live link must carry real NMEA)

The source tracks distinct freshness signals rather than conflating "bytes arriving" with "a working
receiver":

- **Last byte received** drives the no-data watchdog (closes a silent socket after `noDataTimeoutMs`).
- **Last checksum-valid NMEA sentence** drives the no-valid-NMEA watchdog: only a sentence that passes
  geokit-gnss's strict `NmeaFraming.check` (framing **and** checksum) refreshes it. A continuous
  stream of garbage bytes or well-framed-but-bad-checksum `$`-lines keeps bytes flowing yet never
  refreshes this clock, so the link is correctly declared dead and reconnected — it can no longer look
  healthy forever. Valid **no-fix** NMEA (e.g. a quality-0 GGA) *does* refresh it: valid NMEA without a
  position is successful transport streaming, so the lack of an RTK fix never triggers a reconnect.
  This is enforced identically on both transports: the TCP dead-link deadline gates on
  `NmeaFraming.check == VALID` exactly as the Bluetooth read loop does, so neither can be held open by a
  continuous bad-checksum or garbage-`$` stream.

Fusion input is unchanged: every `$`-prefixed line is still handed to the (off-limits) fuser exactly
as before — `NmeaFraming` gates only the app-side health decision, never what the fuser parses (the
fuser/registry checksum policy is deliberately more lenient, so the gate never starves fusion). The
fourth conceptual tier — a valid **position** going stale ⇒ not capture-eligible — is a
capture/presentation concern decided downstream, not by the transport source.

## 4. The connect-retry requirement (hardware-verified)

Live probing of both receivers over Bluetooth Classic SPP on the **standard SPP UUID**
`00001101-0000-1000-8000-00805f9b34fb` (a secure `createRfcommSocketToServiceRecord`, no insecure
socket or reflection needed):

- **RS2 (Reach6, fw 33.1):** secure connect succeeded on the **first** attempt.
- **RS4 Pro (Reach, fw 34.8):** first secure connect was **refused**, the **second succeeded**.

So the production transport **must** implement a bounded connect retry with backoff (default 3
attempts). The custom Emlid UUID `ab0ba111-…` seen in cached SDP is Emlid's own app/control SPP
(what Emlid Flow uses) — **not** the NMEA position stream; connecting to it is refused. Flow must
be disconnected from the receiver before the app can take the SPP link.

## 5. Selection, configuration, persistence

Reserved scaffolding already present (use it; do not invent parallel enums):

- `Provider.EXTERNAL_BT` (geokit-gnss `model/Provider.kt`) — the fix-provenance tag.
- `ExternalConnectionType.BT("bt")` (app `domain/model/LocationSourceType.kt`) — already parses the
  legacy `"bt"` pref value; `DEFAULT` stays `TCP`.

Net-new, additive (existing TCP keys and saved configs untouched):

1. `ProviderChoice.EXTERNAL_BT` in `gnss/source/SourceSettings.kt`, plus a `FixSwitchboard`
   adapters-map entry in `di/GnssModule.kt` wiring a second `NmeaSource` → its own
   `ReconnectingNmeaAdapter`/`ExternalAdapter`.
2. One DataStore key `external_bt_address` (device MAC) + a `externalBtAddress` flow/setter on
   `ExternalReceiverSettingsRepository`; stop hard-coding `EXTERNAL_CONN_TYPE = TCP` in
   `saveExternal…` — branch on transport.
3. A BT-shaped sibling to `GnssSourceCoordinator.activateExternalTcpProvider(host,port)` keyed on
   device address, and a BT path (or skipped-probe path) in `ReceiverConnectionController`
   (the TCP "test before switch" probe is host/port/HTTP-shaped).

`ExternalReceiverProfile` stays metadata only (`defaultPort` is TCP-centric and simply unused for
BT); a profile never creates a source.

### 5a. Unified receiver picker (one sheet, both transports)

`ReceiverPickerSheet` (the "Choose receiver" bottom sheet) presents TCP and Bluetooth with equal
prominence through a Material 3 segmented control (`MaterialButtonToggleGroup`: Wi‑Fi/TCP | Bluetooth).
The rows are a pure, testable model — `ReceiverPickerRows.build(state, transport)`: the Tablet GNSS
entry and the transport toggle are always present, then the selected transport swaps in either the TCP
network/recent rows or the inline Bluetooth paired-device list (`PickerItem.BluetoothSection`, rendered
by the host-agnostic `BluetoothPickerSection` — bonded devices only; pairing itself is done in Android
Settings or Emlid Flow, never here). `initialTransport(state)` opens the sheet on the saved transport,
and `connectedTransport` / `btStatus` derive each row's status (and the toggle's "connected" a11y label)
from the real link state, never from `EXTERNAL_BT`/`EXTERNAL_TCP` merely being the *selected* provider.
There is no longer a separate Bluetooth dialog — the former `BluetoothReceiverDialog` is removed.

The Bluetooth paired list is operator-focused rather than address-centric: **"Pair another receiver"**
(opens Android Bluetooth settings; the bonded list refreshes on return via `onResume`) is always offered,
not only when nothing is paired; each row's subtitle is the model the operator confirmed for that device,
otherwise "Paired", with a short masked address suffix (last two octets) added **only** to disambiguate
two paired devices of the same name — the raw MAC is never shown; and the likely-receivers filter is
reversible (**"Show all paired devices" ↔ "Show receivers only"**). The subtitle/address logic is pure and
unit-tested in `ReceiverPickerRows`.

Switching the transport tab is **presentation only**: it re-renders the list and never disconnects the
active source. The two adapters live in independent scopes (§6), so a live Bluetooth link keeps
streaming while the operator views the TCP tab, and vice versa. (On-device verified 2026‑12‑06 on an
SM‑X940: a TCP↔Bluetooth tab round-trip held the Reach6 Bluetooth link at RTK Float with no drop, while
the TCP entry correctly read "Selected · not connected".)

## 6. Independence of transports (management vs position)

Position transport (TCP / BT-RFCOMM) is **independent** of the receiver's management transport
(Emlid HTTP/Socket.IO over IP, used by `EmlidReachDevice` for battery/corrections/model identity).
Bluetooth position streaming does **not** imply IP management reachability, and a management-link
failure must never tear down a healthy position stream. Receiver identity over BT therefore cannot
rely on the HTTP `/info` probe; model verification stays governed by the existing receiver-identity
rules (a model is "verified" only when the receiver itself reports it).

## 7. Off-limits boundaries honoured

- `NmeaFuser` and all sentence parsers: **unchanged** (called only via the public `accept`).
- `ReconnectingNmeaAdapter` connect/backoff loop: **unchanged** (reused as-is).
- `TcpNmeaSource`: **unchanged** (not refactored into a shared base — the BT source re-expresses the
  ~40 lines of generation/ticker scaffolding rather than editing the off-limits TCP source).

## 8. Diagnostics, recording and receiver status are transport-aware

Everything that observes "the external receiver" must follow the **active** transport, because both the
TCP and the Bluetooth `ExternalAdapter` exist at once and only one is bound at a time. The rule is: a
component that cares about the live external link selects the active transport's link by
`activeProvider`, never a fixed adapter.

- **Raw NMEA recording** (`RawNmeaRecorder`, developer tool). `watchSource(providers, tcpLinks, btLinks,
  profileKeys)` tracks both external links and gates recording availability and teardown on the active
  transport's link, so a Bluetooth recording follows the Bluetooth adapter. Each transport taps under
  its own `RawNmeaOrigin` (`EXTERNAL_TCP` / `EXTERNAL_BT`), so the companion-JSON provenance
  (`connectionType`) names the real transport. The off-limits fuser still receives every line unchanged.
- **GNSS diagnostic feed** (`GnssFeedLogger`). The `conn=` id, the link data-arrival signal and the
  `RECEIVER_LINK` state are driven by the active transport's adapter (`combine(activeProvider, tcpLink,
  btLink)`), reusing the existing `ReceiverLinkTracker` / `DiagnosticsService` — there is no separate
  Bluetooth logger. The Bluetooth source writes its connection lines through the same shared
  `DiagnosticsLinkLog`, so its socket-connected signal already reaches the tracker.
- **Receiver management status** (`ReceiverDeviceManager`). Only TCP exposes an IP endpoint for Emlid's
  HTTP/Socket.IO management, so `externalSourceActive` is TCP-only: a Bluetooth session runs
  `GenericNmeaDevice` (no battery/model/corrections polled) rather than polling the saved TCP host as if
  it were the Bluetooth receiver (§6). Device `start()`/`stop()` are guarded so a management-side failure
  logs and is swallowed — it never cancels the manager or the position stream, which live in separate
  scopes. Bluetooth receiver identity therefore follows the receiver-reported rules, never an HTTP probe.
- **Receiver connection state in the UI** (`ReceiverSelectionState.btLink`, `ReceiverCardPresenter`,
  `ReceiverPickerSheet` / `BluetoothPickerSection`). The Bluetooth adapter's real `ConnectionState` is threaded into the
  selection state, and the receiver card and picker show "Connected" only when the link is actually
  CONNECTED — never inferred from `EXTERNAL_BT` merely being the *selected* provider. A
  selected-but-reconnecting Bluetooth receiver reads "Connecting", and a live position additionally
  gates "streaming".
