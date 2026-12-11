from hashlib import sha256
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from authored_source_corpus import SECTION_COUNT, candidates, locked_openings, source_assignment, source_spans


SOURCES = {name: {'name': name, 'license': 'https://example.org/open-license', 'notice': 'Public fixture attribution'}
           for name in ('building-research', 'public-service', 'fiction')}
POLICY = {'version': 1, 'splits': {'calibration': {'building-research': 'technical-reports'},
                                  'holdout': {'public-service': 'civil-service-reports'}}}


def body(topic):
    return '\n'.join(f'{topic}{number}{topic}。' for number in '甲乙丙丁戊己庚辛')


class TestAuthoredSourceCorpus(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.index = self.root / 'index.json'
        self.policy = self.root / 'policy.json'

    def write_inputs(self, rows, policy=POLICY):
        self.index.write_text(json.dumps({'sources': SOURCES, 'records': rows}), encoding='utf-8')
        self.policy.write_text(json.dumps(policy), encoding='utf-8')

    def work(self, name, source, author, content, *, work_group=None):
        (self.root / (name + '.txt')).write_bytes(content.encode('utf-8'))
        return {'id': name, 'authors': [author], 'title': name, 'source': source,
                'source_url': f'https://example.org/{name}', 'work_group': work_group or name}

    def test_offsets_preserve_utf8_and_ignore_incomplete_or_repeated_fragments(self):
        valid = body('展場保存的手稿記載了多種習慣').splitlines()
        original = '\n'.join(('研究題目', '很短。', '　' + valid[0], valid[0], *valid[1:-1], valid[-1][:-1] + '。」',
                              '最後一行還沒有結句'))
        raw = original.encode('utf-8')
        spans = source_spans(raw)
        self.assertEqual(len(spans), SECTION_COUNT)
        fragments = [raw[span['start_byte']:span['end_byte']] for span in spans]
        self.assertEqual([fragment.decode('utf-8') for fragment in fragments], [*valid[:-1], valid[-1] + '」'])
        self.assertEqual([span['sha256'] for span in spans], [sha256(fragment).hexdigest() for fragment in fragments])
        self.assertEqual(source_spans('\n'.join(valid[:-1]).encode('utf-8')), [])

    def test_split_requires_attribution_and_rejects_a_reused_template(self):
        reused = {'version': 1, 'splits': {'calibration': {'building-research': 'reports'},
                                         'holdout': {'public-service': 'Re-Ports'}}}
        with self.assertRaisesRegex(ValueError, 'family may not cross splits'):
            source_assignment(reused, SOURCES)
        with self.assertRaisesRegex(ValueError, 'one split and a license record'):
            source_assignment(POLICY, {'building-research': {'license': 'https://example.org'},
                                       'public-service': SOURCES['public-service']})
        with self.assertRaisesRegex(ValueError, 'publisher may not cross splits'):
            source_assignment(POLICY, SOURCES | {'building-research': SOURCES['public-service'] | {'name': 'Public Service'}})

    def test_inventory_rejects_reviewed_authors_and_normalized_duplicates(self):
        building = body('研究橋樑結構與耐久性')
        public = body('檢視行政機關公務員的聘僱制度')
        fiction = body('森林積雪將山頭覆蓋形成白色景致')
        rows = [self.work('abri-prior', 'building-research', '曾怡寧', fiction),
                self.work('abri-alias', 'building-research', '曾 怡寧', public),
                self.work('abri-keep', 'building-research', '張姿宜', building),
                self.work('exam-keep', 'public-service', '黃柏元', public),
                self.work('exam-duplicate', 'public-service', '洪雅琴', public.replace('機關', '機、關')),
                self.work('exam-past-duplicate', 'public-service', '林季虹', fiction.replace('森林', '森、林')),
                self.work('fiction-reserve', 'fiction', '蘇曉齊', fiction)]
        self.write_inputs(rows, POLICY | {'previously_reviewed': ['abri-prior']})
        report = candidates(self.index, self.policy)
        self.assertEqual(report['candidate_counts'], {'calibration': 1, 'holdout': 1})
        self.assertEqual(report['exclusions'], {'author-or-work-reused': 2, 'exact-normalized': 2})
        self.assertEqual(report['reserved_sources'], {'fiction': 1})
        self.assertEqual({row['source'] for row in report['records']}, {'building-research', 'public-service'})
        self.assertTrue(all(len(row['opening_spans']) == SECTION_COUNT for row in report['records']))
        self.assertNotIn('corpus_pairs', report)

    def test_openings_require_exact_source_and_ranges_and_use_authored_titles(self):
        building = body('研究橋樑結構與耐久性')
        public = body('檢視行政機關公務員的聘僱制度')
        self.write_inputs([self.work('building', 'building-research', '曾怡寧', building),
                           self.work('personnel', 'public-service', '張姿宜', public)])
        report = candidates(self.index, self.policy)
        inventory = self.root / 'inventory.json'
        inventory.write_text(json.dumps(report), encoding='utf-8')
        titles = [f'公部門研究{word}' for word in '甲乙丙丁戊己庚辛']
        raw = locked_openings(inventory, self.root, 'personnel', titles)
        expected = '\n\n'.join(f'## {title}\n{part}' for title, part in zip(titles, public.splitlines(), strict=True))
        self.assertEqual(raw, (expected + '\n').encode('utf-8'))
        with self.assertRaisesRegex(ValueError, 'distinct authored public section titles'):
            locked_openings(inventory, self.root, 'personnel', [titles[0], *titles[:-1]])
        row = next(row for row in report['records'] if row['id'] == 'personnel')
        row['opening_spans'][0]['start_byte'] += 3
        inventory.write_text(json.dumps(report), encoding='utf-8')
        with self.assertRaisesRegex(ValueError, 'source ranges differ'):
            locked_openings(inventory, self.root, 'personnel', titles)
        (self.root / 'personnel.txt').write_bytes(public.replace('檢視', '觀察').encode('utf-8'))
        with self.assertRaisesRegex(ValueError, 'source text differs'):
            locked_openings(inventory, self.root, 'personnel', titles)


if __name__ == '__main__':
    unittest.main()
