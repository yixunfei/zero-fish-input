"""Host-only public replies grounded in a visible situation followed by a question."""

from hashlib import sha256
import re

import focused_question_reference as focused
import mandarin_source_reference as mandarin
import rolling_section_reference as rolling
from interval_reference import PARAGRAPH_BREAK
from paired_question_reference import SENTENCES
from sectioned_reference import SECTION_BREAK
from topic_continuation_reference import (
    HAN, PAIRED_PART_BYTES, PRIMARY_RAW_CHOICES, authored_carrier_openings, condition_row,
)


STYLE = (
    '请给这位读者写一段实用的中文建议，约两百字。先直接回答问题，再说明理由和局限。'
    '结合读者的处境举例，紧扣原来的物品和选择。不要添加具体时间、数量、地点、人物或规定。'
    '直接写正文，不加标题、序号、称呼或落款。'
)
LIMIT = 64
RULES_SHA256 = sha256(
    b'ZeroInput visible Mandarin situation and question v1\0'
    + bytes.fromhex(focused.RULES_SHA256) + bytes([LIMIT])
    + '\0'.join((STYLE, SENTENCES.pattern, '。')).encode()
).hexdigest()


def predictor_fingerprint(plain_profile):
    return sha256(focused.predictor_fingerprint(plain_profile) + bytes.fromhex(RULES_SHA256)).digest()


def situation(opening):
    # final_sentence, reached through question, checks the entire paragraph before extraction.
    question = focused.question(opening)
    background = opening.partition('\n')[2][:-len(question)]
    sentences = SENTENCES.findall(background)
    if not sentences or not sentences[-1].endswith('。'):
        raise ValueError('Expected a visible situation before the question')
    scene = sentences[-1]
    if (len(scene) > LIMIT or not mandarin.PROSE.fullmatch(scene)
            or mandarin.source_guard(opening)(scene) or focused.EXTRA.search(scene)):
        raise ValueError('Invalid public situation')
    return scene


def cues(openings):
    return {opening: situation(opening) + question for opening, question in focused.cues(openings).items()}


def receiver_cues(carrier):
    return cues(authored_carrier_openings(carrier, part_bytes=PAIRED_PART_BYTES))


def source_guard(opening):
    scene = situation(opening)
    check = focused.source_guard(opening)
    return lambda text: 'copied-situation' if scene in text else check(text)


def missing_choices(question, reply, choices):
    """Return one-based positions of missing literal alternatives chosen for sender review."""
    if (not isinstance(choices, tuple) or len(choices) != 2
            or any(not isinstance(value, str) or question.count(value) != 1 or not re.search(HAN, value)
                   for value in choices)):
        raise ValueError('Expected two unambiguous alternatives from this question')
    left, right = sorted((question.index(value), len(value)) for value in choices)
    if left[0] + left[1] > right[0]:
        raise ValueError('Overlapping alternatives in the public question')
    return tuple(index for index, value in enumerate(choices, 1) if value not in reply)


def check_candidate(carrier, originals, *, comparisons=None):
    """Preserve all focused-question review rules in addition to the new visible source."""
    originals = tuple(originals)
    focused.check_candidate(carrier, originals)
    if comparisons is None:
        comparisons = (None,) * len(originals)
    for block, opening, choices in zip(carrier.split(SECTION_BREAK), originals, comparisons, strict=True):
        reply = block.partition(PARAGRAPH_BREAK)[2]
        if source_guard(opening)(reply):
            raise ValueError('Invalid situation continuation')
        if choices is not None and missing_choices(focused.question(opening), reply, choices):
            raise ValueError('Missing a selected alternative in the corresponding reply')


# The trusted chat boundaries belong to the frozen Qwen3 base, never to carrier text.
QWEN_BASE = bytes.fromhex('8fd655b82d968992a5e69b769c90e651c069b9a011a39b43ed01566fbd5ce57c')
SYSTEM = '<|im_start|>system\n'
USER = '<|im_end|>\n<|im_start|>user\n'
ASSISTANT = '<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n'
ENTRY = re.compile(r'(0|[1-9][0-9]{0,9})=(0|-[1-9][0-9]{0,4})')


def validate_row(raw):
    """The fixed probe ranks 64 distinct ordinary tokens, including on a natural stop."""
    if len(raw) != PRIMARY_RAW_CHOICES + 1 or raw[0] not in ('end=0', 'end=1'):
        raise ValueError('Missing public prediction fields')
    seen = set()
    previous = None
    for field in raw[1:]:
        match = ENTRY.fullmatch(field)
        if not match:
            raise ValueError('Malformed public prediction')
        token, delta = map(int, match.groups())
        if token >= 2**31 or token in seen or delta < -32768:
            raise ValueError('Invalid public prediction')
        rank = (-delta, token)
        if (previous is None and delta != 0) or (previous is not None and rank <= previous):
            raise ValueError('Unexpected public prediction order')
        previous = rank
        seen.add(token)


def header(model, opening, *, style=STYLE):
    prompt = situation(opening) + focused.question(opening)
    return (model.trusted(SYSTEM) + model.tokenize(style) + model.trusted(USER)
            + model.tokenize(prompt) + model.trusted(ASSISTANT))


class PublicSender:
    """One public calibration run. Only visible prompt and answer tokens enter prediction."""

    def __init__(self, model, make_header=header, guard_for=source_guard):
        if model.plain_profile != QWEN_BASE:
            raise ValueError('Expected the matching public Qwen3 profile')
        self.model = model
        self.make_header = make_header
        self.guard_for = guard_for
        self.render = model.render
        self.tokenize = model.tokenize
        self.last_stop = None
        self.opening = None

    def predict(self, prefix):
        opening, separator, body = self.render(prefix).partition(PARAGRAPH_BREAK)
        if not separator:
            raise ValueError('Missing public opening boundary')
        front = opening + separator
        if self.opening != opening:
            self.initial = self.tokenize(front)
            self.header = self.make_header(self.model, opening)
            self.guard = self.guard_for(opening)
            self.opening = opening
        if prefix[:len(self.initial)] != self.initial:
            raise ValueError('Noncanonical public opening')
        tokens = self.header + prefix[len(self.initial):]
        if not self.header or len(tokens) >= 2048:
            raise ValueError('Outside the public prediction window')
        raw = self.model.raw_prediction(tokens)
        row = checked_prediction(self.model, prefix, front, body.encode(), raw, self.guard)
        self.last_stop = prefix if raw[0] == 'end=1' else None
        return row

    def natural_end(self, prefix):
        return self.last_stop == prefix


def replay_section(model, prefix, body, *, make_header=header, guard_for=source_guard):
    """Recompute one visible section on an independent public reference session."""
    if model.plain_profile != QWEN_BASE:
        raise ValueError('Expected the matching public Qwen3 profile')
    front = model.render(prefix)
    opening = front.removesuffix(PARAGRAPH_BREAK)
    if opening == front:
        raise ValueError('Unrecognized public opening')
    yield from conditioned_replay(model, prefix, body, front, make_header(model, opening), guard_for(opening))


def conditioned_replay(model, prefix, body, front, header, guard):
    """Replay a fixed chat prefix, filtering rows against the actual visible token pieces."""
    if not header or len(header) + len(body) >= 2048:
        raise ValueError('Outside the public prediction window')
    # Prediction at the last prompt token selects the first answer token.
    predictions = model.replay_rows(len(header) - 1, header + body)
    visible = b''
    for index, raw in zip(range(len(body) + 1), predictions, strict=True):
        if index:
            visible += model.render_raw((body[index - 1],))
        row = checked_prediction(model, prefix + body[:index], front, visible, raw, guard)
        yield row, raw[0] == 'end=1'


def checked_prediction(model, prefix, front, visible, raw, guard):
    validate_row(raw)
    return condition_row(prefix, front.encode(), visible, raw, model.tokenize_raw, model.render_raw,
                         guard=guard, allow_forced=True)


def decode_fixture(carrier, model, root_for_salt, authenticate):
    """Read the fixed public experiment. The model supplies the tokenizer and causal replay only."""
    if model.plain_profile != QWEN_BASE:
        raise ValueError('Expected the matching public Qwen3 profile')
    receiver_cues(carrier)  # Validate the complete set, including duplicate questions, before inference.

    def replay(prefix, body):
        return replay_section(model, prefix, body)

    return rolling.decode_sized(carrier, predictor_fingerprint(QWEN_BASE), root_for_salt, model, authenticate,
                                parts=PAIRED_PART_BYTES, replay=replay)
