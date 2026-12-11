from hashlib import sha256
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from authored_case_evidence import ORDINARY_SEED, REPLAY_CHECKS, assemble
from authored_source_corpus import candidates, locked_openings
from carrier_corpus_audit import corpus


PROFILE = 'a' * 64


class AuthoredCaseEvidenceTest(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.sources = self.root / 'sources'
        self.captures = self.root / 'captures'
        self.sources.mkdir()
        self.captures.mkdir()
        self.inventory = self.root / 'inventory.json'
        self.plan = self.root / 'plan.json'
        self.output = self.root / 'output'
        ids = {'bridges': ('橋樑結構研究及工地觀察', '陳若思'), 'hiring': ('公務人員訓練與甄試辦法', '陳久安')}
        index = self.sources / 'index.json'
        policy = self.root / 'source-policy.json'
        self.write(index, {'records': [self.source(name, body, author) for name, (body, author) in ids.items()],
                           'sources': {name: {'name': name, 'license': 'https://example.org/open-license',
                                              'notice': 'Synthetic public source attribution'} for name in ids}})
        self.write(policy, {'version': 1, 'splits': {'calibration': {'bridges': 'engineering'},
                                                    'holdout': {'hiring': 'staffing'}}})
        self.write(self.inventory, candidates(index, policy))
        records = [self.capture(name) for name in ids]
        self.write(self.plan, {'version': 1, 'profile': PROFILE,
                              'inventory_sha256': sha256(self.inventory.read_bytes()).hexdigest(), 'cases': records})

    @staticmethod
    def write(path, value):
        path.write_text(json.dumps(value, ensure_ascii=False), encoding='utf-8')

    def source(self, name, body, author):
        raw = '\n'.join(f'{body}{part}{body}。' for part in '甲乙丙丁戊己庚辛')
        (self.sources / f'{name}.txt').write_bytes(raw.encode('utf-8'))
        return {'id': name, 'source': name, 'source_url': f'https://example.org/{name}',
                'authors': [author], 'work_group': name}

    def capture(self, name):
        folder = self.captures / name
        (folder / 'sender').mkdir(parents=True)
        titles = [f'公開研究{part}' for part in '甲乙丙丁戊己庚辛']
        protected = locked_openings(self.inventory, self.sources, name, titles)
        (folder / 'sender/frozen-author-openings.txt').write_bytes(protected)
        self.write(folder / 'authored-titles.json', titles)
        openings = protected.decode('utf-8').rstrip('\n').split('\n\n')
        carrier_body = '附近的工作人員打開資料回頭核對。'
        ordinary_body = '現場訪談者先攤開筆記再整理資料。'
        rewrite_body = '筆記裡保存了現場觀察後的說明。'

        def document(body):
            return '\n\n'.join(f'{opening}\n\n{body}' for opening in openings).encode('utf-8')

        carrier, rewrite = document(carrier_body), document(rewrite_body)
        (folder / 'topic-carrier.txt').write_bytes(carrier)
        (folder / 'native-ordinary-rewrite.txt').write_bytes(rewrite)
        self.write(folder / 'windows-rewrite.json', {'profile': PROFILE, 'sections': 8, 'bytes': len(rewrite),
                                                    'rewrite_sha256': sha256(rewrite).hexdigest()})
        ordinary = []
        for index, opening in enumerate(openings, 1):
            text = f'{opening}\n\n{ordinary_body}'.encode('utf-8')
            filename = f'ordinary-{index}.txt'
            (folder / filename).write_bytes(text)
            ordinary.append({'seed': ORDINARY_SEED, 'case': index, 'file': filename, 'codepoints': len(ordinary_body),
                             'sha256': sha256(text).hexdigest()})
        self.write(folder / 'ordinary-controls.json', ordinary)
        receipt = {'profile': PROFILE, 'carrier_bytes': len(carrier), 'carrier_sha256': sha256(carrier).hexdigest(),
                   'envelope_bytes': 162, 'envelope_sha256': 'e' * 64,
                   'sections': [{'section': index, 'tokens': 15, 'bytes': len(carrier_body.encode('utf-8')),
                                 'row_sha256': 'f' * 64} for index in range(1, 9)]}
        self.write(folder / 'android-send.json', receipt | {'released': True})
        self.write(folder / 'windows-receive.json', receipt | dict.fromkeys(REPLAY_CHECKS, True) |
                   {'sender_openings_fixture_present': False})
        return {'id': name, 'openings_sha256': sha256(protected).hexdigest(), 'sender': 'android',
                'receiver': 'windows', 'rewrite': 'windows'}

    def assemble(self):
        return assemble(self.inventory, self.sources, self.captures, self.plan, self.output)

    def test_complete_capture_stages_separate_source_splits(self):
        result = self.assemble()
        self.assertTrue(result['complete_plan'])
        self.assertEqual({row['id'] for row in result['ready']}, {'bridges', 'hiring'})
        manifest, _ = corpus(self.output / 'manifest.json')
        self.assertEqual(len(manifest['cases']), 2)
        self.assertEqual(len(list((self.output / 'calibration').glob('bridges-*.txt'))), 3)
        self.assertEqual(len(list((self.output / 'holdout').glob('hiring-*.txt'))), 3)
        self.assertFalse((self.output / 'calibration/hiring-carrier.txt').exists())

    def test_missing_replay_leaves_the_locked_cohort_pending(self):
        (self.captures / 'hiring/windows-receive.json').unlink()
        result = self.assemble()
        self.assertFalse(result['complete_plan'])
        self.assertEqual(result['pending'], [{'id': 'hiring', 'missing': 'windows-receive.json'}])
        self.assertFalse((self.output / 'manifest.json').exists())

    def test_protected_bytes_and_receiver_negative_cases_must_match(self):
        path = self.captures / 'hiring/windows-receive.json'
        receiver = json.loads(path.read_bytes())
        self.write(path, receiver | {'changed_fact_reached_authentication_with_original_ciphertext_and_failed': False})
        plan = json.loads(self.plan.read_bytes())
        plan['cases'][0]['openings_sha256'] = 'b' * 64
        self.write(self.plan, plan)
        result = self.assemble()
        self.assertFalse(result['complete_plan'])
        self.assertEqual(len(result['rejected']), 2)
        self.assertIn('locked public source', result['rejected'][0]['reason'])
        self.assertIn('Independent replay evidence', result['rejected'][1]['reason'])

    def _source_conditioned_receipts(self):
        for name in ('bridges', 'hiring'):
            path = self.captures / name / 'windows-receive.json'
            receiver = json.loads(path.read_bytes())
            receiver.update(changed_fact_reached_authentication_with_original_ciphertext_and_failed=False,
                            changed_fact_changed_model_input=True, changed_fact_rejected_without_plaintext=True,
                            receiver_fixture_inputs=['topic-carrier.txt'])
            self.write(path, receiver)

    def test_source_conditioned_case_plan_accepts_rejection_during_replay(self):
        self._source_conditioned_receipts()
        plan = json.loads(self.plan.read_bytes()) | {'fact_challenge': 'source-conditioned'}
        self.write(self.plan, plan)
        result = self.assemble()
        self.assertTrue(result['complete_plan'])
        self.assertEqual(result['fact_challenge'], 'source-conditioned')
        self.assertTrue((self.output / 'manifest.json').is_file())

    def test_original_case_plan_requires_rejection_at_authentication(self):
        self._source_conditioned_receipts()
        result = self.assemble()
        self.assertFalse(result['complete_plan'])
        self.assertEqual(len(result['rejected']), 2)
        self.assertFalse((self.output / 'manifest.json').exists())

    def test_source_conditioned_plan_requires_changed_model_input_and_no_plaintext(self):
        self._source_conditioned_receipts()
        plan = json.loads(self.plan.read_bytes()) | {'fact_challenge': 'source-conditioned'}
        self.write(self.plan, plan)
        for name, field in (('bridges', 'changed_fact_changed_model_input'),
                            ('hiring', 'changed_fact_rejected_without_plaintext')):
            path = self.captures / name / 'windows-receive.json'
            receiver = json.loads(path.read_bytes())
            self.write(path, receiver | {field: False})
        result = self.assemble()
        self.assertFalse(result['complete_plan'])
        self.assertEqual(len(result['rejected']), 2)
        self.assertFalse((self.output / 'manifest.json').exists())

    def test_unknown_fact_challenge_fails_before_staging_a_cohort(self):
        plan = json.loads(self.plan.read_bytes()) | {'fact_challenge': ['source-conditioned']}
        self.write(self.plan, plan)
        with self.assertRaisesRegex(ValueError, 'Unknown protected fact challenge'):
            self.assemble()
        self.assertFalse(self.output.exists())

    def test_source_conditioned_receiver_must_record_only_the_carrier_fixture(self):
        self._source_conditioned_receipts()
        plan = json.loads(self.plan.read_bytes()) | {'fact_challenge': 'source-conditioned'}
        self.write(self.plan, plan)
        unexpected = {'bridges': None, 'hiring': ['topic-carrier.txt', 'source.txt']}
        for name, inputs in unexpected.items():
            path = self.captures / name / 'windows-receive.json'
            receiver = json.loads(path.read_bytes())
            receiver.pop('receiver_fixture_inputs')
            if inputs is not None:
                receiver['receiver_fixture_inputs'] = inputs
            self.write(path, receiver)
        result = self.assemble()
        self.assertFalse(result['complete_plan'])
        self.assertEqual(len(result['rejected']), 2)
        self.assertTrue(all('sole fixture input' in row['reason'] for row in result['rejected']))
        self.assertFalse((self.output / 'manifest.json').exists())


if __name__ == '__main__':
    unittest.main()
