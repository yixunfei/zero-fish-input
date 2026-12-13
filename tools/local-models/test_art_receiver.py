"""Fixed inputs, strict ART reports and cleanup of the offline replay directory."""
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import context_trace as trace
from reference import replay
from reference.art import run


class PublicArtTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / 'carrier.txt'

    def test_only_the_exact_matching_document_can_reach_adb(self):
        for profile, name in [('drawing', 'mandarin-context'), ('botanical', 'botanical')]:
            fixture = Path(__file__).parent / 'fixtures' / ('compact-' + name + '-v1.json')
            rows = json.loads(fixture.read_bytes())
            raw = '\n\n'.join(section['text'] for section in rows).encode()
            self.path.write_bytes(raw)
            self.assertEqual(run.public_sample(self.path, profile), raw)
            other = 'botanical' if profile == 'drawing' else 'drawing'
            predictions = [row for section in rows for row in section['rows']]
            self.assertEqual(run.COUNTS[profile], (len(predictions), predictions.count('end')))
            with patch.object(run, 'stage_android') as stage:
                for content, selected in ((raw, other), (raw, 'auto'), (raw[:-1], profile),
                                          (raw + b'\n', profile), (raw + bytes(17000), profile)):
                    self.path.write_bytes(content)
                    with self.assertRaises(ValueError):
                        run.replay('emulator-0000', None, None, None, None, self.path, selected)
                stage.assert_not_called()

    def test_exit_code_and_all_digests_must_match(self):
        expected = (f'Verified {trace.DRAWING_TRACE} 410 0 {trace.DRAWING_ENVELOPE} {trace.PAYLOAD}\n').encode()
        ok = subprocess.CompletedProcess([], 0, expected)
        self.assertEqual(run.validate('drawing', ok)['payload'], trace.PAYLOAD)
        crlf = subprocess.CompletedProcess([], 0, expected[:-1] + b'\r\n')
        self.assertEqual(run.validate('drawing', crlf), run.validate('drawing', ok))
        with self.assertRaises(ValueError):
            run.validate('botanical', ok)
        for code, output in ((1, expected), (0, b''), (0, expected + b'\n'), (0, expected[:-2]),
                             (0, expected[:-1]), (0, expected[:-1] + b'\r\r\n'),
                             (0, expected.replace(b'410 0', b'410 4')),
                             (0, expected.replace(trace.DRAWING_ENVELOPE.encode(), trace.BOTANICAL_ENVELOPE.encode()))):
            with self.assertRaises(ValueError):
                run.validate('drawing', subprocess.CompletedProcess([], code, output))

    def test_invalid_serial_does_not_start_adb(self):
        with patch.object(subprocess, 'run') as command:
            with self.assertRaises(ValueError), replay.stage_android('bad serial', None, None):
                self.fail('unexpected device')
            command.assert_not_called()

    def test_cleanup_when_copy_changes_or_replay_is_interrupted(self):
        self.path.write_bytes(b'public')
        digest = hashlib.sha256(b'public').hexdigest()
        for fail in ('copy', 'interrupted', 'online'):
            commands = []

            def adb(command, **kwargs):
                parts = command[3:]
                commands.append(parts)
                answer = ''
                if parts[:2] == ['shell', 'dumpsys']:
                    online = fail == 'online' and any(cmd[0] == 'push' for cmd in commands)
                    answer = 'Active default network: ' + ('100' if online else 'none')
                if parts[:2] == ['shell', 'sha256sum']:
                    remote = parts[-1]
                    value = replay.MODEL if remote.endswith('/public.gguf') else digest
                    if fail == 'copy' and remote.endswith('/classes.dex'):
                        value = '0' * 64
                    answer = value + '  ' + remote
                return subprocess.CompletedProcess(command, 0, answer.encode())

            error = TimeoutError if fail == 'interrupted' else ValueError
            with patch.object(subprocess, 'run', adb), patch.object(replay, 'checked_files'):
                with self.assertRaises(error):
                    with replay.stage_android('test', self.path, self.path, art=(self.path,) * 3):
                        if fail == 'copy':
                            self.fail('corrupt DEX reached execution')
                        if fail == 'interrupted':
                            raise TimeoutError()
            directory = commands[-1][-1]
            self.assertEqual(commands[-1], ['shell', 'rmdir', directory])
            self.assertRegex(directory, r'^/data/local/tmp/zi-context-[a-f0-9]{24}$')
            names = ['probe', 'public.gguf', 'classes.dex', 'app.apk', 'carrier.txt']
            self.assertEqual(commands[-2], ['shell', 'rm', '-f', *(directory + '/' + n for n in names)])
