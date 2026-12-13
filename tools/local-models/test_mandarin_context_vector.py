"""Replay the public Qwen3-0.6B vector after tokenization and row conditioning."""

from contextlib import nullcontext, redirect_stderr
from hashlib import sha256
import json
import io
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import context_question_reference as context
import context_trace as trace
from context_trace import RecordedPath
from reference import replay as live
from reference.replay import Probe, collect, require_offline
from test_context_question_reference import Replay, ROW, SOURCES
import focused_question_reference as focused
import interval_reference as codec
import mandarin_source_reference as mandarin
import rolling_section_reference as rolling
from test_sized_sections import FIXTURE, bound_cover, vectors
from topic_continuation_reference import PAIRED_PART_BYTES as PARTS


BASE = context.predictor_fingerprint(context.QWEN_BASE)
TRACE = Path(__file__).parent / 'fixtures/mandarin-context-v1.json'


class MandarinContextVectorTest(unittest.TestCase):
    def setUp(self):
        self.sections = json.loads(TRACE.read_text(encoding='utf8'))
        self.carrier = '\n\n'.join(item['text'] for item in self.sections)
        (vector,) = vectors(FIXTURE.with_name('mandarin-context-v1.txt'))
        length, self.salt, self.root, self.cover, self.envelope, digest = vector
        self.assertEqual((length, len(self.envelope)), (25, 162))
        self.assertEqual(sha256(self.carrier.encode()).hexdigest(), digest)

    def test_frozen_rows_and_real_envelope_in_both_directions(self):
        canonical = json.dumps(self.sections, separators=(',', ':'), ensure_ascii=False).encode()
        self.assertEqual(sha256(canonical).hexdigest(), '75502e1297874c1c5b100786d57cc991ee9ae4f5a04abd894599f5217a9fd39f')
        self.assertEqual([len(item['rows']) for item in self.sections], [89, 88, 108, 90, 100, 89, 99, 70])
        for item in self.sections:
            for row in item['rows']:
                if row != 'end':
                    self.assertEqual(codec.choices(lambda _: row, (), None, 0, 0), row)
        openings = tuple(context.receiver_cues(self.carrier))
        derive = {self.salt: self.root}.__getitem__
        encoded = rolling.encode_sized(openings, self.envelope, self.salt, BASE, derive,
                                       RecordedPath(self.sections), parts=PARTS)
        self.assertEqual(encoded, self.carrier)

        # PublicRollingEnvelopeTest opens this exact cover and ciphertext using the JVM.
        def expected(wire, salt, profile, source):
            self.assertEqual(profile.hex(), '408ed546cf6b86b2fb5f022976f7b646002885fb0bd4e97bc089ce0035a66e21')
            self.assertEqual(salt, self.salt)
            self.assertEqual(bound_cover(profile, salt, source), self.cover)
            self.assertEqual(wire, self.envelope)
            return wire

        reader = RecordedPath(self.sections)
        restored = rolling.decode_sized(self.carrier, BASE, derive, reader, expected, parts=PARTS, replay=reader.replay)
        self.assertEqual(sha256(restored).hexdigest(), '9b4f3a6a6fb0c6d3ead334b585a2f0f6e9e8e88847ab609e1793c9e65cb1368a')

    def test_wrong_root_wrong_profile_and_incomplete_last_section_fail_before_authentication(self):
        def unexpected(*_):
            self.fail('Invalid path reached the authenticator')

        reader = RecordedPath(self.sections)
        for base, key in ((BASE, bytes(32)), (context.QWEN_BASE, self.root)):
            with self.assertRaises(ValueError):
                rolling.decode_sized(self.carrier, base, lambda _: key, reader, unexpected, parts=PARTS, replay=reader.replay)
        self.sections[-1]['rows'].pop()
        reader = RecordedPath(self.sections)
        with self.assertRaisesRegex(ValueError, 'Missing replay'):
            rolling.decode_sized(self.carrier, BASE, lambda _: self.root, reader, unexpected, parts=PARTS, replay=reader.replay)

    def test_successful_transport_does_not_qualify_this_carrier_for_use(self):
        openings = tuple(context.receiver_cues(self.carrier))
        questions = tuple(focused.question(opening) for opening in openings)
        replies = tuple(item['text'].partition(codec.PARAGRAPH_BREAK)[2] for item in self.sections)
        self.assertEqual(focused.review_replies(questions, replies), ((7, 'repeated-action'),))
        self.assertEqual(mandarin.review_surface(self.carrier, openings), (
            (2, 'new-rule'), (2, 'new-assurance'), (3, 'new-assurance'), (8, 'new-marking'),
        ))
        with self.assertRaisesRegex(ValueError, 'Flagged'):
            context.check_candidate(self.carrier, openings)

    def test_live_check_binds_every_interval_before_requesting_the_public_credential(self):
        raw = self.carrier.encode()
        self.assertEqual(trace.public_sections(raw), tuple(s['text'] for s in self.sections))
        for wrong in (raw[:-1], raw + b'\n', raw.replace(b'\n', b'\r\n')):
            with self.assertRaises(ValueError):
                trace.public_sections(wrong)
        derive = {self.salt: self.root}.__getitem__
        expected = self.cover.encode() + self.envelope
        report = trace.verify(self.sections, derive, {expected: bytes.fromhex(trace.PAYLOAD)}.__getitem__)
        self.assertEqual((report['rows'], report['stops']), (733, 7))
        with self.assertRaisesRegex(ValueError, 'verification failed'):
            trace.verify(self.sections, derive, lambda _: bytes(32))

        def unexpected(*_):
            self.fail('A different trace must not reach the credential oracle')

        # Perturb a *non-selected* interval, preserving total mass and the observed token.
        row = self.sections[0]['rows'][0]
        token = self.sections[0]['body'][0]
        larger, smaller = [cell for cell in row if cell[0] != token and cell[1] > 1][:2]
        larger[1] += 1
        smaller[1] -= 1
        with self.assertRaisesRegex(ValueError, 'frozen trace'):
            trace.verify(self.sections, unexpected, unexpected)

    def test_section_probe_reconstructs_one_visible_turn_and_checks_every_piece(self):
        reader = Replay()
        text = SOURCES[0] + codec.PARAGRAPH_BREAK + '甲。'
        item = trace.capture_section(reader, text)
        self.assertEqual(len(reader.prompts), 1)
        self.assertEqual(item['body'], reader.tokenize('甲。'))
        self.assertEqual(sum(item['widths']), len(text.encode()))
        self.assertEqual(len(item['rows']), 3)
        reader.render_raw = lambda _: b'?'
        with self.assertRaisesRegex(ValueError, 'token rendering'):
            trace.capture_section(reader, text)
        reader.plain_profile = bytes(32)
        with self.assertRaisesRegex(ValueError, 'profile'):
            trace.capture_section(reader, text)
        self.assertEqual(len(reader.prompts), 1)

    def test_complete_probe_batch_must_arrive_before_token_requests(self):
        def pipe(reply):
            return Probe(SimpleNamespace(stdin=io.BytesIO(), stdout=io.BytesIO(reply.encode())))

        line = 'ROW 1 OK ' + ' '.join(ROW) + '\n'
        done = 'DONE 78\n'
        reader = pipe(line + done + 'OK e794b2\n')
        self.assertEqual(reader.replay_rows(1, (4, 7)), [list(ROW)])
        self.assertEqual(reader.batch_ms, [78])
        self.assertEqual(reader.render((7,)), '甲')
        self.assertEqual(reader.process.stdin.getvalue(), b'B batch32 1 4 7\nR 7\n')
        with self.assertRaises(ValueError):
            reader.trusted('untrusted input')
        for invalid in (done, line, line + line + done, line.replace('ROW 1', 'ROW 0') + done,
                        line + 'DONE -1\n', line + 'DONE 1800001\n', line + 'DONE 00003\n',
                        line + 'DONE 78 ms\n', line + done.rstrip(), 'a' * 32774 + '\n'):
            reader = pipe(invalid)
            with self.assertRaises(ValueError):
                reader.replay_rows(1, (4, 7))
            self.assertEqual(reader.batch_ms, [])

    def test_batch_times_stay_out_of_the_frozen_trace(self):
        reader = Replay()
        reader.batch_ms = []
        text = SOURCES[0] + codec.PARAGRAPH_BREAK + '甲。'
        with self.assertRaisesRegex(ValueError, 'one prediction batch'):
            collect(reader, [text])

        replay = reader.replay_rows
        times = iter([0, 42])

        def measured(first, tokens):
            reader.batch_ms.append(next(times))
            return replay(first, tokens)

        reader.replay_rows = measured
        log = io.StringIO()
        with redirect_stderr(log):
            records = collect(reader, [text, text])
        self.assertEqual(records, [trace.capture_section(Replay(), text)] * 2)
        self.assertEqual(log.getvalue().splitlines(), [
            'Completed section 1/2 (device batch 0 ms)',
            'Completed section 2/2 (device batch 42 ms)',
        ])

    def test_offline_check_requires_an_unambiguous_current_status(self):
        offline = 'Active default network: none'
        require_offline('Other output\n  ' + offline + '  \n')
        for status in ('', 'Active default network: 100', 'Previous ' + offline,
                       offline + '0', offline + '\nActive default network: 100'):
            with self.subTest(status=status), self.assertRaises(ValueError):
                require_offline(status)


class HostReplayTest(unittest.TestCase):
    @staticmethod
    def reader(last=ROW, elapsed=42):
        data = ''.join(f"ROW 1 OK {' '.join(row)}\nDONE {elapsed}\n" for row in (ROW, last))
        return live.HostReplay(SimpleNamespace(stdin=io.BytesIO(), stdout=io.BytesIO(data.encode())))

    def test_raw_digest_covers_input_order_and_all_candidates_but_not_timing(self):
        expected = [[1, [4, 7], [ROW]], [1, [5, 8], [ROW]]]
        digest = sha256(json.dumps(expected, separators=(',', ':')).encode()).hexdigest()
        for elapsed in (0, 42):
            reader = self.reader(elapsed=elapsed)
            reader.replay_rows(1, (4, 7))
            self.assertNotEqual(reader.raw_digest(), digest)
            reader.replay_rows(1, (5, 8))
            self.assertEqual(reader.raw_digest(), digest)
        reversed_reader = self.reader()
        for prefix in ((5, 8), (4, 7)):
            reversed_reader.replay_rows(1, prefix)
        self.assertNotEqual(reversed_reader.raw_digest(), digest)

    def test_host_check_rejects_changed_raw_stop_or_filtered_alternative_before_credentials(self):
        reference = self.reader()
        for tokens in ((4, 7), (5, 8)):
            reference.replay_rows(1, tokens)
        model, probe = Path('public.gguf'), Path('test-probe')
        for threads, row in ((1, ROW), (4, ROW), (4, ('end=1', *ROW[1:])), (4, (*ROW[:-1], '92=-21'))):
            context.validate_row(row)
            with self.subTest(threads=threads, last=row[-1]), patch.object(live, 'check_model'), \
                    patch.dict(live.HOST_BATCH_DIGESTS, {'fixture': reference.raw_digest()}), \
                    patch.object(live, 'open_probe', return_value=nullcontext(self.reader(row))) as opened:
                outcome = nullcontext() if row == ROW else self.assertRaisesRegex(ValueError, 'Raw public')
                with outcome:
                    with live.host_probe(threads, probe, model, 'fixture') as (_, reader):
                        reader.replay_rows(1, (4, 7))
                        reader.replay_rows(1, (5, 8))
                    self.assertEqual(row, ROW, 'Changed batch passed the check')
                expected = [probe.resolve(), model.resolve()] + (['--replay-four'] if threads == 4 else [])
                opened.assert_called_once_with(expected, live.HostReplay)

    def test_unreviewed_host_modes_cannot_start_inference(self):
        with patch.object(live, 'open_probe') as opened:
            for threads, digest in ((0, trace.CARRIER), (2, trace.CARRIER), (4, 'unknown')):
                with self.assertRaises(ValueError), live.host_probe(threads, Path(), Path(), digest):
                    self.fail('Unreviewed host mode')
            with self.assertRaisesRegex(ValueError, 'approved public'), \
                    live.host_probe(4, Path(), TRACE, trace.DRAWING_CARRIER):
                self.fail('Wrong model file')
            opened.assert_not_called()

    def test_incomplete_host_replay_never_calls_the_credential_checker(self):
        raw = '\n\n'.join(item['text'] for item in json.loads(TRACE.read_bytes())).encode()
        command = ['replay.py', '--host-threads', '4', '--probe', 'probe', '--model', 'model',
                   '--carrier', 'visible.txt', '--classpath', 'unused']
        with patch.object(live.sys, 'argv', command), patch.object(Path, 'open', return_value=io.BytesIO(raw)), \
                patch.object(live, 'check_model'), patch.object(live, 'collect', return_value=[]), \
                patch.object(live, 'open_probe', return_value=nullcontext(self.reader())), \
                patch.object(live, 'verify') as verify:
            with self.assertRaisesRegex(ValueError, 'Raw public predictions'):
                live.main()
            verify.assert_not_called()


class DrawingReplayTest(unittest.TestCase):
    def setUp(self):
        self.records = json.loads(TRACE.with_name('compact-mandarin-context-v1.json').read_bytes())
        self.raw = '\n\n'.join(item['text'] for item in self.records).encode()

    def test_only_the_explicit_drawing_profile_accepts_the_unchanged_drawing_carrier(self):
        self.assertEqual(trace.public_sections(self.raw, drawing=True),
                         tuple(item['text'] for item in self.records))
        with self.assertRaises(ValueError):
            trace.public_sections(self.raw)
        other = json.loads(TRACE.read_bytes())
        original = '\n\n'.join(item['text'] for item in other).encode()
        for wrong in (original, self.raw[:-1], self.raw + b'\n', self.raw.replace(b'/7 ', b'/8 ')):
            with self.subTest(size=len(wrong)), self.assertRaises(ValueError):
                trace.public_sections(wrong, drawing=True)
        with patch.object(trace.compact, 'CONTEXT_PROFILE', bytes.fromhex(trace.PROFILE)):
            with self.assertRaisesRegex(ValueError, 'matching profile'):
                trace.verify(self.records, self.fail, self.fail, drawing=True)

    def test_frequency_drift_and_reordered_sections_never_reach_the_credential(self):
        with self.assertRaisesRegex(ValueError, 'frozen trace'):
            trace.verify(self.records, self.fail, self.fail)
        with self.assertRaisesRegex(ValueError, 'frozen trace'):
            trace.verify(self.records[::-1], self.fail, self.fail, drawing=True)
        # The last prediction is part of the ABI comparison even when it carries no bits.
        row = self.records[-1]['rows'][-1]
        first, second = [cell for cell in row if cell[1] > 1][:2]
        first[1] += 1
        second[1] -= 1
        with self.assertRaisesRegex(ValueError, 'frozen trace'):
            trace.verify(self.records, self.fail, self.fail, drawing=True)
