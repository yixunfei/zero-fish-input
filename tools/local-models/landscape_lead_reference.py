"""Host-only public scenery calibration with an authenticated sentence per reply."""

from hashlib import sha256

import compact_answer_reference as compact
import context_question_reference as context
import landscape_reference as landscape
import locked_answer_reference as locked


STYLE = (
    '从给出的首句接着写一段中文写景散文，再写一百五十到两百字。沿用原来的时间、地点、天气和观察角度。'
    '先细看景物的颜色和纹理，再写它的动态，最后把视线移远，描写周围的光影。'
    '只写一个自然段，不重复首句，不引入人物、地名或事件，不讲道理，不做总结。'
)
PROFILE = compact._profile(sha256(b'ZeroInput public landscape with visible leads v1\0'
                                  + landscape.PROFILE + compact.BASE + STYLE.encode()).digest())


def _crops(text):
    return {name for name, words in (('wheat', ('麦田', '麦穗', '小麦', '麦浪')),
                                     ('rice', ('稻田', '稻穗', '水稻', '稻谷')))
            if any(word in text for word in words)}


def review(text, sources):
    """Sender-only flags. A comparison with another crop may also trigger review."""
    sources = tuple(sources)
    findings = list(landscape.review(text, sources))
    for index, (prompt, block) in enumerate(zip(context.cues(sources).values(),
                                                text.split(context.SECTION_BREAK), strict=True), 1):
        declared = _crops(prompt)
        if declared and _crops(block.partition(context.PARAGRAPH_BREAK)[2]) - declared:
            findings.append((index, 'new-crop'))
    return tuple(findings)


def preflight(sources, leads):
    """Run the same whole-document checks on the visible authored sentences before sealing."""
    sources, leads = tuple(sources), tuple(leads)
    openings = locked.locked_openings(sources, leads)
    visible = context.PARAGRAPH_BREAK.join(source + context.PARAGRAPH_BREAK + lead
                                           for source, lead in zip(sources, leads, strict=True))
    context.check_candidate(visible, sources)
    if review(visible, sources):
        raise ValueError('Flagged landscape lead')
    return openings


def header(model, opening):
    source, lead = locked.split_opening(opening)
    return context.header(model, source, style=STYLE) + model.tokenize(lead)


def guard(opening):
    source, lead = locked.split_opening(opening)
    check = landscape.source_guard(source)
    return lambda text: 'copied-lead' if lead in text else check(text)


def check_candidate(text, model, sources, leads):
    sources = tuple(sources)
    locked.check_candidate(text, model, sources, leads)
    if review(text, sources):
        raise ValueError('Flagged landscape continuation')


def encode(sources, leads, model, salt, root_for_salt, seal, *, observe=None):
    """Only the generated suffixes may carry bits. Withhold the document on any finding."""
    sources, leads = tuple(sources), tuple(leads)
    openings = preflight(sources, leads)
    sender = context.PublicSender(model, header, guard)
    projected = compact._encode(openings, sender, PROFILE, salt, root_for_salt, seal, observe=observe)
    carrier = locked.display(projected)
    check_candidate(carrier, model, sources, leads)
    return carrier


def decode(carrier, model, root_for_salt, authenticate):
    """Recover the eight prompt pairs and leads from the carrier without sender review state."""
    projected = locked.checked_projection(carrier, model)
    landscape.cues(context.receiver_cues(carrier))

    def replay(prefix, body):
        return context.replay_section(model, prefix, body, make_header=header, guard_for=guard)

    return compact._decode(projected, model, PROFILE, replay, root_for_salt, authenticate)
