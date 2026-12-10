import hashlib
import unittest

import interval_reference as codec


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

    def test_zero_and_all_one_boundaries_round_trip(self):
        for fixture in (b'\x00', b'\x01', b'\x7f', b'\x80', b'\xfe', b'\xff'):
            coded = codec.encode_block(fixture, fixture_distribution)
            self.assertEqual(codec.decode_block(coded, len(fixture), fixture_distribution), (fixture, len(coded)))


if __name__ == '__main__':
    unittest.main()
