from hashlib import sha256
import unittest

import brief_drawing_reference as drawing
from carrier_corpus_audit import COMPACT_CONTEXTS
import compact_answer_reference as compact
import context_question_reference as context
from test_context_question_reference import ROW, SCENES, QUESTIONS
from test_locked_answer_reference import PublicRows, Replay, SOURCES, public_root
from test_sectioned_reference import SALT


OPENING = '## 远近\n之前试过油彩。我用水彩画山。怎样调色？'


class BriefDrawingTest(unittest.TestCase):
    def test_word_count_after_a_completed_sentence_cannot_consume_interval_bits(self):
        guard = drawing.source_guard(OPENING)
        sentence = '让远处的山色淡一些。'
        self.assertIsNone(guard(sentence))
        for note in ('\n', '\n\n（共：百字左右）', '（', '字数', '共计'):
            self.assertEqual(guard(sentence + note), 'reply-aside')
        self.assertIsNone(context.source_guard(OPENING)(sentence + '\n\n（共：百字左右）'))

    def test_only_the_visible_scene_and_question_authorize_a_medium(self):
        guard = drawing.source_guard(OPENING)
        for body in ('用水粉。', '改用油画颜料。', '换成水彩笔。', '水彩和铅笔搭配。'):
            self.assertEqual(guard(body), 'new-art-medium')
        self.assertIsNone(guard('试着把远山的水彩调淡。'))
        self.assertTrue(guard('我用水彩画山。'))
        self.assertTrue(guard('请先登记。'))
        guard = drawing.source_guard(OPENING.replace('水彩', '彩色铅笔'))
        self.assertIsNone(guard('试试用彩铅轻轻叠色。'))
        self.assertTrue(guard('换成铅笔。'))
        guard = drawing.source_guard(OPENING.replace('水彩', '水彩笔'))
        self.assertIsNone(guard('用水彩'))
        self.assertIsNone(guard('用水彩笔。'))
        self.assertTrue(guard('用水彩。'))
        self.assertTrue(guard('用水粉和水彩'))

    def test_sender_and_receiver_remove_the_same_split_token_before_interval_mapping(self):
        raw = ('end=0', f'{ord("粉")}=0', f'{ord("彩")}=-1', *ROW[3:])
        front = OPENING + '\n\n'
        model = PublicRows()
        model.raw_prediction = lambda tokens: raw
        prefix = model.tokenize(front)
        body = model.tokenize('你可以尝试用更浓的水')
        sender = context.PublicSender(model, drawing.header, drawing.source_guard)
        previous = context.PublicSender(model).predict(prefix + body)
        self.assertIn(ord('粉'), dict(previous))
        legal = sender.predict(prefix + body)
        self.assertNotIn(ord('粉'), dict(legal))
        self.assertIn(ord('彩'), dict(legal))
        model.replay_rows = lambda first, tokens: [raw] * (len(tokens) - first)
        replay = context.replay_section(model, prefix, body, make_header=drawing.header, guard_for=drawing.source_guard)
        self.assertEqual(list(replay)[-1], (legal, False))

    def test_profile_and_all_visible_openings_are_bound_to_the_public_transport(self):
        self.assertEqual(drawing.PROFILE.hex(), '3b17a88677e00af455b1f3a03595758a9ffb46cf81c727bbdcdfcc02d2d948ec')
        self.assertIn(drawing.PROFILE.hex(), COMPACT_CONTEXTS)
        expected = [context.SYSTEM + drawing.STYLE + context.USER + scene + question + context.ASSISTANT
                    for scene, question in zip(SCENES, QUESTIONS, strict=True)]
        for size in compact.SIZES:
            wire = compact.HEADER + bytes(range(size - 2))
            bindings = []

            def seal(binding):
                bindings.append(binding)
                return wire

            def verify(binding, recovered):
                if bindings == [binding] and recovered == wire:
                    return sha256(recovered).digest()

            text = drawing.encode(SOURCES, PublicRows(), SALT, public_root, seal)
            reader = Replay()
            self.assertEqual(drawing.decode(text, reader, public_root, verify), sha256(wire).digest())
            self.assertEqual(reader.prompts, expected)
        with self.assertRaises(ValueError):
            drawing.decode(text.replace('郑老师', '陈老师'), Replay(), public_root, verify)
        with self.assertRaises(ValueError):
            compact.decode_context(text, Replay(), public_root, verify)
        with self.assertRaises(ValueError):
            drawing.decode(text, Replay(), lambda _: bytes(32), verify)
        reader = Replay()
        reader.plain_profile = bytes(32)
        with self.assertRaises(ValueError):
            drawing.decode(text, reader, self.fail, self.fail)
        self.assertFalse(reader.prompts)
