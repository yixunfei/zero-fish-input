import hashlib
import hmac
from pathlib import Path
import unittest

import interval_reference as codec
from check_full_envelope import OPENING, PROFILE as FULL_PROFILE, SALT as FULL_SALT
from check_full_envelope import encode as encode_full, fixture_render, fixture_row, fixture_tokenize
from check_full_envelope import public_root as full_public_root


BOOTSTRAP = bytes.fromhex('ad7ee4c4adc331c623f5fa58cabc284a')
ENVELOPE = bytes.fromhex('27f165531256b53ae474585e16ae211f')
PROFILE = hashlib.sha256(b'public model interval fixture v2').digest()
PREFIX = (301, 315)


def fixture_distribution(prefix):
    take = (sum(prefix) % 3) * 1024
    return [(103, 20480 + take), (102, 8192), (101, 28672 - take), (104, 8192)]


def public_root(salt):
    return hashlib.sha256(b'public Argon2id output fixture' + salt).digest()


class TestModelIntervals(unittest.TestCase):
    def encode(self):
        return codec.encode_carrier(ENVELOPE, BOOTSTRAP, PROFILE, public_root, fixture_distribution, PREFIX)

    def authenticate(self, envelope, salt, profile):
        if (envelope, salt, profile) == (ENVELOPE, BOOTSTRAP, PROFILE):
            return b'public fixture'

    def decode(self, tokens, profile=PROFILE, root=public_root, authenticate=None):
        return codec.decode_carrier(tokens, profile, root, fixture_distribution,
                                    authenticate or self.authenticate, PREFIX)

    def test_frozen_receiver_recovers_only_from_token_carrier_and_profile(self):
        tokens = self.encode()
        self.assertEqual(hashlib.sha256(bytes(tokens)).hexdigest(),
                         '293bceb8b5fc3b75977589a8ef31d6a207853c15a001ff4650e8c81221c9ea27')
        self.assertEqual(self.decode(tokens), b'public fixture')

    def test_wrong_profile_and_root_fail_closed(self):
        tokens = self.encode()
        with self.assertRaises(ValueError):
            self.decode(tokens, profile=bytes(32))
        with self.assertRaises(ValueError):
            self.decode(tokens, root=lambda _: bytes(32))

    def test_truncation_unlisted_tokens_and_trailing_tokens_are_rejected(self):
        tokens = self.encode()
        for edited in (tokens[:-1], tokens + (101,), (256,) + tokens[1:]):
            with self.subTest():
                with self.assertRaises(ValueError):
                    self.decode(edited)

    def test_authentication_failure_returns_no_bytes(self):
        with self.assertRaisesRegex(ValueError, 'authentication failed'):
            self.decode(self.encode(), authenticate=lambda *_: None)

    def test_receiver_uses_the_carrier_size_for_each_envelope(self):
        for payload in (b'\x00', bytes(19), bytes(128)):
            with self.subTest(length=len(payload)):
                tokens = codec.encode_carrier(payload, BOOTSTRAP, PROFILE, public_root, fixture_distribution, PREFIX)
                recovered = self.decode(tokens, authenticate=lambda value, *_: value if value == payload else None)
                self.assertEqual(recovered, payload)
        with self.assertRaises(ValueError):
            codec.encode_carrier(bytes(129), BOOTSTRAP, PROFILE, public_root, fixture_distribution, PREFIX)

    def test_rejected_size_never_reaches_authentication(self):
        bootstrap = codec.encode_block(BOOTSTRAP, fixture_distribution, PREFIX)
        key = codec.interval_key(public_root(BOOTSTRAP), BOOTSTRAP, PROFILE)
        for invalid in (b'\x00', b'\x81'):
            with self.subTest(header=invalid):
                header = codec.encode_block(invalid, fixture_distribution, PREFIX + bootstrap, key, layer=1)
                with self.assertRaises(ValueError):
                    self.decode(bootstrap + header, authenticate=lambda *_: self.fail('Unauthenticated input escaped'))

    def test_natural_end_cannot_publish_or_authenticate_an_incomplete_frame(self):
        tokens = self.encode()
        _, bootstrap_end = codec.decode_block(tokens, len(BOOTSTRAP), fixture_distribution, PREFIX)
        for stop in (0, bootstrap_end, len(tokens) - 1):
            with self.subTest(stop=stop):
                def predict(prefix):
                    return None if len(prefix) >= len(PREFIX) + stop else fixture_distribution(prefix)

                with self.assertRaisesRegex(codec.CarrierCapacityError, 'natural end'):
                    codec.encode_carrier(ENVELOPE, BOOTSTRAP, PROFILE, public_root, predict, PREFIX)
                with self.assertRaisesRegex(codec.CarrierCapacityError, 'natural end'):
                    codec.decode_carrier(tokens, PROFILE, public_root, predict,
                                         lambda *_: self.fail('Incomplete input reached authentication'), PREFIX)

    def test_natural_end_after_the_complete_frame_is_valid(self):
        tokens = self.encode()

        def predict(prefix):
            return None if len(prefix) >= len(PREFIX) + len(tokens) else fixture_distribution(prefix)

        self.assertEqual(codec.encode_carrier(ENVELOPE, BOOTSTRAP, PROFILE, public_root, predict, PREFIX), tokens)
        self.assertEqual(codec.decode_carrier(tokens, PROFILE, public_root, predict, self.authenticate, PREFIX),
                         b'public fixture')

    def test_zero_and_all_one_boundaries_round_trip(self):
        for fixture in (b'\x00', b'\x01', b'\x7f', b'\x80', b'\xfe', b'\xff'):
            coded = codec.encode_block(fixture, fixture_distribution)
            self.assertEqual(codec.decode_block(coded, len(fixture), fixture_distribution), (fixture, len(coded)))

    def test_forced_tokens_consume_a_visible_position_without_coding_bits(self):
        def predict(prefix):
            return ((100, codec.TOTAL),) if len(prefix) % 2 == 0 else fixture_distribution(prefix[1::2])

        payload = b'\x00\xff'
        coded = codec.encode_block(payload, predict)
        expected = codec.encode_block(payload, fixture_distribution)
        self.assertEqual(coded[::2], (100,) * len(expected))
        self.assertEqual(coded[1::2], expected)
        self.assertEqual(codec.decode_block(coded, len(payload), predict), (payload, len(coded)))
        with self.assertRaisesRegex(ValueError, 'outside the frozen profile'):
            codec.decode_block((101,) + coded[1:], len(payload), predict)

    def test_forced_tokens_without_any_choices_cannot_complete_a_payload(self):
        with self.assertRaisesRegex(codec.CarrierCapacityError, 'token budget'):
            codec.encode_block(b'\xff', lambda _: ((100, codec.TOTAL),))


class TestVisibleCarrier(unittest.TestCase):
    OPENING = '图书馆周五上午九点开放。'
    PUBLIC_PAYLOAD = b'public visible fixture'
    PROFILE = hashlib.sha256(b'ZeroInput public paragraph carrier fixture v1').digest()

    @staticmethod
    def tokenize(text):
        return tuple(map(ord, text))

    @staticmethod
    def render(tokens):
        return ''.join(map(chr, tokens))

    @staticmethod
    def predict(_):
        # Deliberately independent of the opening so the test relies on authentication to bind it.
        return [(101, 16384), (102, 16384), (103, 16384), (104, 16384)]

    def tag(self, salt, profile, opening):
        return hmac.digest(b'public visible envelope fixture', profile + salt + opening + self.PUBLIC_PAYLOAD, 'sha256')

    def authenticate(self, envelope, salt, profile, opening):
        if hmac.compare_digest(envelope, self.tag(salt, profile, opening)):
            return self.PUBLIC_PAYLOAD

    def encode(self, tokenize=None):
        opening = (self.OPENING + '\n\n').encode('utf-8')
        envelope = self.tag(BOOTSTRAP, self.PROFILE, opening)
        return codec.encode_visible_carrier(self.OPENING, envelope, BOOTSTRAP, self.PROFILE, public_root,
                                            self.predict, tokenize or self.tokenize, self.render)

    def decode(self, carrier, authenticate=None, tokenize=None):
        return codec.decode_visible_carrier(carrier, self.PROFILE, public_root, self.predict,
                                            authenticate or self.authenticate, tokenize or self.tokenize, self.render)

    def test_receiver_recovers_the_opening_from_only_the_visible_text(self):
        carrier = self.encode()
        self.assertTrue(carrier.startswith(self.OPENING + '\n\n'))
        self.assertEqual(hashlib.sha256(carrier.encode('utf-8')).hexdigest(),
                         '9c10905049fd95385844f704364754e1832b280b945891c4b691c1392831f1fe')
        self.assertEqual(self.decode(carrier), self.PUBLIC_PAYLOAD)

    def test_capacity_error_does_not_render_a_partial_visible_carrier(self):
        opening = self.OPENING + '\n\n'
        prefix = self.tokenize(opening)
        envelope = self.tag(BOOTSTRAP, self.PROFILE, opening.encode('utf-8'))

        def predict(tokens):
            return None if len(tokens) >= len(prefix) + 5 else self.predict(tokens)

        def render(tokens):
            self.assertEqual(tokens, prefix)
            return self.render(tokens)

        with self.assertRaises(codec.CarrierCapacityError):
            codec.encode_visible_carrier(self.OPENING, envelope, BOOTSTRAP, self.PROFILE, public_root,
                                         predict, self.tokenize, render)

    def test_editing_the_visible_opening_fails_authentication(self):
        carrier = self.encode().replace('周五', '周六', 1)
        with self.assertRaisesRegex(ValueError, 'authentication failed'):
            self.decode(carrier)

    def test_missing_boundary_and_invalid_text_bounds_do_not_reach_authentication(self):
        carrier = self.encode()
        oversized_utf16 = '\U0001f600' * 3800 + 'a' * 650 + '\n\nx'
        oversized_utf8 = '图' * 5500 + '\n\nx'
        self.assertLess(len(oversized_utf16.encode('utf-8')), codec.MAX_CARRIER_UTF8)
        self.assertLess(len(oversized_utf8.encode('utf-16-le')) // 2, codec.MAX_CARRIER_UTF16)
        for edited in (carrier.replace('\n\n', '\n', 1), '\u0000' + carrier, oversized_utf16, oversized_utf8):
            with self.subTest():
                with self.assertRaises(ValueError):
                    self.decode(edited, authenticate=lambda *_: self.fail('Unauthenticated input escaped'))

    def test_encoding_rejects_retokenization_across_the_opening_boundary(self):
        def merge(text):
            if '\n\n' in text and not text.endswith('\n\n'):
                opening, remainder = text.split('\n\n', 1)
                return self.tokenize(opening + '\n') + (1_000_000,) + self.tokenize(remainder[1:])
            return self.tokenize(text)

        with self.assertRaisesRegex(ValueError, 'Noncanonical visible fixture tokenization'):
            self.encode(tokenize=merge)


class TestFullEnvelopeLimits(unittest.TestCase):
    def frozen_envelope(self):
        root = Path(__file__).resolve().parents[2]
        path = root / 'security/src/test/resources/message/rustcrypto-v1.txt'
        line = next(line for line in path.read_text(encoding='utf-8').splitlines()
                    if line.startswith('# envelope-aes='))
        return bytes.fromhex(line.partition('=')[2])

    def test_full_independent_aes_vector_recovered_from_the_visible_fixture(self):
        envelope = self.frozen_envelope()
        self.assertEqual(len(envelope), 162)
        carrier = encode_full(envelope)
        self.assertTrue(carrier.startswith(OPENING + '\n\n'))
        self.assertEqual(hashlib.sha256(carrier.encode('utf-8')).hexdigest(),
                         'f15b9a8733ad37500c6a1f6b4d4367502abf27e58451f776cfac813dc0f80360')

        def check_receive(value, salt, profile, opening):
            self.assertEqual((value, salt, profile, opening),
                             (envelope, FULL_SALT, FULL_PROFILE, (OPENING + '\n\n').encode('utf-8')))
            return value

        recovered = codec.decode_visible_carrier(carrier, FULL_PROFILE, full_public_root, fixture_row,
                                                 check_receive, fixture_tokenize, fixture_render, max_envelope_bytes=162)
        self.assertEqual(recovered, envelope)

    def test_legacy_bound_rejects_full_vector_before_authentication(self):
        carrier = encode_full(self.frozen_envelope())
        with self.assertRaisesRegex(ValueError, 'length exceeds'):
            codec.decode_visible_carrier(carrier, FULL_PROFILE, full_public_root, fixture_row,
                                         lambda *_: self.fail('The legacy fixture accepted a wider frame'),
                                         fixture_tokenize, fixture_render)

    def test_wire_size_limit_and_invalid_profile_bounds(self):
        envelope = bytes(range(255))
        tokens = codec.encode_carrier(envelope, FULL_SALT, FULL_PROFILE, full_public_root, fixture_row,
                                      max_envelope_bytes=255)
        recovered = codec.decode_carrier(tokens, FULL_PROFILE, full_public_root, fixture_row,
                                         lambda value, *_: value, max_envelope_bytes=255)
        self.assertEqual(recovered, envelope)
        for bound in (0, 256, True, 162.0):
            with self.subTest(bound=bound), self.assertRaisesRegex(ValueError, 'envelope bound'):
                codec.encode_carrier(envelope, FULL_SALT, FULL_PROFILE, full_public_root, fixture_row,
                                      max_envelope_bytes=bound)
        with self.assertRaisesRegex(ValueError, 'Invalid fixture framing'):
            codec.encode_carrier(envelope + b'\x00', FULL_SALT, FULL_PROFILE, full_public_root, fixture_row,
                                  max_envelope_bytes=255)


if __name__ == '__main__':
    unittest.main()
