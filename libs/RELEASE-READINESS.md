# GeoKit release readiness (assessed 2026-11-28, updated after the integrity / API pass)

GeoKit is at `0.1.0-SNAPSHOT`. This is an honest snapshot of where it stands as an SDK, what is verified and what
is not, and what each release milestone still needs. It makes no API-stability promise and no survey-grade claim.

## Summary

| Area | State |
|---|---|
| Architectural separation | Good. Five modules, acyclic graph, enforced by `ArchitectureGuardTest` (imports, directions, no vendor names in geokit-gnss). Mechanisms live in GeoKit; field-tuned values, wording and workflow stay in SurReal AR. |
| Public API cohesion | Fair → good. Engine intermediates (`PipelineCoordinate.legacy`, `ModelHeightConverter`, `BetaCoordinateConverter`), the standard NMEA parsers, SPCS internals and GLB byte helpers are no longer public; final results (`heightDetail`) are authoritative; naming follows units-in-names. A committed ABI baseline (`checkKotlinAbi`) makes every change visible. Error handling follows documented conventions (ARCHITECTURE.md). Remaining: some lookups still return `null` where a typed reason would help. |
| Numerical correctness | Good where verified independently (see below); the rest is behaviour-pinned, not independently verified. Independent NumPy / SciPy / PROJ fixtures now cover statistics and uncertainty propagation (geokit-core) and control-point calibration (geokit-ar); synthetic agreement, not field accuracy. Full 3-D rigid calibration covariance is implemented and validated (library only). |
| Measurement integrity | Good. Fail-closed correction age, invalid-height admission, one position reference per occupation, conservative Emlid unknown-output rule, reported vs estimated accuracy carried on capture results. |
| Dependency management | Good. `api`/`implementation` scopes checked by an outside consumer build; org.json runtime-only; Java 17 API enforced. |
| Standalone usability | Good. Builds and tests with no Android SDK; local Maven publishing; `consumer-check` uses only published artifacts. |
| GNSS simulation / receiver lifecycle | Good for testing: simulation numerically verified (NumPy / SciPy), 35 end-to-end virtual receiver scenarios through the real chain, TCP socket ownership tested with loopback sockets, generation-bound capture admission. Physical receiver validation outstanding. |
| Thread safety / resources | Good. A per-class contract table (ARCHITECTURE.md) covers threading, scope and resource ownership; deterministic lifecycle tests for the TCP source, switchboard, receiver probe (cancellation, socket closure, bounded reads) and tilt association (reset generations). |
| Documentation | Good. Module READMEs, architecture and conventions, getting started, CHANGELOG, NOTICE, and a generated Dokka reference for the five libraries published under `/geokit/` on the developer site. |
| Automated testing | Good. 1,648 library tests (2026-11-29: core 547, gnss 552, receiver-emlid 268, ar 152, models 127, smoke 2; 29 consumer-check) (+ smoke, guards, consumer); line coverage 95.9–99.4 %, branch 79.5–93.1 % per module. |
| Dataset distribution | Documented (NOTICE.md: source, version, coverage, size, checksum, terms per dataset); ~12 MB of data in the 16.6 MB `geokit-core` JAR, kept for offline use. GEOID2022 / SPCS2022 are NGS beta products; redistribution of beta data is an open question. |
| Licensing | Decision needed before an external release. GPL-3.0 obligations attach to *distribution*: private or in-house use carries none, but distributing GeoKit, or a program combined with it, requires GPL-3.0-compatible terms and corresponding source. Whether an SDK should stay GPL-3.0 (or move to LGPL / Apache-2.0) is the copyright holders' decision — see the open questions in NOTICE.md. |
| Versioning | One version for all modules (`GEOKIT_VERSION`); CHANGELOG.md with a lightweight release process; ABI baseline check. |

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

## External-release blockers (unchanged, not engineering work)

1. Final library licence decision (GPL-3.0 kept until then).
2. Copyright ownership and contributor permissions for any licence change.
3. GEOID2022 (beta_v0a) redistribution terms from NGS.
4. SPCS2022 beta definitions redistribution terms from NGS.
5. Any further institutional / legal requirements. Public availability of a dataset is not assumed to grant
   unrestricted redistribution.

## Milestones

1. **Developer preview (`0.1.x`, local artifacts)** — reached: local publishing, consumer check, guards, docs.
   Done since: CHANGELOG, NOTICE, Dokka for the libraries, ABI baseline. Remaining: decide the licence.
2. **Pre-release (`0.2.0`, first external artifacts, e.g. a GitHub release or Maven snapshot)** — needs the licence
   decision; a NOTICE with dataset provenance and checksums; optional data packaging (keep `geokit-core` small:
   geoid/SPCS data as a classifier JAR or opt-in pack, without a sixth module); signing; a public-API dump check
   — in place (KGP built-in ABI validation).
3. **API stabilisation (`0.9`)** — trim the public surface (make parsers, byte helpers and pipeline internals
   `internal`); one error-handling convention per kind (programming error → exception, unavailable data → typed
   result); naming pass (done for `AccuracyEstimate` and stakeout `…M`; continue module by module); Java-friendly
   entry points where worthwhile (`@JvmStatic`, alternatives to value-class parameters); thread-safety notes on every
   public stateful type.
4. **Independent distribution** — Maven Central under `io.github.pennstatecs`; consider a standalone `libs/` checkout
   (own version catalog) only when external consumers need it.
5. **1.0** — after a period of external use with no breaking changes; never before the licence and data questions
   are settled.
