# Executive summary

Compared starting head `136794d96536535c3ceb3553fccbf8958fdefc49` with baseline `42883fb4c82468294a2adcde93f2330fb7781388`. The integration contains 27 commits and 81 changed files, including 27 test files. Its three integration parents are AR `c54ecbccca74fe7e66d89eb3a096c4fe95e32530`, Coordinates `2c60807f541b737e3796ad8e49a2398351e2ec8b` and Home `da8f21df684f2b584c4313e8a0d2389d6e3b16f8`.

| Area | Readiness |
| --- | --- |
| AR registration | GeoKit checks passed on the starting combined revision. Saved vertical moves now preserve untouched offsets. Android also passed CI. A tracked-model field check remains. |
| Coordinates | Source paths and fixtures reviewed. Android suite passed. Marker work now cancels when replaced or destroyed. Requires runtime navigation and clipboard checks. |
| Home | Shared attribution, provenance, and published-rate code traced. Corrected GNSS fixtures passed in the full Android suite. Requires runtime receiver, replay and layout checks. |
| Combined branch | Automated checks and debug APK assembly passed on the corrective code revision. Device smoke testing and physical field validation remain. |

The existing heading save policy can move a feature roughly 87 mm at a 100 m horizontal lever arm at the worst rounding angle. The correction preserves existing quantization for axes with an actual session edit.
