"""Cross-check the rolling transport against the JVM public passphrase vectors."""

from hashlib import sha256
from pathlib import Path
import unittest

import interval_reference as codec
import rolling_section_reference as rolling
import sectioned_reference as sections
from test_rolling_section_reference import PARTS, SOURCES, ReplayReader, ShortSections, replay_rows
from test_sectioned_reference import Model, PROFILE


FIXTURE = Path(__file__).resolve().parents[2] / 'security/src/test/resources/message/rolling-public-v1.txt'
SELECTED = rolling.sized_profile_for(PROFILE, PARTS)


class OrderedReader(ShortSections):
    """Simulate the same natural ends without looking up sender paragraphs by content."""

    def __init__(self, limits):
        self.remaining_limits = iter(limit for limit in limits if limit)
        self.opening = None

    def remaining(self, prefix):
        opening, body = self.render(prefix).split(codec.PARAGRAPH_BREAK)
        if self.opening != opening:
            self.opening = opening
            self.limit = next(self.remaining_limits)
        return self.limit - len(body)


def vectors(path=FIXTURE):
    for line in path.read_text(encoding='ascii').splitlines():
        if line.startswith('#'):
            continue
        length, salt, root, cover, envelope, digest = line.split(',')
        yield int(length), bytes.fromhex(salt), bytes.fromhex(root), cover, bytes.fromhex(envelope), digest


def bound_cover(profile, salt, context):
    return sha256(b'ZeroInput public password envelope fixture v1\0' + profile + salt + context).hexdigest()


class SizedSectionsTest(unittest.TestCase):
    def test_frozen_jvm_envelopes_replay_under_one_profile(self):
        self.assertEqual(SELECTED.hex(), '5bd42dc8f19051ce484f6baaab9b8e8cd8ddc729fe16a75b7295632da118ffee')
        self.assertNotEqual(SELECTED, rolling.profile_for(PROFILE, PARTS))
        self.assertNotEqual(SELECTED, rolling.sized_profile_for(PROFILE, PARTS[::-1]))
        self.assertEqual([v[0] for v in vectors()], [1, 28, 29, 92])
        for length, salt, root, cover, envelope, digest in vectors():
            with self.subTest(length=length):
                self.assertEqual(len(envelope), 162 if length <= 28 else 226)
                self.assertEqual(cover, bound_cover(SELECTED, salt, sections.envelope_context(SOURCES, part_bytes=PARTS)))
                derive = {salt: root}.__getitem__
                text = rolling.encode_sized(SOURCES, envelope, salt, PROFILE, derive, Model(), parts=PARTS)
                self.assertEqual(sha256(text.encode()).hexdigest(), digest)
                # The JVM test authenticates this exact pair. Neither is passed to the predictor.
                def expected(value, recovered, profile, context):
                    if value == envelope and bound_cover(profile, recovered, context) == cover:
                        return value

                self.assertEqual(rolling.decode_sized(text, PROFILE, derive, Model(), expected, parts=PARTS), envelope)
                self.assertEqual(rolling.decode_sized(text, PROFILE, derive, ReplayReader(), expected, parts=PARTS,
                                                      replay=lambda p, b: replay_rows(Model(), p, b)), envelope)
                with self.assertRaises(ValueError):
                    rolling.decode(text, PROFILE, derive, Model(), expected, parts=PARTS)

    def test_padding_is_distributed_in_order_while_skipping_opening_only_sections(self):
        self.assertEqual(rolling.sized_parts(162, PARTS), PARTS)
        self.assertEqual(rolling.sized_parts(226, PARTS), (17, 35, 34, 35, 35, 35, 0, 35))
        self.assertEqual(rolling.sized_parts(226, (162, 0)), (226, 0))
        self.assertEqual(rolling.sized_parts(226), (52, 58, 58, 58))

    def test_long_frame_crosses_early_salt_and_length_cuts_without_sender_lengths(self):
        _, salt, root, cover, envelope, _ = list(vectors())[-1]
        derive = {salt: root}.__getitem__
        limits = (33, 36, 170, 126, 150, 260, 0, 320)
        text = rolling.encode_sized(SOURCES, envelope, salt, PROFILE, derive, ShortSections(limits), parts=PARTS)
        self.assertIn(SOURCES[6] + '\n\n' + SOURCES[7], text)

        def authenticate(value, recovered, profile, context):
            if bound_cover(profile, recovered, context) == cover and value == envelope:
                return value

        def receive(surface, batch):
            reader = OrderedReader(limits)
            if batch:
                return rolling.decode_sized(surface, PROFILE, derive, ReplayReader(), authenticate, parts=PARTS,
                                            replay=lambda p, b: replay_rows(reader, p, b))
            return rolling.decode_sized(surface, PROFILE, derive, reader, authenticate, parts=PARTS)

        damaged = envelope[:-1] + bytes([envelope[-1] ^ 1])
        corrupted = rolling.encode_sized(SOURCES, damaged, salt, PROFILE, derive, ShortSections(limits), parts=PARTS)
        for batch in (False, True):
            with self.subTest(batch=batch):
                self.assertEqual(receive(text, batch), envelope)
                for changed in (text.replace('12 visitors', '13 visitors'), corrupted):
                    with self.assertRaisesRegex(ValueError, 'authentication failed'):
                        receive(changed, batch)
        with self.assertRaises(codec.CarrierCapacityError):
            rolling.encode_sized(SOURCES, envelope, salt, PROFILE, derive, ShortSections(), parts=PARTS)

    def test_unrecognized_size_is_rejected_before_body_or_authentication(self):
        _, salt, root, _, envelope, _ = list(vectors())[-1]
        derive = {salt: root}.__getitem__
        key = codec.interval_key(root, salt, SELECTED)
        text = rolling.encode_sized(SOURCES, envelope, salt, PROFILE, derive, Model(), parts=PARTS)
        front, body = text.split(codec.PARAGRAPH_BREAK, 1)
        bootstrap = codec.encode_block(salt, Model.predict)
        self.assertTrue(body.startswith(Model.render(bootstrap)))
        for size in (0, 1, 161, 163, 225, 227, 255):
            with self.subTest(size=size):
                with self.assertRaisesRegex(ValueError, 'Unsupported'):
                    rolling.encode_sized(SOURCES, bytes(size), salt, PROFILE, self.fail, Model(), parts=PARTS)
                header = codec.encode_block(bytes([size]), Model.predict, bootstrap, key, layer=1)
                changed = front + codec.PARAGRAPH_BREAK + Model.render(bootstrap + header) + body[len(bootstrap + header):]
                with self.assertRaisesRegex(ValueError, 'Unsupported'):
                    rolling.decode_sized(changed, PROFILE, derive, Model(), self.fail, parts=PARTS)

    def test_wrong_profile_key_or_noncanonical_tail_never_yields_an_envelope(self):
        _, salt, root, _, envelope, _ = list(vectors())[-1]
        derive = {salt: root}.__getitem__
        text = rolling.encode_sized(SOURCES, envelope, salt, PROFILE, derive, Model(), parts=PARTS)
        for surface, profile, key in ((text, bytes(32), derive), (text, PROFILE, lambda _: bytes(32)),
                                      (text + '.', PROFILE, derive), (text[:-8] + '.', PROFILE, derive)):
            with self.assertRaises(ValueError):
                rolling.decode_sized(surface, profile, key, Model(), self.fail, parts=PARTS)
