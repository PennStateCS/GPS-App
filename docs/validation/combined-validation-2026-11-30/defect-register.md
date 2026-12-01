# Defect register

| ID | Severity and scope | Cause and correction | Verification |
| --- | --- | --- | --- |
| CV-01 | Medium, AR saved placement | The shared save helper rounded every offset even for a zero delta. Preserve the stored offset when its session delta is zero. Changed offsets still round to the millimetre. Baseline code shared the issue and the vertical-only path exposes it directly. | Added repository-level save regression with submillimetre East/North offsets and nonzero yaw, pitch, roll and scale. |
| CV-02 | Medium, Coordinates view lifecycle | Combined reactive detail rebinding could leave prior marker thumbnail jobs in flight, with completion still attempting to update a removed marker. Cancel previous work before rebind, clear or destruction, and fence completion on map and record identity. Baseline also lacked the completion fence. | Source review and diff check. Device stress test outstanding. |
| OBS-01 | Field precision limitation, AR | A real yaw edit saves to a 0.1° step. The worst half-step displacement scales with horizontal radius. | Independent chord calculation in the AR report. Save policy retained. |
