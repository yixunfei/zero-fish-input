"""Fixed inputs, strict ART reports and cleanup of the offline replay directory."""
import hashlib
import json
from contextlib import contextmanager
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import context_trace as trace
from reference import replay
from reference.art import boundaries, prepare, run


class PublicArtTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / 'carrier.txt'
        self.reader = self.path.with_name('reader.dex')
        self.writer = self.path.with_name('writer.dex')
        self.reader.write_bytes(b'dex\nLPublicReceiver;')
        self.writer.write_bytes(self.reader.read_bytes() + b'LPublicSender;LInputs;')

    @staticmethod
    def drawing():
        rows = json.loads((Path(__file__).parent / 'fixtures/compact-mandarin-context-v1.json').read_bytes())
        return '\n\n'.join(item['text'] for item in rows).encode()

    def test_synthetic_length_reader_excludes_sender_data_and_known_answers(self):
        sample = boundaries.compact.Boundary(28, bytes(range(16)), b'W' * 88, b'public time 14:20\n\npublic reply')
        dex = self.reader.read_bytes() + b'LPublicBoundaries;' + boundaries.hash_hex(sample.carrier).encode()
        boundaries.check_dex(dex, [sample])
        with self.assertRaises(ValueError):
            prepare.verify_layout(dex, (), False)
        with self.assertRaises(ValueError):
            boundaries.check_dex(self.reader.read_bytes(), [sample])
        for value in (sample.salt, sample.wire, b'public time 14:20', b'public reply', b'LInputs;',
                      hashlib.sha256(sample.wire).digest(),
                      hashlib.sha256((boundaries.compact.SAMPLE * 7)[:28]).hexdigest().encode()):
            with self.assertRaises(ValueError):
                boundaries.check_dex(dex + value, [sample])

    def test_synthetic_reports_require_both_digests_and_no_extra_output(self):
        wire = b'x' * 216
        message = (boundaries.compact.SAMPLE * 7)[:156]
        line = f'Verified {boundaries.hash_hex(wire)} {boundaries.hash_hex(message)}'.encode()
        for ending in (b'\n', b'\r\n'):
            result = subprocess.CompletedProcess([], 0, line + ending)
            self.assertEqual(boundaries.validate(result, 156, wire)['length'], 156)
            with self.assertRaises(ValueError):
                boundaries.validate(result, 155, wire)
            with self.assertRaises(ValueError):
                boundaries.validate(result, 156, wire[:-1] + b'y')
        for status, raw in ((1, line + b'\n'), (0, line), (0, line + b'\n' + message), (0, b'')):
            with self.assertRaises(ValueError):
                boundaries.validate(subprocess.CompletedProcess([], status, raw), 156, wire)

    def test_boundary_staging_never_transfers_a_model_fixture_or_native_probe(self):
        commands = []
        reader = self.reader

        def adb(*args):
            commands.append(args)
            if args[:2] == ('shell', 'sha256sum'):
                return replay.digest(reader) + '  ' + args[-1]
            return 'Active default network: none'

        with patch.object(replay, 'offline_android', return_value=('x86_64', [], adb)):
            with replay.stage_synthetic('test', reader, reader) as (_, _, folder):
                self.assertEqual([args[-1] for args in commands if args[0] == 'push'],
                                 [folder + '/classes.dex', folder + '/app.apk'])
        self.assertEqual(commands[-1], ('shell', 'rmdir', folder))
        self.assertEqual(commands[-2], ('shell', 'rm', '-f', folder + '/classes.dex', folder + '/app.apk'))

    def test_separate_dex_roles_and_absence_of_precomputed_replies(self):
        sections = trace.public_sections(self.drawing(), drawing=True)
        reader = self.reader.read_bytes()
        openings = b'\0'.join(item.partition('\n\n')[0].encode() for item in sections)
        answer = sections[-1].partition('\n\n')[2].encode()
        writer = self.writer.read_bytes() + openings
        prepare.verify_layout(reader, sections, False)
        prepare.verify_layout(writer, sections, True)
        for data, sender in ((reader + openings, False), (reader + answer, False), (reader + b'LInputs;', False),
                             (reader, True), (writer, False), (writer + answer, True), (self.writer.read_bytes(), True)):
            with self.assertRaises(ValueError):
                prepare.verify_layout(data, sections, sender)
        with patch.object(run, 'stage_android') as stage:
            for reader_path, writer_path, sample, profile in (
                    (self.writer, self.reader, None, 'drawing'), (self.reader, self.reader, None, 'drawing'),
                    (self.reader, self.writer, self.path, 'drawing'), (self.reader, self.writer, None, 'auto')):
                with self.assertRaises(ValueError):
                    run.replay('test', None, None, reader_path, None, sample, profile, writer_path)
            stage.assert_not_called()

    def test_reader_has_no_expected_prediction_envelope_or_plaintext_digests(self):
        rules = '\n'.join(prepare.rules())
        for allowed in (trace.DRAWING_CARRIER, trace.BOTANICAL_CARRIER, trace.DRAWING_PROFILE,
                        trace.BOTANICAL_PROFILE, prepare.MODEL):
            self.assertIn(allowed, rules)
        for value in (trace.DRAWING_TRACE, trace.BOTANICAL_TRACE, trace.DRAWING_ENVELOPE,
                      trace.BOTANICAL_ENVELOPE, trace.PAYLOAD):
            self.assertNotIn(value, rules)
            for leaked in (value.encode(), value.upper().encode(), bytes.fromhex(value)):
                self.reader.write_bytes(b'dex\nLPublicReceiver;' + leaked)
                with self.assertRaisesRegex(ValueError, 'expected digest'):
                    run.check_role(self.reader, False)

    def test_generated_bytes_are_the_only_artifact_passed_to_a_fresh_receiver(self):
        raw = self.drawing()
        phases = []

        @contextmanager
        def stage(serial, probe, model, *, art):
            dex, _, sample = art
            if dex == self.writer:
                self.assertIsNone(sample)
                phases.append('send')
                yield 'arm64-v8a', ['adb'], 'sender'
                phases.append('clean')
            else:
                self.assertEqual(phases, ['send', 'clean'])
                self.assertEqual(dex, self.reader)
                self.assertEqual(sample.read_bytes(), raw)
                phases.append('receive')
                yield 'arm64-v8a', ['adb'], 'receiver'

        report = f'Verified {trace.DRAWING_TRACE} 410 0 {trace.DRAWING_ENVELOPE} {trace.PAYLOAD}\n'.encode()
        with patch.object(run, 'stage_android', stage), patch.object(run.sys, 'stderr'), patch.object(subprocess, 'run', side_effect=[
                subprocess.CompletedProcess([], 0, raw.hex().encode() + b'\r\n'),
                subprocess.CompletedProcess([], 0, report)]) as command:
            result = run.replay('test', self.reader, None, self.reader, self.writer, None, 'drawing', self.writer)
        self.assertEqual(result['carrier_bytes'], len(raw))
        self.assertFalse(result['separate_devices'])
        self.assertEqual(phases, ['send', 'clean', 'receive'])
        self.assertIn('PublicSender drawing', command.call_args_list[0].args[0][-1])
        self.assertIn('PublicReceiver drawing', command.call_args_list[1].args[0][-1])

    def test_distinct_devices_receive_only_their_own_executables_and_the_public_carrier(self):
        raw = self.drawing()
        events = []
        incoming, outgoing = 'test-reader', 'test-writer'
        model = self.path.with_name('public.gguf')
        apk = self.path.with_name('app.apk')
        apk.write_bytes(b'apk')
        probes = {incoming: self.path.with_name('arm'), outgoing: self.path.with_name('x86')}
        for device, path in probes.items():
            path.write_bytes(device.encode())

        @contextmanager
        def stage(device, probe, weights, *, art):
            self.assertEqual((probe, weights), (probes[device], model))
            dex, library, sample = art
            self.assertEqual(library, apk)
            if device == outgoing:
                self.assertEqual((dex, sample), (self.writer, None))
                abi = 'x86_64'
            else:
                self.assertEqual(events, [('run', outgoing), ('clean', outgoing)])
                self.assertEqual(dex, self.reader)
                self.assertEqual(sample.read_bytes(), raw)
                abi = 'arm64-v8a'
            events.append(('run', device))
            yield abi, ['adb', '-s', device], 'tmp'
            events.append(('clean', device))

        report = f'Verified {trace.DRAWING_TRACE} 410 0 {trace.DRAWING_ENVELOPE} {trace.PAYLOAD}\n'.encode()
        responses = [subprocess.CompletedProcess([], 0, raw.hex().encode() + b'\n'),
                     subprocess.CompletedProcess([], 0, report)]
        with patch.object(run, 'check_android', return_value=('arm64-v8a', [], None)) as preflight, \
                patch.object(run, 'stage_android', stage), patch.object(run.sys, 'stderr'), \
                patch.object(subprocess, 'run', side_effect=responses) as command:
            result = run.replay(incoming, probes[incoming], model, self.reader, apk, None, 'drawing', self.writer,
                                sender_serial=outgoing, sender_probe=probes[outgoing])
        preflight.assert_called_once_with(incoming, probes[incoming], model)
        self.assertEqual([call.args[0][2] for call in command.call_args_list], [outgoing, incoming])
        self.assertEqual(events[-1], ('clean', incoming))
        self.assertTrue(result['separate_devices'])
        self.assertEqual((result['sender_abi'], result['abi']), ('x86_64', 'arm64-v8a'))
        self.assertEqual(result['sender_probe_sha256'], replay.digest(probes[outgoing]))
        self.assertEqual(result['probe_sha256'], replay.digest(probes[incoming]))
        for device in probes:
            self.assertNotIn(device, json.dumps(result))

    def test_incomplete_or_identical_pair_never_transfers_a_file(self):
        with patch.object(subprocess, 'run') as command:
            for serial, probe, dex, carrier in (
                    ('other', None, self.writer, None), (None, self.reader, self.writer, None),
                    ('test', self.writer, self.writer, None), ('other', self.writer, None, self.path),
                    ('other', self.writer, self.writer, self.path)):
                with self.assertRaises(ValueError):
                    run.replay('test', None, None, self.reader, None, carrier, 'drawing', dex,
                               sender_serial=serial, sender_probe=probe)
            command.assert_not_called()

    def test_receiver_must_be_offline_before_generation_and_at_staging(self):
        for networks in (['100'], ['none', '100']):
            statuses = iter(networks)

            def adb(command, **kwargs):
                self.assertEqual(command[:3], ['adb', '-s', 'reader'])
                self.assertIn(command[3:5], (['shell', 'getprop'], ['shell', 'dumpsys']))
                value = 'arm64-v8a' if 'getprop' in command else 'Active default network: ' + next(statuses)
                return subprocess.CompletedProcess(command, 0, value.encode())

            with patch.object(subprocess, 'run', adb), patch.object(replay, 'checked_files'), \
                    patch.object(run, 'generate', return_value=('x86_64', self.drawing())) as send, \
                    patch.object(run.sys, 'stderr'), self.assertRaisesRegex(ValueError, 'offline'):
                run.replay('reader', self.reader, None, self.reader, self.writer, None, 'drawing', self.writer,
                           sender_serial='writer', sender_probe=self.writer)
            self.assertEqual(send.call_count, len(networks) - 1)

    def test_receiver_abi_cannot_change_during_generation(self):
        for paired in (False, True):
            kwargs = dict(sender_serial='writer', sender_probe=self.writer) if paired else {}
            with patch.object(run, 'check_android', return_value=('x86_64', [], None)), \
                    patch.object(run, 'stage_android') as stage, patch.object(run.sys, 'stderr'), \
                    patch.object(run, 'generate', return_value=('x86_64', self.drawing())), \
                    patch.object(subprocess, 'run') as command:
                stage.return_value.__enter__.return_value = ('arm64-v8a', ['adb'], 'receiver')
                with self.assertRaisesRegex(ValueError, 'receiver ABI changed'):
                    run.replay('reader', self.reader, None, self.reader, self.writer, None, 'drawing',
                               self.writer, **kwargs)
                stage.return_value.__exit__.assert_called_once()
                command.assert_not_called()

    def test_sender_cleanup_error_stops_the_transfer(self):
        @contextmanager
        def stage(device, probe, weights, *, art):
            self.assertEqual(device, 'writer')
            yield 'arm64-v8a', ['adb'], 'sender'
            raise RuntimeError('cleanup')

        output = self.drawing().hex().encode() + b'\n'
        with patch.object(run, 'check_android', return_value=('x86_64', [], None)), \
                patch.object(run, 'stage_android', stage), patch.object(subprocess, 'run',
                    return_value=subprocess.CompletedProcess([], 0, output)) as command:
            with self.assertRaisesRegex(RuntimeError, 'cleanup'):
                run.replay('reader', self.reader, None, self.reader, self.writer, None, 'drawing', self.writer,
                           sender_serial='writer', sender_probe=self.writer)
            command.assert_called_once()

    def test_invalid_generation_never_starts_the_receiver(self):
        line = self.drawing().hex().encode() + b'\n'
        for code, output, profile in ((1, line, 'drawing'), (0, line, 'botanical'), (0, b'', 'drawing'),
                                      (0, line[:-1], 'drawing'), (0, line + b'\n', 'drawing'),
                                      (0, line.upper(), 'drawing'), (0, line[2:], 'drawing')):
            with patch.object(run, 'stage_android') as stage, patch.object(
                    subprocess, 'run', return_value=subprocess.CompletedProcess([], code, output)):
                stage.return_value.__enter__.return_value = ('x86_64', ['adb'], 'sender')
                with self.assertRaises(ValueError):
                    run.replay('test', None, None, self.reader, None, None, profile, self.writer)
                stage.assert_called_once()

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
                             (0, expected.replace(trace.DRAWING_TRACE.encode(), trace.BOTANICAL_TRACE.encode())),
                             (0, expected.replace(trace.PAYLOAD.encode(), trace.DRAWING_TRACE.encode())),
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
