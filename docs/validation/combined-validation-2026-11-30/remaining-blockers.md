# Remaining blockers

- Android tests, lint, APK assembly and GeoKit checks passed on the corrective code revision. Exact passing-run test counts and lint warning totals are unavailable in the artifacts.
- Device smoke, receiver reconnect, repeated navigation/memory, and field surveying validation require accessible hardware/test data.
- Heading quantization remains an explicit storage policy limitation. Surveying acceptance policy and geometry memory budgets were preserved.

- Heading quantization correction implemented after this report; full CI and actual saved-pose verification pending. The preceding quantization limitation describes the original revision, not the corrected save path. Renderer Float precision and millimetre translation rounding remain.
