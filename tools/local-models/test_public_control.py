"""Checks for the public comparison harness without a model or dictionary install."""
from contextlib import nullcontext, redirect_stdout
import io
import json
import random
import unittest
from unittest.mock import Mock, patch

from reference.art import check_prefix, control, fresh, trials


class PublicControlTest(unittest.TestCase):
    row = ['end=0'] + [f'{i}=0' for i in range(64)]
    end = ['end=1', *row[1:]]

    def setUp(self):
        self.openings = trials.openings(3, 1234, 'brief').split('\n\n')
        self.source = '\n\n'.join(self.openings).encode()
        self.body = '会场附近可以放一把椅子。'
        self.carrier = '\n\n'.join(o + '\n\n' + self.body for o in self.openings).encode()

    def test_top_24_and_natural_stop_require_full_ranked_rows(self):
        rng = random.Random(1301)
        self.assertEqual(set(range(24)), {control.sample(self.row, rng) for _ in range(512)})
        self.assertIsNone(control.sample(self.end, rng))
        for bad in (self.row[:-1], self.end[:-1], self.row + ['65=0'], self.row[:-1] + ['0=0']):
            with self.assertRaises(ValueError):
                control.sample(bad, rng)

    def test_ordinary_resets_each_visible_question_and_emits_only_scores(self):
        probe = Mock()
        probe.trusted.return_value = (1,)
        probe.tokenize.return_value = (2,)
        probe.render.return_value = self.body
        probe.raw_prediction.side_effect = [self.row, self.end] * 8
        with patch.object(control, 'stage_android', return_value=nullcontext(('abi', [], 'directory'))), \
                patch.object(control, 'open_probe', return_value=nullcontext(probe)):
            report = control.compare('serial', None, None, False, 3, self.source, self.carrier)
        self.assertEqual('complete', report['status'])
        self.assertEqual(report['ordinary'], report['encoded'])
        self.assertEqual(8, report['ordinary']['mentions'])
        self.assertNotIn(self.body, json.dumps(report, ensure_ascii=False))
        self.assertEqual([5, 6] * 8, [len(call.args[0]) for call in probe.raw_prediction.call_args_list])

    def test_incomplete_control_cannot_be_reported_as_a_pair(self):
        with patch.object(control.context, 'header', return_value=(1,)):
            probe = Mock()
            with self.assertRaisesRegex(control.Incomplete, 'expired'):
                control.ordinary(probe, self.openings, 3, 0)
            probe.raw_prediction.assert_not_called()
            probe.raw_prediction.return_value = self.end
            with self.assertRaisesRegex(control.Incomplete, 'empty'):
                control.ordinary(probe, self.openings, 3, 2**63)
            probe.raw_prediction.return_value = self.row
            with self.assertRaisesRegex(control.Incomplete, 'no_stop'):
                control.ordinary(probe, self.openings, 3, 2**63)
        for bodies in ([self.body] * 7, [''] * 8, [self.body * 1024] * 8):
            with self.assertRaises(control.Incomplete):
                control.scores(self.openings, bodies, 3)

    def test_mismatched_receipt_never_publishes_a_comparison(self):
        result = (bytes(16), b'a', self.source, self.carrier, 100, b'rows')
        output = io.StringIO()
        compare = Mock(return_value={'status': 'complete'})
        with patch.object(fresh, 'generate', return_value=result), redirect_stdout(output):
            with self.assertRaisesRegex(ValueError, 'mismatch'):
                fresh.judge(Mock(return_value=(b'b', 1, b'rows')), 3, 1, False, control=compare)
        compare.assert_called_once_with(3, self.source, self.carrier)
        self.assertNotIn('comparison', output.getvalue())

    def test_fixed_instruction_requires_exact_count_and_equal_raw_predictions(self):
        probe = Mock()
        probe.request.return_value = ['2']
        for tokens in ([], [1], [1] * 33):
            with self.assertRaises(ValueError):
                check_prefix.activate(probe, tokens)
        probe.request.assert_called_once_with('F 1')
        def inputs(_, __, group):
            return (1,), [(1, 2) if group == 'drawing' else (1,)] * 8
        with patch.object(check_prefix, 'open_probe', return_value=nullcontext(probe)), \
                patch.object(check_prefix, 'headers', side_effect=inputs), \
                patch.object(check_prefix, 'measure', side_effect=[([[self.row]], 1, None), ([[self.end]], 1, None)]):
            with self.assertRaisesRegex(ValueError, 'divergence'):
                check_prefix.compare([], 3)

    def test_matching_local_predictions_must_also_match_the_external_reference(self):
        def inputs(_, __, group):
            return (1,), [(1, 2) if group == 'drawing' else (1,)] * 8

        with patch.object(check_prefix, 'open_probe', return_value=nullcontext(Mock())), \
                patch.object(check_prefix, 'headers', side_effect=inputs), \
                patch.object(check_prefix, 'measure', return_value=([[self.row]], 1, '0' * 64)):
            with self.assertRaisesRegex(ValueError, 'reference CPU vector'):
                check_prefix.compare([], 3)
