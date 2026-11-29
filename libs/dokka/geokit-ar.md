# Module geokit-ar

AR placement mathematics without ARCore, Filament or Android: frame conventions (`ArFrames`: anchor East-Up-South ⇄
ENU), model bounds and placement (`ModelBounds`, `ModelPlacement`), the model transform shared by renderer and analysis
(`ModelTransform.compose`, `toLocal`, `verticalExtent`), gesture maths, screen projection, AR-vs-GNSS offsets, a rough
placement error estimate (`ArPlacementError`, an estimate — not a measurement), floor selection and ground-height
stabilisation (`GroundHeightHysteresis`, counting updates, not time).

**Types:** render-side values are `Float` (`float[16]` matrices as ARCore / Filament use them); geodetic and accuracy
values are `Double`.
