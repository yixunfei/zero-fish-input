"""Public host calibration for single-light drawing studies. No application entry point."""

from hashlib import sha256
import json
import re

import brief_drawing_reference as brief
import compact_answer_reference as compact
import context_question_reference as context
import mandarin_source_reference as mandarin
from topic_continuation_reference import HAN


LIGHT = re.compile(r'(?:^|，)光从(左上|左下|右上|右下)方照过来。$')
OPPOSITE = {'左上': '右下', '右下': '左上', '右上': '左下', '左下': '右上'}
SUBJECTS = ('高光', '投影')
HINT = '这次练习约定高光偏{}，投影偏{}。请分别明确写出这两个方向。'
CLAUSE = re.compile(r'(高光|投影)((?:(?!高光|投影)[^，。！？；：、])*)')
LOCATION = re.compile(r'[左右][上下]|中心|中央|正中|[左右上下]两侧|左右|上下|两边|两侧')
ECHO = re.compile(rf'({HAN}{{2,6}})\1')
NEGATION = re.compile(r'不|别|勿|避免|切忌|远离|无需')
INK = '墨'
RULES = json.dumps([LIGHT.pattern, OPPOSITE, SUBJECTS, HINT, CLAUSE.pattern, LOCATION.pattern,
                    ECHO.pattern, INK, NEGATION.pattern], ensure_ascii=False, sort_keys=True, separators=(',', ':')).encode()
PROFILE = compact._profile(sha256(b'ZeroInput public drawing study v1\0' + brief.PROFILE + RULES).digest())


def placement(opening):
    scene, question = context.situation(opening), context.focused.question(opening)
    light = LIGHT.search(scene)
    if light and all(subject in question for subject in SUBJECTS):
        return dict(zip(SUBJECTS, (light[1], OPPOSITE[light[1]]), strict=True))
    return {}


def style(opening):
    positions = placement(opening)
    return brief.STYLE + (HINT.format(*positions.values()) if positions else '')


def header(model, opening):
    return context.header(model, opening, style=style(opening))


def source_guard(opening):
    base = brief.source_guard(opening)
    prompt = context.situation(opening) + context.focused.question(opening)
    avoid_ink = bool(mandarin.media(prompt)) and INK not in prompt
    positions = placement(opening)

    def check(text):
        violation = base(text)
        if violation:
            return violation
        if avoid_ink and INK in text:
            return 'undeclared-ink'
        if ECHO.search(text):
            return 'adjacent-repeat'
        if positions:
            for subject, description in CLAUSE.findall(text):
                if any(place != positions[subject] for place in LOCATION.findall(description)):
                    return 'exercise-placement'
        return None

    return check


def pencil_review(opening, reply):
    """Sender only. Unexpected compounds and brush comparisons need a person to review them."""
    prompt = context.situation(opening) + context.focused.question(opening)
    media = mandarin.media(prompt)
    if not media or not media <= {'铅笔', '彩铅'}:
        return ()

    def compounds(text):
        # Exclude recognized pencil names before looking for new uses of 铅.
        remainder = mandarin.MEDIA.sub(' ', text).replace('铅芯', ' ')
        return set(re.findall(rf'铅{HAN}?', remainder))

    findings = []
    if compounds(reply) - compounds(prompt):
        findings.append('unrecognized-pencil-term')
    if any(tool in reply and tool not in prompt for tool in ('笔刷', '毛笔', '排刷', '画刷', '刷子')):
        findings.append('possible-brush-switch')
    return tuple(findings)


def check_candidate(text, sources):
    """Only the sender requires a complete, separately stated placement for each subject."""
    context.check_candidate(text, sources)
    for opening, block in zip(sources, text.split(context.SECTION_BREAK), strict=True):
        reply = block.partition(context.PARAGRAPH_BREAK)[2]
        if source_guard(opening)(reply):
            raise ValueError('Invalid drawing study reply')
        if pencil_review(opening, reply):
            raise ValueError('Review the drawing tools in this reply')
        positions = placement(opening)
        if not positions:
            continue
        stated = set()
        for clause in re.split(r'[，。！？；：、]', reply):
            for subject, description in CLAUSE.findall(clause):
                if positions[subject] in description:
                    # The negative can precede the subject, as in "不要把高光画在…".
                    if NEGATION.search(clause):
                        raise ValueError('Ambiguous drawing study placement')
                    stated.add(subject)
        if stated != positions.keys():
            raise ValueError('Missing a drawing study placement')


def encode(sources, model, salt, root_for_salt, seal):
    sources = tuple(sources)
    context.cues(sources)
    sender = context.PublicSender(model, header, source_guard)
    text = compact._encode(sources, sender, PROFILE, salt, root_for_salt, seal)
    check_candidate(text, sources)
    return text


def decode(carrier, model, root_for_salt, authenticate):
    if model.plain_profile != context.QWEN_BASE:
        raise ValueError('Expected the matching public Qwen3 profile')
    context.receiver_cues(carrier)

    def replay(prefix, body):
        return context.replay_section(model, prefix, body, make_header=header, guard_for=source_guard)

    return compact._decode(carrier, model, PROFILE, replay, root_for_salt, authenticate)
