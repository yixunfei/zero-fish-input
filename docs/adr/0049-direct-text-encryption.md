# ADR 0049 - Direct text encryption

Accepted on 2026-12-28.

## Context

The private draft in [ADR 0036](0036-private-temporary-input.md) can save
an encrypted local copy, but its submit commands give the recipient app
the original text. Users also need to send visible ciphertext without a
cover text and exchange it with other tools.

## Decision

Open one protected panel from the toolbar or transfer the current private
draft explicitly. The toolbar works with the private draft and vault disabled.
Enabling private input still requires system authentication and discloses
the associated vault activation in its own guide. The earlier private
save, submit and authenticated read paths retain their existing rules.

Use eligible unlocked ordinary text sessions only. Reject passwords,
unknown editors, identifiers, incognito mode and editor personalization
opt-outs. Limit the plaintext to 2,048 UTF-8 bytes, the credential to 1,024
UTF-8 bytes and the encoded input to 8,192 ASCII characters. Preserve the
plaintext's exact UTF-8 representation, including whitespace and line
endings. Reject invalid text, empty messages, NULs and over-budget inputs.
Use the shared one-slot worker and the lifetime controls from
[ADR 0039](0039-text-steganography.md). Editing expires after 120 seconds
of inactivity, work after 120 seconds and a local result after 30 seconds.
Session, panel, settings and lock changes revoke pending work.

Only an explicit encryption action can commit the self-checked ciphertext
to the current editor, once, without invoking Send. The decrypt action
accepts an entered ciphertext or an explicitly imported selection.
[ADR 0050](0050-cipher-clipboard.md) adds explicit paste into either text
field and a separate authenticated vault save for a decrypted result.
The result is local and masked by default. The panel does not learn from
input or call AI or network services. It adds no permission, exported
component or stored key.

## Formats

- **Enhanced**, the default, uses `ZIE1.` followed by canonical unpadded
  Base64url. The existing message envelope uses binding version 4 and the
  digest of the `ZeroInput/message/v1/direct-text-v1` domain. It requires
  no public cover. The six cipher families from ADR 0039 are available
  individually and in preset combinations. Each layer gets its own
  HKDF-derived key and fresh nonce. A passphrase uses Argon2id with a fresh
  salt. A random master key or a file can be used without a passphrase.
  A file can also supplement either credential. The generator offers 256,
  512, 1,024 and 2,048 bits. The cipher's key size remains fixed by the
  selected algorithm. No device-bound biometric credential is accepted.
- **Basic compatibility** uses [JWE Compact Serialization](https://datatracker.ietf.org/doc/html/rfc7516#section-7.1)
  with [JWA](https://datatracker.ietf.org/doc/html/rfc7518), `enc=A256GCM`,
  a fresh 96-bit IV and a 128-bit tag. For `alg=dir`, supply a 32-byte
  random key as 43 unpadded Base64url characters in the IME. For
  `alg=PBES2-HS512+A256KW`, use the exact UTF-8 passphrase. The sender
  generates a 16-byte salt and sets `p2c=220000`. The receiver accepts
  8 to 64 salt bytes and 1,000 to 300,000 iterations. Only `alg`, `enc` and the
  two required PBES2 fields `p2s` and `p2c` are allowed. For the JavaScript
  `jose` library, explicitly allow the selected key management algorithm and
  set `maxPBES2Count` to 300000 for this password profile. Password complexity
  guidance is advisory. Empty passwords are rejected.
- **Xianyu Lock** uses standard Base64 of the unsigned symmetric `CVTENC01`
  version 1 text envelope. The fixed metadata identifies `text_message.txt`
  and `text/plain;charset=utf-8`. The sender offers 17 presets including
  Serpent combinations and uses HMAC-SHA-256. The receiver also accepts
  supported custom cascades of one to seven distinct algorithms and the
  SM3 and Whirlpool MAC profiles. Only this profile applies NFC normalization
  to the passphrase. It preserves the original message bytes.
  The sender and recipient must agree on password, one file or both.
  Argon2id applies even to file-only operation. Signed, recipient-key and
  arbitrary file envelopes are outside this profile.

The Argon2id profiles use 64 MiB and three iterations, 128 MiB and three
iterations, or 256 MiB and four iterations. Enhanced uses one lane at all
three levels. Xianyu Lock uses one, two and four lanes respectively.
Insufficient memory fails the operation without lowering the profile.

## File handling and alternatives

Choose a key file before entering text. Confirming the switch to the
system picker retires the old draft. The private host reads a single
32-byte to 1-MiB file with temporary access. Enhanced uses the existing
length-bound file factor. Xianyu Lock uses the file's SHA-256 digest.
Both factors are sensitive. The host returns one factor in memory for
the selected purpose and matching editor identity, for at most 30 seconds.
Reopening the panel and starting an operation are separate user actions.

Making vault access mandatory would couple portable encryption to local
storage. Reusing the cover-based format would require a second input and
leave other tools unable to open a message. Separate, bounded codecs let
each recipient use an agreed format without trial decryption or fallback.
The trade-offs are recognizable ciphertext, extra length and a finite
set of compatible profiles. Credentials and key files must be protected
and backed up independently by the user.

## Acceptance checks

Use synthetic text only. Exercise both entries with pending composition,
whitespace, combining characters, emoji and a draft over the byte limit.
Verify that only ciphertext reaches the original editor, that no automatic
vault copy appears and that local decryption preserves the full original text. Exchange
both JWE profiles with a separate JOSE implementation and symmetric text
with Xianyu Lock in both directions. Check altered tags, unsupported costs,
wrong credentials, late file results, duplicate taps, editor replacement,
lock and timeout. Each failure must leave the editor and vault untouched
unless an editor call has already begun, in which case never replay it.
