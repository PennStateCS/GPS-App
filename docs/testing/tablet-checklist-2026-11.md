# Tablet checklist — lifecycle, rotation and integrity changes (2026-11)

Detailed procedures (equipment, steps, measurements, pass/fail): [field-validation-plan.md](field-validation-plan.md).

Physical-device checks for behaviour that JVM / Robolectric tests cannot exercise. Not yet performed: record the
date, device (e.g. SM-X940), build and result for each line. Use an Emlid Reach RS4 (tilt) and an RS2+ where noted.

## Capture survives activity recreation (merged 9f58d17)
- [ ] Start an external RTK capture; mid-occupation switch system dark mode. The dialog stays open, the elapsed time and
      sample count continue, Save works; the point list shows the saved point.
- [ ] Same with a font-size change and with a locale change.
- [ ] Recreate with no capture running: the dialog reopens empty or closes cleanly, never saves anywhere.
- [ ] Kill the app process mid-capture (Developer options): the dialog closes, nothing is saved.
- [ ] External connection continuity: the receiver stays connected and the toolbar fix does not drop during recreation.

## AR display rotation
- [ ] Open AR in landscape, turn the tablet 180° (reverse landscape): camera image upright, models stay on their points,
      labels / arrows point correctly. Turn back.
- [ ] Repeat after placing anchors and after a camera-recovery cycle (cover the camera until AR recovers).
- [ ] Portrait ⇄ landscape (configuration change path) still correct.

## AR altitude selection (this branch)
- [ ] Auto: an RTK point with vertical accuracy ≤ 0.5 m sits at its stored height; a point without a vertical accuracy
      figure (older capture) and an internal-GPS point go on terrain.
- [ ] Stored mode: points with heights use them; a point without a height goes on terrain and the snackbar says
      "Stored height unavailable for N point(s)".
- [ ] No model ever appears at the user's own height because its point lacks one.

## Occupation reference integrity (RS4, this branch)
- [ ] Compensated output Enabled, firmware ≥ 34.7, tilt active: capture completes as pole tip.
- [ ] During a pole-tip capture, disable ETC output (or block the stream) for > 10 s: the capture stops with
      "tilt data stopped confirming the position reference"; a short drop (< 10 s) only pauses averaging.
- [ ] Shake the pole to trigger a persistent receiver warning: the capture stops with the receiver-warning message.
- [ ] RS4 connected with the RS2+ profile selected: the profile-mismatch warning appears; tilt-on epochs are not averaged.
- [ ] Output Unknown, one Float epoch then Fix epochs with tilt off: the saved point is not "Unconfirmed".

## Elevation details
- [ ] Point Details for NAVD88, EGM2008, ellipsoidal and (preview on) GEOID2022: h, N, H shown, h − N = H to the
      displayed precision; GEOID18 loading state still shows "Loading…".
