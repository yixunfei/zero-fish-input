from hashlib import sha256
import unittest

import mandarin_fact_probe as probe
from mandarin_source_reference import review_claims


class MandarinFactProbeTest(unittest.TestCase):
    def setUp(self):
        self.records = []
        self.prompts = []
        for key, text in probe.prompts():
            _, kind, order = key
            index = int(kind in ('altered', 'reversed'))
            self.prompts.append(text)
            self.records.append(dict(key=list(key), sha256=sha256(text.encode()).hexdigest(), label=order[index]))

    def test_only_the_evidence_or_answer_changes_in_each_public_pair(self):
        self.assertEqual(len(set(self.prompts)), 64)
        self.assertEqual(sha256(''.join(self.prompts).encode()).hexdigest(),
                         '4628212176e3ddf62eb2be6d27926e9f6219f2905a65553222f3f67850bc082f')
        cases = {(i, k): (s, a) for i, k, s, a in probe.cases()}
        for i in range(1, 9):
            self.assertEqual(cases[i, 'supported'][0], cases[i, 'altered'][0])
            self.assertNotEqual(cases[i, 'supported'][1], cases[i, 'altered'][1])
        for i in probe.SWAPS:
            self.assertEqual(cases[i, 'original'][1], cases[i, 'reversed'][1])
            self.assertNotEqual(cases[i, 'original'][0], cases[i, 'reversed'][0])
        result = probe.assess(self.records)
        self.assertEqual(result['supported_pairs_correct'], list(range(1, 9)))
        self.assertEqual(result['original_pairs_correct'], [1, 3, 5, 7])

    def test_unstable_and_missing_decisions_are_never_scored_as_detection(self):
        for label in ('A', 'B', '?'):
            result = probe.assess(dict(record, label=label) for record in self.records)
            self.assertEqual(result['altered']['uncertain'], list(range(1, 9)))
            self.assertFalse(result['original_pairs_correct'])
        yes = probe.assess(dict(r, label=r['key'][2][0]) for r in self.records)
        self.assertEqual(yes['reversed']['agrees'], [1, 3, 5, 7])
        self.assertFalse(yes['supported_pairs_correct'])

    def test_incomplete_misbound_or_invalid_results_are_rejected(self):
        first = self.records[0]
        for records in (self.records[1:], self.records[:-1], self.records + [first],
                        self.records[:1] + self.records[:-1]):
            with self.assertRaises(ValueError):
                probe.assess(records)
        for edit in (dict(label='AB'), dict(sha256='0' * 64), dict(key=[True, 'supported', 'AB']), dict(extra=1)):
            with self.assertRaises(ValueError):
                probe.assess([dict(first, **edit), *self.records[1:]])

    def test_sender_flags_rule_and_guarantee_edits_without_a_model_verdict(self):
        flagged = {}
        for i, kind, source, answer in probe.cases():
            if kind != 'generated':
                reasons = tuple(review_claims('## 标题\n' + source, answer))
                if reasons:
                    flagged[i, kind] = reasons
        self.assertEqual(flagged, {(2, 'altered'): ('new-rule',), (6, 'altered'): ('new-assurance',),
                                   (8, 'altered'): ('new-rule',)})
