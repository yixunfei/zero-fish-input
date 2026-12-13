"""Cross-check public sender observations against independent receiver rows."""
import io
import json
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import context_question_reference as context
from context_trace import RecordedPath
from reference import replay, send_public


class PublicSenderTest(unittest.TestCase):
    def setUp(self):
        self.fixtures = Path(__file__).parent / 'fixtures'
        self.records = json.loads((self.fixtures / 'compact-botanical-v1.json').read_bytes())
        self.rows = RecordedPath(self.records).predictions

    def test_only_final_predictions_may_be_unvisited(self):
        drawing = json.loads((self.fixtures / 'compact-mandarin-context-v1.json').read_bytes())
        for records in (self.records, drawing):
            observed = RecordedPath(records).predictions
            send_public.check_observed(observed, records)
            for section in records:
                del observed[tuple(section['prefix'] + section['body'])]
            as_tuples = {key: tuple(map(tuple, row)) for key, row in observed.items()}
            send_public.check_observed(as_tuples, records)
            as_tuples.pop(next(iter(as_tuples)))
            with self.assertRaises(ValueError):
                send_public.check_observed(as_tuples, records)

    def test_extra_key_or_observed_stop_changed_to_choices(self):
        stop = next(key for key, row in self.rows.items() if row is None)
        for key in (stop, ()):
            with self.assertRaises(ValueError):
                send_public.check_observed({**self.rows, key: [[1, 65536]]}, self.records)

    def test_different_weights_on_unselected_tokens_are_rejected(self):
        for section in self.records:
            prefix = tuple(section['prefix'])
            for index, token in enumerate(section['body']):
                key = prefix + tuple(section['body'][:index])
                row = self.rows[key]
                others = [i for i, (candidate, weight) in enumerate(row) if candidate != token and weight > 1]
                if len(others) >= 2:
                    a, b = others[:2]
                    changed = [list(item) for item in row]
                    changed[a][1] -= 1
                    changed[b][1] += 1
                    with self.assertRaises(ValueError):
                        send_public.check_observed({**self.rows, key: changed}, self.records)
                    return
        self.fail('No suitable multi-choice public row')

    def test_unstable_repeat_fails_before_replay(self):
        sender = send_public.PublicSender(replay.Probe(None), False)
        with patch.object(context.PublicSender, 'predict', side_effect=[[(4, 65536)], None]):
            sender.predict((1, 2))
            with self.assertRaisesRegex(ValueError, 'Unstable'):
                sender.predict((1, 2))

    def test_prompt_requests_only_token_ids_and_checks_response(self):
        process = SimpleNamespace(stdin=io.BytesIO(), stdout=io.BytesIO(b'OK end=0 4=0\nERROR\n'))
        probe = replay.Probe(process)
        raw = probe.raw_prediction((11, 22, 33))
        self.assertEqual(process.stdin.getvalue(), b'P 11 22 33\n')
        with self.assertRaisesRegex(ValueError, 'Missing'):
            context.validate_row(raw)
        with self.assertRaisesRegex(ValueError, 'command failed'):
            probe.raw_prediction((11, 22, 33, 44))
