from hashlib import sha256
import json
from pathlib import Path
import unittest
from unittest.mock import patch

import brief_drawing_reference as brief
from carrier_corpus_audit import COMPACT_CONTEXTS
import compact_answer_reference as compact
import context_question_reference as context
import drawing_study_reference as study
from test_context_question_reference import ROW
from test_locked_answer_reference import PublicRows, Replay, SOURCES, public_root
from test_sectioned_reference import SALT


FIXTURES = Path(__file__).parent / 'fixtures'
SCENE = '我用水彩画水珠，光从左上方照过来。'
QUESTION = '高光和投影分别留在哪里？'
OPENING = '## 水珠\n之前试过浓墨。' + SCENE + QUESTION


class DrawingStudyTest(unittest.TestCase):
    def test_live_public_study_and_controls_are_withheld_despite_matching_lengths(self):
        raw = (FIXTURES / 'drawing-study-controls-v1.json').read_text(encoding='utf8').encode()
        self.assertEqual(sha256(raw).hexdigest(), '2b165570a33242cd9626e18d579d3098df0e711d845b7a43529856d5ac762493')
        documents = json.loads(raw)
        openings = tuple(context.receiver_cues(documents['carrier']))
        expected = {'carrier': [(1, 'unrecognized-pencil-term'), (3, 'unrecognized-pencil-term'),
                                (4, 'possible-brush-switch')],
                    'ordinary': [], 'rewrite': [(1, 'unrecognized-pencil-term')]}
        for role, length in [('carrier', 587), ('ordinary', 613), ('rewrite', 636)]:
            document = documents[role]
            self.assertEqual(tuple(context.receiver_cues(document)), openings)
            replies = [block.partition('\n\n')[2] for block in document.split(context.SECTION_BREAK)]
            self.assertEqual(sum(map(len, replies)), length)
            self.assertEqual([(i, flag) for i, (o, r) in enumerate(zip(openings, replies, strict=True), 1)
                              for flag in study.pencil_review(o, r)], expected[role])
            if role != 'ordinary':
                self.assertTrue(all(study.source_guard(o)(r) is None for o, r in zip(openings, replies, strict=True)))
            with self.assertRaises(ValueError):
                study.check_candidate(document, openings)

    def test_sender_distinguishes_declared_pencils_and_other_tools(self):
        opening = '## 枝条\n我用铅笔和彩铅画树枝。怎样表现纹理？'
        self.assertFalse(study.pencil_review(opening, '轻轻转动铅笔，用彩色铅笔的铅芯侧面铺色。'))
        self.assertEqual(study.pencil_review(opening, '改用画刷。'), ('possible-brush-switch',))
        self.assertFalse(study.pencil_review(opening.replace('铅笔和彩铅', '水彩'), '用画刷。'))
        self.assertFalse(study.pencil_review(opening.replace('画树枝', '搭配毛笔画树枝'), '用毛笔勾线。'))

    def test_frozen_calibration_fails_before_the_two_changed_words_complete(self):
        records = json.loads((FIXTURES / 'compact-botanical-v1.json').read_bytes())
        for index, reason in ((2, 'exercise-placement'), (4, 'undeclared-ink')):
            record = records[index - 1]
            opening, reply = record['text'].split('\n\n')
            self.assertIsNone(brief.source_guard(opening)(reply))
            guard = study.source_guard(opening)
            self.assertEqual(guard(reply), reason)
            end = next(i for i in range(1, len(reply) + 1) if guard(reply[:i]))
            self.assertTrue(reply[:end].endswith('中心' if index == 2 else '浓墨'))
        controls = json.loads((FIXTURES / 'botanical-controls-v1.json').read_bytes())
        block = controls['rewrite'].split(context.SECTION_BREAK)[0]
        opening, reply = block.split('\n\n')
        self.assertEqual(study.source_guard(opening)(reply), 'adjacent-repeat')

    def test_only_visible_last_pair_selects_a_light_exercise(self):
        for light, shadow in [('左上', '右下'), ('左下', '右上'), ('右上', '左下'), ('右下', '左上')]:
            opening = OPENING.replace('左上', light)
            self.assertEqual(study.placement(opening), {'高光': light, '投影': shadow})
            prompt = Replay.render(study.header(Replay(), opening))
            self.assertNotIn('浓墨', prompt)
            self.assertIn(study.HINT.format(light, shadow), prompt)
            guard = study.source_guard(opening)
            self.assertIsNone(guard(f'高光靠{light}，投影偏{shadow}。'))
            self.assertIsNone(guard(f'高光靠{light}投影偏{shadow}。'))
            for reply in (f'高光靠{shadow}。', f'投影在{light}。', '高光集中在中心。', '投影分向左右两侧。'):
                self.assertEqual(guard(reply), 'exercise-placement')
        for other in (OPENING.replace('光从', '没有光从'), OPENING.replace('投影', '轮廓'),
                      OPENING.replace(QUESTION, '我在画水珠。' + QUESTION)):
            self.assertEqual(study.style(other), brief.STYLE)
            self.assertIsNone(study.source_guard(other)('高光集中在中心。'))

    def test_incomplete_and_negated_placements_never_pass_the_sender(self):
        with patch.object(context, 'check_candidate') as earlier:
            for reply in ('高光在左上。', '高光不在左上，投影在右下。', '高光在左上，投影偏左上。',
                          '不要把高光画在左上，投影在右下。'):
                with self.assertRaises(ValueError):
                    study.check_candidate(OPENING + '\n\n' + reply, (OPENING,))
            study.check_candidate(OPENING + '\n\n高光在左上，投影在右下。', (OPENING,))
            self.assertEqual(earlier.call_count, 5)

    def test_filter_before_mapping_is_shared_by_sender_and_recipient(self):
        for partial, last in (('勾勒时用浓', '墨'), ('高光在水珠的中', '心'), ('过渡自然自', '然')):
            model = PublicRows()
            raw = ('end=0', f'{ord(last)}=0', *ROW[2:])
            model.raw_prediction = lambda tokens: raw
            prefix = model.tokenize(OPENING + '\n\n')
            body = model.tokenize(partial)
            old = context.PublicSender(model, brief.header, brief.source_guard)
            self.assertIn(ord(last), dict(old.predict(prefix + body)))
            sender = context.PublicSender(model, study.header, study.source_guard)
            legal = sender.predict(prefix + body)
            self.assertNotIn(ord(last), dict(legal))
            model.replay_rows = lambda first, tokens: [raw] * (len(tokens) - first)
            predictions = context.replay_section(model, prefix, body, make_header=study.header,
                                                 guard_for=study.source_guard)
            self.assertEqual(list(predictions)[-1], (legal, False))
        declared = OPENING.replace('用水彩', '用水彩和墨水')
        self.assertIsNone(study.source_guard(declared)('在边缘轻点浓墨。'))

    def test_explicit_profile_round_trip_and_failed_binding(self):
        self.assertEqual(study.PROFILE.hex(), 'f85960f81141cae5dc1c5119eefcba5a71fcaf20a3cf8f93f25c5c80ffaeba03')
        self.assertIn(study.PROFILE.hex(), COMPACT_CONTEXTS)
        self.assertNotEqual(study.PROFILE, brief.PROFILE)
        bindings = []
        wire = compact.HEADER + bytes(range(86))

        def seal(binding):
            bindings.append(binding)
            return wire

        def authenticate(binding, data):
            if [binding] != bindings or wire != data:
                raise ValueError('Wrong public binding')
            return data

        document = study.encode(SOURCES, PublicRows(), SALT, public_root, seal)
        self.assertEqual(study.decode(document, Replay(), public_root, authenticate), wire)
        with self.assertRaises(ValueError):
            study.decode(document.replace('郑老师', '王老师'), Replay(), public_root, authenticate)
        with self.assertRaises(ValueError):
            brief.decode(document, Replay(), public_root, authenticate)
        with self.assertRaises(ValueError):
            study.decode(document, Replay(), lambda _: bytes(32), authenticate)
        wrong = Replay()
        wrong.plain_profile = bytes(32)
        with self.assertRaises(ValueError):
            study.decode(document, wrong, self.fail, self.fail)
        self.assertFalse(wrong.prompts)
