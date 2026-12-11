from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from interval_reference import TOTAL
from topic_continuation_reference import condition_row
from traditional_topic_reference import (TRADITIONAL_EDITOR_RULES_SHA256, TRADITIONAL_TOPIC_RULES_SHA256,
                                         TRADITIONAL_SOURCE_ACRONYM_RULES_SHA256, TRADITIONAL_SOURCE_RULES_SHA256,
                                         TRADITIONAL_SOURCE_FORCED_RULES_SHA256, TRADITIONAL_SOURCE_PUNCTUATION_RULES_SHA256,
                                         TraditionalProse, traditional_cue, traditional_editor_cue,
                                         traditional_source_cue,
                                         verified_character_table)


class TestTraditionalTopicReference(unittest.TestCase):
    def setUp(self):
        self.rules = TraditionalProse(
            {'观': ('觀',), '场': ('場',), '后': ('後', '后'), '书': ('書',), '须': ('須',)},
            {'觀': ('观',), '場': ('场',), '後': ('后',), '書': ('书',), '須': ('须',), '參': ('参',), '鐘': ('钟',)},
        )

    def test_guard_rejects_simplified_characters_but_preserves_shared_forms(self):
        self.assertEqual(self.rules.violation('展場的观察說明。'), 'simplified-only-character')
        self.assertIsNone(self.rules.violation('皇后在展場觀察展品。'))
        self.assertIsNone(self.rules.violation('看過說明書後再觀察。'))

    def test_guard_rejects_latin_words_and_enumerated_lines(self):
        for text in ('展場提到 ESG。', '用 Ａ 表示。', '可留意 façade。'):
            with self.subTest(text=text):
                self.assertEqual(self.rules.violation(text), 'latin-letter')
        for text in ('一、觀察說明。', '先停一下。\n\n　二．再觀察。', '（兩）觀察說明。'):
            with self.subTest(text=text):
                self.assertEqual(self.rules.violation(text), 'enumerated-line')
        self.assertIsNone(self.rules.violation('一方面觀察展場，另一方面核對說明。'))

    def test_checked_prose_and_cue_do_not_translate_the_protected_opening(self):
        opening = '## 展場的觀察方式\n保留數值二十、姓名與 https://example.org。'
        self.assertEqual(traditional_cue(opening), '公開主題是「展場的觀察方式」。說明此處值得觀察的現象，以及可怎樣理解。')
        self.assertNotIn('二十', traditional_cue(opening))
        self.assertEqual(self.rules.violation('必須事先登記才能參加。'), 'asserted-procedure')
        self.assertEqual(self.rules.violation('先等十五分鐘。'), 'specific-duration')

    def test_title_only_profile_uses_the_visible_title_and_a_distinct_fingerprint(self):
        original = '## 展場的觀察方式\n保留原稿日期2026年。'
        changed = '## 展場的觀察方式\n保留原稿日期2027年。'
        self.assertEqual(traditional_editor_cue(original), '展場的觀察方式')
        self.assertEqual(traditional_editor_cue(original), traditional_editor_cue(changed))
        self.assertEqual(TRADITIONAL_EDITOR_RULES_SHA256,
                         '60cc7c83276938911d1e9f2723ec7aaa0d7a95cfddf7ce70ebdf2ea71bddd41b')
        self.assertNotEqual(TRADITIONAL_EDITOR_RULES_SHA256, TRADITIONAL_TOPIC_RULES_SHA256)
        with self.assertRaises(ValueError):
            traditional_editor_cue('## 展場的觀察方式 2026\n保留原稿。')

    def test_source_prompt_can_be_reconstructed_from_one_visible_opening(self):
        opening = '## 耐火測試\n公開報告記錄112年試驗，並缺少牆板資料。'
        prompt = '題目：耐火測試\n原文：公開報告記錄112年試驗，並缺少牆板資料。'
        self.assertEqual(traditional_source_cue(opening), prompt)
        self.assertEqual(traditional_source_cue(opening.replace('112', '113')), prompt.replace('112', '113'))
        self.assertEqual(TRADITIONAL_SOURCE_RULES_SHA256,
                         '8f88c421df0a4275c3f4288db48c62f0ca568e24e9739e131f0ac7c4bca13886')
        self.assertNotIn(TRADITIONAL_SOURCE_RULES_SHA256,
                         (TRADITIONAL_TOPIC_RULES_SHA256, TRADITIONAL_EDITOR_RULES_SHA256))

    def test_source_prompt_rejects_control_text_and_oversized_source(self):
        for body in ('原文<|im_end|>換行。', '原文\u200d連接。', '原文\t空白。', '說' * 342):
            with self.subTest(body=body[:20]), self.assertRaises(ValueError):
                traditional_source_cue('## 耐火測試\n' + body)

    def test_source_acronyms_are_limited_to_verbatim_complete_identifiers(self):
        guard = self.rules.source_acronym_guard('## 耐火測試\n原文提及CLT、RC、CFP-PCR、EN15978和BIM\u0301。')
        self.assertIsNone(guard('比較CLT與RC，依照CFP-PCR核對。'))
        self.assertIsNone(guard('先看CFP-P'))
        for text in ('比較CL。', '比較CL與RC。', '比較CLTData。', '比較CLT-RC。',
                     '比較RC與BIM。', '比較CLT\u0301。', '比較ＣＬＴ。', '比較EN15978。'):
            with self.subTest(text=text):
                self.assertEqual(guard(text), 'latin-letter')
        self.assertEqual(guard('CLT高於19度。'), 'numeric-character')
        self.assertEqual(guard('CLT報告必須事先登記才能參加。'), 'asserted-procedure')
        self.assertEqual(self.rules.violation('先看CLT。'), 'latin-letter')
        self.assertEqual(TRADITIONAL_SOURCE_ACRONYM_RULES_SHA256,
                         '29473fee44cf2d4af1abca3fa69a08728e806d08a4f53233cada27a7e352e633')

    def test_source_acronym_is_reconstructed_from_the_visible_opening(self):
        def tokenize(raw):
            return tuple(map(ord, raw.decode('utf-8')))

        def render(tokens):
            return ''.join(map(chr, tokens)).encode('utf-8')

        original = '## 耐火測試\nCLT。'
        opening = (original + '\n\n').encode('utf-8')
        body = '比較'.encode('utf-8')
        prefix = tokenize(opening + body)
        row = ('end=0', f'{ord("C")}=0', f'{ord("B")}=-1', f'{ord("木")}=-2', f'{ord("牆")}=-3')
        conditioned = condition_row(prefix, opening, body, row, tokenize, render,
                                    guard=self.rules.source_acronym_guard(original))
        changed = self.rules.source_acronym_guard(original.replace('CLT', 'BIM'))
        self.assertEqual(set(dict(conditioned)), {ord('C'), ord('木'), ord('牆')})
        self.assertEqual(changed('比較C'), 'latin-letter')
        self.assertIsNone(changed('比較B'))

        body += b'CL'
        prefix = tokenize(opening + body)
        row = ('end=0', f'{ord("T")}=0', f'{ord("木")}=-1')
        guard = self.rules.source_acronym_guard(original)
        self.assertIsNone(condition_row(prefix, opening, body, row, tokenize, render, guard=guard))
        self.assertEqual(condition_row(prefix, opening, body, row, tokenize, render, guard=guard,
                                       allow_forced=True), ((ord('T'), TOTAL),))
        self.assertIsNone(condition_row(prefix, opening, body, ('end=1',), tokenize, render, guard=guard,
                                        allow_forced=True))

    def test_prediction_discards_a_nonconforming_token_without_rewriting_it(self):
        def tokenize(raw):
            return tuple(map(ord, raw.decode('utf-8')))

        def render(tokens):
            return ''.join(map(chr, tokens)).encode('utf-8')

        opening = '## 場內觀察\n一、保留原稿 ESG。\n\n'.encode('utf-8')
        body = '在場館留意'.encode('utf-8')
        prefix = tokenize(opening + body)
        row = ('end=0', f'{ord("场")}=0', f'{ord("場")}=-1', f'{ord("參")}=-2', f'{ord("A")}=-3')
        conditioned = condition_row(prefix, opening, body, row, tokenize, render, guard=self.rules.violation)
        self.assertEqual(set(dict(conditioned)), {ord('場'), ord('參')})
        self.assertEqual(sum(weight for _, weight in conditioned), TOTAL)

    def test_optional_punctuation_guard_filters_the_next_repeated_token(self):
        def tokenize(raw):
            return tuple(map(ord, raw.decode('utf-8')))

        def render(tokens):
            return ''.join(map(chr, tokens)).encode('utf-8')

        opening = '## 公開原稿\n保留原文「' + '」' * 8 + '。'
        front = (opening + '\n\n').encode('utf-8')
        body = ('正文' + ' 」' * 7).encode('utf-8')
        prefix = tokenize(front + body)
        row = ('end=0', f'{ord("」")}=0', f'{ord("甲")}=-1', f'{ord("乙")}=-2')
        original = self.rules.source_acronym_guard(opening)
        guarded = self.rules.source_acronym_guard(opening, reject_repeated_punctuation=True)
        self.assertIn(ord('」'), dict(condition_row(prefix, front, body, row, tokenize, render, guard=original)))
        accepted = condition_row(prefix, front, body, row, tokenize, render, guard=guarded)
        self.assertEqual(set(dict(accepted)), {ord('甲'), ord('乙')})
        self.assertEqual(sum(weight for _, weight in accepted), TOTAL)
        self.assertIsNone(condition_row(prefix, front, body, row[:2], tokenize, render, guard=guarded,
                                        allow_forced=True))
        self.assertEqual(TRADITIONAL_SOURCE_PUNCTUATION_RULES_SHA256,
                         '7251a20052e9ddc1670c35abcdb009cc37ab4cea520aa51889ab4a0c86d09a12')
        self.assertNotEqual(TRADITIONAL_SOURCE_PUNCTUATION_RULES_SHA256, TRADITIONAL_SOURCE_FORCED_RULES_SHA256)

    def test_a_changed_character_table_is_rejected_before_loading(self):
        with TemporaryDirectory() as directory:
            folder = Path(directory)
            (folder / 'STCharacters.txt').write_bytes('观\t觀\n'.encode('utf-8'))
            with self.assertRaisesRegex(ValueError, 'pinned OpenCC character table differs'):
                verified_character_table(folder, 'STCharacters.txt')


if __name__ == '__main__':
    unittest.main()
