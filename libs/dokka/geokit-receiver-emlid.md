# Module geokit-receiver-emlid

Emlid Reach RS2+ / RS4 / RS4 Pro support: device status over the receiver's HTTP / socket.io API as a `ReceiverDevice`
(`EmlidReachDevice`), network discovery, antenna phase-centre offsets and IMU capability per model (`EmlidReachModel`),
the Emlid NMEA sentences EBP / ETC (`EmlidNmea.parsers`), tilt-state association (`EmlidTiltTracker`) and position-reference
rules (`EmlidPositionReference`, `EmlidEpochReference`) that feed geokit-gnss's `OccupationReferenceGate`.

**Safety:** an ETC sentence alone never makes a position a pole tip; with the compensated-output setting unknown, an
epoch is flagged `mayBeCompensated` whenever the tilt engine may be on. The position itself always comes from the
standard NMEA stream.
