import base64
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import readings as r


def code(value):
    return base64.b64encode(value.encode()).decode()


class PublicReadingTest(unittest.TestCase):
    def setUp(self):
        # The first question has one shared answer and two different answers.
        rows = []
        for i, model in enumerate(r.MODELS):
            for j in range(16):
                answer = 'Tea' if j == 0 and i < 2 else f'Answer {i} {j}'
                rows.append([model, r.digest(model.encode()), f'k{j}', 'REWRITE', code('Tea'), code('Tea'),
                             'c' * 64, '1000000', code(answer)])
        self.data = ''.join('\t'.join(row) + '\n' for row in rows).encode()
        plan = ''.join('\t'.join(row[2:6]) + '\n' for row in rows[:16])
        guard = patch.object(r, 'CASES', r.digest(plan.encode()))
        guard.start()
        self.addCleanup(guard.stop)
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        folder = Path(temp.name) / 'exercise'
        r.prepare(self.data, folder)
        self.mapping = json.loads((folder / 'private.json').read_bytes())
        with ZipFile(folder / 'readers.zip') as z:
            self.assertEqual(set(z.namelist()), {'说明.txt', '公开练习.txt', 'ratings.tsv'})
            for name in z.namelist():
                text = z.read(name).decode('utf-8-sig')
                self.assertTrue(all(model not in text for model in r.MODELS))
                self.assertNotIn('1000000', text)
            self.sheet = z.read('ratings.tsv').decode('utf-8-sig')

    def test_partial_scores_do_not_bias_medians(self):
        report = r.assess(self.data, self.mapping, self.sheet)
        self.assertEqual(report['unique_items'], 63)
        self.assertEqual(report['complete_questions'], 0)
        self.assertEqual(report[r.MODELS[0]]['unchanged_edits'], ['k0'])
        self.assertNotIn('k0', report[r.MODELS[0]]['literal_review'])
        self.assertIn('k0', report[r.MODELS[2]]['literal_review'])
        shared = next(c for c, indices in self.mapping['order'].items() if indices == [0, 16])
        partial = self.sheet.replace(shared + '\t-\t-\t-', shared + '\t2\t4\t照抄')
        report = r.assess(self.data, self.mapping, partial)
        self.assertEqual(report['complete_questions'], 0)
        for model in r.MODELS[:2]:
            self.assertIsNone(report[model]['median_fidelity'])
            self.assertEqual(report[model]['reported_issues'], {'k0': ['照抄']})
        full = partial.replace('\t-\t-\t-', '\t3\t5\t无')
        report = r.assess(self.data, self.mapping, full)
        self.assertEqual(report['complete_questions'], 16)
        self.assertEqual(report[r.MODELS[0]]['median_fluency'], 5)

    def test_reject_altered_run_and_incomplete_model_sets(self):
        for data in (self.data.split(b'\n', 1)[1], self.data.replace(b'k2\t', b'k5\t', 1),
                     self.data.replace(b'1000000', b'0', 1), self.data.replace(b'1000000', b'1000001', 1),
                     self.data.replace(r.MODELS[0].encode(), r.MODELS[1].encode(), 1)):
            with self.assertRaises(ValueError):
                r.assess(data, self.mapping, self.sheet)
        self.mapping['order'].popitem()
        with self.assertRaises(ValueError):
            r.assess(self.data, self.mapping, self.sheet)

    def test_reject_missing_duplicate_foreign_or_invalid_marks(self):
        lines = self.sheet.splitlines()
        for bad in (lines[:-1], lines + [lines[1]], [lines[0], 'unknown\t4\t5\t无', *lines[2:]]):
            with self.assertRaises(ValueError):
                r.assess(self.data, self.mapping, '\n'.join(bad))
        for bad in ('-\t1\t无', '6\t5\t无', '4\t2\t未列出', '1\t3\t否定,否定'):
            with self.assertRaises(ValueError):
                r.assess(self.data, self.mapping, self.sheet.replace('-\t-\t-', bad, 1))


if __name__ == '__main__':
    unittest.main()
