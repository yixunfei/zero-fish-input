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

    def test_control_pilot_keeps_rejected_sends_and_expired_controls_out_of_pairs(self):
        sources = []
        seen = []

        def invoke(role, data):
            if role == 'reader':
                return b'a', 2, b'rows'
            source = data[21:]
            sources.append(source)
            if len(sources) == 1:
                raise fresh.TrialRejected(4, 5)
            carrier = b'\n\n'.join(part + b'\n\n!' for part in source.split(b'\n\n'))
            return carrier, 1, b'rows'

        def compare(scene, source, carrier):
            seen.append(source)
            self.assertEqual(carrier is None, scene == 0)
            if scene == 1:
                return dict(status='expired')
            metrics = dict(chars=scene, mentions=2, review={'flag': 1}, fourgram_bp=10)
            if carrier is None:
                return dict(status='complete', ordinary=metrics)
            return dict(status='complete', ordinary=metrics, encoded=metrics)

        def sample(scene, size, group):
            return bytes(16), b'a', trials.openings(scene, 1234, group).encode()

        with patch.object(trials, 'trial', side_effect=sample) as new, redirect_stdout(io.StringIO()):
            result = fresh.run_pilot(invoke, 1, True, 'brief', control=compare)
        self.assertEqual((12, 11), (new.call_count, result['delivered']))
        self.assertEqual(sources, seen)
        summary = result['controls']
        self.assertEqual({'complete': 11, 'expired': 1}, summary['ordinary_outcomes'])
        self.assertEqual(10, summary['paired'])
        self.assertEqual(summary['ordinary'], summary['encoded'])
        self.assertEqual(dict(median_chars=6.5, mentions=20, sections=80, review={'flag': 10},
                              median_fourgram_bp=10), summary['encoded'])

    def test_no_matched_runs_report_absent_metrics_instead_of_zero_bias(self):
        result = control.summarize([dict(status='receipt_failed'),
                                    dict(status='capacity', comparison=dict(status='complete'))])
        self.assertEqual({'unverified': 1, 'complete': 1}, result['ordinary_outcomes'])
        self.assertEqual(0, result['paired'])
        self.assertIsNone(result['ordinary'])
        self.assertIsNone(result['encoded'])

    def test_interrupted_control_pilot_keeps_receipt_and_skips_already_started_scenes(self):
        def invoke(role, data):
            if role == 'reader':
                return b'a', 3, b'tables'
            source = data[21:]
            carrier = b'\n\n'.join(part + b'\n\n!' for part in source.split(b'\n\n'))
            return carrier, 2, b'tables'

        def sample(scene, size, group):
            return bytes(16), b'a', trials.openings(scene, 1234, group).encode()

        with patch.object(trials, 'trial', side_effect=sample) as new, redirect_stdout(io.StringIO()) as out:
            with self.assertRaisesRegex(RuntimeError, 'interrupted'):
                fresh.run_pilot(invoke, 1, True, 'brief', 4, control=Mock(side_effect=RuntimeError('interrupted')))
            interrupted = json.loads(out.getvalue().splitlines()[-1])
            suffix = fresh.run_pilot(invoke, 1, True, 'brief', 5, control=Mock(return_value={'status': 'expired'}))
        self.assertEqual([4, 5, 6, 7, 8, 9, 10, 11], [c.args[0] for c in new.call_args_list])
        self.assertEqual(1, interrupted['delivered'])
        self.assertEqual({'unverified': 1}, interrupted['controls']['ordinary_outcomes'])
        self.assertEqual((5, 7, 0), (suffix['first_scene'], suffix['attempted'], suffix['controls']['paired']))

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
