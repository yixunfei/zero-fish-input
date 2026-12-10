# ADR 0046. Foreground clipboard import and fragment assembly

Accepted 2026-12-07 on explicit user approval.

Automatic clipboard capture and replacement were withdrawn on 2026-12-10. Multi-part imports use this ADR's explicit per-item foreground flow, followed by authenticated in-vault assembly.

A copy-only source cannot invoke Android text sharing. A private, focused and unlocked page may acquire one current direct plain-text item on each explicit read click, subject to independent opt-in and an enabled vault. A five-second single-use permit binds the worker to that page and vault generation. A frozen snapshot has at most 8,192 UTF-16 units. The page shows its length, requests system authentication, previews the authenticated selection and requires a separate save click. Vault-only snapshots have no external handoff. Source applications and Android may already hold copies.

On API 26–29 devices with a secure credential the private page uses the system Keyguard confirmation result bound to its own Activity. Other supported configurations use the existing authentication broker. Both paths enforce a 30-second request lifetime and issue a separate one-use grant. A restored Activity discards the session.

The guard worker serializes optional post-save cleanup with its existing actions. Automatic clearing and import are mutually exclusive through a confirmed settings change. A successful ordinary add, a live foreground lease and matching observed metadata are required for one cleanup attempt. When cleanup authentication is configured the user uses the existing separate cleanup flow. Replacement after the final check, including a timestamp collision, can cause a newer item to be cleared.

Fragments are individually saved first. The private assembly page uses opaque IDs, individual read grants and explicit read confirmations, followed by a separate final grant and confirmation for one ordinary addition. The page owns wipeable buffers for at most eight entries and 8,192 units for an absolute 120 seconds. Only its own pending system authentication may temporarily cover and hide those buffers. Generation checks inside the vault lock coordinate removals. Rotation, departure, lock and expiry discard the session. Archive formats and keys remain those of ADR 0002.

Background collection, notification-triggered reads, clipboard history reconstruction, decoy writes and extended authentication sessions were rejected. Platform text objects cannot be reliably erased. See the [user guide and security boundaries](../clipboard-security-boundaries.md).
