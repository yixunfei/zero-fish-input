from hashlib import sha256
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import brief_drawing_reference as drawing
from carrier_corpus_audit import AUTHORED_LAYOUT, COMPACT_CONTEXTS, measure
import compact_answer_reference as compact
import context_question_reference as context
import context_trace as trace
from test_context_question_reference import ROW, SCENES, QUESTIONS
from test_locked_answer_reference import PublicRows, Replay, SOURCES, public_root
from test_sectioned_reference import SALT


OPENING = '## 远近\n之前试过油彩。我用水彩画山。怎样调色？'


class BriefDrawingTest(unittest.TestCase):
    def test_public_receiver_refuses_changed_predictions_and_other_profiles_before_derivation(self):
        fixture = Path(__file__).parent / 'fixtures/compact-botanical-v1.json'
        records = json.loads(fixture.read_bytes())
        raw = '\n\n'.join(item['text'] for item in records).encode()
        self.assertEqual(trace.trace_digest(records), trace.BOTANICAL_TRACE)
        self.assertEqual(sum(len(item['rows']) for item in records), 457)
        self.assertEqual(sum(item['rows'].count('end') for item in records), 4)
        self.assertEqual(trace.public_sections(raw, botanical=True), tuple(item['text'] for item in records))
        for mode in ({}, {'drawing': True}, {'drawing': True, 'botanical': True}):
            with self.assertRaises(ValueError):
                trace.public_sections(raw, **mode)
        with self.assertRaises(ValueError):
            trace.public_sections(raw.replace(b'/12 ', b'/13 '), botanical=True)
        records[-1]['rows'].pop()
        with self.assertRaisesRegex(ValueError, 'frozen trace'):
            trace.verify(records, self.fail, self.fail, botanical=True)

    def test_botanical_controls_match_length_but_the_pencil_reply_adds_ink(self):
        root = Path(__file__).parent / 'fixtures'
        records = json.loads((root / 'compact-botanical-v1.json').read_bytes())
        text = '\n\n'.join(item['text'] for item in records)
        controls = json.loads((root / 'botanical-controls-v1.json').read_bytes())
        expected = {'carrier': trace.BOTANICAL_CARRIER,
                    'ordinary': '14b6f086c06b8f148affc148845d7af56956b393a6fc4a2704273617adf6fc25',
                    'rewrite': '93e2f2281ce557e5efd916a00853b2ec7bff984f1e9dfcc09720dd4ad79e96c5'}
        case = {'id': 'public-botanical', 'envelope_bytes': 88, 'payload_bytes': 25}
        openings = tuple(context.receiver_cues(text))
        with TemporaryDirectory() as temporary:
            directory = Path(temporary)
            for role, document in {'carrier': text, **controls}.items():
                raw = document.encode()
                self.assertEqual(sha256(raw).hexdigest(), expected[role])
                name = role + '.txt'
                (directory / name).write_bytes(raw)
                case[role] = dict(name=name, sha256=expected[role])
            row, = measure(directory, [case], AUTHORED_LAYOUT, profile=drawing.PROFILE.hex())
        self.assertEqual(row['body_codepoints'], dict(carrier=577, ordinary=630, rewrite=635))
        self.assertEqual(context.mandarin.review_surface(text, openings), ((4, 'possible-ink-switch'),))
        self.assertEqual(context.mandarin.review_surface(controls['ordinary'], openings),
                         tuple((i, 'new-art-medium') for i in (1, 2, 6)))
        self.assertFalse(context.mandarin.review_surface(controls['rewrite'], openings))
        with self.assertRaisesRegex(ValueError, 'Flagged public continuation'):
            context.check_candidate(text, openings)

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
