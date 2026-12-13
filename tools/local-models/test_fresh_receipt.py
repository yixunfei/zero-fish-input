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
            return (carrier if role == 'sender' else payload), 1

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
            return (carrier if role == 'sender' else payload), 1

        with patch.object(trials, 'trial', return_value=(key, payload, source)), redirect_stdout(io.StringIO()):
            for reuse in (False, True):
                fresh.judge(invoke, 0, 1, False, reuse)
        self.assertEqual((calls[0][16], calls[2][16]), (0, 3))
        self.assertEqual(calls[1], calls[3])

    def test_changed_opening_or_wrong_payload_cannot_count_as_delivery(self):
        key, payload, source = trials.trial(0, 1)
        carrier = b'\n\n'.join(section + b'\n\n!' for section in source.split(b'\n\n'))
        for changed in (carrier, b'X' + carrier):
            results = iter([(changed, 1), (payload + b'x', 1)])
            with patch.object(trials, 'trial', return_value=(key, payload, source)), redirect_stdout(io.StringIO()):
                with self.assertRaises(ValueError):
                    fresh.judge(lambda *_: next(results), 0, 1, False)

    def test_expired_workspace_never_delivers_or_counts_as_invalid_input(self):
        for output, error in ((b'', TimeoutError), (b'00\n', ValueError)):
            result = subprocess.CompletedProcess([], 5, output)
            with patch.object(subprocess, 'run', return_value=result), redirect_stdout(io.StringIO()):
                with self.assertRaises(error):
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
