"""The independent judge never supplies a reference answer to the reader."""
from contextlib import redirect_stdout
import hashlib
import io
import json
from pathlib import Path
import tempfile
import subprocess
import unittest
from unittest.mock import patch

import context_question_reference as context
import context_trace as trace
from reference.art import build_fresh, check_lifecycle, fresh, phrases, prepare, trials


class FreshReceiptTest(unittest.TestCase):
    def test_fresh_rules_exclude_fixture_identifiers_and_writer(self):
        rules = '\n'.join(prepare.rules(fresh=True)).encode()
        reader = rules + b'FreshReader'
        build_fresh.check_reader(reader)
        for marker in (trace.DRAWING_CARRIER, trace.BOTANICAL_CARRIER, trace.DRAWING_TRACE,
                       trace.BOTANICAL_TRACE, trace.PAYLOAD, trace.DRAWING_ENVELOPE, trace.BOTANICAL_ENVELOPE):
            for value in (marker.upper().encode(), bytes.fromhex(marker)):
                with self.assertRaises(ValueError):
                    build_fresh.check_reader(reader + value)
        for leaked in (b'FreshSender', b'FreshLifecycle', b'CompactWriter', b'PublicIntervals', b'PublicReceiver',
                       b'public calibration passphrase'):
            with self.assertRaises(ValueError):
                build_fresh.check_reader(reader + leaked)
        for invalid in (rules, b'FreshReader', b''):
            with self.assertRaises(ValueError):
                build_fresh.check_reader(invalid)

    def test_stop_report_requires_one_bounded_release_per_reason_and_successful_restart(self):
        rows = b'CANCELLED 11\nTIMEOUT 12\nLOW_MEMORY 13\nRESTARTED\n'
        self.assertEqual({'CANCELLED': 11, 'TIMEOUT': 12, 'LOW_MEMORY': 13}, check_lifecycle.verify(rows))
        for bad in (b'', rows[:-3], rows + b'\n', rows.replace(b'12', b'5001'),
                    rows.replace(b'TIMEOUT', b'CANCELLED'), rows.replace(b'CANCELLED', b'OTHER')):
            with self.assertRaises(ValueError):
                check_lifecycle.verify(bad)
        with patch.object(subprocess, 'run', return_value=subprocess.CompletedProcess([], 1, rows)), \
                self.assertRaises(RuntimeError):
            check_lifecycle.run([])

    def test_lifecycle_probe_cannot_be_built_as_a_writer_or_with_a_different_profile(self):
        for sender, short in ((True, True), (False, False)):
            with self.assertRaises(ValueError):
                build_fresh.build(None, sender, False, short, lifecycle=True)

    def test_short_profile_binds_prompt_and_has_no_frozen_fallback(self):
        self.assertEqual(build_fresh.SHORT_PROFILE, prepare.short_profile())
        short = '\n'.join(prepare.rules(fresh=True, short=True)).encode() + b'FreshReader'
        build_fresh.check_reader(short, short=True)
        self.assertIn(prepare.SHORT_STYLE.encode(), short)
        self.assertNotIn(context.STYLE.encode(), short)
        with self.assertRaises(ValueError):
            build_fresh.check_reader(short)
        with self.assertRaises(ValueError):
            build_fresh.check_reader(short + trace.DRAWING_PROFILE.encode(), short=True)
        with self.assertRaises(ValueError):
            list(prepare.rules(short=True))
        with patch.object(prepare, 'SHORT_STYLE', prepare.SHORT_STYLE + ' '):
            self.assertNotEqual(build_fresh.SHORT_PROFILE, prepare.short_profile())

    def test_section_profile_is_pinned_and_excludes_both_older_profiles(self):
        self.assertEqual(build_fresh.SECTIONED_PROFILE, prepare.sectioned_profile())
        reader = '\n'.join(prepare.rules(fresh=True, short=True, sectioned=True)).encode() + b'FreshReader'
        build_fresh.check_reader(reader, short=True, sectioned=True)
        self.assertIn(b'SECTIONED = true', reader)
        for short in (False, True):
            with self.assertRaises(ValueError):
                build_fresh.check_reader(reader, short=short)
            old = '\n'.join(prepare.rules(fresh=True, short=short)).encode() + b'FreshReader'
            for data in (old, old + reader):
                with self.assertRaises(ValueError):
                    build_fresh.check_reader(data, short=True, sectioned=True)
        with self.assertRaises(ValueError):
            list(prepare.rules(fresh=True, sectioned=True))
        with self.assertRaises(ValueError):
            build_fresh.build(None, False, False, True, lifecycle=True, sectioned=True)
        with patch.object(prepare, 'SHORT_STYLE', prepare.SHORT_STYLE + ' '):
            self.assertNotEqual(build_fresh.SECTIONED_PROFILE, prepare.sectioned_profile())

    def test_other_profile_receives_the_same_document_only_after_verified_delivery(self):
        key, payload, source = trials.trial(9, 25)
        carrier = b'\n\n'.join(section + b'\n\n!' for section in source.split(b'\n\n'))
        calls = []

        def invoke(role, data, expected=0):
            calls.append((role, data, expected))
            return (carrier if role == 'sender' else payload), 1, b'rows'

        with patch.object(trials, 'trial', return_value=(key, payload, source)), redirect_stdout(io.StringIO()):
            fresh.judge(invoke, 9, 25, False, reuse=True, mismatch=True)
        self.assertEqual(['sender', 'reader', 'mismatch'], [item[0] for item in calls])
        self.assertEqual(('mismatch', calls[1][1], 2), calls[2])

    def test_all_public_openings_follow_the_existing_visible_prompt_rules(self):
        for i in range(12):
            for group in ('drawing', 'brief', 'phrases'):
                key, payload, source = trials.trial(i, 25, group)
                self.assertEqual((16, 25), (len(key), len(payload)))
                self.assertEqual(8, len(context.cues(source.decode().split('\n\n'))))

    def test_brief_comparison_preserves_public_facts_and_shortens_each_scene(self):
        for i, (_, fact, subject) in enumerate(trials.SCENES):
            full = trials.openings(i, 1234)
            brief = trials.openings(i, 1234, 'brief')
            self.assertLess(len(brief), len(full))
            alternative = trials.openings(i, 1234, 'phrases')
            self.assertNotEqual(brief, alternative)
            for text in (full, brief, alternative):
                self.assertEqual(1, text.count(fact))
                self.assertEqual(8, text.count('1234'))
                cues = context.cues(text.split('\n\n'))
                self.assertTrue(all(subject in cue and fact not in cue for cue in cues.values()))

    def test_alternatives_are_checked_against_the_pinned_public_table(self):
        words = []
        for options in phrases.OPTIONS:
            for word, question in options:
                self.assertIn(word, question)
                words.append(word.encode() + b'\tentry\n')
        with tempfile.TemporaryDirectory() as directory:
            table = Path(directory) / 'base'
            data = b''.join(words)
            table.write_bytes(data)
            phrases.check_table(table, hashlib.sha256(data).hexdigest())
            for invalid, digest in [(data, '0' * 64), (b''.join(words[1:]), None), (data + b'x' * 4097, None)]:
                table.write_bytes(invalid)
                with self.assertRaises(ValueError):
                    phrases.check_table(table, digest or hashlib.sha256(invalid).hexdigest())
        with self.assertRaises(ValueError):
            trials.openings(0, 1234, 'unknown')

    def test_prefix_reuse_is_explicit_and_isolated_to_the_requested_role(self):
        for role in ('sender', 'reader'):
            self.assertEqual(['--workspace-prefix'], fresh.workspace_flags(True, role, role))
            self.assertEqual(['--workspace-prefix'], fresh.workspace_flags(True, 'both', role))
            self.assertEqual(['--workspace'], fresh.workspace_flags(True, None, role))
            with self.assertRaises(ValueError):
                fresh.workspace_flags(False, role, role)
        self.assertEqual(['--workspace'], fresh.workspace_flags(True, 'sender', 'reader'))
        self.assertEqual(['--workspace'], fresh.workspace_flags(True, 'both', 'mismatch'))

    def test_judge_gives_only_the_credential_and_visible_text_to_reader(self):
        key, payload, source = trials.trial(3, 25)
        carrier = b'\n\n'.join(section + '\n\n答。'.encode() for section in source.split(b'\n\n'))
        calls = []

        def invoke(role, data, expected=0):
            calls.append((role, data, expected))
            if expected:
                return b'', 1
            return (carrier if role == 'sender' else payload), 1, b'rows'

        with patch.object(trials, 'trial', return_value=(key, payload, source)), redirect_stdout(io.StringIO()):
            fresh.judge(invoke, 3, 25, True)
        self.assertEqual(('reader', key + len(carrier).to_bytes(2, 'big') + carrier, 0), calls[1])
        self.assertEqual([0, 0, 13, 3] + [2] * 8, [call[-1] for call in calls])
        self.assertEqual(9, len({data for role, data, _ in calls if role == 'reader'}))

    def test_channel_simulation_never_repairs_or_replays_unchanged_documents(self):
        key, _, source = trials.trial(0, 1)
        carrier = b'\n\n'.join(part + b'\n\n!' for part in source.split(b'\n\n'))
        calls = []
        with redirect_stdout(io.StringIO()) as output:
            fresh.check_edits(lambda *args: calls.append(args), key, carrier)
        self.assertEqual(1, output.getvalue().count('unchanged'))
        self.assertEqual(4, len(calls))
        for role, data, code in calls:
            self.assertEqual(('reader', key, 2), (role, data[:16], code))
            self.assertNotEqual(carrier, data[18:])
        self.assertEqual(carrier[:-1], calls[-2][1][18:])
        reordered = calls[-1][1][18:].split(b'\n\n## ')
        original = carrier.split(b'\n\n## ')
        self.assertEqual([original[2], original[1]], reordered[1:3])

    def test_row_reuse_cannot_change_any_reader_bytes(self):
        key, payload, source = trials.trial(0, 1)
        carrier = b'\n\n'.join(section + b'\n\n!' for section in source.split(b'\n\n'))
        calls = []

        def invoke(role, data):
            calls.append(data)
            return (carrier if role == 'sender' else payload), 1, b'rows'

        with patch.object(trials, 'trial', return_value=(key, payload, source)), redirect_stdout(io.StringIO()):
            for reuse in (False, True):
                fresh.judge(invoke, 0, 1, False, reuse)
        self.assertEqual((calls[0][16], calls[2][16]), (0, 3))
        self.assertEqual(calls[1], calls[3])

    def test_changed_opening_or_wrong_payload_cannot_count_as_delivery(self):
        key, payload, source = trials.trial(0, 1)
        carrier = b'\n\n'.join(section + b'\n\n!' for section in source.split(b'\n\n'))
        for changed in (carrier, b'X' + carrier):
            results = iter([(changed, 1, b'rows'), (payload + b'x', 1, b'rows')])
            with patch.object(trials, 'trial', return_value=(key, payload, source)), redirect_stdout(io.StringIO()):
                with self.assertRaises(ValueError):
                    fresh.judge(lambda *_: next(results), 0, 1, False)

    def test_section_check_keeps_the_four_selected_slots_including_failures(self):
        errors = [fresh.TrialRejected(code, 9) for code in (7, 8, 11, 15)]
        with patch.object(fresh, 'generate', side_effect=errors) as send, redirect_stdout(io.StringIO()):
            report = fresh.run_pilot(None, 25, True, 'brief', section_check=True)
        self.assertEqual([0, 1, 5, 11], [call.args[1] for call in send.call_args_list])
        self.assertTrue(report['section_check'])
        self.assertEqual(4, report['attempted'])
        self.assertEqual(0, report['generated'])
        self.assertEqual({'sections': 1, 'tail_tokens': 1}, report['capacity_limits'])

    def test_pilot_counts_failed_attempts_and_preserves_no_sample(self):
        for code in (2, 4, 6, 7, 8):
            with patch.object(fresh, 'generate', side_effect=fresh.TrialRejected(code, 5)) as send, \
                    redirect_stdout(io.StringIO()):
                report = fresh.run_pilot(None, 1, True)
            self.assertEqual(send.call_count, 12)
            self.assertEqual([c.args[1] for c in send.call_args_list], list(range(12)))
            self.assertIsNone(report['recovery'])
            self.assertEqual(report['delivered'], 0)

    def test_capacity_summary_separates_limits_and_never_guesses_old_failures(self):
        codes = (4, 11, 12, 13, 14, 15, 8, 6, 7, 2, 11, 15)
        failures = [fresh.TrialRejected(code, 1) for code in codes]
        with patch.object(fresh, 'generate', side_effect=failures), redirect_stdout(io.StringIO()):
            report = fresh.run_pilot(None, 25, True)
        self.assertEqual(8, report['outcomes']['capacity'])
        self.assertEqual(1, report['outcomes']['incomplete_sections'])
        self.assertEqual({'unspecified': 1, 'sections': 2, 'answer_tokens': 1, 'predictions': 1,
                          'block_steps': 1, 'tail_tokens': 2}, report['capacity_limits'])
        self.assertNotIn('limit', report['cases'][0])
        self.assertEqual('tail_tokens', report['cases'][-1]['limit'])

    def test_pilot_uses_each_new_sender_result_once_and_stops_on_failed_receipt(self):
        def generate(_, scene, size, reuse, group):
            self.assertEqual('drawing', group)
            if scene == 2:
                raise fresh.WorkspaceExpired()
            return bytes([scene]), b'payload', b'source', b'carrier', 200 + scene, bytes([scene])

        def receive(_, key, payload, carrier, elapsed, rows):
            self.assertEqual(key, rows)
            self.assertEqual((key, payload, carrier), (bytes([elapsed - 200]), b'payload', b'carrier'))
            return elapsed + 1

        with patch.object(fresh, 'generate', generate), patch.object(fresh, 'receive', receive), \
                redirect_stdout(io.StringIO()):
            report = fresh.run_pilot(None, 1, True)
        self.assertEqual((report['attempted'], report['generated'], report['delivered']), (12, 11, 11))
        self.assertEqual(report['read_ms']['p95'], 212)
        self.assertEqual(report['cases'][2]['status'], 'expired')
        with patch.object(fresh, 'generate', side_effect=generate) as send, \
                patch.object(fresh, 'receive', side_effect=ValueError('mismatch')), \
                redirect_stdout(io.StringIO()), self.assertRaises(ValueError):
            fresh.run_pilot(None, 1, True)
        self.assertLessEqual(send.call_count, 2)

    def test_series_runs_exactly_two_independent_rounds_per_size_and_uses_nearest_rank(self):
        calls = []
        def generate(_, scene, size, reuse, group):
            calls.append((size, scene))
            return bytes(16), b'payload', b'source', b'carrier', len(calls), b'rows'

        with patch.object(fresh, 'generate', generate), patch.object(fresh, 'receive', return_value=100_000), \
                redirect_stdout(io.StringIO()):
            report = fresh.run_series(None, True, 'brief')
        self.assertEqual([(size, i) for size in (1, 12, 25) for _ in range(2) for i in range(12)], calls)
        self.assertEqual((72, 72, 69), (report['attempted'], report['delivered'], report['send_ms']['p95']))
        self.assertEqual(23, report['by_size'][1]['send_ms']['p95'])
        self.assertEqual(24, report['by_size'][12]['attempted'])
        self.assertIsNone(report['stop'])

    def test_series_stops_after_failed_screen_and_keeps_unrun_sizes_empty(self):
        ok = (bytes(16), b'a', b'source', b'carrier', 1, b'rows')
        for reason, result in [('time_screen', [ok] * 12), ('no_delivery', [fresh.TrialRejected(4, 5)] * 12),
                               ('expired', [fresh.WorkspaceExpired()] + [ok] * 11)]:
            with patch.object(fresh, 'generate', side_effect=result), \
                    patch.object(fresh, 'receive', return_value=100_001), redirect_stdout(io.StringIO()):
                report = fresh.run_series(None, True, 'brief')
            self.assertEqual((reason, 12, 72), (report['stop'], report['attempted'], report['planned']))
            self.assertEqual(0, report['by_size'][12]['attempted'])
            self.assertIsNone(report['by_size'][25]['recovery'])

    def test_interrupted_series_never_replaces_attempted_slots(self):
        ok = (bytes(16), b'a', b'source', b'carrier', 1, b'rows')
        with patch.object(fresh, 'generate', return_value=ok) as send, \
                patch.object(fresh, 'receive', return_value=1), redirect_stdout(io.StringIO()):
            report = fresh.run_series(None, True, 'brief', skip=17)
        self.assertEqual((17, 55), (report['skipped'], report['attempted']))
        self.assertEqual(7, report['by_size'][1]['attempted'])
        self.assertEqual((5, 1), send.call_args_list[0].args[1:3])
        for invalid in (-1, 72):
            with self.assertRaises(ValueError):
                fresh.run_series(None, True, 'brief', skip=invalid)

    def test_failed_send_does_not_hide_pending_receipt(self):
        from threading import Event
        sent = Event()

        def generate(_, scene, *args):
            if scene:
                sent.set()
                raise RuntimeError('staging failed')
            return bytes(16), b'a', b'source', b'carrier', 1, b'rows'

        def receive(*args):
            self.assertTrue(sent.wait(3))
            return 42

        with patch.object(fresh, 'generate', generate), patch.object(fresh, 'receive', receive), \
                redirect_stdout(io.StringIO()) as out, self.assertRaisesRegex(RuntimeError, 'staging failed'):
            fresh.run_pilot(None, 1, True)
        report = json.loads(out.getvalue().splitlines()[-1])
        self.assertEqual({'delivered': 1, 'error': 1}, report['outcomes'])
        self.assertEqual(42, report['cases'][0]['read_ms'])

    def test_expired_workspace_never_delivers_or_counts_as_invalid_input(self):
        for output, error in ((b'', TimeoutError), (b'00\n', ValueError)):
            result = subprocess.CompletedProcess([], 5, output)
            with patch.object(subprocess, 'run', return_value=result), redirect_stdout(io.StringIO()):
                with self.assertRaises(error):
                    fresh.execute([], b'', None, 2)

    def test_missing_duplicate_malformed_or_divergent_tables_cannot_pass(self):
        evidence = b'trial-rows ' + b'0' * 64 + b'\n'
        for bad in (b'', evidence + evidence, evidence[:-2], evidence.upper(), evidence + b'trial-rows x'):
            result = subprocess.CompletedProcess([], 0, b'00\n', bad)
            with patch.object(subprocess, 'run', return_value=result), self.assertRaises(ValueError):
                fresh.execute([], b'', None)
        with patch.object(subprocess, 'run', return_value=subprocess.CompletedProcess([], 0, b'00\n', evidence)):
            self.assertEqual(fresh.execute([], b'', None)[2], evidence.strip())
        with self.assertRaisesRegex(ValueError, 'tables diverged'):
            fresh.receive(lambda *_: (b'ok', 10, b'different'), bytes(16), b'ok', b'text', 1, evidence)
        with patch.object(subprocess, 'run', return_value=subprocess.CompletedProcess([], 2, b'', evidence)), \
                self.assertRaises(ValueError):
            fresh.execute([], b'', None, 2)

    def test_bounds_and_canonical_output_including_failure(self):
        key = bytes(16)
        for message in (b'', bytes(157)):
            with self.assertRaises(ValueError):
                fresh.request(key, b'x', message)
        for value in (b'', bytes(16385)):
            with self.assertRaises(ValueError):
                fresh.request(key, value)
        fresh.request(key, bytes(16384), bytes(156))
        for status, output in ((2, b'00\n'), (3, b'x'), (4, b'x'), (0, b'ff'), (0, b'ff\n\n'), (0, b'\n')):
            result = subprocess.CompletedProcess([], status, output)
            with patch.object(subprocess, 'run', return_value=result), self.assertRaises(ValueError):
                fresh.execute([], b'', None, status)
