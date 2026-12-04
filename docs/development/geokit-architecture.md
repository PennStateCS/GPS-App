# GeoKit architecture

GeoKit is two JVM libraries under `libs/`. They have no Android dependency and no dependency on the app. The Iteration 2
capabilities on `feature/geokit-forward-development` are not integrated into the app; this page describes the library
structure they extend.

## Modules and packages

```mermaid
flowchart TB
    subgraph core["geokit-core (pure Kotlin/JVM + GeographicLib)"]
        ell["ellipsoid · datum · convert · crs"]
        proj["projection (SPCS83/2022, UTM, distortion)"]
        geoid["geoid"]
        geom["geometry (Rotation3, transforms, fits, uncertainty)"]
        acc["accuracy (covariance validation, ellipses)"]
        stats["stats (robust statistics, IRLS)"]
        survey["survey (traverse, levels, intersections, polygons,<br/>alignments, profiles, construction checks)"]
        georef["georef (ModelGeoreferencing, IFC mapping)"]
        tracking["tracking (drift diagnostics)"]
    end
    subgraph models["geokit-models (core + org.json API)"]
        mesh["mesh · spatial (BVH index)"]
        analysis["analysis (surface/mesh comparison,<br/>topology, pseudo-normal signed distance)"]
        exchange["exchange (BoundedXml, LandXml, GeoJson, mesh I/O)"]
        glb["glb · gltf · georef (bounded JSON, GLB)"]
    end
    app["Android app"] -. "uses released APIs only;<br/>Iteration 2 APIs not integrated" .-> core
    app -.-> models
    models --> core
    georef --> proj
    georef --> geom
    survey --> geom
    tracking --> geom
    analysis --> mesh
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
