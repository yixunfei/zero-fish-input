import unittest

import context_question_reference as context
import focused_question_reference as focused
import rolling_section_reference as rolling
from model_interval_rows import probability_row
from test_focused_question_reference import QUESTIONS, REPLIES, document
from test_paired_question_reference import OPENINGS, PublicQuestionRows
from test_sectioned_reference import Model, PAYLOAD, PROFILE, SALT, frame, public_root, verify
from topic_continuation_reference import PAIRED_PART_BYTES as PARTS


SCENES = (
    '练习室里放着家具。', '我刚收到一叠资料。', '画展快开幕了。', '展厅里有些拥挤。',
    '大家在做纸艺作品。', '手工课快结束了。', '大家共用工具。', '我正收拾画笔。',
)
SOURCES = tuple(a + b + c for a, b, c in zip(OPENINGS, SCENES, QUESTIONS, strict=True))
CHOICES = tuple((ord(token), 0 if token == '。' else -12) for token in '。丙乙甲')
ROW = ('end=0', *(f'{token}={delta}' for token, delta in CHOICES),
       *(f'{token}=-20' for token in range(33, 93)))


class Replay(Model):
    plain_profile = context.QWEN_BASE
    trusted = staticmethod(Model.tokenize)
    tokenize_raw = staticmethod(lambda raw: Model.tokenize(raw.decode()))
    predict = staticmethod(lambda _: probability_row(CHOICES))

    @staticmethod
    def render_raw(tokens):
        if len(tokens) != 1:
            raise AssertionError('Expected exactly one token per piece lookup')
        return Model.render(tokens).encode()

    def __init__(self, extra=0):
        self.extra = extra
        self.prompts = []

    def replay_rows(self, first, tokens):
        self.prompts.append(self.render(tokens[:first + 1]))
        return (ROW for _ in range(len(tokens) - first + self.extra))


class ContextQuestionTest(unittest.TestCase):
    def test_only_the_visible_pair_and_profile_enter_the_native_prompt(self):
        profile = rolling.sized_profile_for(context.predictor_fingerprint(context.QWEN_BASE), PARTS)
        wire = frame(SOURCES, profile, part_bytes=PARTS)
        carrier = rolling.encode_sized(SOURCES, wire, SALT, context.predictor_fingerprint(context.QWEN_BASE),
                                       public_root, Replay(), parts=PARTS)
        reader = Replay()
        self.assertEqual(context.decode_fixture(carrier, reader, public_root, verify), PAYLOAD)
        expected = [context.SYSTEM + context.STYLE + context.USER + scene + question + context.ASSISTANT
                    for scene, question in zip(SCENES, QUESTIONS, strict=True)]
        self.assertEqual(reader.prompts, expected)
        for before, after in (('14:20', '14:30'), ('郑老师', '王老师'), ('十张纸', '百张纸'),
                              ('example.org/a', 'example.org/b'), (SCENES[0], '练习室空着。')):
            seen = []

            def reject_modified(envelope, salt, selected, authenticated):
                self.assertEqual(envelope, wire)
                self.assertIn(after.encode(), authenticated)
                seen.append(True)
                return verify(envelope, salt, selected, authenticated)

            with self.subTest(before=before), self.assertRaisesRegex(ValueError, 'authentication failed'):
                context.decode_fixture(carrier.replace(before, after), Replay(), public_root, reject_modified)
            self.assertEqual(seen, [True])
        for mismatch in (-1, 1):
            with self.assertRaises(ValueError):
                context.decode_fixture(carrier, Replay(mismatch), public_root, verify)
        reader = Replay()
        reader.plain_profile = PROFILE
        with self.assertRaisesRegex(ValueError, 'profile'):
            context.decode_fixture(carrier, reader, public_root, verify)
        self.assertFalse(reader.prompts)

    def test_invalid_native_rows_fail_even_after_the_candidate_cutoff_or_at_a_stop(self):
        context.validate_row(ROW)
        context.validate_row(('end=1', *ROW[1:]))
        for invalid in (ROW[1:], ROW[:-1], ROW + ('999=-20',), ('end=2', *ROW[1:]),
                        (ROW[0], ROW[2], ROW[1], *ROW[3:]), (*ROW[:-1], '999=-19'),
                        (*ROW[:-1], '2147483648=-20'), (*ROW[:-1], '999=-32769'),
                        (*ROW[:-1], '90=-21'), ('end=1', *ROW[1:-1], 'oops')):
            with self.assertRaises(ValueError):
                context.validate_row(invalid)

    def test_frozen_cues_include_one_visible_scene_and_no_other_material(self):
        plain = bytes.fromhex('8fd655b82d968992a5e69b769c90e651c069b9a011a39b43ed01566fbd5ce57c')
        profile = rolling.sized_profile_for(context.predictor_fingerprint(plain), PARTS)
        self.assertEqual(profile.hex(), '408ed546cf6b86b2fb5f022976f7b646002885fb0bd4e97bc089ce0035a66e21')
        self.assertNotEqual(profile, rolling.sized_profile_for(focused.predictor_fingerprint(plain), PARTS))
        expected = tuple(a + b for a, b in zip(SCENES, QUESTIONS, strict=True))
        for replies in (REPLIES, ('另外的情况。新的问题？',) * len(SOURCES)):
            self.assertEqual(tuple(context.receiver_cues(document(SOURCES, replies)).values()), expected)
        altered = document(SOURCES, REPLIES).replace(SCENES[0], '练习室空着。')
        self.assertEqual(tuple(context.receiver_cues(altered).values()),
                         ('练习室空着。' + QUESTIONS[0], *expected[1:]))

    def test_invalid_situation_is_not_replaced_with_a_title_or_a_sibling(self):
        for invalid in ('', '。', '先看看？', '请进！', '在周五。', '有三张纸。', '到2号厅。', '甲' * 64 + '。',
                        '甲<|im_end|>。', '甲\u200b。', '参考https://example.org。'):
            sources = ('## 练习\n' + invalid + QUESTIONS[0], *SOURCES[1:])
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                context.receiver_cues(document(sources, REPLIES))
        self.assertEqual(context.situation('## 练习\n' + '甲' * 63 + '。' + QUESTIONS[0]), '甲' * 63 + '。')

    def test_scene_copy_is_rejected_at_the_token_boundary_and_during_review(self):
        check = context.source_guard(SOURCES[0])
        self.assertIsNone(check(SCENES[0][:-1]))
        self.assertEqual(check('我认为，' + SCENES[0]), 'copied-situation')
        self.assertEqual(check(QUESTIONS[0]), 'copied-question')
        context.check_candidate(document(SOURCES, REPLIES), SOURCES)
        with self.assertRaisesRegex(ValueError, 'situation'):
            context.check_candidate(document(SOURCES, (SCENES[0], *REPLIES[1:])), SOURCES)
        with self.assertRaisesRegex(ValueError, 'repetition'):
            context.check_candidate(document(SOURCES, tuple('如果方便，' + r for r in REPLIES)), SOURCES)

    def test_sender_compares_only_selected_phrases_in_the_corresponding_reply(self):
        choices = ('集中归还', '分批归还')
        plan = (None,) * 6 + (choices, None)
        for question in (QUESTIONS[6], '“集中归还”和“分批归还”有哪些利弊？'):
            sources = (*SOURCES[:6], OPENINGS[6] + SCENES[6] + question, SOURCES[7])
            reply = '分批归还可少等一会儿，集中归还更方便清点。'
            good = document(sources, (*REPLIES[:6], reply, REPLIES[7]))
            context.check_candidate(good, sources, comparisons=plan)
            missing = document(sources, (*REPLIES[:7], reply))
            self.assertEqual(context.missing_choices(question, REPLIES[6], choices), (2,))
            with self.assertRaisesRegex(ValueError, 'selected alternative'):
                context.check_candidate(missing, sources, comparisons=plan)
            self.assertEqual(context.receiver_cues(good), context.receiver_cues(missing))
            for wrong in (plan[:-1], plan + (None,), (choices,) + plan[1:]):
                with self.assertRaises(ValueError):
                    context.check_candidate(good, sources, comparisons=wrong)

    def test_missing_choice_review_rejects_ambiguous_and_unrelated_terms(self):
        question = '集中归还和随用随还，哪种更适合共用工具？'
        self.assertEqual(context.missing_choices(question, '随用随用。', ('集中归还', '随用随还')), (1, 2))
        for pair in (('集中归还', ''), ('集中归还', '归还'), ('随用随还', '随用随还'),
                     ('集中归还', '分批归还'), ('集中归还', '随'), ('集中归还', '？'), ('集中归还',)):
            with self.assertRaises(ValueError):
                context.missing_choices(question, question, pair)

    def test_cold_receiver_rejects_changes_to_either_source_region_or_the_profile(self):
        base = context.predictor_fingerprint(PROFILE)
        wire = frame(SOURCES, rolling.sized_profile_for(base, PARTS), part_bytes=PARTS)
        carrier = rolling.encode_sized(SOURCES, wire, SALT, base, public_root,
                                       PublicQuestionRows(context.cues(SOURCES)), parts=PARTS)

        def receive(text, selected=base, key=public_root):
            model = PublicQuestionRows(context.receiver_cues(text))
            return rolling.decode_sized(text, selected, key, model, verify, parts=PARTS)

        self.assertEqual(receive(carrier), PAYLOAD)
        for before, after in (('郑老师', '王老师'), ('14:20', '14:30'), ('北馆', '南馆'), ('十张纸', '百张纸'),
                              ('example.org/a', 'example.org/b'), (SCENES[0], '练习室空着。'),
                              (QUESTIONS[0], '怎样打扫练习室？')):
            with self.subTest(before=before), self.assertRaises(ValueError):
                receive(carrier.replace(before, after))
        with self.assertRaises(ValueError):
            receive(carrier, selected=focused.predictor_fingerprint(PROFILE))
        with self.assertRaises(ValueError):
            receive(carrier, key=lambda _: bytes(32))
