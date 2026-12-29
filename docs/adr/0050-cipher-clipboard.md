# ADR 0050 - Clipboard access in direct text encryption

Accepted on 2026-12-28 with explicit user approval.

## Context

A message received in another application may have a Copy action but no
selection an IME can read. Retyping an entire ciphertext is error prone.
Users also need to keep a decrypted result inside the authenticated local
vault. This amends the input and result actions of
[ADR 0049](0049-direct-text-encryption.md). Its cryptographic formats,
editor restrictions and single ciphertext commit remain unchanged.

## Decision

Offer Paste beside the plaintext or ciphertext field. A successful paste
replaces the complete field. Importing a ciphertext clears the previous
credential. Credentials and key length have no paste action.
Use the two existing switches from [ADR 0039](0039-text-steganography.md)
for both workspaces. Each source is independently enabled by default.
The vault itself remains off by default and must be enabled for reads.
Settings changes revoke outstanding actions. Neither choice subscribes to
changes, reads editor surroundings, sends data to AI or writes the editor.

### System paste

Use `app/textstego/StegoSystemPaste` on the bounded source worker after
the user selects the system source. Read at most one current plain-text
item. Reject URI or Intent data, multiple items, malformed text, NULs and
overflow. Retain the 2,048 UTF-8 byte limit on plaintext and the selected
codec's 8,192 character ceiling on ciphertext. Do not truncate or attempt
another format. Check the active workspace, source setting, unlocked device
and outstanding operation before using the result. The source application,
system history or a sync service may retain a copy. This action cannot
identify the original sender or undo the user's copy.

### Authenticated vault paste

Opening the private source host retires the current draft and credentials.
Only an opaque one-use token crosses the internal launch Intent. The request
identifies the editor, format, direction, credential mode and target field.
Authenticate the selected entry and require a separate foreground read
confirmation. The authentication callback cannot read the entry.

For a key file plus a vault entry, select the file first and choose the
combined action at its confirmation page. Keep only temporary URI access
through authentication. Read both sources after confirmation and return
them together or discard both. Never save the URI or retain the original
draft, passphrase or a file factor across the authentication detour.

Only the matching editor can claim a successful return, once within
30 seconds, by explicitly reopening direct encryption. The isolated field
remains subject to the same length, format and masking checks as manual
input. A steganography workspace cannot consume a direct return. A different
editor, expiry, lock, changed settings or vault deletion invalidates it.
Returning does not start encryption or decryption.

### Explicit result save

Only an authenticated decryption result with non-whitespace content can
start a save. Explain any vault activation before authentication.
Request fresh system authentication and
a separate foreground confirmation for one ordinary encrypted addition
under [ADR 0002](0002-private-clipboard.md). The original result deadline
still applies throughout the handoff, authentication and confirmation.
Do not extend the 30 seconds by navigating, revealing or retrying. Discard
cancelled or expired buffers. Never replay an uncertain write.

The vault retains a successfully saved entry until deletion. Reading that
entry requires its own authorization. The result has no command to write
the system clipboard or insert plaintext into the external editor.

## Alternatives and consequences

Automatic clipboard inspection on panel entry could read unrelated content.
A separate pair of switches would leave users with two places to disable
the same sources. Reusing the existing switches preserves prior opt-outs.
The separate [foreground import flow](0046-foreground-vault-import.md)
continues to control direct system-to-vault import. Paste grants no
authority to clear the system clipboard or save its contents automatically.
No new permission, export or storage format is needed.

## Verification

Use public fixtures. Exercise both directions and both sources, disabled
sources, credential exclusion, malformed and over-budget input, late source
results, wrong workspace or editor, lock, settings revocation and deletion.
Verify that file and vault reads succeed or fail together. Cancel and expire
a save, then verify a fresh confirmed save produces one private entry.
Neither a paste nor a save should edit the host field.
