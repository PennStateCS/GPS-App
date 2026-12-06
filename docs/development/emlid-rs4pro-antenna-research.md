# Reach RS4 Pro antenna reference point / phase-centre offset research

Status: **ESTABLISHED** from an authoritative Emlid source (verified 2026-12-05).
Scope: resolves the `null` `phaseCenterOffsetM` for `EmlidReachModel.RS4_PRO` (assignment item #10).

## Question

`EmlidReachModel.RS4_PRO.phaseCenterOffsetM` was `null` ("not confirmed separately from the RS4").
`AntennaGeometry` needs the **ARP → L1 antenna-phase-centre (APC)** offset in metres. We must only
set a real value if an authoritative Emlid source gives one, and we must be careful not to confuse
the several distinct vertical references involved.

## The vertical references (do not conflate)

- **Enclosure reference / mark on the housing** — a physical feature on the case. Not used here.
- **Antenna Reference Point (ARP)** — the defined physical datum of the antenna. For Reach RS4 /
  RS4 Pro, Emlid states the ARP is **on the bottom of the receiver**. In the field you measure pole
  height *to the ARP*.
- **Antenna Phase Centre (APC), per band (L1/L2/L5)** — the electrical point the GNSS solution
  actually refers to, offset vertically above the ARP; it differs per frequency and is defined by
  calibration (NGS). The receiver's reported position is at the APC (then reduced to the ARP /
  ground by the antenna-height model).
- **Pole height** — operator-entered; the distance from the ground mark to the ARP. Independent of
  the antenna's internal ARP→APC offset.
- **Receiver-compensated position** — with tilt compensation active the RS4 Pro can output the pole
  *tip* position rather than the antenna position. That is a separate concern (tilt), not the
  ARP→APC offset, and is handled elsewhere (`EmlidPositionReference`).

`phaseCenterOffsetM` is specifically the **ARP → L1 APC** vertical offset in metres.

## Finding

Emlid's official specification page, which covers both the Reach RS4 and the RS4 Pro, states:

- "The antenna phase-center offsets for L1, L2, and L5 are **95 mm, 77 mm, and 80 mm**,
  respectively."
- The ARP is "on the bottom of the receiver"; in the field you "enter only the height from the
  ground to the antenna reference point (ARP) on the bottom of the receiver."
- "GNSS antennas are precisely calibrated through the National Geodetic Survey measurements. These
  calibrations define the antenna phase center (APC)."
- "If you need more details about **Reach RS4 Pro** antenna calibration, check out the ANTEX file."
  (The ANTEX reference links to the NGS ANTCAL calibration database.)
- Emlid Flow applies the offset automatically; Emlid Studio requires entering the 95 mm L1 offset
  plus the pole height manually.

The 95/77/80 mm figures are published on the shared page without being split per model, and the
page explicitly ties the **RS4 Pro** to that antenna calibration. The L1 value therefore matches
the RS4: **ARP → L1 APC = 95 mm = 0.095 m.**

## Decision

Set `EmlidReachModel.RS4_PRO.phaseCenterOffsetM = 0.095` (L1, metres), with the source cited in the
enum doc comment. `EmlidReachModelTest` now pins 0.095 for the RS4 Pro.

## Confidence and limitations

- **Confidence: high** for the L1 ARP→APC value, because it is Emlid's own published specification
  for this exact model, sourced from NGS calibration.
- The model stores only the **L1** offset (as for every other model); L2 (77 mm) and L5 (80 mm) are
  recorded here for completeness but are not represented in `EmlidReachModel`.
- The published page presents 95/77/80 mm on a combined RS4 / RS4 Pro page and does not print a
  separate per-model table row for the offsets; it does, however, explicitly name "Reach RS4 Pro
  antenna calibration" when pointing to the ANTEX file. If Emlid ever publishes a distinct RS4 Pro
  ANTEX L1 value that differs from 95 mm, this constant should be revisited against that file.
- Not independently verified against the raw NGS ANTEX/ANTCAL entry (the file contents were not
  retrievable during this research); the value rests on Emlid's published specification.

## Sources

- Reach RS4 / RS4 Pro specifications (antenna height, phase-centre offsets), verified 2026-12-05:
  https://docs.emlid.com/reachrs4/specifications/specs/
- NGS antenna calibration (ANTCAL), referenced by Emlid for the ANTEX file:
  https://www.ngs.noaa.gov/ANTCAL/FAQ.xhtml
