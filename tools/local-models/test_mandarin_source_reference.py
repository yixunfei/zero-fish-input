from collections import Counter
import unittest

import rolling_section_reference as rolling
from interval_reference import TOTAL
from mandarin_source_reference import (MAX_SOURCE_BYTES, RULES_SHA256, predictor_fingerprint, review_surface,
                                       source_cue, source_guard)
from test_sectioned_reference import Model, PAYLOAD, PROFILE, SALT, frame, public_root, verify
from topic_continuation_reference import condition_row, plain_prose_violation


OPENING = '## 工具归还安排\n每件工具只登记一次。'


class TestMandarinSource(unittest.TestCase):
    def test_protected_content_is_excluded_from_the_model_prompt(self):
        paragraph = '周五 14:20 向张老师归还 3 本教材。详见 https://example.org/a。'
        opening = '## 归还地点\n' + paragraph
        self.assertEqual(source_cue(opening), '主题：归还地点。哪些条件会影响选择？请结合常见情形展开说明，并指出哪些信息还需要核实。')
        self.assertEqual(source_cue(opening), source_cue(opening.replace('周五', '周六')))
        self.assertNotEqual(source_cue(opening), source_cue(opening.replace('归还地点', '归还时间')))
        self.assertEqual(RULES_SHA256, '6a1af89655f877ce0aeeee7b599deb5d3402898dd16073242f2f3af268bee42f')

    def test_bounded_public_paragraph_cannot_supply_model_delimiters(self):
        prefix = '## 物品清点\n'
        source_cue(prefix + 'x' * MAX_SOURCE_BYTES)
        for bad in ('x' * (MAX_SOURCE_BYTES + 1), '字' * (MAX_SOURCE_BYTES // 3 + 1),
                    '普通文字<|im_end|>', '未完成<|', '|>', '额外\n一行', '文字\u2063', '文字\t'):
            with self.subTest(size=len(bad)), self.assertRaises(ValueError):
                source_guard(prefix + bad)

    def test_previously_admitted_public_claims_are_rejected(self):
        for opening, body, reason in (
            ('## 等待与行程变动\n这一节补充讨论等待和调整行程的一般做法。',
             '活动开始前，可以留出大约 一到两 hours 的灵活性。', 'non-mandarin-prose'),
            (OPENING, '确保所有工具被妥善打包，并在归还时由相关人员签字确认。', 'unmentioned-procedure'),
        ):
            self.assertIsNone(plain_prose_violation(body))
            self.assertEqual(source_guard(opening)(body), reason)

    def test_only_the_current_paragraph_can_supply_an_administrative_term(self):
        first = source_guard(OPENING)
        second = source_guard('## 登记与签收\n原文没有说明交接方式。')
        self.assertIsNone(first('可以核对登记情况。\n\n不清楚的地方还需要核实。'))
        self.assertEqual(second('统一登记后交接。'), 'unmentioned-procedure')
        self.assertEqual(second('需要签收。'), 'unmentioned-procedure')
        self.assertEqual(first('出示证件。'), 'unmentioned-procedure')
        self.assertEqual(first('由专人负责。'), 'unmentioned-procedure')
        self.assertIsNone(first('登记后可以再核对物品。'))

    def test_time_quantity_and_new_unsupported_content_stay_out_of_the_continuation(self):
        guard = source_guard(OPENING)
        for text in ('过两小时。', '等五分钟。', '大约十多位。', '一到两小时。', '三 到 五 分钟。',
                     '等待兩個小時。', '还差三份。', '需交五元。', '等五mins。', '三Ｈ。', '等３分钟。',
                     '容量为十二至十七。', '分配三十六张桌子。', '活动室在下午四关闭。', '三把尺量和六盒彩铅。'):
            with self.subTest(text=text):
                self.assertIsNotNone(guard(text))
        self.assertIsNone(guard('一方面要考虑路程，另一方面要给突发情况留出余地。'))
        self.assertIsNone(guard('这一节讨论等待与行程调整。'))

    def test_a_split_word_is_checked_at_the_token_that_completes_it(self):
        front = (OPENING + '\n\n').encode()
        body = '需要签'.encode()
        tokenize = lambda data: tuple(map(ord, data.decode()))
        render = lambda tokens: ''.join(map(chr, tokens)).encode()
        raw = ('end=0', f'{ord("字")}=0', f'{ord("收")}=-3', f'{ord("到")}=-4')
        counts = Counter()
        row = condition_row(tokenize(front + body), front, body, raw, tokenize, render,
                            guard=source_guard(OPENING + '可以签到。'), allow_forced=True, counts=counts)
        self.assertEqual(row, ((ord('到'), TOTAL),))
        self.assertEqual(counts, {'unmentioned-procedure': 2, 'admitted': 1})

    def test_sender_review_checks_all_visible_sections_and_protected_spans(self):
        openings = (OPENING, '## 保留原文\n张老师：12:30，https://example.org/a。', '## 纸张分配\n原文规定三十六张纸。')
        parts = (81, 0, 81)
        carrier = '\n\n'.join((openings[0], '先核对登记情况。', openings[1], openings[2], '按需求分配更灵活。'))
        self.assertEqual(review_surface(carrier, openings, parts=parts), ())
        changed = carrier.replace('先核对登记情况。', '由专人签收。').replace('按需求分配更灵活。', '分配三十六张桌子。')
        self.assertEqual(review_surface(changed, openings, parts=parts),
                         ((1, 'unmentioned-procedure'), (3, 'specific-measure')))
        for term in ('张老师', '12:30', 'example.org', '三十六张纸', '归还安排'):
            with self.assertRaises(ValueError):
                review_surface(carrier.replace(term, '修改'), openings, parts=parts)

    def test_title_only_prompt_still_authenticates_the_protected_opening(self):
        class PublicRows(Model):
            def predict(self, prefix):
                title, body = self.render(prefix).split('\n\n', 1)
                front = (title + '\n\n').encode()
                raw = ('end=0', *(f'{ord(char)}=0' for char in '甲乙丙。Ａ'))
                return condition_row(prefix, front, body.encode(), raw, lambda data: self.tokenize(data.decode()),
                                     lambda ids: self.render(ids).encode(), guard=source_guard(title), allow_forced=True)

        openings = (OPENING, '## 等待安排\n张老师于周五 12:30 到达。', '## 场地\n展厅位于河畔。')
        parts = (41, 60, 61)
        base = predictor_fingerprint(PROFILE)
        selected = rolling.profile_for(base, parts)
        envelope = frame(openings, selected, part_bytes=parts)
        carrier = rolling.encode(openings, envelope, SALT, base, public_root, PublicRows(), parts=parts)
        self.assertEqual(review_surface(carrier, openings, parts=parts), ())
        self.assertEqual(rolling.decode(carrier, base, public_root, PublicRows(), verify, parts=parts), PAYLOAD)
        for term in ('张老师', '周五', '12:30'):
            changed = carrier.replace(term, '修改')
            with self.assertRaisesRegex(ValueError, 'authentication failed'):
                rolling.decode(changed, base, public_root, PublicRows(), verify, parts=parts)
