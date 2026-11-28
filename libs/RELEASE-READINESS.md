# GeoKit release readiness (assessed 2026-11-28)

GeoKit is at `0.1.0-SNAPSHOT`. This is an honest snapshot of where it stands as an SDK, what is verified and what
is not, and what each release milestone still needs. It makes no API-stability promise and no survey-grade claim.

## Summary

| Area | State |
|---|---|
| Architectural separation | Good. Five modules, acyclic graph, enforced by `ArchitectureGuardTest` (imports, directions, no vendor names in geokit-gnss). Mechanisms live in GeoKit; field-tuned values, wording and workflow stay in SurReal AR. |
| Public API cohesion | Fair. Coherent per module, but ~865 public declarations include implementation details (standard NMEA parsers, GLB byte helpers, geoid grid internals, `ModelHeightConverter` / `BetaCoordinateConverter` behind `ConversionPipeline`). Error handling is mixed (exceptions for programming errors and beta opt-in, nulls for some lookups, sealed results elsewhere). |
| Numerical correctness | Good where verified independently (see below); the rest is behaviour-pinned, not independently verified. |
| Measurement integrity | Good. Fail-closed correction age, invalid-height admission, one position reference per occupation, conservative Emlid unknown-output rule, reported vs estimated accuracy carried on capture results. |
| Dependency management | Good. `api`/`implementation` scopes checked by an outside consumer build; org.json runtime-only; Java 17 API enforced. |
| Standalone usability | Good. Builds and tests with no Android SDK; local Maven publishing; `consumer-check` uses only published artifacts. |
| Thread safety / resources | Fair. Contracts documented per class (single-threaded mechanisms; `TcpNmeaSource` lifecycle now synchronised). No systematic concurrency test suite beyond the TCP and switchboard regressions. |
| Documentation | Fair. Module READMEs, architecture, getting started; no generated API site for the libraries yet (Dokka runs for the app only). |
| Automated testing | Good. 1,235 library tests (+ smoke, guards, consumer); line coverage 95.9–99.4 %, branch 79.5–93.1 % per module. |
| Dataset distribution | Open question. ~12 MB of geoid/SPCS data inside the `geokit-core` JAR (16.6 MB); GEOID2022 is an NGS beta product. |
| Licensing | Decision needed. GPL-3.0 makes every consumer GPL; a library SDK usually wants LGPL/Apache — the copyright holders must decide. |
| Versioning | One version for all modules (`GEOKIT_VERSION`); no changelog or API-compatibility check yet. |

## Independently verified vs behaviour-pinned

Independently verified (against external references): State Plane (< 1 µm vs PROJ 9.8.1), UTM (< 1 mm), ITRF2014 ⇄
NAD83(2011) Helmert (~2 × 10⁻⁹ m vs PROJ), GEOID18 (≤ 0.46 mm on the grid; NGS service points), GEOID2022 beta_v0a
(≤ 0.46 mm vs NGS's published test values), EGM96 / EGM2008 (≤ 0.5 mm vs PROJ `vgridshift`) — geokit-core README,
"Verified accuracy".

Behaviour-pinned only (golden / equivalence tests, not external truth): NMEA fusion output, the app coordinate
golden, the AR transform golden (equal to the old `android.opengl.Matrix` sequence), GLB reprojection bytes, and the
new `verticalExtent` ⇄ `compose` parity. These prove "unchanged", not "correct".

Not verified at all: end-to-end field accuracy of captures or AR placement. Nothing here certifies survey-grade
results; RTK Fixed is never treated as verified accuracy by the libraries.

## Milestones

1. **Developer preview (`0.1.x`, local artifacts)** — reached: local publishing, consumer check, guards, docs.
   Remaining: CHANGELOG; Dokka for the libraries; decide the licence.
2. **Pre-release (`0.2.0`, first external artifacts, e.g. a GitHub release or Maven snapshot)** — needs the licence
   decision; a NOTICE with dataset provenance and checksums; optional data packaging (keep `geokit-core` small:
   geoid/SPCS data as a classifier JAR or opt-in pack, without a sixth module); signing; a public-API dump check
   (binary-compatibility-validator) to see every API change in review.
3. **API stabilisation (`0.9`)** — trim the public surface (make parsers, byte helpers and pipeline internals
   `internal`); one error-handling convention per kind (programming error → exception, unavailable data → typed
   result); naming pass (`…M` units: `distanceMeters` / `Accuracy1Sigma` renames with deprecations); Java-friendly
   entry points where worthwhile (`@JvmStatic`, alternatives to value-class parameters); thread-safety notes on every
   public stateful type.
4. **Independent distribution** — Maven Central under `io.github.pennstatecs`; consider a standalone `libs/` checkout
   (own version catalog) only when external consumers need it.
5. **1.0** — after a period of external use with no breaking changes; never before the licence and data questions
   are settled.
