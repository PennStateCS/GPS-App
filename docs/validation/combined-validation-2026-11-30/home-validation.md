# Home validation

- Native fix snapshots preserve East, North and Up deviations. Home and toolbar quality share measurement provenance classification. Existing capture admission remains sourced from GeoKit.
- The switchboard counts normalized publication arrivals under its publication lock and resets the rate on stale fix, failed transform, binding change and changed connection generation. A reference window with four publications after the initial boundary over two seconds yields 2 Hz. This is a post-conflation rate.
- Receiver attribution gates the map fix and replay state. Freshness uses monotonic arrival metadata. The conversion-health card consumes the toolbar's matching conversion frame and reports the actual reference and fallback.
- Source inspection confirmed both layouts removed the legacy Home badge. Reused settings rows and status chips and map teardown guards are present. HomeNativeMeasurementTest and FixPublicationRateTest cover native deviations, attribution, missing satellite counts and publication window behavior.
- Receiver reconnect/replay and layout readability need runtime checks.
