# Map GeoKit enhancements

Based on combined validation revision 7a057e23. Separate feature branch; main and integration untouched.

## Work package 1–2
- Shared receiver-core attribution extracted from Home; production Map consumes nullable currentFix + selected source + attribution + staleness. Legacy constructor seam retained for older controller fixtures. Draw throttled to 250 ms, invalidation immediate. Provider/generation changes clear trail and position.
- Live marker color uses shared quality classification for RTK Fixed; circle distinguishes reported and unverified values. Replay marker is explicitly labelled and cannot drive live stakeout. Loss clears dependent readouts, line, arrow, labels, and feedback latch. Selected relationship updates with position. Stakeout uses GeoKit status and accuracy warning, configured units, local offset label. Existing proximity feedback policy retained; uncertainty-aware arrival is not implied.
- No validation executed yet.
