from hashlib import sha256
import json
from pathlib import Path
import unittest

import compact_answer_reference as compact
import locked_answer_reference as locked
import rolling_section_reference as rolling
from test_locked_answer_reference import PublicRows, Replay, SOURCES, REPLIES, public_root


FIXTURE = json.loads((Path(__file__).parent / 'fixtures/compact-public-answers-v1.json').read_bytes())
SALT = bytes.fromhex(FIXTURE['salt'])
WIRE = bytes.fromhex(FIXTURE['wire'])
BINDING = bytes.fromhex(FIXTURE['binding'])


class CompactAnswerTest(unittest.TestCase):
    def test_frozen_context_and_layout(self):
        self.assertEqual(compact.PROFILE.hex(), FIXTURE['profile'])
        self.assertEqual(compact.SIZES, (88, 152, 216))
        self.assertEqual(compact.HEADER, b'\x01\x02')
        openings = locked.locked_openings(SOURCES, REPLIES)
        context = compact.envelope_context(openings, part_bytes=compact.PARTS)
        self.assertEqual(compact.binding(SALT, context), BINDING)
        self.assertNotEqual(compact.binding(bytes(16), context), BINDING)
        for size in compact.SIZES:
            lengths = compact.partition(size, compact.PARTS)
            self.assertEqual(sum(lengths), size)
            self.assertTrue(all(lengths))
            self.assertEqual(len(lengths), len(SOURCES))
        for size in (0, 87, 88.0, 89, 162, 217, 226, 280):
            with self.subTest(size=size), self.assertRaises(ValueError):
                compact.partition(size, compact.PARTS)
        for bad in ((1,) * 8, (88,), (0, 16, 12, 12, 12, 12, 12, 12)):
            with self.assertRaises(ValueError):
                rolling._check_layout(88, compact.PARTS, bad)

    def test_public_interval_path_and_context_rejection(self):
        # The JVM integration runner independently checks the real KDF, carrier digest and tag.
        def seal(context):
            self.assertEqual(context, BINDING)
            return WIRE

        def compare(context, wire):
            if (context, wire) == (BINDING, WIRE):
                return sha256(wire).digest()

        text = compact.encode_fixture(SOURCES, REPLIES, PublicRows(), SALT, public_root, seal)
        self.assertEqual(compact.decode_fixture(text, Replay(), public_root, compare), sha256(WIRE).digest())
        for before, after in (('郑老师', '王老师'), ('14:20', '14:21'), (REPLIES[0], '可以先看看场地。')):
            with self.subTest(before=before), self.assertRaisesRegex(ValueError, 'authentication failed'):
                compact.decode_fixture(text.replace(before, after), Replay(), public_root, compare)
        with self.assertRaises(ValueError):
            compact.decode_fixture(text + '甲。', Replay(), public_root, self.fail)
        with self.assertRaises(ValueError):
            compact.decode_fixture(text, Replay(), lambda _: bytes(32), compare)
        reader = Replay()
        reader.plain_profile = bytes(32)
        with self.assertRaises(ValueError):
            compact.decode_fixture(text, reader, self.fail, self.fail)
        self.assertFalse(reader.prompts)

    def test_rejects_before_derivation(self):
        for bad in (WIRE[:-1], WIRE + bytes(74), b'\x01\x01' + WIRE[2:], b'\x02' + WIRE[1:]):
            with self.assertRaises(ValueError):
                compact.encode_fixture(SOURCES, REPLIES, PublicRows(), SALT, self.fail, lambda _: bad)
        with self.assertRaises(ValueError):
            compact.encode_fixture(SOURCES, REPLIES, PublicRows(), SALT[:-1], self.fail, self.fail)
        with self.assertRaisesRegex(ValueError, 'protected alternative'):
            compact.encode_fixture(SOURCES, REPLIES, PublicRows(), SALT, self.fail, self.fail,
                                   comparisons=(None,) * 6 + (('集中归还', '分批归还'), None))
