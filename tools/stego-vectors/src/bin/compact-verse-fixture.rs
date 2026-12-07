//! Host fixture for the fixed-suite, original-length-buckets candidate. Public test data only.
use argon2::{Algorithm, Argon2, Params, Version};
use chacha20poly1305::aead::{rand_core::RngCore, Aead, KeyInit, OsRng, Payload};
use chacha20poly1305::{XChaCha20Poly1305, XNonce};
use hkdf::Hkdf;
use sha2::{Digest, Sha256};
use std::io::{self, Read, Write};
use zero_input_message_vectors::fields;

const DOMAIN: &[u8] = b"ZeroInput/host-metrical-compact/v1/xchacha20/original-buckets";
const NONCE: usize = 24;
const TAG: usize = 16;
const MAX_PACKET: usize = 2048;
const RAW_FLAG: u16 = 1 << 15;
const REVIEW_LABEL: &[u8] = b"ZeroInput/compact-seven/review-v2/zwc1-and-gb4";
const SEVEN_V3: &[u8] = b"41c2538dfef35d10b6855c01bbc053458877e5cc43c37d29c7a2767bad362874";
const GB_MAPPING: &[u8] = b"6024035deb18bbc26f7d3a97ccca8a25b6351485e6d50985282a8c7e751828d2";
const GB_DICTIONARY: &[u8] = b"d0b0515c17072c6fd5bd83e8a3c0fd86bc0308867a9d31e00ea38d5ed400ff1f";

#[derive(Clone, Copy)]
enum Suite {
    Shared,
    Passphrase,
}

impl Suite {
    fn header(self) -> [u8; 2] {
        [
            1,
            match self {
                Self::Shared => 1,
                Self::Passphrase => 2,
            },
        ]
    }

    fn salt_len(self) -> usize {
        match self {
            Self::Shared => 0,
            Self::Passphrase => 16,
        }
    }

    fn cipher(self, credential: &[u8], header: &[u8], profile: &[u8]) -> Option<XChaCha20Poly1305> {
        let mut password_key = [0; 32];
        let factor = match self {
            Self::Shared => credential,
            Self::Passphrase => {
                let params = Params::new(65_536, 3, 1, Some(32)).ok()?;
                Argon2::new(Algorithm::Argon2id, Version::V0x13, params)
                    .hash_password_into(credential, &header[2..18], &mut password_key)
                    .ok()?;
                &password_key
            }
        };
        let nonce = &header[header.len() - NONCE..];
        let mut key = [0; 32];
        Hkdf::<Sha256>::new(Some(nonce), factor)
            .expand(
                &fields(&[DOMAIN, b"key", &self.header(), profile]),
                &mut key,
            )
            .ok()?;
        Some(XChaCha20Poly1305::new((&key).into()))
    }
}

fn frame_size(len: usize) -> usize {
    (len + 36).div_ceil(64) * 64 - 36 + 2
}

fn seal(
    suite: Suite,
    credential: &[u8],
    profile: &[u8],
    packet: &[u8],
    raw: bool,
) -> Option<Vec<u8>> {
    if !(1..=MAX_PACKET).contains(&packet.len()) {
        return None;
    }
    let mut header = vec![0; 2 + suite.salt_len() + NONCE];
    header[..2].copy_from_slice(&suite.header());
    OsRng.fill_bytes(&mut header[2..]);
    let mut frame = vec![0; frame_size(packet.len())];
    let length = packet.len() as u16 | if raw { RAW_FLAG } else { 0 };
    frame[..2].copy_from_slice(&length.to_be_bytes());
    frame[2..2 + packet.len()].copy_from_slice(packet);
    OsRng.fill_bytes(&mut frame[2 + packet.len()..]);
    let cipher = suite.cipher(credential, &header, profile)?;
    let nonce = XNonce::from_slice(&header[header.len() - NONCE..]);
    let aad = fields(&[DOMAIN, b"aad", profile, &header]);
    let ciphertext = cipher
        .encrypt(
            nonce,
            Payload {
                msg: &frame,
                aad: &aad,
            },
        )
        .ok()?;
    header.extend_from_slice(&ciphertext);
    Some(header)
}

fn open(
    suite: Suite,
    credential: &[u8],
    profile: &[u8],
    wire: &[u8],
    gated: bool,
) -> Option<Vec<u8>> {
    let prefix = 2 + suite.salt_len() + NONCE;
    let size = wire.len().checked_sub(prefix + TAG)?;
    if !(frame_size(1)..=frame_size(MAX_PACKET)).contains(&size)
        || (size - frame_size(1)) % 64 != 0
        || wire[..2] != suite.header()
    {
        return None;
    }
    let (header, ciphertext) = wire.split_at(prefix);
    let nonce = XNonce::from_slice(&header[prefix - NONCE..]);
    let aad = fields(&[DOMAIN, b"aad", profile, header]);
    let frame = suite
        .cipher(credential, header, profile)?
        .decrypt(
            nonce,
            Payload {
                msg: ciphertext,
                aad: &aad,
            },
        )
        .ok()?;
    let (raw, packet) = read_packet(&frame, gated)?;
    if gated {
        // The test pipe returns the authenticated flag separately from the body.
        Some([&[u8::from(raw)][..], packet].concat())
    } else {
        Some(packet.to_vec())
    }
}

fn read_packet(frame: &[u8], gated: bool) -> Option<(bool, &[u8])> {
    let field = u16::from_be_bytes(frame.get(..2)?.try_into().ok()?);
    let raw = field & RAW_FLAG != 0;
    if raw && !gated {
        return None;
    }
    let len = usize::from(field & !RAW_FLAG);
    if !(1..=MAX_PACKET).contains(&len) || frame_size(len) != frame.len() {
        return None;
    }
    Some((raw, frame.get(2..2 + len)?))
}

// Only the public fixture pipe has a credential-length prefix. No credential bytes
// or lengths are added to the wire. Each implementation builds this binding locally.
fn reviewed(operation: &str, suite: Suite, input: &[u8]) -> Option<Vec<u8>> {
    let len = usize::from(u16::from_be_bytes(input.get(..2)?.try_into().ok()?));
    let credential = input.get(2..2 + len)?;
    let valid = match suite {
        Suite::Shared => (32..=512).contains(&len),
        Suite::Passphrase => {
            (1..=1024).contains(&len)
                && !credential.contains(&0)
                && std::str::from_utf8(credential).is_ok()
        }
    };
    if !valid {
        return None;
    }
    let profile = Sha256::digest(fields(&[REVIEW_LABEL, SEVEN_V3, GB_MAPPING, GB_DICTIONARY]));
    let data = &input[2 + len..];
    match operation {
        "review-seal" => seal(suite, credential, &profile, data, false),
        "review-open" => open(suite, credential, &profile, data, false),
        _ => None,
    }
}

fn main() -> io::Result<()> {
    let invalid = || io::Error::from(io::ErrorKind::InvalidData);
    let mut args = std::env::args().skip(1);
    let operation = args.next().ok_or_else(invalid)?;
    // The caller approves the credential and the fixed KDF cost before parsing the wire.
    let suite = match args.next().as_deref() {
        Some("shared") => Suite::Shared,
        Some("passphrase") => Suite::Passphrase,
        _ => return Err(invalid()),
    };
    if args.next().is_some() {
        return Err(invalid());
    }
    let review = matches!(operation.as_str(), "review-seal" | "review-open");
    let overhead = if review { 2 + 1024 } else { 64 };
    let limit = overhead + 2 + suite.salt_len() + NONCE + frame_size(MAX_PACKET) + TAG;
    let mut input = Vec::new();
    io::stdin()
        .take((limit + 1) as u64)
        .read_to_end(&mut input)?;
    if input.len() > limit {
        return Err(invalid());
    }
    if review {
        let result = reviewed(&operation, suite, &input).ok_or_else(invalid)?;
        return io::stdout().write_all(&result);
    }
    if input.len() < 65 {
        return Err(invalid());
    }
    let (credential, rest) = input.split_at(32);
    let (profile, data) = rest.split_at(32);
    let gated_profile = || Sha256::digest(fields(&[DOMAIN, b"authenticated-raw-bit/v1", profile]));
    let result = match operation.as_str() {
        "seal" => seal(suite, credential, profile, data, false),
        "open" => open(suite, credential, profile, data, false),
        "seal-raw" | "seal-compressed" => seal(
            suite,
            credential,
            &gated_profile(),
            data,
            operation == "seal-raw",
        ),
        "open-gated" => open(suite, credential, &gated_profile(), data, true),
        _ => None,
    }
    .ok_or_else(invalid)?;
    io::stdout().write_all(&result)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_impossible_lengths_even_after_authentication() {
        for (size, length) in [(30, 0u16), (30, 29), (94, 3), (2078, 2049), (31, 28)] {
            let mut frame = vec![0; size];
            frame[..2].copy_from_slice(&length.to_be_bytes());
            assert!(read_packet(&frame, false).is_none());
            assert!(read_packet(&frame, true).is_none());
        }
    }

    #[test]
    fn raw_bit_costs_no_frame_bytes_and_reserved_bits_reject() {
        for size in [1, 28, 29, 92, 93, 2048] {
            let mut frame = vec![0; frame_size(size)];
            frame[..2].copy_from_slice(&(RAW_FLAG | size as u16).to_be_bytes());
            assert_eq!(read_packet(&frame, true), Some((true, &frame[2..2 + size])));
            assert!(read_packet(&frame, false).is_none());
            frame[0] |= 0x40;
            assert!(read_packet(&frame, true).is_none());
        }
    }
}
