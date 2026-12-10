"""Public integration fixture for the interval carrier and the existing RustCrypto envelope."""

import argparse
import hashlib
import json
from pathlib import Path
import subprocess

import interval_reference as codec


MAX_ENVELOPE = 162
OPENING = 'public cover'
MESSAGE = b'public integration fixture'
PUBLIC_KEY = bytes(range(32))
SALT = bytes.fromhex('7cbcf18226c0f0f5157d748b81940d28')
PROFILE = hashlib.sha256(b'ZeroInput full public envelope transport fixture v1').digest()


def public_root(salt):
    return hashlib.sha256(b'ZeroInput public interval root fixture\0' + salt).digest()


def public_binding(profile, salt, opening):
    return hashlib.sha256(b'ZeroInput public full envelope binding v1\0' + profile + salt + opening).digest()


def request_envelope(binary, operation, data, salt, profile, opening, key=PUBLIC_KEY):
    request = key + public_binding(profile, salt, opening) + data
    response = subprocess.run([binary, operation], input=request, capture_output=True, timeout=30, check=False)
    if response.returncode != 0:
        if operation == 'open' and not response.stdout:
            return None
        raise RuntimeError(f'Public envelope {operation} failed')
    return response.stdout


def fixture_row(_):
    # An opening edit leaves these rows unchanged, so only the envelope can reject it.
    return [(ord(token), codec.TOTAL // 4) for token in 'abcd']


def fixture_tokenize(text):
    return tuple(map(ord, text))


def fixture_render(tokens):
    return ''.join(map(chr, tokens))


def encode(envelope, *, opening=OPENING, profile=PROFILE):
    return codec.encode_visible_carrier(opening, envelope, SALT, profile, public_root, fixture_row,
                                        fixture_tokenize, fixture_render, max_envelope_bytes=MAX_ENVELOPE)


def check(binary, output):
    envelope = request_envelope(binary, 'seal', MESSAGE, SALT, PROFILE, (OPENING + '\n\n').encode('utf-8'))
    if len(envelope) != MAX_ENVELOPE:
        raise RuntimeError('Unexpected public envelope length')

    def decode(carrier, profile=PROFILE, key=PUBLIC_KEY):
        return codec.decode_visible_carrier(
            carrier, profile, public_root, fixture_row,
            lambda value, salt, selected, opening: request_envelope(binary, 'open', value, salt, selected, opening, key),
            fixture_tokenize, fixture_render, max_envelope_bytes=MAX_ENVELOPE,
        )

    carrier = encode(envelope)
    if decode(carrier) != MESSAGE:
        raise RuntimeError('Recovered public envelope could not be opened')

    altered = envelope[:-1] + bytes([envelope[-1] ^ 1])
    other_profile = hashlib.sha256(PROFILE).digest()
    modified = {
        'edited_opening': ('edited public cover' + carrier[len(OPENING):], PROFILE, PUBLIC_KEY),
        'reencoded_ciphertext': (encode(altered), PROFILE, PUBLIC_KEY),
        'reencoded_for_other_profile': (encode(envelope, profile=other_profile), other_profile, PUBLIC_KEY),
        'wrong_public_key': (carrier, PROFILE, bytes(32)),
    }
    for name, (edited, profile, key) in modified.items():
        try:
            decode(edited, profile, key)
        except ValueError as failure:
            if str(failure) != 'Fixture authentication failed':
                raise RuntimeError(f'{name} failed before the envelope check') from failure
        else:
            raise RuntimeError(f'{name} released fixture plaintext')

    encoded = carrier.encode('utf-8')
    output.write_bytes(encoded)
    return {
        'envelope_bytes': len(envelope), 'encoded_frame_bytes': len(envelope) + len(SALT) + 1,
        'visible_utf8_bytes': len(encoded), 'carrier_sha256': hashlib.sha256(encoded).hexdigest(),
        'opened': True, 'rejected_by_authentication': list(modified),
    }


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('binary', type=Path, help='built verse-envelope public fixture tool')
    parser.add_argument('output', type=Path, help='destination for the synthetic visible carrier')
    arguments = parser.parse_args()
    print(json.dumps(check(arguments.binary.resolve(), arguments.output)))
