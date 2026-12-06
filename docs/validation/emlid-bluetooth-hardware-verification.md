# Emlid Reach — Bluetooth GNSS hardware verification

Scope: Bluetooth Classic RFCOMM/SPP NMEA position streaming for SurReal AR, verified against real
Emlid Reach hardware on the SM-X940 tablet. No coordinates, MAC addresses, serials or network
addresses appear here (privacy).

Hardware: Emlid Reach **RS2** (BT name "Reach6", firmware 33.1) and Emlid Reach **RS4 Pro** (BT name
"Reach", firmware 34.8). Tablet: Samsung SM-X940, Android. Emlid Flow closed during tests. Dates:
2026-12-05.

## 1. Transport discovery (probe: `ReachRfcommProbeTest`)

A bounded on-tablet RFCOMM probe characterised how the receiver's SPP must be reached:

- The NMEA position stream is served over **Bluetooth Classic SPP on the standard UUID
  `00001101-0000-1000-8000-00805f9b34fb`**, with a **secure** `createRfcommSocketToServiceRecord` —
  no insecure socket and no reflection required.
- The custom Emlid UUID `ab0ba111-…` seen in cached SDP is Emlid's own app/control SPP (used by
  Emlid Flow), **not** the NMEA stream — connecting to it is refused. Flow must be disconnected from
  the receiver before the app takes the SPP link.
- **Connect retry is required.** The first secure connect is sometimes refused and the next succeeds
  (observed on the RS4 Pro); on other runs both units connected first try. The refusal is
  intermittent, so the production transport retries regardless (bounded, with back-off).
- Cached `dumpsys` SDP UUID lists are misleading — connect to 1101 and read.

## 2. Short-window integrity (15 s) and sustained streaming (90 s)

Both units streamed valid NMEA with **zero checksum errors**:

| Unit | Window | Sentences | Rate | Bad checksums | GGA fix quality |
|------|--------|-----------|------|---------------|-----------------|
| RS2 (Reach6) | 15 s | 194 | ~12.9/s | 0 | 5 (FLOAT, indoor) |
| RS2 (Reach6) | 90 s | 2713 | ~30/s total; GGA ~1.7 Hz | 0 | 5 (FLOAT, indoor) |
| RS4 Pro (Reach) | 15 s | 168 | ~11.2/s | 0 | 5 (FLOAT, indoor) |
| RS4 Pro (Reach) | 90 s | 2109 | ~23/s total; GGA ~5 Hz | 0 | 5 (FLOAT, indoor) |

Sentence types seen: GGA, GSA, GSV, GST, RMC, VTG, ZDA, EBP; the RS4 Pro additionally streams **ETC**
(tilt) at ~5 Hz. Per-model GGA rates differ (RS2 ~1.7 Hz, RS4 Pro ~5 Hz) — the app must not assume a
fixed rate.

## 3. Production source end-to-end (`BluetoothRfcommNmeaSourceHardwareTest`)

The instrumented test drove the **production** `BluetoothRfcommNmeaSource` through the app's real
wiring (`LiveNmeaRegistry` + `DiagnosticsLinkLog`), exercising connect-retry, the `ByteLineFramer`,
the `NmeaFuser` pipeline, fix publication and the `EXTERNAL_BT` provenance stamping. Both passed, at
**RTK FIX**:

| Unit | connectionActive | fixes (valid) | raw events | provider | RTK | sats |
|------|------------------|---------------|-----------|----------|-----|------|
| RS2 (Reach6) | true | 3 / 3 | 51 | EXTERNAL_BT | FIX | 26 |
| RS4 Pro (Reach) | true | 3 / 3 | 6 | EXTERNAL_BT | FIX | 13 |

This confirms the full production path publishes valid, RTK-FIX fixes over Bluetooth on both
receivers.

## 4. Status and what remains

- **Verified:** transport discovery, framing/checksum integrity, sustained streaming, and the
  production source publishing RTK-FIX fixes — on both RS2 and RS4 Pro.
- **Pending on-device (through the app UI, not just tests):** selecting Bluetooth and a paired
  receiver from Settings and confirming a live position on Home/Map; reconnection after the receiver
  is powered off/on or moved out of range and back; tilt (ETC) handling on the RS4 Pro; and
  independent surveying-accuracy checks. These are tracked for the Part VII on-device matrix.
