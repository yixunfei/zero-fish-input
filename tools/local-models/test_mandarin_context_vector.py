"""Replay the public Qwen3-0.6B vector after tokenization and row conditioning."""

from hashlib import sha256
import json
from pathlib import Path
import unittest

import context_question_reference as context
import focused_question_reference as focused
import interval_reference as codec
import mandarin_source_reference as mandarin
import rolling_section_reference as rolling
from test_sized_sections import FIXTURE, bound_cover, vectors
from topic_continuation_reference import PAIRED_PART_BYTES as PARTS


BASE = context.predictor_fingerprint(context.QWEN_BASE)
TRACE = Path(__file__).parent / 'fixtures/mandarin-context-v1.json'


class RecordedPath:
    """Only the observed public token path exists. No fallback to another section or prompt."""

    def __init__(self, sections):
        self.pieces = {}
        self.tokens = {}
        self.predictions = {}
        self.paths = {}
        for item in sections:
            prefix, body = tuple(item['prefix']), tuple(item['body'])
            text = item['text']
            raw = text.encode()
            offset = 0
            for token, width in zip(prefix + body, item['widths'], strict=True):
                piece = raw[offset:offset + width]
                if width <= 0 or self.pieces.setdefault(token, piece) != piece:
                    raise ValueError('Inconsistent public token rendering')
                offset += width
            if offset != len(raw) or not self.render(prefix).endswith(codec.PARAGRAPH_BREAK):
                raise ValueError('Invalid token boundaries')
            self.tokens[self.render(prefix)] = prefix
            self.tokens[text] = prefix + body
            self.paths[prefix, body] = item['rows']
            for index, row in enumerate(item['rows']):
                self.predictions[prefix + body[:index]] = None if row == 'end' else row

    def render(self, tokens):
        return b''.join(self.pieces[token] for token in tokens).decode()

    def tokenize(self, text):
        return self.tokens[text]

    def replay(self, prefix, body):
        for row in self.paths[prefix, body]:
            yield (None, True) if row == 'end' else (row, False)

    def predict(self, prefix):
        return self.predictions[prefix]

    def natural_end(self, prefix):
        return self.predictions[prefix] is None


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
        self.assertEqual(mandarin.review_surface(self.carrier, openings), ((8, 'new-marking'),))
        with self.assertRaisesRegex(ValueError, 'Flagged'):
            context.check_candidate(self.carrier, openings)
