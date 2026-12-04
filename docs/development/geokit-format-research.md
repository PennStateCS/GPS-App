# Format research for georeferenced models and survey data (Workstream L)

Status: research notes to guide future phases. Nothing here has been implemented on this branch. The summaries are
from the published specifications as generally documented; they were **not** re-checked against the specification
texts in this session. Confirm details (version numbers, entity names, extension status) against the official
specification before implementing.

## What GeoKit supports today

| Format | Support on `main` | Limits stated in code |
|---|---|---|
| glTF 2.0 / GLB | Read container, facts, meshes; write meshes; detect and reproject embedded georeference | No Draco or meshopt decoding in GeoKit |
| OBJ | Geometry-only triangle subset (read and write) | No units, axes, materials, normals or polygon triangulation |
| STL (binary) | Read and write | No units; no ASCII STL |
| WKT | `POINT` and `POINT Z` only | No CRS or other geometry types |
| GeoJSON | Point FeatureCollection writer (RFC 7946: WGS84 longitude, latitude) | Writer only |
| CSV survey points | `SurveyPointCsv` | — |

## Assessment

| Format | What it is | Georeferencing | Relevance | Suggested phase | Main risks |
|---|---|---|---|---|---|
| **IFC** (ISO 16739) | BIM exchange schema (STEP text or XML) | `IfcSite` lat/lon/elevation (often imprecise); IFC4 adds `IfcMapConversion` (eastings, northings, orthogonal height, x-axis abscissa/ordinate for grid rotation, scale) and `IfcProjectedCRS` (EPSG name, units) | High: most building models originate here | Phase 4 import, via an external converter to glTF first | Very large schema; geometry needs a geometry kernel (B-rep, extrusions, booleans). Map conversion often missing or wrong; scale is frequently 1.0 even when grid ≠ ground. Do not parse IFC geometry in GeoKit; read only the georeference entities. |
| **LandXML** 1.2 | Civil and survey XML: points, surfaces (TIN), alignments (lines, arcs, spirals), profiles, parcels | `CoordinateSystem` element (EPSG code or name, units); horizontal and vertical datum names | High for alignments and surfaces; complements `PolylineAlignment` and `TerrainSurface` | Phase 3/4 import of `CgPoints`, `Surface` (TIN) and `Alignment` | Vendor variation in curve definitions (spiral types), mixed units, missing CRS. Arc and spiral support is needed before alignments can be imported faithfully. |
| **LAS / LAZ** (ASPRS) | Point clouds (binary); LAZ is lossless compressed LAS | CRS in VLRs (GeoTIFF keys or OGC WKT, newer versions favour WKT); scale and offset per axis | Medium: as-built comparison against `SurfaceComparison` | Phase 4 | Size (10⁷–10⁹ points) needs streaming and spatial subsampling; LAZ needs a decompressor (licence check). Scale and offset must be applied in double precision. |
| **E57** (ASTM E2807) | Terrestrial scanner data: point clouds, images, poses | Per-scan poses in a local frame; optional geodetic reference | Low to medium | Later | Complex container; heavy libraries. Usually converted to LAS first. |
| **OBJ** | Simple mesh text format | None (no units, no CRS); sometimes an offset in comments or a sidecar | Already supported as geometry | — | Users assume units; require explicit units and origin from the operator. |
| **glTF 2.0** | Runtime 3D transmission format | None in core (metres, +Y up); georeference via extensions or sidecars; the app's existing detection covers embedded conventions | Primary model format | Current | Extensions vary; validate before trusting any embedded georeference. |
| **3D Tiles** (OGC Community Standard) | Hierarchical tiled glTF content for large datasets | Tile transforms to ECEF (WGS84); bounding volumes in ECEF or regions | Medium for city-scale context models | Later | Streaming and level-of-detail selection are out of scope for GeoKit; would sit in the app or a renderer. |
| **GeoJSON** (RFC 7946) | Vector features in JSON | WGS84 longitude, latitude only (no CRS member in RFC 7946) | Medium: point and line exchange | Reader for points and line strings, Phase 3 | Users put projected coordinates in GeoJSON; reject coordinates outside ±180/±90. |
| **GeoPackage** (OGC) | SQLite container for vector features, tiles and attributes | Full CRS table (`gpkg_spatial_ref_sys`) | Medium: survey project exchange with GIS | Later | Needs SQLite on JVM and Android; the app already has Room, but GeoKit should stay database-free. |

## Recommendations

1. **Import order:** LandXML points, TIN and alignments first (fits existing survey and terrain code), then a GeoJSON
   point and line reader, then IFC georeference entities only (paired with an external IFC-to-glTF conversion).
2. **Georeference descriptor:** before any importer, define one descriptor type (backlog item E): CRS identifier,
   units, origin, grid rotation, scale and whether coordinates are grid or ground. Each importer should fill that
   descriptor, and show the operator any missing fields, rather than guess them.
3. **Never infer units or datums.** Every importer should require explicit units and CRS, or ask the operator. This
   matches the existing OBJ and STL readers.
4. **Point clouds** belong in a separate module if added. They should stream and subsample, and should not be loaded
   into `TriangleMesh`.

## Iteration 2 status (2026-12-04)

Recommendation 2 is now implemented as `ModelGeoreferencing`. Foundations for three formats were added on this branch.
None of them are integrated into the app. The specification texts were still not consulted: no network access to the
publishers was available in this session.

| Format | Implemented | Not implemented | Assumptions to confirm against the specification |
|---|---|---|---|
| LandXML 1.x | `LandXml`: units (meter, millimeter, centimeter, foot, USSurveyFoot), `CoordinateSystem` attributes (reported, not interpreted), `CgPoints`, `Alignment` with `Line` and `Curve` (Start/Center/End, `rot`), `ProfAlign` with `PVI` and symmetric `ParaCurve`. Stated radius and length are checked against the geometry | Spirals, `CircCurve`, unsymmetric parabolas, `Surface` (TIN), parcels, `Station` equations | "N E Z" coordinate order; `ParaCurve` text is the PVI and `length` the curve length; unit names as listed |
| GeoJSON (RFC 7946) | `GeoJson` reader: all geometry types, Feature, FeatureCollection, range and ring checks, right-hand-rule and antimeridian warnings, legacy `crs` rejection unless CRS84 | Writing anything other than points (`GeoJsonPoints`); `bbox` validation; foreign members other than `crs` are ignored | Legacy CRS84 URN spellings accepted |
| IFC4 georeference entities | `IfcGeoreferencing`: `IfcMapConversion` + `IfcProjectedCRS` values to `ProjectedGrid`, separating unit ratio from grid factor | Reading IFC files (STEP or XML); `IfcMapConversionScaled` (IFC4.3); `IfcSite` lat/lon | Omitted `MapUnit` = project unit; Eastings/Northings/OrthogonalHeight in map units; Scale defined for units only in IFC4 |

Both XML and JSON input pass through bounded parsers: `BoundedXml` rejects any DOCTYPE, and `BoundedJson` is strict
RFC 8259. See [geokit-architecture.md](geokit-architecture.md).
