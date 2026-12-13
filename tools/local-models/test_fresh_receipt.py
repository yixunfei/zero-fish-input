"""The independent judge never supplies a reference answer to the reader."""
from contextlib import redirect_stdout
import io
import subprocess
import unittest
from unittest.mock import patch

import context_question_reference as context
import context_trace as trace
from reference.art import build_fresh, fresh, prepare, trials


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
        for leaked in (b'FreshSender', b'CompactWriter', b'PublicIntervals', b'PublicReceiver',
                       b'public calibration passphrase'):
            with self.assertRaises(ValueError):
                build_fresh.check_reader(reader + leaked)
        for invalid in (rules, b'FreshReader', b''):
            with self.assertRaises(ValueError):
                build_fresh.check_reader(invalid)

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
            key, payload, source = trials.trial(i, 25)
            self.assertEqual((16, 25), (len(key), len(payload)))
            self.assertEqual(8, len(context.cues(source.decode().split('\n\n'))))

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
        self.assertEqual([0, 0, 4, 3, 2, 2, 2, 2], [call[-1] for call in calls])
        self.assertEqual(5, len({data for role, data, _ in calls if role == 'reader'}))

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

    def test_pilot_counts_failed_attempts_and_preserves_no_sample(self):
        for code in (2, 4, 6, 7, 8):
            with patch.object(fresh, 'generate', side_effect=fresh.TrialRejected(code, 5)) as send, \
                    redirect_stdout(io.StringIO()):
                report = fresh.run_pilot(None, 1, True)
            self.assertEqual(send.call_count, 12)
            self.assertEqual([c.args[1] for c in send.call_args_list], list(range(12)))
            self.assertIsNone(report['recovery'])
            self.assertEqual(report['delivered'], 0)

    def test_pilot_uses_each_new_sender_result_once_and_stops_on_failed_receipt(self):
        def generate(_, scene, size, reuse):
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
