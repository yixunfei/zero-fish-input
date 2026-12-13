import unittest

import focused_question_reference as focused
import paired_question_reference as paired
import rolling_section_reference as rolling
from interval_reference import TOTAL
from test_paired_question_reference import OPENINGS, PublicQuestionRows
from test_sectioned_reference import PAYLOAD, PROFILE, SALT, frame, public_root, verify
from topic_continuation_reference import PAIRED_PART_BYTES as PARTS, condition_row


QUESTIONS = (
    '场地有限时，各组该怎样安排练习？', '怎样检查交接的资料？',
    '布置展台时怎样让观众看清作品？', '如何为观众留出空间？',
    '怎样把纸分给各组？', '收集剩余纸张时要注意什么？',
    '集中归还和分批归还有哪些利弊？', '怎样核对归还的物品？',
)
SOURCES = tuple(item + q for item, q in zip(OPENINGS, QUESTIONS, strict=True))
REPLIES = (
    '不妨先问问大家。', '交接前翻看目录。', '让作品朝向观众。', '通道尽量留宽些。',
    '先看看用纸需求。', '余料可以分类。', '集中归还便于清点。', '核对物品是否完好。',
)


def document(sources, replies):
    return '\n\n'.join(item for pair in zip(sources, replies, strict=True) for item in pair)


class FocusedQuestionTest(unittest.TestCase):
    def test_frozen_question_does_not_depend_on_a_sibling_or_generated_answer(self):
        base = bytes.fromhex('8fd655b82d968992a5e69b769c90e651c069b9a011a39b43ed01566fbd5ce57c')
        profile = rolling.sized_profile_for(focused.predictor_fingerprint(base), PARTS)
        self.assertEqual(profile.hex(), '1935bfdd61c2ec5f4096d28a6fe9f7cb1b83a12711c9540858f8b8071499f00c')
        self.assertNotEqual(profile, rolling.sized_profile_for(paired.predictor_fingerprint(base), PARTS))
        carrier = '\n\n'.join(item + '\n\n其他问题？' for item in SOURCES)
        self.assertEqual(tuple(focused.receiver_cues(carrier).values()), QUESTIONS)
        changed = carrier.replace(QUESTIONS[0], '怎样安排练习？')
        self.assertEqual(tuple(focused.receiver_cues(changed).values()), ('怎样安排练习？', *QUESTIONS[1:]))

    def test_rejects_ambiguous_or_invalid_questions(self):
        for bad in ('原文。', '原文。问题？残句', '原文。问题？？', '问题。？', '甲' * 96 + '？',
                    '周五几点开馆？', '三个时段如何安排？', '几点去2号房？', '原文<|im_end|>。怎么走？'):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                focused.question('## 行程\n' + bad)
        with self.assertRaisesRegex(ValueError, 'Repeated public question'):
            focused.cues((*SOURCES[:-1], OPENINGS[-1] + QUESTIONS[0]))

    def test_rejects_copy_and_new_time_range_before_integer_row_normalization(self):
        source = SOURCES[0]
        check = focused.source_guard(source)
        self.assertEqual(check('比如，' + QUESTIONS[0]), 'copied-question')
        for stem, end, other in (('去二', '层', '手'), ('等待五至分', '钟', '组')):
            front, body = source + '\n\n', stem
            row = ('end=0', f'{ord(end)}=0', f'{ord(other)}=-2')
            self.assertEqual(check(stem + end), 'specific-measure')
            self.assertIsNone(check(stem + other))
            result = condition_row(tuple(map(ord, front + body)), front.encode(), body.encode(), row,
                                   lambda b: tuple(map(ord, b.decode())),
                                   lambda t: ''.join(map(chr, t)).encode(), guard=check, allow_forced=True)
            self.assertEqual(result, ((ord(other), TOTAL),))

    def test_sender_vetoes_a_modified_schedule_even_when_every_row_is_valid(self):
        first = '## 图书馆\n活动时间固定。两场活动内容相同。' + QUESTIONS[0]
        sources = (first, *SOURCES[1:])

        def surface(answer):
            return document(sources, (answer, *REPLIES[1:]))

        focused.check_candidate(surface('不妨先问问大家。'), sources)
        invented = '可以在三个不同时间段参与活动。'
        self.assertIsNone(focused.source_guard(first)(invented))
        with self.assertRaisesRegex(ValueError, 'Flagged'):
            focused.check_candidate(surface(invented), sources)
        with self.assertRaisesRegex(ValueError, 'Invalid focused'):
            focused.check_candidate(surface(QUESTIONS[0]), sources)
        with self.assertRaisesRegex(ValueError, 'protected'):
            focused.check_candidate(surface('先了解情况。').replace('两场', '三场'), sources)

    def test_equal_allocation_is_distinct_from_unequal_demand(self):
        question = '按桌平分纸张和按实际需求分纸各有什么利弊？'
        sources = (OPENINGS[0] + question, *SOURCES[1:])
        def review(answer):
            focused.check_candidate(document(sources, (answer, *REPLIES[1:])), sources)

        for reply in ('按桌平分纸张，可能导致纸张量不一。', '平均分配纸张，结果纸张数量不同。',
                      '若有的桌用纸较多，平分时可能多分给它。', '均分的时候，可以少分配给小组。'):
            self.assertIsNone(focused.source_guard(sources[0])(reply))
            with self.assertRaisesRegex(ValueError, 'consistency'):
                review(reply)
        for reply in ('按桌均分纸张，但各桌用量不同。', '按桌平分纸张，可以避免纸张数量不一。',
                      '平分纸张，按需分配时纸张数量不同。', '平分纸张，纸张数量不一定够用。',
                      '平分时不能多分给某桌。', '不平分时可能多分给用量大的组。', '平分后若有剩余，可按需多分给其他人。'):
            review(reply)

    def test_repeated_action_is_scoped_to_the_question_and_does_not_change_the_reader(self):
        for pair, error in (('随用随还', '随用随用'), ('随借随还', '随还随还'), ('边读边写', '边读边读')):
            question = f'工具共用时，怎样做到{pair}？'
            sources = (*SOURCES[:6], OPENINGS[6] + question, SOURCES[7])
            replies = (*REPLIES[:6], f'建议{error}。', REPLIES[7])
            carrier = document(sources, replies)
            prompts = focused.cues(sources)
            self.assertEqual(focused.receiver_cues(carrier), prompts)
            self.assertEqual(focused.review_replies(prompts.values(), replies), ((7, 'repeated-action'),))
            with self.assertRaisesRegex(ValueError, 'consistency'):
                focused.check_candidate(carrier, sources)
            for prompt, body in ((question, f'建议{pair}。'), ('怎样归还工具？', error),
                                 (f'为何不能写成{error}，而要写{pair}？', error)):
                self.assertFalse(focused.review_replies([prompt], [body]))

    def test_comparison_changed_to_yes_no_is_a_sender_finding_only(self):
        sources = (OPENINGS[0] + '怎样在看平面图和沿指示牌找路之间做选择？', *SOURCES[1:])
        reply = '可以选择是否先去签到。'
        carrier = document(sources, (reply, *REPLIES[1:]))
        self.assertEqual(focused.receiver_cues(carrier), focused.cues(sources))
        with self.assertRaisesRegex(ValueError, 'consistency'):
            focused.check_candidate(carrier, sources)
        focused.check_candidate(document(SOURCES, (reply, *REPLIES[1:])), SOURCES)
        focused.check_candidate(document(sources, ('平面图能帮助辨认方向。', *REPLIES[1:])), sources)

    def test_repeated_leads_count_only_replies_and_require_a_strict_majority(self):
        replies = tuple('如果方便，' + item for item in REPLIES)
        focused.check_candidate(document(SOURCES, replies[:4] + REPLIES[4:]), SOURCES)
        repeated = replies[:4] + ('“如果方便”，' + REPLIES[4],) + REPLIES[5:]
        self.assertEqual(focused.review_replies(QUESTIONS, repeated),
                         tuple((i, 'repeated-lead') for i in range(1, 6)))
        with self.assertRaisesRegex(ValueError, 'repetition'):
            focused.check_candidate(document(SOURCES, repeated), SOURCES)

    def test_cold_receiver_authenticates_the_protected_background_and_question(self):
        base = focused.predictor_fingerprint(PROFILE)
        profile = rolling.sized_profile_for(base, PARTS)
        wire = frame(SOURCES, profile, part_bytes=PARTS)
        carrier = rolling.encode_sized(SOURCES, wire, SALT, base, public_root,
                                       PublicQuestionRows(focused.cues(SOURCES)), parts=PARTS)

        def receive(text):
            model = PublicQuestionRows(focused.receiver_cues(text))
            return rolling.decode_sized(text, base, public_root, model, verify, parts=PARTS)

        self.assertEqual(receive(carrier), PAYLOAD)
        for original, replacement in (('14:20', '14:30'), ('北馆', '南馆'), ('郑老师', '王老师'),
                                      ('十张纸', '百张纸'), ('example.org/a', 'example.org/b')):
            with self.subTest(original=original), self.assertRaisesRegex(ValueError, 'authentication failed'):
                receive(carrier.replace(original, replacement))
        with self.assertRaises(ValueError):
            receive(carrier.replace(QUESTIONS[0], '如何准备练习？'))
