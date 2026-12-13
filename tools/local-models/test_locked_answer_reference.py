import unittest
from unittest.mock import patch

import context_question_reference as context
import locked_answer_reference as locked
import rolling_section_reference as rolling
from test_context_question_reference import Replay, ROW, SOURCES, SCENES, QUESTIONS, REPLIES, document
from test_sectioned_reference import PAYLOAD, PROFILE, SALT, frame, public_root, verify
from topic_continuation_reference import PAIRED_PART_BYTES as PARTS


class PublicRows(Replay):
    def raw_prediction(self, tokens):
        return ROW


class LockedAnswerTest(unittest.TestCase):
    def test_author_sentence_is_visible_and_authenticated_but_never_consumes_payload_bits(self):
        openings = locked.locked_openings(SOURCES, REPLIES)
        base = locked.predictor_fingerprint(context.QWEN_BASE)
        profile = rolling.sized_profile_for(base, PARTS)
        self.assertEqual(profile.hex(), '78afa074dbef6f636f17efd14c70bbafe09b79d9c39791bea737bc748846da3f')
        wire = frame(openings, profile, part_bytes=PARTS)

        def seal(salt, selected, authenticated):
            self.assertEqual((salt, selected), (SALT, profile))
            self.assertEqual(verify(wire, salt, selected, authenticated), PAYLOAD)
            return wire

        text = locked.encode_fixture(SOURCES, REPLIES, PublicRows(), SALT, public_root, seal)
        self.assertEqual(locked.display(locked.project(text)), text)
        for source, lead in zip(SOURCES, REPLIES, strict=True):
            self.assertIn(source + '\n\n' + lead, text)
        reader = Replay()
        with patch.object(locked.mandarin, 'review_claims', side_effect=AssertionError):
            self.assertEqual(locked.decode_fixture(text, reader, public_root, verify), PAYLOAD)
        self.assertEqual(reader.prompts, [
            context.SYSTEM + locked.STYLE + context.USER + scene + question + context.ASSISTANT + lead
            for scene, question, lead in zip(SCENES, QUESTIONS, REPLIES, strict=True)
        ])
        for before, after in (('郑老师', '王老师'), ('14:20', '14:21'), ('example.org/a', 'example.org/b'),
                              (REPLIES[0], '你可以先看看场地。'), (SCENES[5], '大家都在画画。')):
            seen = []

            def reject(envelope, salt, selected, authenticated):
                self.assertEqual(envelope, wire)
                self.assertIn(after.encode(), authenticated)
                seen.append(True)
                return verify(envelope, salt, selected, authenticated)

            with self.subTest(before=before), self.assertRaisesRegex(ValueError, 'authentication failed'):
                locked.decode_fixture(text.replace(before, after), Replay(), public_root, reject)
            self.assertEqual(seen, [True])

    def test_forbidden_punctuation_and_stops_are_prefix_specific(self):
        model = PublicRows()
        sender = locked.PublicSender(model)
        prefix = sender.tokenize(SOURCES[0] + REPLIES[0] + '\n\n')
        self.assertIn(ord('。'), dict(sender.predict(prefix)))
        run = prefix + (ord('。'),) * 7
        self.assertNotIn(ord('。'), dict(sender.predict(run)))
        model.raw_prediction = lambda _: ('end=1', *ROW[1:])
        self.assertIsNone(sender.predict(run))
        self.assertTrue(sender.natural_end(run))
        self.assertFalse(sender.natural_end(prefix))

    def test_malformed_surface_and_wrong_model_fail_before_prediction(self):
        good = document(SOURCES, tuple(r + '可以再商量。' for r in REPLIES))
        lead = REPLIES[0]
        for bad in ('空着', '。', '，，。', '甲' * 64 + '。', '请问？', '隔天。\n',
                    '甲<|im_end|>。', '甲\u200d。', '有两张纸。', SCENES[0]):
            reader = Replay()
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                locked.decode_fixture(good.replace(lead, bad), reader, public_root, verify)
            self.assertFalse(reader.prompts)
        reader = Replay()
        reader.plain_profile = PROFILE
        with self.assertRaisesRegex(ValueError, 'profile'):
            locked.decode_fixture(good, reader, public_root, verify)
        self.assertFalse(reader.prompts)
        with self.assertRaises(ValueError):
            locked.project(document(SOURCES, REPLIES))

    def test_crossing_token_is_rejected_before_predicting(self):
        class Merged(Replay):
            @staticmethod
            def tokenize(text):
                return tuple(map(ord, text.replace('。甲', '㊀')))

            @staticmethod
            def render(tokens):
                return ''.join(map(chr, tokens)).replace('㊀', '。甲')

        reader = Merged()
        with self.assertRaisesRegex(ValueError, 'crosses'):
            locked.decode_fixture(document(SOURCES, tuple(r + '甲。' for r in REPLIES)), reader, public_root, verify)
        self.assertFalse(reader.prompts)

    def test_sender_rejects_changed_repeated_and_unreviewed_leads(self):
        carrier = document(SOURCES, tuple(r + '这样也方便大家。' for r in REPLIES))
        locked.check_candidate(carrier, Replay(), SOURCES, REPLIES)
        for bad in ('看看场地。', REPLIES[0] * 2, REPLIES[0] + '这样能保证人人有座位。'):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                locked.check_candidate(carrier.replace(REPLIES[0], bad), Replay(), SOURCES, REPLIES)
        for invalid in (REPLIES[1:], REPLIES * 2, ('先问好吗？那就行。', *REPLIES[1:]),
                        ('这里一定有座位。', *REPLIES[1:])):
            with self.assertRaises(ValueError):
                locked.locked_openings(SOURCES, invalid)

    def test_sender_checks_fixed_choices_before_sealing_and_refuses_short_answers(self):
        model = PublicRows()
        with self.assertRaisesRegex(ValueError, 'protected alternative'):
            locked.encode_fixture(SOURCES, REPLIES, model, SALT, self.fail, self.fail,
                                  comparisons=(None,) * 6 + (('集中归还', '分批归还'), None))
        model.raw_prediction = lambda _: ('end=1', *ROW[1:])
        with self.assertRaisesRegex(ValueError, 'natural section ending'):
            locked.encode_fixture(SOURCES, REPLIES, model, SALT, public_root, lambda *_: bytes(162))
