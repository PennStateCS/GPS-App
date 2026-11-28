# GeoKit — third-party code and bundled datasets

GeoKit is licensed under GPL-3.0 (repository `LICENSE`, also inside each JAR's `META-INF`). This file records what
else is in or used by the artifacts, so a redistributor can see sources, versions and terms. It is an inventory,
not legal advice; open questions are listed at the end.

## Third-party libraries (runtime dependencies, not bundled)

| Library | Used by | Licence |
|---|---|---|
| GeographicLib (Java) | geokit-core | MIT |
| kotlinx-coroutines-core | geokit-gnss (api) | Apache-2.0 |
| kotlin-stdlib | all | Apache-2.0 |
| socket.io-client (Java) | geokit-receiver-emlid | MIT |
| org.json `json` 20240303 | geokit-receiver-emlid, geokit-models (runtime only) | Public domain |

## Datasets bundled in `geokit-core` (≈ 16.6 MB JAR)

All are used offline from the classpath; the generators and their exact inputs are in `libs/geokit-core/tools/` and
the cited docs. SHA-256 prefixes identify the committed files (2026-11-28).

| Resource | Content | Source | Version / status | Coverage | Bytes | SHA-256 (prefix) | Terms |
|---|---|---|---|---|---|---|---|
| `geoid/geoid18.srgt` | GEOID18 hybrid geoid (NAVD88 / PRVD02 / VIVD09 on NAD83(2011)) | NGS, `geodesy.noaa.gov/PC_PROD/GEOID18/Format_unix/` (g2018u0.bin, g2018p0.bin) | GEOID18 (final) | CONUS, PR/VI | 5 241 561 | 74be9cef3305285c | US-government work (public domain in the US) |
| `geoid/geoid2022_*.srgp` (7 packs incl. `dgeoid`) | GEOID2022 time-dependent geoid (SGEOID2022 + DGEOID2022) | NGS, `beta.ngs.noaa.gov/NAPGD2022/data/geoid2022/` | **beta_v0a — pre-release, not authoritative** | CONUS, AK, HI, PR/VI, Guam/CNMI, American Samoa | 5 782 135 | conus 04604fcd637d6a59 | US-government work; NGS labels it beta |
| `geoid/egm2008_*.srgp` (5 packs) | EGM2008 2.5′ undulations | NGA via PROJ-data `us_nga_egm08_25.tif` (sha256 4191d471…) | EGM2008 | CONUS, AK, HI, PR/VI, Guam/CNMI tiles | 1 725 836 | conus ff0b3bada4988c0b | Public domain (PROJ-data `us_nga_README.txt`) |
| `geoid/egm96_global.srgp` | EGM96 15′ undulations | NGA via PROJ-data `us_nga_egm96_15.tif` (sha256 db493027…) | EGM96 | Global | 1 715 960 | b1d924d9d14bbb5a | Public domain (same) |
| `spcs/spcs2022_zones.bin`, `crs/spcs2022_catalog.csv` | SPCS2022 zone definitions and catalog | NGS NSRS2022 (see `docs/geodesy/nsrs2022-sources-spcs2022.md`) | **beta (NGS pre-release)** | US states/territories | 1 700 944 + 314 528 | 85c0cec1f3502825 / 478ef53fad8be990 | US-government work |
| `spcs/spcs83_zones.bin` | SPCS83 zone suggestion boundaries | derived from US Census `cb_2023_us_county_500k` + NGS zone/county table | 2023 boundaries | US | 356 429 | 8b680c8b5a89e919 | Census cartographic boundaries: public domain |

Attribution GeoKit gives (and asks redistributors to keep): "Geoid and State Plane data: NOAA National Geodetic
Survey; EGM96/EGM2008: National Geospatial-Intelligence Agency (via PROJ-data); county boundaries: US Census Bureau."
Beta products (GEOID2022, NSRS2022 frames, SPCS2022) are opt-in in the API (`allowBeta`) and must not be presented
as authoritative.

## Open questions for institutional / legal review (before any external release)

1. **Licence choice.** GPL-3.0 applies to *distribution*: anyone may use GeoKit privately or inside an organisation
   without obligations; whoever distributes GeoKit, or a program combined with it, must do so under GPL-3.0-compatible
   terms with corresponding source. Whether a library SDK should stay GPL-3.0, or move to LGPL / Apache-2.0, is the
   copyright holders' decision (contributors' consent may be needed). Not changed here.
2. **US-government data abroad.** NGS/NGA/Census works are public domain in the US; confirm the position for
   non-US redistribution and whether attribution is required or only requested.
3. **NGS beta data.** Confirm NGS permits redistributing GEOID2022 beta_v0a and the SPCS2022 beta definitions inside a
   third-party artifact, and how superseded beta versions should be withdrawn.
4. **Derived data.** The packs are re-encoded (mm integer storage, tiling); confirm that derived formats need no
   additional notice beyond the provenance above.
