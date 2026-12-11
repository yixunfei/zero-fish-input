from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from interval_reference import TOTAL
from topic_continuation_reference import condition_row
from traditional_topic_reference import (TRADITIONAL_EDITOR_RULES_SHA256, TRADITIONAL_TOPIC_RULES_SHA256,
                                         TraditionalProse, traditional_cue, traditional_editor_cue,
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

    def test_a_changed_character_table_is_rejected_before_loading(self):
        with TemporaryDirectory() as directory:
            folder = Path(directory)
            (folder / 'STCharacters.txt').write_bytes('观\t觀\n'.encode('utf-8'))
            with self.assertRaisesRegex(ValueError, 'pinned OpenCC character table differs'):
                verified_character_table(folder, 'STCharacters.txt')


if __name__ == '__main__':
    unittest.main()
