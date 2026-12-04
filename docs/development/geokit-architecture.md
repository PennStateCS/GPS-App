# GeoKit architecture

GeoKit is a set of JVM libraries under `libs/` (core, models, ar, gnss, emlid). They have no Android dependency and no
dependency on the app. The Iteration 2 and Phase 3–6 foundation capabilities are not integrated into the app; this page
describes the library structure they extend. What exists, how it was verified and which phase it serves is listed in
the [capability matrix](geokit-capability-matrix.md).

## Modules and packages

```mermaid
flowchart TB
    subgraph core["geokit-core (pure Kotlin/JVM + GeographicLib)"]
        ell["ellipsoid · datum · convert · crs"]
        proj["projection (SPCS83/2022, UTM, distortion,<br/>extent distortion)"]
        geoid["geoid"]
        geom["geometry (Rotation3, transforms, Affine3, fits,<br/>robust fits, exact predicates, uncertainty)"]
        acc["accuracy (covariance validation, ellipses)"]
        stats["stats (robust statistics, IRLS, RANSAC,<br/>serial correlation, block bootstrap)"]
        survey["survey (traverse, levels, intersections, polygons,<br/>alignments, clothoids, 3D alignments, profiles,<br/>construction checks)"]
        georef["georef (ModelGeoreferencing, IFC mapping,<br/>placement pipeline, validation)"]
        tracking["tracking (drift diagnostics)"]
    end
    subgraph models["geokit-models (core + org.json API)"]
        mesh["mesh · spatial (BVH index, k-nearest,<br/>tiling, partitioning)"]
        analysis["analysis (surface/mesh comparison,<br/>topology, pseudo-normal signed distance,<br/>Hausdorff bounds)"]
        terrain["terrain · lod (TIN queries, earthwork,<br/>corridors, LOD arithmetic)"]
        exchange["exchange (BoundedXml, LandXml incl. TIN,<br/>GeoJson read/write, format detection, mesh I/O)"]
        glb["glb · gltf · georef (bounded JSON, GLB)"]
    end
    app["Android app"] -. "uses released APIs only;<br/>Iteration 2 and Phase 3–6 APIs not integrated" .-> core
    app -.-> models
    models --> core
    georef --> proj
    georef --> geom
    survey --> geom
    tracking --> geom
    analysis --> mesh
    terrain --> mesh
    terrain --> survey
    exchange --> survey
    exchange --> georef
```

## Georeferencing pipeline

```mermaid
flowchart LR
    IFC["IFC IfcMapConversion<br/>+ IfcProjectedCRS"] -- "IfcGeoreferencing" --> PG
    LX["LandXML<br/>CoordinateSystem + geometry"] -- "LandXml (attributes reported,<br/>not interpreted)" --> APP["caller decides CRS"]
    APP --> PG["ModelGeoreferencing.ProjectedGrid"]
    APP --> LTP["ModelGeoreferencing.LocalTangentPlane"]
    APP --> LE["ModelGeoreferencing.LocalEngineering"]
    PG -- "projection inverse" --> GEO["GeodeticResult.Value"]
    LTP --> GEO
    LE -. "always" .-> UN["GeodeticResult.Unavailable(reason)"]
    PG -. "no projection / not ellipsoidal" .-> UN
```

The rule throughout: GeoKit never infers a CRS, datum, epoch or vertical reference. A conversion it cannot justify
returns `Unavailable` with a reason, or an exception at construction.

## Untrusted input boundaries

```mermaid
flowchart LR
    T["untrusted text"] --> L{"size limit"}
    L -- "XML" --> X["BoundedXml<br/>DOCTYPE rejected · no entities<br/>depth / element / attribute limits<br/>iterative"]
    L -- "JSON" --> J["BoundedJson<br/>strict RFC 8259 · depth 128<br/>duplicate names rejected"]
    X --> LXR["LandXml: strict decimals,<br/>geometry consistency checks,<br/>unsupported elements listed"]
    J --> GJ["GeoJson: WGS 84 ranges,<br/>ring closure, legacy crs check"]
    J --> GLB["glTF / GLB readers"]
```

Every rejection is an `IllegalArgumentException`. A reader returns either a complete result or a result that names
what it skipped (`LandXmlAlignment.unsupported`, `GeoJsonDocument.warnings`), never a silently partial one.

## Analysis data flow

```mermaid
flowchart LR
    M["TriangleMesh"] --> TA["MeshTopologyAnalysis<br/>(primitive arrays; optional weld)"]
    M --> IDX["MeshSpatialIndex (BVH)"]
    TA --> PN["PseudoNormalSignedDistance"]
    IDX --> PN
    IDX --> SC["SurfaceComparison<br/>(points → surface)"]
    IDX --> MC["MeshComparison<br/>(area-weighted samples, both directions)"]
    S["MeshSampling<br/>(SplitMix64, systematic)"] --> MC
```

## API discipline

- `explicitApi()` and committed ABI dumps (`libs/*/api/*.api`). After an API change, `updateKotlinAbi` must run in a
  separate Gradle invocation from `checkKotlinAbi`.
- Public result types have internal constructors. Collections are unmodifiable copies.
- Every floating-point tolerance is stated in KDoc, along with what it is relative to.
