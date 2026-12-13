"""Host-only experiment with an authenticated first sentence in each public reply."""

from hashlib import sha256
import re

import context_question_reference as context
import mandarin_source_reference as mandarin
import rolling_section_reference as rolling
from interval_reference import PARAGRAPH_BREAK, SALT_BYTES
from sectioned_reference import SECTION_BREAK, envelope_context, parse_section
from topic_continuation_reference import HAN, PAIRED_PART_BYTES, authored_carrier_openings


STYLE = (
    '你在续写一封简短的中文回信。开头已经给出了建议，接着用日常口语说明具体怎么做、为什么管用，'
    '写一段约一百八十字。直接续写，不复述开头，不重新选择，不加总结。只谈读者手边的东西，'
    '不能添加新的人物、设施、规定、时间或数量。'
)
LEAD = re.compile(rf'(?:{HAN}|[，、]){{1,63}}。')


def predictor_fingerprint(plain):
    rules = b'ZeroInput public first answer sentence after final question v1\0'
    return sha256(rules + context.predictor_fingerprint(plain) + (STYLE + '\0' + LEAD.pattern).encode()).digest()


def split_opening(opening):
    before, mark, lead = opening.rpartition('？')
    source = before + mark
    if (not mark or not LEAD.fullmatch(lead) or not re.search(HAN, lead)
            or context.source_guard(source)(lead)):
        raise ValueError('Invalid public answer lead')
    return source, lead


def locked_openings(sources, leads):
    """Preflight author text before sealing. Sender review rules never run on the reader."""
    locked = _combine(sources, leads)
    for opening in locked:
        if any(mandarin.review_claims(*split_opening(opening))):
            raise ValueError('Flagged public answer lead')
    return locked


def _combine(sources, leads):
    sources = tuple(sources)
    context.cues(sources)
    result = []
    for source, lead in zip(sources, leads, strict=True):
        opening = source + lead
        if split_opening(opening) != (source, lead):
            raise ValueError('Ambiguous answer boundary')
        result.append(opening)
    return tuple(result)


def header(model, opening):
    source, lead = split_opening(opening)
    prompt = context.situation(source) + context.focused.question(source)
    return (model.trusted(context.SYSTEM) + model.tokenize(STYLE) + model.trusted(context.USER)
            + model.tokenize(prompt) + model.trusted(context.ASSISTANT) + model.tokenize(lead))


def continuation_guard(opening):
    source, lead = split_opening(opening)
    check = context.source_guard(source)
    return lambda text: 'copied-lead' if lead in text else check(text)


class PublicSender:
    """One public calibration run. Only visible prompt and answer tokens enter prediction."""

    def __init__(self, model):
        if model.plain_profile != context.QWEN_BASE:
            raise ValueError('Expected the matching public Qwen3 profile')
        self.model = model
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
            self.header = header(self.model, opening)
            self.guard = continuation_guard(opening)
            self.opening = opening
        if prefix[:len(self.initial)] != self.initial:
            raise ValueError('Noncanonical public opening')
        tokens = self.header + prefix[len(self.initial):]
        if not self.header or len(tokens) >= 2048:
            raise ValueError('Outside the public prediction window')
        raw = self.model.raw_prediction(tokens)
        row = context.checked_prediction(self.model, prefix, front, body.encode(), raw, self.guard)
        self.last_stop = prefix if raw[0] == 'end=1' else None
        return row

    def natural_end(self, prefix):
        return self.last_stop == prefix


def _blocks(text):
    openings = authored_carrier_openings(text, part_bytes=PAIRED_PART_BYTES)
    for opening, block in zip(openings, text.split(SECTION_BREAK), strict=True):
        yield opening, block.partition(PARAGRAPH_BREAK)[2]


def project(carrier):
    """Move exactly the first sentence inside the existing authenticated opening."""
    sources, leads, continuations = [], [], []
    for source, answer in _blocks(carrier):
        lead, stop, rest = answer.partition('。')
        if not stop or not rest.strip() or rest[0].isspace():
            raise ValueError('Expected a public lead followed by a continuation')
        sources.append(source)
        leads.append(lead + stop)
        continuations.append(rest)
    locked = _combine(sources, leads)
    return PARAGRAPH_BREAK.join(o + PARAGRAPH_BREAK + c for o, c in zip(locked, continuations, strict=True))


def display(projected):
    """Move the authenticated sentence to the beginning of the reply, without normalization."""
    sections = []
    for opening, rest in _blocks(projected):
        source, lead = split_opening(opening)
        sections.append(source + PARAGRAPH_BREAK + lead + rest)
    carrier = PARAGRAPH_BREAK.join(sections)
    if project(carrier) != projected:
        raise ValueError('Noncanonical answer boundary')
    return carrier


def checked_projection(carrier, model):
    """Require the same continuation tokens before and after moving the visible lead."""
    if model.plain_profile != context.QWEN_BASE:
        raise ValueError('Expected the matching public Qwen3 profile')
    projected = project(carrier)
    for (source, answer), (opening, rest) in zip(_blocks(carrier), _blocks(projected), strict=True):
        _, _, actual = parse_section(source + PARAGRAPH_BREAK + answer, model, strict_tail=True)
        _, _, suffix = parse_section(opening + PARAGRAPH_BREAK + rest, model, strict_tail=True)
        lead = split_opening(opening)[1]
        if actual != model.tokenize(lead) + suffix:
            raise ValueError('Token crosses a protected answer boundary')
    return projected


def check_candidate(carrier, model, sources, leads, *, comparisons=None):
    sources = tuple(sources)
    expected = locked_openings(sources, leads)
    projected = checked_projection(carrier, model)
    for (opening, rest), original in zip(_blocks(projected), expected, strict=True):
        if opening != original or continuation_guard(opening)(rest):
            raise ValueError('Changed or repeated public lead or invalid continuation')
    context.check_candidate(carrier, sources, comparisons=comparisons)


def preflight(sources, leads, comparisons):
    locked = locked_openings(sources, leads)
    if comparisons is not None:
        for source, lead, choices in zip(sources, leads, comparisons, strict=True):
            if choices is not None and context.missing_choices(context.focused.question(source), lead, choices):
                raise ValueError('Missing a protected alternative in the answer lead')
    return locked


def encode_fixture(sources, leads, model, salt, root_for_salt, seal, *, comparisons=None):
    """Seal the public fixture against all fixed text. Withhold the entire candidate on any finding."""
    sender = PublicSender(model)
    sources, leads = tuple(sources), tuple(leads)
    comparisons = tuple(comparisons) if comparisons is not None else None
    locked = preflight(sources, leads, comparisons)
    if not isinstance(salt, bytes) or len(salt) != SALT_BYTES:
        raise ValueError('Invalid public salt')
    base = predictor_fingerprint(context.QWEN_BASE)
    profile = rolling.sized_profile_for(base, PAIRED_PART_BYTES)
    wire = seal(salt, profile, envelope_context(locked, part_bytes=PAIRED_PART_BYTES))
    projected = rolling.encode_sized(locked, wire, salt, base, root_for_salt, sender, parts=PAIRED_PART_BYTES)
    carrier = display(projected)
    check_candidate(carrier, model, sources, leads, comparisons=comparisons)
    return carrier


def reader(model):
    def replay(prefix, body):
        front = model.render(prefix)
        opening = front.removesuffix(PARAGRAPH_BREAK)
        return context.conditioned_replay(model, prefix, body, front, header(model, opening), continuation_guard(opening))

    return replay


def decode_fixture(carrier, model, root_for_salt, authenticate):
    projected = checked_projection(carrier, model)
    return rolling.decode_sized(projected, predictor_fingerprint(context.QWEN_BASE), root_for_salt, model,
                                authenticate, parts=PAIRED_PART_BYTES, replay=reader(model))
