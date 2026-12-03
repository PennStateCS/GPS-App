# Registration save journal

Implementation handoff (validation intentionally delegated).

- Room v16 adds a receipt table. The receipt and coordinate mutation commit in one transaction; old receipts survive later coordinate edits.
- The private per-anchor draft carries a UUID and exact session delta before database mutation. A process-wide claim excludes concurrent writes and reconciliation. Ordinary saves now require an indexed model fingerprint.
- Save completion consults durable receipts; reconciliation only removes or retains recovery data, never automatically applies a delta. Unknown outcomes require reopening AR and explicit recovery. A definitive failure retains the draft. Restore requires matching anchor/model provenance, resolved placement, scale and revision.
- Ordinary placement-only recovery does not construct a survey-control controller. Control-bearing recovery still requires renderer correspondence checks.
- Receipts currently have no eviction policy; retain them until a safe cleanup protocol exists. A later database restore/replacement or external model change can make the draft unusable; fail closed rather than guessing.

Validation handoff: generate and commit the Room v16 exported schema (do not fabricate identity hash), check migration 15→16 and all previous paths, run Android unit tests/lint/assemble and GeoKit checks. Verify actual production save, rollback, interrupted process before/after DB commit, receipt lookup failure, stale base, old journal, concurrent fragments, ordinary placement-only recovery and preservation of controls. Review any lifecycle callbacks after view recreation; device accuracy is not established by CI. No tests or builds were executed for this handoff.
