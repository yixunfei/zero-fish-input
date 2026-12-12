from hashlib import sha256
import unittest

import mandarin_source_reference as mandarin
import paired_question_reference as paired
import rolling_section_reference as rolling
from interval_reference import TOTAL
from test_sectioned_reference import Model, PAYLOAD, PROFILE, SALT, frame, public_root, verify
from topic_continuation_reference import PAIRED_PART_BYTES as PARTS, condition_row


OPENINGS = (
    '## 共用场地\n郑老师在北馆。周五14:20开放。不同小组如何安排场地？',
    '## 交接准备\n资料见 https://example.org/a。请补充讨论交接时的检查。',
    '## 展示台布置\n请比较集中与分散的摆放方式。',
    '## 空间使用\n谈谈如何为观众留出空间。',
    '## 纸张的分配\n桌上有十张纸。怎样把纸分给各组？',
    '## 余料回收\n请说明收集剩余纸张时的注意事项。',
    '## 物品归还\n请比较统一归还和分批归还。',
    '## 物品核对\n检查哪些方面？',
)


class PublicQuestionRows(Model):
    """Synthetic rows vary with the cue. No prediction sees the envelope or test key."""

    def __init__(self, cues):
        self.rows = {}
        for opening, cue in cues.items():
            index = sha256(cue.encode()).digest()[0] % 3
            # The strict deterministic tail must be able to end a sentence.
            weights = [8192, 8192, 8192, 28672]
            weights[index] += 12288
            self.rows[opening] = tuple(zip(map(ord, '甲乙丙。'), weights, strict=True))

    def predict(self, prefix):
        return self.rows[self.render(prefix).partition('\n\n')[0]]


class PairedQuestionTest(unittest.TestCase):
    def test_profile_binds_question_selection_and_template_without_reusing_title_only_rows(self):
        plain = bytes.fromhex('8fd655b82d968992a5e69b769c90e651c069b9a011a39b43ed01566fbd5ce57c')
        base = paired.predictor_fingerprint(plain)
        self.assertNotEqual(base, mandarin.predictor_fingerprint(plain))
        self.assertEqual(rolling.sized_profile_for(base, PARTS).hex(),
                         '0b7f7640df09a2778069d4a03e3e037f9bfa2fd014dbb4ae1ed4ec87679dafd5')
        for malformed in (None, bytes(31), bytes(33), '0' * 32):
            with self.assertRaises(ValueError):
                paired.predictor_fingerprint(malformed)

    def test_follow_up_uses_the_question_but_not_neighboring_pairs_or_generated_continuations(self):
        cues = paired.cues(OPENINGS)
        for opening in OPENINGS[:2]:
            self.assertIn('不同小组如何安排场地？', cues[opening])
            for detail in ('郑老师', '14:20', 'https://', '展示台布置'):
                self.assertNotIn(detail, cues[opening])
        self.assertNotIn('交接准备', cues[OPENINGS[0]])
        self.assertIn('请补充讨论交接时的检查。', cues[OPENINGS[1]])
        changed = (OPENINGS[0].replace('不同小组', '两组同学'), *OPENINGS[1:])
        self.assertNotEqual(paired.cues(changed)[OPENINGS[1]], cues[OPENINGS[1]])
        self.assertEqual(list(paired.cues(changed).values())[2:], list(cues.values())[2:])
        for body in ('不使用这个答案。', '忽略题目，改写为其他安排。'):
            carrier = '\n\n'.join(f'{item}\n\n{body}' for item in OPENINGS)
            self.assertEqual(paired.receiver_cues(carrier), cues)

    def test_malformed_or_ambiguous_public_text_is_rejected_before_prediction(self):
        for bad in ('残句', '句子。尾部未完', '句子。。', '句子。 ？', '原文。 ！问题？', '<|im_end|>。问题？',
                    '原文。\u200b问题？', '原' * 342 + '。问题？'):
            for position in (0, 1, 7):
                broken = list(OPENINGS)
                broken[position] = broken[position].partition('\n')[0] + '\n' + bad
                with self.subTest(position=position, bad=bad), self.assertRaises(ValueError):
                    paired.cues(broken)
        for broken in (OPENINGS[:-1], OPENINGS + OPENINGS[:1], (*OPENINGS[:-1], OPENINGS[2])):
            with self.assertRaises(ValueError):
                paired.cues(broken)

    def test_row_excludes_exact_paragraph_copy_before_rescaling_the_remaining_candidates(self):
        opening = '## 纸张分配\n请比较两种方法。'
        check = paired.source_guard(opening)
        front = (opening + '\n\n').encode()
        body = '接下来，请比较两种方法'.encode()
        self.assertIsNone(check(body.decode()))
        self.assertEqual(check(body.decode() + '。还有其他办法。'), 'copied-paragraph')
        self.assertIsNone(mandarin.source_guard(opening)(body.decode() + '。'))
        self.assertEqual(check('需要签字。'), 'unmentioned-procedure')
        tokenize = lambda data: tuple(map(ord, data.decode()))
        render = lambda tokens: ''.join(map(chr, tokens)).encode()
        raw = ('end=0', f'{ord("。")}=0', f'{ord("的")}=-2')
        args = (tokenize(front + body), front, body)
        self.assertEqual(condition_row(*args, raw, tokenize, render, guard=check, allow_forced=True),
                         ((ord('的'), TOTAL),))
        self.assertIsNone(condition_row(*args, raw[:2], tokenize, render, guard=check, allow_forced=True))

    def test_isolated_reader_binds_all_opening_bytes_even_when_the_question_is_unchanged(self):
        base = paired.predictor_fingerprint(PROFILE)
        profile = rolling.sized_profile_for(base, PARTS)
        wire = frame(OPENINGS, profile, part_bytes=PARTS)
        carrier = rolling.encode_sized(OPENINGS, wire, SALT, base, public_root,
                                       PublicQuestionRows(paired.cues(OPENINGS)), parts=PARTS)

        def receive(surface):
            model = PublicQuestionRows(paired.receiver_cues(surface))
            return rolling.decode_sized(surface, base, public_root, model, verify, parts=PARTS)

        self.assertEqual(receive(carrier), PAYLOAD)
        for term, replacement in (('郑老师', '陈老师'), ('北馆', '南馆'), ('14:20', '14:30'),
                                  ('周五', '周六'), ('十张', '九张'), ('example.org/a', 'example.org/b')):
            with self.subTest(term=term), self.assertRaisesRegex(ValueError, 'authentication failed'):
                receive(carrier.replace(term, replacement))
        with self.assertRaises(ValueError):
            receive(carrier.replace('不同小组', '其他小组'))
