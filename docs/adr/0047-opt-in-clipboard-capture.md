# ADR 0047. Automatic clipboard capture — withdrawn

Accepted 2026-12-08 and amended 2026-12-09. Withdrawn 2026-12-10 after review of persistent user-visible failures and the limits of Android and OEM clipboard history APIs.

## Decision

The automatic capture, bait insertion, spaced replacement, closing writes, temporary capture batch, notification, tile and keyboard controls described by this ADR are removed from production. They must not be reintroduced under this decision.

Android's public clipboard API operates on the current clipboard item. It does not provide a general way for an ordinary app to inspect, alter or delete clipboard history maintained by a device manufacturer, keyboard or cloud synchronization service. Replacing the current item therefore cannot guarantee that an original copy disappears from those histories, prevent a reader from seeing the original before replacement, or make bait text useful as protection. The last ownership check and write are separate operations, so a concurrent user copy can also be overwritten.

This limitation defeats the feature's expected protection on affected devices, while the implementation added background observation, shared clipboard writes, focus changes and independent consent paths. The user allowed removal if the OEM history requirement could not be met. We withdrew automatic capture on that basis.

## Retained behavior

The private encrypted vault, explicit foreground import under [ADR 0046](0046-foreground-vault-import.md), direct keyboard selection and share imports, authenticated in-vault assembly, per-item deletion, and the existing authenticated keyboard paste flow remain available. Multi-part text is imported one item at a time and assembled from saved vault entries.

No production feature reads clipboard history. The foreground import page may read one bounded current plain-text item only after its explicit user action, under ADR 0046. Other approved one-time adapters remain governed by their own decisions.

## Migration and verification

Removing the capture path does not delete encrypted vault entries already saved by an earlier build. On first clipboard-guard initialization, its background worker cancels the old capture notification, deletes the retired notification channel and removes the obsolete opt-in preference file. No vault format or key migration is required.

Source, UI, manifest components, strings, tests and privacy-check exceptions belonging only to automatic capture have been removed. Historical test results for earlier capture builds remain records of those builds and do not establish current support or OEM clipboard-history behavior.
