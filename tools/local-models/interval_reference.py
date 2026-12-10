"""Host-only reference for mapping public fixture bytes into fixed token intervals."""

from fractions import Fraction
from hashlib import sha256
import hmac


TOTAL = 1 << 16
MAX_CHOICES = 256
MAX_BYTES = 128
MAX_TOKENS = 2048
SALT_BYTES = 16


def interval_key(argon_root, salt, profile):
    if len(argon_root) != 32 or len(salt) != SALT_BYTES or len(profile) != 32:
        raise ValueError('Invalid mapping key inputs')
    # HKDF-SHA-256 extract and one expand block. The Argon2id root is owned by
    # the envelope implementation. Neither root nor key is sent to the predictor.
    prk = hmac.digest(salt, argon_root, sha256)
    return hmac.digest(prk, b'ZeroInput model intervals v1\x00' + profile + b'\x01', sha256)


def choices(predict, prefix, key, layer, index):
    row = sorted(predict(prefix))
    if not 2 <= len(row) <= MAX_CHOICES or sum(weight for _, weight in row) != TOTAL:
        raise ValueError('Invalid probability row')
    previous = -1
    for token, weight in row:
        if type(token) is not int or not previous < token < 2**32 or type(weight) is not int or weight <= 0:
            raise ValueError('Invalid token interval')
        previous = token
    if key is not None:
        domain = b'ZeroInput token interval v1\x00' + bytes([layer]) + index.to_bytes(4, 'big')
        row.sort(key=lambda item: (hmac.digest(key, domain + item[0].to_bytes(4, 'big'), sha256), item[0]))
    return row


def refine(low, high, start, weight):
    width = high - low
    return low + width * Fraction(start, TOTAL), low + width * Fraction(start + weight, TOTAL)


def identified(low, high, scale):
    left = low * scale
    right = high * scale
    lower = left.numerator // left.denominator
    upper = (right.numerator - 1) // right.denominator
    return lower if lower == upper else None


def encode_block(data, predict, prefix=(), key=None, layer=0):
    if not 1 <= len(data) <= MAX_BYTES:
        raise ValueError('Invalid fixture block size')
    scale = 1 << (8 * len(data))
    value = int.from_bytes(data, 'big')
    point = Fraction(2 * value + 1, 2 * scale)
    low, high = Fraction(0), Fraction(1)
    emitted = []
    for index in range(MAX_TOKENS):
        row = choices(predict, prefix + tuple(emitted), key, layer, index)
        slot = int((point - low) * TOTAL / (high - low))
        start = 0
        for token, weight in row:
            if slot < start + weight:
                emitted.append(token)
                low, high = refine(low, high, start, weight)
                break
            start += weight
        if identified(low, high, scale) == value:
            return tuple(emitted)
    raise ValueError('Fixture exceeds token budget')


def decode_block(tokens, length, predict, prefix=(), key=None, layer=0):
    if not 1 <= length <= MAX_BYTES or len(tokens) > MAX_TOKENS:
        raise ValueError('Invalid fixture block size')
    scale = 1 << (8 * length)
    low, high = Fraction(0), Fraction(1)
    for index, observed in enumerate(tokens):
        row = choices(predict, prefix + tokens[:index], key, layer, index)
        start = 0
        for token, weight in row:
            if token == observed:
                low, high = refine(low, high, start, weight)
                break
            start += weight
        else:
            raise ValueError('Token outside the frozen profile')
        value = identified(low, high, scale)
        if value is not None:
            return value.to_bytes(length, 'big'), index + 1
    raise ValueError('Truncated fixture block')


def encode_payload(envelope, predict, prefix, key):
    header = encode_block(bytes([len(envelope)]), predict, prefix, key, layer=1)
    return header + encode_block(envelope, predict, prefix + header, key, layer=2)


def encode_carrier(envelope, salt, profile, root_for_salt, predict, prefix=()):
    if len(salt) != SALT_BYTES or not 1 <= len(envelope) <= MAX_BYTES:
        raise ValueError('Invalid fixture framing')
    bootstrap = encode_block(salt, predict, prefix)
    key = interval_key(root_for_salt(salt), salt, profile)
    return bootstrap + encode_payload(envelope, predict, prefix + bootstrap, key)


def decode_carrier(tokens, profile, root_for_salt, predict, authenticate, prefix=()):
    """Return only the authenticator's complete value after exact regeneration."""
    salt, offset = decode_block(tokens[:MAX_TOKENS], SALT_BYTES, predict, prefix)
    key = interval_key(root_for_salt(salt), salt, profile)
    bootstrap = tokens[:offset]
    size, header_length = decode_block(tokens[offset:offset + MAX_TOKENS], 1, predict, prefix + bootstrap, key, layer=1)
    offset += header_length
    envelope, used = decode_block(tokens[offset:], size[0], predict, prefix + tokens[:offset], key, layer=2)
    canonical = encode_block(salt, predict, prefix) + encode_payload(envelope, predict, prefix + bootstrap, key)
    if offset + used != len(tokens) or canonical != tokens:
        raise ValueError('Noncanonical fixture carrier')
    verified = authenticate(envelope, salt, profile)
    if verified is None:
        raise ValueError('Fixture authentication failed')
    return verified
