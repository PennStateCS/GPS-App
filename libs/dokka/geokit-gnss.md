# Module geokit-gnss

GNSS processing without Android: NMEA 0183 framing (`NmeaFraming`) and parsing (`DefaultNmeaRegistry`, extensible with
vendor `extraParsers`), epoch fusion into `Fix` (`NmeaFuser`), satellite inventory, accuracy estimation
(`AccuracyEstimator`, `VerticalAccuracyValidity`, `CorrectionAgeMonitor`), averaged capture (`ObservationSession`) with
composable admission filters (`HeightAdmission`, `OccupationReferenceGate`), a TCP NMEA source with reconnect
(`TcpNmeaSource`, `ReconnectingNmeaAdapter`), replay, and the receiver-neutral `ReceiverDevice` contract.

**Conventions:** `Fix.hAccM` is a 68 % horizontal radius, vertical values 1σ; RTK Fixed is never treated as verified
accuracy; missing accuracy or correction age is unknown, never a pass (with fresh corrections required, an epoch
without a correction age is rejected).

**Threading and lifecycle:** `NmeaFuser.accept` is called from one reader thread in stream order; stateful mechanisms
(`CorrectionAgeMonitor`, `HeightAdmission`, `OccupationReferenceGate`, `ObservationSession`) are single-threaded and
use a caller-supplied monotonic clock; sources own their coroutine work in the scope you pass and are started/stopped
by you. Logging goes through `GnssLog`, which the host installs.
