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
| Cancellation of a blocked **connect or read** | child coroutine closes socket on cancel | same pattern — the attempt's socket is published to `activeSocket` **before** the blocking connect, so `stop()` and job cancellation abort an in-flight connect, not only a blocked read |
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
