# GeoKit consumer check

A small standalone JVM project that uses GeoKit the way an outside project would: it depends on the
**published** `io.github.pennstatecs.geokit:*` artifacts only (no `project(...)`, no `includeBuild`, no Android
SDK, no SurReal AR code). It is not part of the `libs/` build.

```
./gradlew -p libs publishAllPublicationsToLocalTestRepository   # → libs/build/local-repo
./gradlew -p libs/consumer-check test
```

(On Windows use `.\gradlew.bat`.) CI runs both steps in the `libraries` job.

What it shows, one test each (`src/test/kotlin/consumer/GeoKitConsumerTest.kt`):

1. Geographic, UTM and State Plane conversions
2. Datum transformation at a coordinate epoch
3. Geoid-based elevations (GEOID18, EGM2008)
4. NMEA framing, parsing and recorded-stream replay
5. GNSS observation averaging
6. Receiver-independent quality assessment (reported vs estimated accuracy, invalid heights, correction age)
7. Emlid position reference and occupation integrity
8. Model file inspection and georeferencing
9. AR placement (forward) and 10. its inverse

`src/test/java/consumer/JavaInteropTest.java` calls representative APIs from Java. Limitations: Kotlin `object`s
are reached through `INSTANCE` and companion members through `Companion` (no `@JvmStatic`); functions that take
the `CoordinateEpoch` value class (e.g. `GeodeticDatum.transformTo`) have mangled JVM names and cannot be called
from Java — use `CoordinateConverter` / `ConversionPipeline`, which take the epoch as a plain decimal year.

The recorded NMEA captures come from `libs/geokit-gnss/src/test/resources/nmea/` (test data only).
