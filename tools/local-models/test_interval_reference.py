import hashlib
import unittest

import interval_reference as codec


BOOTSTRAP = bytes.fromhex('ad7ee4c4adc331c623f5fa58cabc284a')
ENVELOPE = bytes.fromhex('27f165531256b53ae474585e16ae211f')
PROFILE = hashlib.sha256(b'public model interval fixture v1').digest()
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
        return codec.decode_carrier(tokens, len(ENVELOPE), profile, root, fixture_distribution,
                                    authenticate or self.authenticate, PREFIX)

    def test_frozen_receiver_recovers_only_from_token_carrier_and_profile(self):
        tokens = self.encode()
        self.assertEqual(hashlib.sha256(bytes(tokens)).hexdigest(),
                         '1abb2d1b65fbc766d08ea6392aec4031db0a01f2731255d12a63fe1b5e8474af')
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

    def test_zero_and_all_one_boundaries_round_trip(self):
        for fixture in (b'\x00', b'\x01', b'\x7f', b'\x80', b'\xfe', b'\xff'):
            coded = codec.encode_block(fixture, fixture_distribution)
            self.assertEqual(codec.decode_block(coded, len(fixture), fixture_distribution), (fixture, len(coded)))


if __name__ == '__main__':
    unittest.main()
