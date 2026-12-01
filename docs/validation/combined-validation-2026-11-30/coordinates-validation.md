# Coordinates validation

- Map and Home call the shared StoredDatum plotting adapter. Check known datum markers against an independent reference and review the legacy unknown-CRS fallback disclosure in the detail UI.
- Detail position and elevation share a single conversion result. The grid clipboard path requires easting and northing. Geographic fallback carries its system note, and complete copy includes height availability and reference context.
- Reactive selection clears displayed conversion and switches the observed record by ID. Same-ID edits and deletion feed back from the repository; async model results are fenced by binding generation. Marker thumbnails now also cancel on selection or view changes.
- Preview decodes subsample to a 512 px target. Placement details use GeoKit's placement resolver. Historical quality distinguishes receiver-reported measurements, derived values and unknown origin, and applies vertical accuracy validity.
- Relevant fixtures cover clipboard, reference policy, model placement and stored measurement details. Runtime marker, deletion, rapid navigation, height model loading and configured-unit checks remain in the device checklist.
