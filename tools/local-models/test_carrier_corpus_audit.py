from hashlib import sha256
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from carrier_corpus_audit import evaluate, plan, proportion, surface_scores


PROFILE = 'a' * 64
CARRIER = '窗外有石桥，树枝轻轻摇动。'
ORDINARY = '岸旁立着一排树；风从枝叶间穿过。'
REWRITE = '风吹过石桥，河面上起了微波。'


class TestCarrierCorpusAudit(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.manifest = self.root / 'manifest.json'

    def pair(self, split, source, theme, suffix, *, opening=None, ordinary=ORDINARY):
        case = {'split': split, 'id': split, 'source_group': source, 'template_group': theme,
                'payload_bytes': 25, 'envelope_bytes': 162}
        payloads = {}
        for role, text in (('carrier', CARRIER), ('ordinary', ordinary), ('rewrite', REWRITE)):
            front = opening or source
            doc = '\n\n'.join(f'## 练习{index}\n公开说明{front}。\n\n{text}{suffix}。' for index in range(4))
            name = f'{split}-{role}.txt'
            raw = doc.encode('utf-8')
            case[role] = {'name': name, 'sha256': sha256(raw).hexdigest()}
            payloads[name] = raw
        return case, payloads

    def write_manifest(self, *cases):
        self.manifest.write_text(json.dumps({'version': 1, 'profile': PROFILE, 'language': 'zh', 'cases': cases}),
                                 encoding='utf-8')

    def write_files(self, payloads):
        for name, raw in payloads.items():
            (self.root / name).write_bytes(raw)

    def test_calibration_reads_only_its_split_and_reports_rewrite_separately(self):
        calibration, files = self.pair('calibration', '甲', '草图', '日光清亮')
        holdout, held_files = self.pair('holdout', '乙', '插图', '空气清新')
        self.write_manifest(calibration, holdout)
        self.write_files(files)
        frozen = plan(self.manifest, self.root)
        self.assertEqual(frozen['selected_detector'], 'comma_stop_only')
        self.write_files(held_files)
        report = evaluate(self.manifest, self.root, frozen)
        values = report['holdout_rates']['comma_stop_only']
        self.assertEqual([values[role]['count'] for role in ('carrier', 'ordinary', 'rewrite')], [1, 0, 1])
        self.assertFalse(report['enough_pairs'])
        self.assertFalse(report['selected_operating_point_within_limits'])
        self.assertEqual(report['holdout'][0]['envelope_bytes'], 162)
        self.assertEqual(report['holdout'][0]['payload_bytes'], 25)
        self.assertGreater(values['ordinary']['wilson_95'][1], .5)

    def test_reject_source_or_template_overlap_and_unlocked_corpus(self):
        calibration, files = self.pair('calibration', '甲', '草图', '日光清亮')
        for source, theme in (('甲', '插图'), ('乙', '草图')):
            holdout, _ = self.pair('holdout', source, theme, '空气清新')
            self.write_manifest(calibration, holdout)
            with self.assertRaisesRegex(ValueError, 'may not cross splits'):
                plan(self.manifest, self.root)
        holdout, held_files = self.pair('holdout', '乙', '插图', '空气清新')
        self.write_manifest(calibration, holdout)
        self.write_files(files | held_files)
        frozen = plan(self.manifest, self.root)
        with self.manifest.open('a', encoding='utf-8') as stream:
            stream.write('\n')
        with self.assertRaisesRegex(ValueError, 'exact corpus'):
            evaluate(self.manifest, self.root, frozen)

    def test_reject_reused_opening_and_unmatched_body_length(self):
        calibration, files = self.pair('calibration', '甲', '草图', '日光清亮', opening='一')
        holdout, held_files = self.pair('holdout', '乙', '插图', '空气清新', opening='一')
        self.write_manifest(calibration, holdout)
        self.write_files(files | held_files)
        with self.assertRaisesRegex(ValueError, 'document is reused'):
            evaluate(self.manifest, self.root, plan(self.manifest, self.root))
        holdout, held_files = self.pair('holdout', '乙', '插图', '空气清新', ordinary=ORDINARY * 4)
        self.write_manifest(calibration, holdout)
        self.write_files(held_files)
        with self.assertRaisesRegex(ValueError, 'match total body length'):
            evaluate(self.manifest, self.root, plan(self.manifest, self.root))

    def test_markers_invisible_selectors_and_mixed_identifier_are_measured_separately(self):
        for marker in ('\u2063\u2060\u2063', '\u2063\u2061\u2063', '[ZIS1', '[ZIM1', '[ZIM2'):
            self.assertEqual(surface_scores(marker + CARRIER, (CARRIER,))['exact_marker'], 1)
        for char in ('\u200d', '\ufe0f', '\U000e0100'):
            scores = surface_scores(CARRIER + char, (CARRIER,))
            self.assertEqual((scores['exact_marker'], scores['invisible_character']), (0, 1))
        for identifier in ('Urаl', 'A２'):
            self.assertEqual(surface_scores(identifier + '。', (CARRIER,))['confusable_identifier'], 1)
        self.assertEqual(surface_scores('中文 A［图］', (CARRIER,))['confusable_identifier'], 0)
        self.assertEqual(proportion(0, 1_000)['count'], 0)
        self.assertLess(proportion(0, 1_000)['wilson_95'][1], .01)


if __name__ == '__main__':
    unittest.main()
