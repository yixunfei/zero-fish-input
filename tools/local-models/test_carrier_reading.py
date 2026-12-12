from hashlib import sha256
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import carrier_corpus_audit as audit
import carrier_reading as reading
import test_carrier_corpus_audit as fixtures


class ReadingTest(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.first = self.root / 'first'
        self.second = self.root / 'second'
        self.manifest = self.root / 'manifest.json'
        self.thresholds = self.root / 'threshold-plan.json'
        cases = []
        self.by_digest = {}
        for split, source in zip(audit.SPLITS, ('甲', '乙'), strict=True):
            folder = self.root / split
            folder.mkdir()
            case, files = fixtures.TestCarrierCorpusAudit.pair(split, source, source, source, titles=fixtures.TITLES)
            for name, raw in files.items():
                (folder / name).write_bytes(raw)
            for role in audit.ROLES:
                self.by_digest[case[role]['sha256']] = (split, role)
            cases.append(case)
        self.manifest.write_bytes(reading.canonical_json({
            'version': 1, 'profile': fixtures.PROFILE, 'language': 'zh', 'layout': audit.AUTHORED_LAYOUT, 'cases': cases,
        }))
        self.thresholds.write_bytes(reading.canonical_json(audit.plan(self.manifest, self.root / 'calibration')))
        reading.prepare(self.root, self.first)

    def answers(self, packet, values):
        folder = packet / 'reading'
        sheet = folder / 'ratings.tsv'
        lines = [reading.HEADER]
        for line in sheet.read_text(encoding='utf-8').splitlines()[1:]:
            label = line.split('\t')[0]
            raw = (folder / (label + '.txt')).read_bytes()
            key = self.by_digest[sha256(raw).hexdigest()]
            lines.append(label + '\t' + values.get(key, '4\t4\t无'))
        sheet.write_bytes(('\r\n'.join(lines) + '\r\n').encode('utf-8-sig'))

    def test_packet_hides_labels_preserves_raw_text_and_never_counts_blanks_as_clear(self):
        folder = self.first / 'reading'
        samples = sorted(folder.glob('R*.txt'))
        self.assertEqual(len(samples), 6)
        self.assertEqual({sha256(f.read_bytes()).hexdigest() for f in samples}, set(self.by_digest))
        for f in samples:
            self.assertRegex(f.name, r'^R[0-9a-f]{20}\.txt$')
        self.assertEqual(len(list(folder.iterdir())), 8)
        sheet = (folder / 'ratings.tsv').read_text(encoding='utf-8')
        for item in (*audit.ROLES, *audit.SPLITS, fixtures.PROFILE):
            self.assertNotIn(item, sheet)
        result = reading.assess(self.root, [self.first])
        self.assertEqual((result['rated_documents'], result['pending_documents']), (0, 6))
        self.assertIsNone(result['splits']['holdout']['carrier']['naturalness'])
        self.assertIsNone(result['splits']['holdout']['carrier']['flagged_cases'])
        self.assertEqual(result['splits']['holdout']['carrier']['reviewed_cases'], 0)
        self.assertFalse(result['reader_independence_verified'])
        self.assertFalse(result['enough_pairs'])
        with self.assertRaises(FileExistsError):
            reading.prepare(self.root, self.first)

    def test_reversed_sheets_are_mapped_by_digest_and_partial_reviews_keep_flags(self):
        reading.prepare(self.root, self.second)
        self.answers(self.first, {('holdout', 'carrier'): '1\t2\t3-数量 5-无依据',
                                  ('calibration', 'ordinary'): '2\t3\t7-否定'})
        self.answers(self.second, {('holdout', 'carrier'): '4\t4\t无', ('holdout', 'rewrite'): '-\t-\t-'})
        result = reading.assess(self.root, [self.second, self.first])
        self.assertEqual(result['pending_documents'], 1)
        held = result['splits']['holdout']
        self.assertEqual(held['complete_cases'], 0)
        self.assertIsNone(held['ordinary']['naturalness'])
        self.assertEqual(held['carrier']['flagged_cases'], 1)
        self.assertEqual(held['rewrite']['reviewed_cases'], 1)
        self.assertEqual(result['cases'][1]['issues']['carrier'], [
            {'sheet': 1, 'section_issue': '3-数量'}, {'sheet': 1, 'section_issue': '5-无依据'}])
        self.assertEqual(result['splits']['calibration']['ordinary']['flagged_cases'], 1)
        self.answers(self.second, {('holdout', 'carrier'): '4\t4\t无'})
        complete = reading.assess(self.root, [self.first, self.second])
        self.assertEqual(complete['rated_documents'], 12)
        self.assertEqual(complete['splits']['holdout']['carrier']['naturalness'], 2.5)
        self.assertEqual(complete['splits']['holdout']['carrier']['relevance'], 3)
        self.assertEqual(complete['splits']['holdout']['ordinary']['naturalness'], 4)

    def test_duplicate_packets_mixed_labels_and_edited_prose_are_rejected(self):
        with self.assertRaises(ValueError):
            reading.assess(self.root, [self.first, self.first])
        reading.prepare(self.root, self.second)
        sheet = self.first / 'reading/ratings.tsv'
        original = sheet.read_bytes()
        lines = original.splitlines(keepends=True)
        for changed in (b''.join(lines[:-1]), b''.join(lines[:-1] + [lines[1]]),
                        (self.second / 'reading/ratings.tsv').read_bytes()):
            sheet.write_bytes(changed)
            with self.assertRaises(ValueError):
                reading.assess(self.root, [self.first])
        sheet.write_bytes(original)
        sample = next((self.first / 'reading').glob('R*.txt'))
        sample.write_bytes(sample.read_bytes() + b' ')
        with self.assertRaises(ValueError):
            reading.assess(self.root, [self.first])

    def test_malformed_answers_cannot_silently_clear_an_issue(self):
        for row in ('0 4 无', '4 6 无', '4 - 无', '5 5 0-事实', '4 3 9-跑题', '3 3 2-未知',
                    '4 4 -', '4 4', '5 5 无 1-重复', '3 3 1-数量 2-事实'):
            with self.subTest(row=row), self.assertRaises(ValueError):
                reading.rating(row.split(), 8)
        with self.assertRaises(ValueError):
            reading.rating(['1', '1', '2-数量 2-数量'], 8)
        self.assertEqual(reading.rating(['2', '1', '8-链接 1-引用'], 8)['issues'], ['8-链接', '1-引用'])

    def test_recalibration_or_changed_source_prevents_packet_reuse(self):
        plan = json.loads(self.thresholds.read_bytes())
        plan['thresholds']['fourgram_reuse'] += 1
        self.thresholds.write_bytes(reading.canonical_json(plan))
        with self.assertRaisesRegex(ValueError, 'Calibration'):
            reading.assess(self.root, [self.first])
        self.thresholds.write_bytes(reading.canonical_json(audit.plan(self.manifest, self.root / 'calibration')))
        doc = next((self.root / 'holdout').glob('*.txt'))
        doc.write_bytes(b'changed')
        with self.assertRaises(ValueError):
            reading.prepare(self.root, self.second)
        self.assertFalse(self.second.exists())
