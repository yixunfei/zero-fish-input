from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

import sectioned_reference as sections
from fixed_topic_fixtures import COMPANION_TOPICS, TOPICS, profile_hashes
from interval_reference import TOTAL, decode_block, encode_block
from topic_continuation_reference import (
    AUTHORED_TITLE_LIMIT, CANDIDATE_LIMIT, CONTINUATION_LIMIT, PAIRED_PART_BYTES, PAIRED_TOPIC_RULES_SHA256,
    PRIMARY_RAW_CHOICES, PROMPT_STYLE, SPECIFIC, TOPIC_RULES_SHA256, WIDER_RAW_CHOICES, authored_carrier_openings,
    authored_cue, condition_row, condition_wider_row, continuation_violation, paired_openings,
    plain_prose_violation, procedural_violation, public_cue, repeated_punctuation_violation, validate_authored_openings,
)


class TestTopicContinuation(unittest.TestCase):
    def test_frozen_ancestry_matches_the_fixed_topic_rules(self):
        hashes = profile_hashes(CANDIDATE_LIMIT, CONTINUATION_LIMIT, PROMPT_STYLE, SPECIFIC, PAIRED_PART_BYTES)
        self.assertEqual(hashes, (TOPIC_RULES_SHA256, PAIRED_TOPIC_RULES_SHA256))

    def test_mandarin_receiver_loads_without_calibration_text(self):
        # This test process already imported the calibration fixtures.
        # Run the actual reader imports in isolation with only a visible surface on stdin.
        modules = ('interval_reference', 'sectioned_reference', 'model_interval_rows', 'rolling_section_reference',
                   'topic_continuation_reference', 'mandarin_source_reference')
        openings = paired_openings(tuple(f'{title}\n仅使用这里的内容。' for title in TOPICS))
        surface = '\n\n'.join(opening + '\n\n可以先查看周围的情况。' for opening in openings)
        with TemporaryDirectory() as directory:
            for module in modules:
                data = Path(__file__).with_name(module + '.py').read_bytes()
                for opening in openings:
                    self.assertNotIn(opening.split('\n')[1].encode(), data)
                    self.assertNotIn(opening.split('\n')[0].encode(), data)
                (Path(directory) / (module + '.py')).write_bytes(data)
            check = """
import sys
sys.path.insert(0, '.')
import mandarin_source_reference as source
import rolling_section_reference as rolling
openings = source.authored_carrier_openings(sys.stdin.buffer.read().decode('utf-8'))
for opening in openings:
    source.source_cue(opening)
    source.source_guard(opening)
base = source.predictor_fingerprint(bytes.fromhex('8fd655b82d968992a5e69b769c90e651c069b9a011a39b43ed01566fbd5ce57c'))
print(rolling.sized_profile_for(base, source.PAIRED_PART_BYTES).hex())
"""
            result = subprocess.run([sys.executable, '-I', '-S', '-B', '-c', check], cwd=directory,
                                    input=surface.encode(), stdout=subprocess.PIPE, check=True, timeout=15)
        self.assertEqual(result.stdout.strip(), b'd8f9def33838cfcc21ac143e8b577da245f9d96ce2ad6614547fdde384f78a7e')

    def test_authored_titles_come_from_the_carrier_and_facts_stay_out_of_the_cue(self):
        titles = ('林间鸟叫的辨别', '温室的光照和湿度', '书封纸张的纹理', '窗纸、剪纸',
                  '车间 工具标记', '雨棚的排水方向', '试种芽苗的记录', '舞台背景布的悬挂')
        openings = tuple(f'## {title}\n17号由郑葵校对。来源 https://example.org/a。' for title in titles)
        carrier = '\n\n'.join(f'{opening}\n\n可以先留意现场的情况。' for opening in openings)
        visible = authored_carrier_openings(carrier)
        self.assertEqual(visible, openings)
        for title, opening in zip(titles, visible, strict=True):
            cue = authored_cue(opening)
            self.assertEqual(cue, f'公开主题为「{title}」。说明在这一场景里可怎样观察、判断和处理。')
            self.assertNotIn('郑葵', cue)
            self.assertNotIn('example.org', cue)
            with self.assertRaises(ValueError):
                public_cue(opening, paired=True)
        changed = (visible[0].replace('17号', '18号'), *visible[1:])
        self.assertEqual(authored_cue(visible[0]), authored_cue(changed[0]))
        self.assertNotEqual(sections.envelope_context(visible, part_bytes=PAIRED_PART_BYTES),
                            sections.envelope_context(changed, part_bytes=PAIRED_PART_BYTES))

    def test_authored_title_rejects_markup_controls_and_excess_length(self):
        first = '林' * AUTHORED_TITLE_LIMIT
        self.assertIn(first, authored_cue(f'## {first}\n原稿。'))
        for heading in (first + '林', ' 展柜', '展柜 ', '展  柜', '展柜、', '展柜\t题目', '题目\u2063',
                        '展\ufe0f柜', '紧接\n## 新题', '展柜1', '展柜\u3000标签', '展柜<|im_end|>'):
            with self.subTest(heading=heading), self.assertRaises(ValueError):
                authored_cue(f'## {heading}\n原稿。')

    def test_authored_layout_rejects_duplicate_titles_and_incomplete_sections(self):
        openings = tuple(f'## {title}\n原句。' for title in '春夏秋冬晴雨风雪')
        validate_authored_openings(openings)
        with self.assertRaisesRegex(ValueError, 'distinct authored public section titles'):
            validate_authored_openings((*openings[:-1], '## 春\n更换原稿。'))
        valid_blocks = tuple(f'{opening}\n\n说明。' for opening in openings)
        for blocks in (valid_blocks[:-1], (*valid_blocks, valid_blocks[0]), (*valid_blocks[:-1], openings[-1])):
            with self.subTest(blocks=len(blocks)), self.assertRaises(ValueError):
                authored_carrier_openings('\n\n'.join(blocks))

    def test_authored_preview_uses_the_selected_profile_to_find_verbatim_sections(self):
        openings = tuple(f'## {title}\n原句。' for title in '春夏秋冬晴雨风雪')
        parts = (7, 26, 25, 26, 26, 26, 0, 26)
        blocks = tuple(f'{opening}\n\n说明。' if length else opening
                       for opening, length in zip(openings, parts, strict=True))
        carrier = '\n\n'.join(blocks)
        self.assertEqual(authored_carrier_openings(carrier, part_bytes=parts), openings)
        with self.assertRaises(ValueError):
            authored_carrier_openings(carrier)
        changed = carrier.replace(openings[6], openings[6] + '\n\n额外正文。')
        with self.assertRaisesRegex(ValueError, 'one opening paragraph'):
            authored_carrier_openings(changed, part_bytes=parts)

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

    def test_wider_row_keeps_a_legal_primary_row_and_respects_the_end_token(self):
        def tokenize(value):
            return tuple(map(ord, value.decode('utf-8')))

        def render(tokens):
            return ''.join(map(chr, tokens)).encode('utf-8')

        front = '## 展廳\n原稿。\n\n'.encode('utf-8')
        body = '可以核對'.encode('utf-8')
        prefix = tokenize(front + body)
        tokens = [ord('場'), ord('館'), *range(0xe000, 0xe000 + WIDER_RAW_CHOICES - 3), ord('門')]
        row = ('end=0', *(f'{token}={-rank}' for rank, token in enumerate(tokens)))
        result = condition_wider_row(prefix, front, body, row, tokenize, render)
        self.assertEqual(result, condition_row(prefix, front, body, row[:PRIMARY_RAW_CHOICES + 1], tokenize, render))
        self.assertNotIn(ord('門'), dict(result))
        single_primary = (row[0], f'{ord("場")}=0', f'{0xe400}=-1', *row[3:])
        self.assertEqual(condition_wider_row(prefix, front, body, single_primary, tokenize, render), ((ord('場'), TOTAL),))
        self.assertIsNone(condition_wider_row(prefix, front, body, ('end=1', *row[1:]), tokenize, render))

    def test_wider_row_recovers_only_canonical_legal_choices_and_checks_its_bound(self):
        def tokenize(value):
            if value.endswith('甲'.encode('utf-8')):
                return ()
            return tuple(map(ord, value.decode('utf-8')))

        def render(tokens):
            return ''.join(map(chr, tokens)).encode('utf-8')

        front = '## 展廳\n原稿。\n\n'.encode('utf-8')
        body = '可以核對'.encode('utf-8')
        prefix = tokenize(front + body)
        tokens = list(range(0xe000, 0xe000 + WIDER_RAW_CHOICES))
        tokens[PRIMARY_RAW_CHOICES:PRIMARY_RAW_CHOICES + 3] = list(map(ord, '3甲乙'))
        tokens[-1] = ord('丙')
        row = ('end=0', *(f'{token}={-rank}' for rank, token in enumerate(tokens)))
        self.assertIsNone(condition_row(prefix, front, body, row[:PRIMARY_RAW_CHOICES + 1], tokenize, render,
                                        allow_forced=True))
        result = condition_wider_row(prefix, front, body, row, tokenize, render)
        self.assertEqual(set(dict(result)), {ord('乙'), ord('丙')})
        self.assertEqual(sum(weight for _, weight in result), TOTAL)
        with self.assertRaisesRegex(ValueError, 'full wider native prediction row'):
            condition_wider_row(prefix, front, body, row[:-1], tokenize, render)

    def test_wider_public_row_supports_exact_interval_replay(self):
        front = '## 展廳\n原稿。\n\n'.encode('utf-8')
        tokens = list(range(0xe000, 0xe000 + WIDER_RAW_CHOICES - 4)) + list(map(ord, '甲乙丙丁'))
        raw = ('end=0', *(f'{token}={-rank}' for rank, token in enumerate(tokens)))

        def tokenize(value):
            return tuple(map(ord, value.decode('utf-8')))

        def render(tokens):
            return ''.join(map(chr, tokens)).encode('utf-8')

        def predict(prefix):
            body = render(prefix)[len(front):]
            return condition_wider_row(prefix, front, body, raw, tokenize, render)

        original = tokenize(front)
        payload = bytes(range(26))
        suffix = encode_block(payload, predict, original)
        received, used = decode_block(suffix, len(payload), predict, original)
        self.assertEqual(received, payload)
        self.assertEqual(used, len(suffix))

    def test_procedure_guard_rejects_stated_criteria_and_preserves_ways_to_find_them(self):
        unsupported = (
            '物品可以归还的条件包括：物品已整理妥当，未使用过。',
            '活动的签到资格为持有邀请函。',
            '借用条件如下，先提交证件。',
            '材料分发一律凭登记表。',
            '不允许自行领取材料。',
            '交回凭证后才可补领材料。',
            '必须先提交证明再入场。',
            '证明身份后才能办理签到手续。',
        )
        accepted = (
            '归还的实际要求可以查看场地公布的说明。',
            '可以先核对哪些信息与签到有关。',
            '借用工具时可以询问现场人员。',
            '先查看余量，再比较如何分发。',
            '领取安排发生变化时，可以向工作人员核对。',
            '可以按可查的规定了解补领方式。',
            '先了解入场路线，再决定是否需要调整。',
            '比较签到方式时应先确认各自的适用情况。',
        )
        for text in unsupported:
            with self.subTest(text=text):
                self.assertIsNone(continuation_violation(text))
                self.assertEqual(procedural_violation(text), 'asserted-procedure')
        for text in accepted:
            with self.subTest(text=text):
                self.assertIsNone(procedural_violation(text))

    def test_procedure_rule_applies_when_the_candidate_completes_a_claim(self):
        def tokenize(value):
            return tuple(map(ord, value.decode('utf-8')))

        def render(tokens):
            return ''.join(map(chr, tokens)).encode('utf-8')

        front = '## 工具归还安排\n原稿保留。\n\n'.encode('utf-8')
        body = '归还的条件包'.encode('utf-8')
        prefix = tokenize(front + body)
        row = ('end=0', f'{ord("括")}=0', f'{ord("在")}=-1', f'{ord("容")}=-2')
        before = condition_row(prefix, front, body, row, tokenize, render)
        after = condition_row(prefix, front, body, row, tokenize, render, guard=procedural_violation)
        self.assertIn(ord('括'), dict(before))
        self.assertNotIn(ord('括'), dict(after))

    def test_plain_prose_allows_paragraphs_and_blocks_specific_durations_and_formatting(self):
        self.assertIsNone(plain_prose_violation('先核对可查信息。\n\n可以适当留出等待余地。'))
        for text in ('预留约十五分钟时间。', '过半个小时再看。', '将近两刻钟。', '等十几秒。'):
            with self.subTest(text=text):
                self.assertEqual(plain_prose_violation(text), 'specific-duration')
        for text in ('文字中的**强调**。', '段落\n\n\n继续。', ' 开头有空格。', '词\ufe0f。'):
            with self.subTest(text=text):
                self.assertEqual(plain_prose_violation(text), 'plain-prose-format')

    def test_repeated_punctuation_counts_spacing_and_rejects_an_internal_run(self):
        seven = ' 」' * 7
        self.assertIsNone(repeated_punctuation_violation('正文' + seven))
        self.assertIsNone(repeated_punctuation_violation('「可以先核對……」\n\n他答道：「好。」'))
        self.assertIsNone(repeated_punctuation_violation('８８８８８８８８' + '☆' * 8))
        self.assertEqual(repeated_punctuation_violation('正文' + seven + '\u3000」仍有後文。'), 'repeated-punctuation')
        self.assertEqual(repeated_punctuation_violation('。\n' * 8), 'repeated-punctuation')


if __name__ == '__main__':
    unittest.main()
