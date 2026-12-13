"""Live receiver checks for fixed public Mandarin calibration vectors."""

from hashlib import sha256
import json

import brief_drawing_reference as brief
import compact_answer_reference as compact
import context_question_reference as context
import interval_reference as codec
import rolling_section_reference as rolling
import sectioned_reference as sections
from topic_continuation_reference import PAIRED_PART_BYTES as PARTS


CARRIER = 'ec0189c79dff4a28c592c6fb6fa377a46cd6189787556377f7137817d8c3af01'
TRACE = '75502e1297874c1c5b100786d57cc991ee9ae4f5a04abd894599f5217a9fd39f'
BASE = context.predictor_fingerprint(context.QWEN_BASE)
PROFILE = '408ed546cf6b86b2fb5f022976f7b646002885fb0bd4e97bc089ce0035a66e21'
ENVELOPE = '9b4f3a6a6fb0c6d3ead334b585a2f0f6e9e8e88847ab609e1793c9e65cb1368a'
PAYLOAD = '54e37ee8d6b2006576595054a48b4b06596fca515a11d7d78be6740004404891'
DRAWING_CARRIER = '25d47589a0a28971b02d1b9d1d9d223752d9558dda9acfe8de99ceb3f16a6c0c'
DRAWING_TRACE = '35fe44bb25717283f08a3ae3bfd5fe700ddec5137c9ba0b12169f8badbe8d6ad'
DRAWING_PROFILE = '675015319060bc24ba257b155e4178218bd8f1f5a0954ebed1eab750a6eefc8c'
DRAWING_ENVELOPE = '9ffb7b0f19967334227fcf0b6b316c0941939324bb6567d35c443223a9a1181b'
BOTANICAL_CARRIER = '24304f1bfadd42b1a717266e4cbcbd61a41400f0321000fd3759aed5684c19ad'
BOTANICAL_TRACE = '8e39b6a445d6ceea5f6c972f8e648bcc6cfa72d8b5b7dc1685fabd7177e9f1c8'
BOTANICAL_PROFILE = '3b17a88677e00af455b1f3a03595758a9ffb46cf81c727bbdcdfcc02d2d948ec'
BOTANICAL_ENVELOPE = '23e955488a4d70da38890ccbdf187ae7f483efc249fe8c5f9b7b216493808a05'


def vector(drawing, botanical):
    if drawing and botanical:
        raise ValueError('Select one explicit public vector')
    if botanical:
        return brief.PROFILE, BOTANICAL_PROFILE, BOTANICAL_CARRIER, BOTANICAL_TRACE, BOTANICAL_ENVELOPE
    if drawing:
        return compact.CONTEXT_PROFILE, DRAWING_PROFILE, DRAWING_CARRIER, DRAWING_TRACE, DRAWING_ENVELOPE
    return rolling.sized_profile_for(BASE, PARTS), PROFILE, CARRIER, TRACE, ENVELOPE


def public_sections(raw, *, drawing=False, botanical=False):
    """No sender-owned material, alternative carriers or user credentials are accepted."""
    profile, expected, carrier, _, _ = vector(drawing, botanical)
    if sha256(raw).hexdigest() != carrier or profile.hex() != expected:
        raise ValueError('Expected the public Mandarin carrier and its matching profile')
    text = raw.decode('utf8')
    context.receiver_cues(text)
    first, *rest = text.split(sections.SECTION_BREAK)
    return (first, *(sections.HEADING + block for block in rest))


def capture_section(model, visible, *, botanical=False):
    if model.plain_profile != context.QWEN_BASE:
        raise ValueError('Unexpected model profile')
    _, prefix, body = sections.parse_section(visible, model, strict_tail=True)
    if len(body) > rolling.SECTION_LIMIT:
        raise ValueError('Unexpected public answer length')
    pieces = [model.render_raw((token,)) for token in prefix + body]
    if not all(pieces) or b''.join(pieces) != visible.encode():
        raise ValueError('Inconsistent public token rendering')
    rows = []
    predictions = (context.replay_section(model, prefix, body, make_header=brief.header, guard_for=brief.source_guard)
                   if botanical else context.replay_section(model, prefix, body))
    for row, ended in predictions:
        if row is None and not ended:
            raise ValueError('No legal public reply token')
        rows.append('end' if ended else row)
    return dict(text=visible, prefix=prefix, body=body, widths=[len(piece) for piece in pieces], rows=rows)


def trace_digest(records):
    return sha256(json.dumps(records, separators=(',', ':'), ensure_ascii=False).encode()).hexdigest()


def verify(records, derive, authenticate, *, drawing=False, botanical=False):
    """Compare live model output before invoking the public JVM credential oracle."""
    selected, expected, _, expected_trace, expected_envelope = vector(drawing, botanical)
    if trace_digest(records) != expected_trace:
        raise ValueError('The public replay differs from the frozen trace')
    carrier = '\n\n'.join(item['text'] for item in records)
    public_sections(carrier.encode(), drawing=drawing, botanical=botanical)
    reader = RecordedPath(records)

    def check(binding, wire):
        if sha256(wire).hexdigest() != expected_envelope:
            raise ValueError('Unexpected public envelope')
        digest = authenticate(binding + wire)
        if digest != bytes.fromhex(PAYLOAD):
            raise ValueError('Public message verification failed')
        return digest

    def check_sized(wire, salt, profile, source):
        if profile.hex() != PROFILE:
            raise ValueError('Unexpected public profile')
        cover = sha256(b'ZeroInput public password envelope fixture v1\0' + profile + salt + source).hexdigest()
        return check(cover.encode('ascii'), wire)

    if drawing or botanical:
        restored = compact._decode(carrier, reader, selected, reader.replay, derive, check)
    else:
        restored = rolling.decode_sized(carrier, BASE, derive, reader, check_sized, parts=PARTS, replay=reader.replay)
    return dict(profile=expected, carrier_sha256=sha256(carrier.encode()).hexdigest(),
                trace_sha256=expected_trace,
                rows=sum(len(item['rows']) for item in records),
                stops=sum(item['rows'].count('end') for item in records),
                envelope_sha256=expected_envelope, payload_sha256=restored.hex())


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
