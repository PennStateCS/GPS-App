# Field validation plan (physical equipment) — 2026-11

None of these tests has been performed yet. Record date, operator, tablet (e.g. SM-X940) and build (git commit) for
every run. Diagnostics: export the diagnostics bundle after each test (Settings → Developer) and keep the capture log
lines (`CAPTURE`), `AR_ANCHOR`, `AR_VS_GNSS`, `GNSS` and receiver lines.

**Equipment:** Android tablet with the build under test; Emlid Reach RS4 (tilt, firmware ≥ 34.7) and Reach RS2+; survey
pole with known height; NTRIP or local-base corrections; at least two known control points (published coordinates
with stated accuracy, ideally NGS marks) ≥ 20 m apart; tape measure; optional second receiver for checks.

Pass/fail criteria are given where they are objectively measurable; otherwise the expected behaviour is the criterion.

## A. Device lifecycle

| # | Test | Preconditions | Steps | Expected | Record | Pass/fail |
|---|---|---|---|---|---|---|
| A1 | Portrait ⇄ landscape | Map and AR screens open | Rotate 90° several times on Map, Coordinates, AR | Screens re-lay out; AR camera upright; no crash | screenshots | no crash, AR image upright |
| A2 | Reverse landscape | AR open with anchors | Turn the tablet 180° and back | Camera image and models stay correct (no mirrored / rotated view) | screenshots, `AR` log | models stay on their points |
| A3 | Dark mode during capture | External RTK capture running | Toggle system dark mode mid-occupation | Dialog stays, elapsed/samples continue, Save works | sample count before/after | samples continue increasing; point saved once |
| A4 | Font / locale change during capture | as A3 | Change font size, then locale | as A3 | as A3 | as A3 |
| A5 | GNSS continuity across recreation | External receiver connected | Recreate activity (A3) | Toolbar fix never drops to "waiting" for > 2 s | toolbar timestamps | gap ≤ 2 s |

## B. GNSS solution and corrections

| # | Test | Preconditions | Steps | Expected | Record | Pass/fail |
|---|---|---|---|---|---|---|
| B1 | RTK Fixed capture | Open sky, corrections on | Capture a point (Survey preset) | Completes; hAcc labelled "reported" when GST is present | hAcc, vAcc, samples, diffAge | completes; provenance label correct |
| B2 | RTK Float | Partially obstructed or corrections throttled | Start a Fix-required capture | Float epochs not averaged; status shows Float | samples during Float | 0 Float epochs averaged |
| B3 | Correction interruption | During B1 | Disable corrections > 15 s, then restore | Warning appears at once (stale), clears only after recovery hold; epochs without a correction age are rejected | warning timestamps, excluded count | no epoch averaged while age missing/stale |

## C. RS4 position reference (tilt)

| # | Test | Preconditions | Steps | Expected | Record | Pass/fail |
|---|---|---|---|---|---|---|
| C1 | Antenna reference | Compensated output Disabled | Capture on a plumb pole | Saved as antenna; pole height + PCO subtracted once | saved h vs mark h | |Δh| within the receiver's vertical accuracy (2σ) |
| C2 | Compensated pole tip | Output Enabled, fw ≥ 34.7, tilt active | Capture with the pole tilted ~15° | Saved as pole tip; no reduction applied | saved position vs mark | horizontal Δ within 2× reported hAcc |
| C3 | Missing / stale ETC | During C2 | Disable ETC output (or block it) for 3 s, then > 10 s | ≤ 10 s: averaging pauses; > 10 s: capture stops "tilt data stopped confirming" | samples, stop reason | stop after 10 ± 1 s; no epoch averaged while missing |
| C4 | Receiver warnings | During C2 | Shake the pole until ETC reports a warning, sustain > 10 s | Epochs excluded; capture stops with the receiver-warning message | stop reason | stop reason RECEIVER_WARNING |
| C5 | Reference change mid-occupation | During C1 | Enable compensation (or tilt on) mid-capture | Capture stops with "position reference changed" | stop reason | no mixed average saved |
| C6 | Wrong profile | RS4 connected, RS2+ profile selected | Capture | Profile-mismatch warning; tilt-on epochs not averaged | warning text | warning shown |

## D. AR placement

| # | Test | Preconditions | Steps | Expected | Record | Pass/fail |
|---|---|---|---|---|---|---|
| D1 | Auto altitude | Points: RTK with vAcc ≤ 0.5 m; RTK without vAcc (old); internal GPS | Open AR in Auto | First at stored height; others on terrain | anchor log choices | choices match `AltitudePolicy` |
| D2 | Stored altitude | Same points + one without height | Switch to Stored | Height points use stored height; no-height point on terrain with the snackbar count | snackbar text | count correct |
| D3 | Terrain altitude | Same | Switch to Terrain | All on terrain / detected ground | — | all on terrain |
| D4 | Missing stored elevation | Point with no height | Auto and Stored | Never at the user's own height | visual vs ground | model on the ground |
| D5 | Saved model movement | Model moved 1 m east, saved | Re-open AR; open the readiness preview | AR and preview both show the moved position | tape-measured offset | offset 1.0 ± AR localization accuracy |
| D6 | Preview vs AR | Model with origin offset, yaw 45°, scale 2 | Compare preview surveyed-point marker with AR | Same relationship model ↔ point | screenshots | consistent |

## E. Known control points (accuracy evidence)

| # | Test | Preconditions | Steps | Expected | Record | Pass/fail |
|---|---|---|---|---|---|---|
| E1 | Captured vs published | ≥ 2 control points | Capture each 3× (independent occupations), export CSV in the published datum/epoch | Differences consistent with the receiver's reported accuracy and the control's stated accuracy | ΔE, ΔN, ΔU per occupation; RMS | report RMS; flag any |Δ| > 3× combined σ |
| E2 | AR overlay at control | AR open at a control point | Measure the distance from the AR pin to the physical mark | Reflects ARCore localization + GNSS error (not survey accuracy) | horizontal offset, ARCore hAcc / yaw acc | report only (no pass threshold yet) |

These results are field evidence for SurReal AR on the tested hardware; they do not certify survey-grade accuracy.
