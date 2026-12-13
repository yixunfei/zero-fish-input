"""Host-only reference for mapping public fixture bytes into fixed token intervals."""

from fractions import Fraction
from hashlib import sha256
import hmac


TOTAL = 1 << 16
MAX_CHOICES = 256
MAX_BYTES = 128
MAX_WIRE_BYTES = 255
MAX_TOKENS = 2048
SALT_BYTES = 16
PARAGRAPH_BREAK = '\n\n'
MAX_CARRIER_UTF8 = 16_384
MAX_CARRIER_UTF16 = 8_192


class CarrierCapacityError(ValueError):
    """The public predictor cannot continue an incomplete carrier frame."""


def interval_key(argon_root, salt, profile):
    if len(argon_root) != 32 or len(salt) != SALT_BYTES or len(profile) != 32:
        raise ValueError('Invalid mapping key inputs')
    # HKDF-SHA-256 extract and one expand block. The Argon2id root is owned by
    # the envelope implementation. Neither root nor key is sent to the predictor.
    prk = hmac.digest(salt, argon_root, sha256)
    return hmac.digest(prk, b'ZeroInput model intervals v1\x00' + profile + b'\x01', sha256)


def choices(predict, prefix, key, layer, index):
    predicted = predict(prefix)
    if predicted is None:
        raise CarrierCapacityError('The carrier reached its natural end before the frame was complete')
    row = sorted(predicted)
    if not 1 <= len(row) <= MAX_CHOICES or sum(weight for _, weight in row) != TOTAL:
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


def encode_block(data, predict, prefix=(), key=None, layer=0, *, observe=None):
    if not 1 <= len(data) <= MAX_WIRE_BYTES:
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
        complete = identified(low, high, scale) == value
        if observe is not None:
            observe(layer, len(row), weight, complete)
        if complete:
            return tuple(emitted)
    raise CarrierCapacityError('Fixture exceeds token budget')


def decode_block(tokens, length, predict, prefix=(), key=None, layer=0):
    if not 1 <= length <= MAX_WIRE_BYTES or len(tokens) > MAX_TOKENS:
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


def validate_envelope_limit(max_envelope_bytes):
    if type(max_envelope_bytes) is not int or not 1 <= max_envelope_bytes <= MAX_WIRE_BYTES:
        raise ValueError('Invalid fixture envelope bound')


def encode_carrier(envelope, salt, profile, root_for_salt, predict, prefix=(), *, max_envelope_bytes=MAX_BYTES):
    validate_envelope_limit(max_envelope_bytes)
    if len(salt) != SALT_BYTES or not 1 <= len(envelope) <= max_envelope_bytes:
        raise ValueError('Invalid fixture framing')
    bootstrap = encode_block(salt, predict, prefix)
    key = interval_key(root_for_salt(salt), salt, profile)
    return bootstrap + encode_payload(envelope, predict, prefix + bootstrap, key)


def decode_carrier(tokens, profile, root_for_salt, predict, authenticate, prefix=(), *, max_envelope_bytes=MAX_BYTES):
    """Return only the authenticator's complete value after exact regeneration."""
    validate_envelope_limit(max_envelope_bytes)
    salt, offset = decode_block(tokens[:MAX_TOKENS], SALT_BYTES, predict, prefix)
    key = interval_key(root_for_salt(salt), salt, profile)
    bootstrap = tokens[:offset]
    size, header_length = decode_block(tokens[offset:offset + MAX_TOKENS], 1, predict, prefix + bootstrap, key, layer=1)
    if not 1 <= size[0] <= max_envelope_bytes:
        raise ValueError('Envelope length exceeds the selected fixture bound')
    offset += header_length
    envelope, used = decode_block(tokens[offset:], size[0], predict, prefix + tokens[:offset], key, layer=2)
    canonical = encode_block(salt, predict, prefix) + encode_payload(envelope, predict, prefix + bootstrap, key)
    if offset + used != len(tokens) or canonical != tokens:
        raise ValueError('Noncanonical fixture carrier')
    verified = authenticate(envelope, salt, profile)
    if verified is None:
        raise ValueError('Fixture authentication failed')
    return verified


def visible_bytes(text):
    if not isinstance(text, str) or not text or len(text) > MAX_CARRIER_UTF16 or '\x00' in text or '\r' in text:
        raise ValueError('Invalid visible fixture text')
    encoded = text.encode('utf-8', errors='strict')
    if len(encoded) > MAX_CARRIER_UTF8 or len(text.encode('utf-16-le', errors='strict')) // 2 > MAX_CARRIER_UTF16:
        raise ValueError('Visible fixture exceeds text budget')
    return encoded


def visible_inputs(carrier, tokenize, render):
    visible_bytes(carrier)
    opening, separator, continuation = carrier.partition(PARAGRAPH_BREAK)
    if not separator or not opening.strip() or not continuation.strip():
        raise ValueError('Visible fixture must have an opening paragraph and continuation')
    context = opening + separator
    prefix = tuple(tokenize(context))
    tokens = tuple(tokenize(carrier))
    if (not 1 <= len(prefix) <= MAX_TOKENS or not len(prefix) < len(tokens) <= len(prefix) + 3 * MAX_TOKENS
            or tokens[:len(prefix)] != prefix or render(prefix) != context or render(tokens) != carrier):
        raise ValueError('Noncanonical visible fixture tokenization')
    return visible_bytes(context), prefix, tokens[len(prefix):]


def encode_visible_carrier(opening, envelope, salt, profile, root_for_salt, predict, tokenize, render, *,
                           max_envelope_bytes=MAX_BYTES):
    """Use a public opening paragraph and an envelope already authenticated with that opening."""
    visible_bytes(opening)
    if not opening.strip() or PARAGRAPH_BREAK in opening:
        raise ValueError('Provide one public opening paragraph')
    context = opening + PARAGRAPH_BREAK
    opening_bytes = visible_bytes(context)
    prefix = tuple(tokenize(context))
    if not 1 <= len(prefix) <= MAX_TOKENS or render(prefix) != context:
        raise ValueError('Noncanonical visible fixture tokenization')
    continuation = encode_carrier(envelope, salt, profile, root_for_salt, predict, prefix,
                                  max_envelope_bytes=max_envelope_bytes)
    carrier = render(prefix + continuation)
    if visible_inputs(carrier, tokenize, render) != (opening_bytes, prefix, continuation):
        raise ValueError('Noncanonical visible fixture tokenization')
    return carrier


def decode_visible_carrier(carrier, profile, root_for_salt, predict, authenticate, tokenize, render, *,
                           max_envelope_bytes=MAX_BYTES):
    """Recover the public prompt from the carrier and pass its exact bytes to authentication."""
    opening, prefix, continuation = visible_inputs(carrier, tokenize, render)
    return decode_carrier(continuation, profile, root_for_salt, predict,
                          lambda envelope, salt, selected: authenticate(envelope, salt, selected, opening), prefix,
                          max_envelope_bytes=max_envelope_bytes)
