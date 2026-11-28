# Module geokit-models

Portable glTF / GLB processing: the GLB container reader (`GlbContainer`), model facts (`GltfFactsReader`: bounds,
triangle / vertex / mesh counts, textures, extensions, missing resources), resource URIs and sidecar files, and
embedded-georeference detection and reprojection (`GlbGeoreferenceDetector`, `GlbGeoreferenceReprojector`, axis
convention east → −X, north → +Z).

**Errors:** malformed files give a `parseError` / sealed result, never an exception into the caller's import flow.
Renderer limits and readiness thresholds are the host application's policy.
