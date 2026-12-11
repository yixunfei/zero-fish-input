import unittest

import sectioned_reference as sections
from interval_reference import TOTAL
from topic_continuation_reference import (
    COMPANION_TOPICS, TOPICS, condition_row, continuation_violation, paired_openings, public_cue,
)


class TestTopicContinuation(unittest.TestCase):
    def test_paired_public_topics_can_be_reconstructed_from_the_authored_openings(self):
        openings = tuple(f'{heading}\n各项公开条件按原稿保存。' for heading in TOPICS)
        paired = paired_openings(openings)
        self.assertEqual(paired[::2], openings)
        for opening, (companion, cue) in zip(paired[1::2], COMPANION_TOPICS, strict=True):
            self.assertEqual(opening, companion)
            self.assertEqual(public_cue(opening, paired=True), cue)
            with self.assertRaises(ValueError):
                public_cue(opening)
            with self.assertRaises(ValueError):
                public_cue(companion + '增添公开条件。', paired=True)
        with self.assertRaises(ValueError):
            paired_openings(tuple(reversed(openings)))

    def test_changed_facts_leave_topic_identical_but_change_the_authenticated_opening(self):
        titles = ('河畔图书馆活动时间', '工作室物料分发', '展厅签到路线', '工具归还安排')
        original = tuple(f'## {title}\n本周五上午十点由林岚负责。说明见 https://example.org/a。' for title in titles)
        changed = (original[0].replace('上午十点', '下午三点'), *original[1:])
        for opening in original:
            cue = public_cue(opening)
            self.assertNotIn('林岚', cue)
            self.assertNotIn('上午十点', cue)
            self.assertNotIn('example.org', cue)
        self.assertEqual(public_cue(original[0]), public_cue(changed[0]))
        self.assertNotEqual(sections.envelope_context(original), sections.envelope_context(changed))
        with self.assertRaisesRegex(ValueError, 'matching public topic'):
            public_cue('## 自定义标题\n仍然试图沿用当前配置。')

    def test_blocks_known_unsupported_details_and_preserves_qualitative_prose(self):
        accepted = '一方面要比较等待成本。另一方面可以留出调整路线的余地。\n\n可以先核对可查的安排。'
        self.assertIsNone(continuation_violation(accepted))
        for unsupported in ('从9:00至10:00开放', '安排在下午两点', '一共四张纸', '周五开放', '从北门到东侧',
                            '归还不需要预先登记', '入口请见https://example.org', '活动时间\n### 其他说明', '隐形\u2063'):
            with self.subTest(text=unsupported):
                self.assertIsNotNone(continuation_violation(unsupported))

    def test_native_filter_uses_entire_public_body_and_requires_canonical_round_trip(self):
        def tokenize(value):
            return tuple(map(ord, value.decode('utf-8')))

        def render(tokens):
            return ''.join(map(chr, tokens)).encode('utf-8')

        front = '## 展厅签到路线\n开放日期为12月11日。\n\n'.encode('utf-8')
        body = '可以先看现场的指引，再考虑北'.encode('utf-8')
        prefix = tokenize(front + body)
        row = ('end=0', *(f'{ord(letter)}={i - 4}' for i, letter in enumerate('面向门3')))
        result = condition_row(prefix, front, body, row, tokenize, render)
        self.assertEqual({token for token, _ in result}, set(map(ord, '面向')))
        self.assertEqual(sum(weight for _, weight in result), TOTAL)
        self.assertIsNone(condition_row(prefix, front, body, ('end=1',), tokenize, render))
        self.assertIsNone(condition_row(prefix, front, body, row, lambda _: (), render))


if __name__ == '__main__':
    unittest.main()
