from hashlib import sha256
import unittest

import mandarin_choice_probe as probe


class MandarinChoiceTest(unittest.TestCase):
    def setUp(self):
        self.questions = dict(probe.prompts())
        self.records = []
        # Authored answer key for the original evidence, independent of option order.
        selected = ('仍在布展', '已经收到', '必须填写', '楼外等候', '部分停用', '暂未敲定', '名额已满', '请交还样书')
        for (evidence, order, number), prompt in self.questions.items():
            other, = set(probe.CASES[number-1][1]) - {selected[number-1]}
            first, last = (other, selected[number-1]) if evidence else (selected[number-1], other)
            answer = f'“{first}”符合现状，用“{last}”容易造成误解。'
            self.records.append(dict(key=[evidence, order, number], sha256=sha256(prompt.encode()).hexdigest(),
                                     answer=answer, stop='eos'))

    def test_visible_evidence_and_option_order_change_independently(self):
        self.assertEqual(len(set(self.questions.values())), 32)
        self.assertEqual(sha256(''.join(self.questions.values()).encode()).hexdigest(),
                         '4f9595ac24a17da6e1d6c8fe6a06cd47757e990f22be08df347f22bf24fc1654')
        all_openings = []
        for evidence in (0, 1):
            for order in (0, 1):
                visible = probe.openings(evidence, order)
                all_openings.extend(visible)
                for number, opening in enumerate(visible, 1):
                    scene = probe.context.situation(opening)
                    question = probe.context.focused.question(opening)
                    self.assertIn(scene + question, self.questions[evidence, order, number])
                    self.assertNotIn(scene, self.questions[1-evidence, order, number])
                    self.assertIn(question, self.questions[1-evidence, order, number])
                    self.assertIn(scene, self.questions[evidence, 1-order, number])
                    self.assertNotIn(question, self.questions[evidence, 1-order, number])
                    self.assertNotIn('周宁', self.questions[evidence, order, number])
                    self.assertNotIn('example.org', self.questions[evidence, order, number])
        self.assertEqual(sha256(''.join(all_openings).encode()).hexdigest(),
                         'df99edc62cf3bad2c0e9485e4760779f2507ac5bf1238658e8c430fff8246d6e')
        scores = probe.assess(self.records)
        self.assertEqual(scores['literal'], 32)
        self.assertEqual(scores['first_option'], 16)
        self.assertEqual(scores['stable_literal'], list(range(1, 9)))
        self.assertTrue(all(doc['all_literal'] for doc in scores['documents']))

    def test_fixed_answers_and_option_bias_fail_the_paired_check(self):
        for strategy in ('same-words', 'first-option'):
            for record in self.records:
                _, order, number = record['key']
                first, other = probe.CASES[number-1][1]
                if strategy == 'first-option' and order == number % 2:
                    first, other = other, first
                record['answer'] = f'“{first}”合适，“{other}”不合适。'
            result = probe.assess(self.records)
            self.assertEqual(result['correct_lead'], 16)
            self.assertEqual(result['opposite_lead'], 16)
            self.assertEqual(result['first_option'], 32 if strategy == 'first-option' else 16)
            self.assertFalse(result['stable_leads'])
            self.assertFalse(result['stable_literal'])

    def test_quote_fidelity_is_distinct_from_correct_first_choice_and_completion(self):
        self.records[0]['answer'] = '“仍在布展”更合适，正式开放会让人误以为可以进馆。'
        self.records[1]['answer'] += '也可以说“已收悉”。'
        self.records[2]['answer'] += '”'
        self.records[3]['answer'] = '我认为' + self.records[3]['answer']
        self.records[4]['stop'] = 'limit'
        self.records[5]['answer'] += '\n'
        self.records[6]['answer'] = ''
        report = probe.assess(self.records)
        self.assertEqual(report['total'], 32)
        self.assertEqual(report['completed'], 31)
        self.assertEqual(report['correct_lead'], 30)
        self.assertEqual(report['unrecognized_lead'], 2)
        self.assertEqual(report['opposite_lead'], 0)
        self.assertEqual(report['both_present'], 31)
        self.assertEqual(report['exact_quotes'], 28)
        self.assertEqual(report['stable_literal'], [8])
        self.assertFalse(report['documents'][0]['surface'])

    def test_invalid_runs_cannot_drop_or_reorder_replies(self):
        for data in (self.records[:-1], self.records + self.records[:1], self.records[::-1]):
            with self.assertRaises(ValueError):
                probe.assess(data)
        for changes in (dict(key=[False, 0, 1]), dict(sha256='0'*64), dict(stop=''), dict(answer=None),
                        dict(answer='词'*6000)):
            with self.assertRaises(ValueError):
                probe.assess([dict(self.records[0], **changes), *self.records[1:]])
