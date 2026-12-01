# Defect register

| ID | Severity and scope | Cause and correction | Verification |
| --- | --- | --- | --- |
| CV-01 | Medium, AR saved placement | The shared save helper rounded every offset even for a zero delta. Preserve the stored offset when its session delta is zero. Changed offsets still round to the millimetre. Baseline code shared the issue and the vertical-only path exposes it directly. | Added repository-level save regression with submillimetre East/North offsets and nonzero yaw, pitch, roll and scale. |
| CV-02 | Medium, Coordinates view lifecycle | Combined reactive detail rebinding could leave prior marker thumbnail jobs in flight, with completion still attempting to update a removed marker. Cancel previous work before rebind, clear or destruction, and fence completion on map and record identity. Baseline also lacked the completion fence. | Source review and diff check. Device stress test outstanding. |
| OBS-01 | Field precision limitation, AR | A real yaw edit saves to a 0.1° step. The worst half-step displacement scales with horizontal radius. | Independent chord calculation in the AR report. Save policy retained. |

| CV-03 | Medium, shared GNSS regression fixtures | One toolbar test used explicit zero to mean missing counts. Two accessibility assertions expected reported accuracy without provenance. The report sheet test provided two different Fix objects and so triggered the live attribution guard. Fixtures now represent missing counts, reported accuracy and matching live observations respectively. Existing assertions and production thresholds are preserved. | Four failures reproduced in CI XML. Corrected fixtures passed in CI run 46558204806. |

| CV-04 | AR heading storage precision | Remove 0.1° decimal rounding from changed yaw, keep stored Double and canonical wrapping, preserve untouched fields and manual step policy. | Added unit and Room regression source; CI and device verification pending. |
