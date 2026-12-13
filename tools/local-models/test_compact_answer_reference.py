from hashlib import sha256
import json
from pathlib import Path
import unittest

import compact_answer_reference as compact
import context_question_reference as context
from context_trace import trace_digest
import locked_answer_reference as locked
import rolling_section_reference as rolling
from test_locked_answer_reference import PublicRows, Replay, SOURCES, REPLIES, public_root
from test_context_question_reference import SCENES, QUESTIONS


FIXTURE = json.loads((Path(__file__).parent / 'fixtures/compact-public-answers-v1.json').read_bytes())
SALT = bytes.fromhex(FIXTURE['salt'])
WIRE = bytes.fromhex(FIXTURE['wire'])
BINDING = bytes.fromhex(FIXTURE['binding'])


class CompactAnswerTest(unittest.TestCase):
    def test_context_recipient_needs_only_public_text_and_matching_profile(self):
        self.assertEqual(compact.CONTEXT_PROFILE.hex(),
                         '675015319060bc24ba257b155e4178218bd8f1f5a0954ebed1eab750a6eefc8c')
        binding = bytes.fromhex('dfe6002144c3712c09187224404843d4ff8e7842e0c821119aec6325295fccbb')
        expected = [context.SYSTEM + context.STYLE + context.USER + scene + question + context.ASSISTANT
                    for scene, question in zip(SCENES, QUESTIONS, strict=True)]
        for size in compact.SIZES:
            # Known bytes stand in for the envelope here. The separate JVM check authenticates real frames.
            wire = compact.HEADER + bytes(range(size - 2))

            def seal(source):
                self.assertEqual(source, binding)
                return wire

            def authenticate(source, recovered):
                if source == binding and recovered == wire:
                    return sha256(recovered).digest()

            text = compact.encode_context(SOURCES, PublicRows(), SALT, public_root, seal)
            reader = Replay()
            self.assertEqual(compact.decode_context(text, reader, public_root, authenticate), sha256(wire).digest())
            self.assertEqual(reader.prompts, expected)
        for before, after in (('郑老师', '王老师'), ('14:20', '14:21'), ('example.org/a', 'example.org/b'),
                              ('十张纸', '百张纸'), (SCENES[0], '练习室空着。'), (QUESTIONS[1], '如何安排交接？')):
            with self.subTest(edit=before), self.assertRaisesRegex(ValueError, 'authentication failed'):
                compact.decode_context(text.replace(before, after), Replay(), public_root, authenticate)
        with self.assertRaises(ValueError):
            compact.decode_context(text, Replay(), lambda _: bytes(32), self.fail)
        with self.assertRaises(ValueError):
            compact.decode_fixture(text, Replay(), public_root, self.fail)
        with self.assertRaises(ValueError):
            compact.decode_context(text + '甲。', Replay(), public_root, self.fail)

    def test_context_rejects_wrong_model_and_duplicate_prompt_before_derivation(self):
        reader = Replay()
        reader.plain_profile = bytes(32)
        with self.assertRaises(ValueError):
            compact.encode_context(SOURCES, reader, SALT, self.fail, self.fail)
        with self.assertRaises(ValueError):
            compact.decode_context('invalid', reader, self.fail, self.fail)
        self.assertFalse(reader.prompts)
        repeated = (*SOURCES[:-1], SOURCES[-1].replace(QUESTIONS[-1], QUESTIONS[0]))
        with self.assertRaisesRegex(ValueError, 'Repeated public question'):
            compact.encode_context(repeated, PublicRows(), SALT, self.fail, self.fail)

    def test_drawing_trace_preserves_public_facts_but_changes_the_medium(self):
        records = json.loads((Path(__file__).parent / 'fixtures/compact-mandarin-context-v1.json').read_bytes())
        self.assertEqual(trace_digest(records), '35fe44bb25717283f08a3ae3bfd5fe700ddec5137c9ba0b12169f8badbe8d6ad')
        text = '\n\n'.join(item['text'] for item in records)
        self.assertEqual(sha256(text.encode()).hexdigest(),
                         '25d47589a0a28971b02d1b9d1d9d223752d9558dda9acfe8de99ceb3f16a6c0c')
        openings = tuple(context.receiver_cues(text))
        for span in ('林老师', '练习稿第 7 期', '2026 年 4 月 21 日', 'https://example.org/art/7'):
            self.assertEqual(text.count(span), 1)
            self.assertIn(span, '\n'.join(openings))
        self.assertEqual(context.mandarin.review_surface(text, openings), ((6, 'new-art-medium'),))
        with self.assertRaisesRegex(ValueError, 'Flagged public continuation'):
            context.check_candidate(text, openings)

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
