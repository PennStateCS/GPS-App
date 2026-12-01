# Cross-workstream regression

| Boundary | Evidence | Outstanding |
| --- | --- | --- |
| Coordinates, Home, map | Shared StoredDatum utility. Detail uses one conversion snapshot for display/copy/elevation. Home consumes a receiver-attributed fix and toolbar conversion state. | Compare the same record/fix across screens while changing datum, units and geoid availability. |
| Receiver, toolbar, capture | Shared switchboard and GeoKit arrival, generation and measurement provenance. | Rapid switching and loss/reconnect with open screens, using device and external receiver. |
| Coordinate, AR placement | Shared GeoKit placement resolution. Room schema and migrations are outside the integration diff. | Reopen preexisting models and coordinates with an isolated migrated installation. |
| Fragment and worker lifecycle | Reviewed map callback guards, view scopes, archive snapshot publication and app-scope draft persistence. Corrected stale detail marker publication. | Repeated recreation with map callbacks and loaded models, observe retained views and active jobs. |
