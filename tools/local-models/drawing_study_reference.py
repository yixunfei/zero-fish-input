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


_DRY_TOOLS = frozenset(('铅笔', '彩铅', '炭笔'))
_BRUSHES = ('笔刷', '毛笔', '排刷', '画刷', '刷子', '干刷', '湿刷')
_PENS = ('圆珠笔', '钢笔', '签字笔', '中性笔', '马克笔')
_PAINT = ('厚涂', '颜料', '调色板', '调色刀', '刮刀')


def pencil_review(opening, reply):
    """Sender only. Unexpected compounds and brush comparisons need a person to review them."""
    prompt = context.situation(opening) + context.focused.question(opening)
    media = mandarin.media(prompt)
    if not media or not media <= _DRY_TOOLS:
        return ()

    def compounds(text):
        # Exclude recognized pencil names before looking for new uses of 铅.
        remainder = mandarin.MEDIA.sub(' ', text).replace('铅芯', ' ')
        return set(re.findall(rf'铅{HAN}?', remainder))

    findings = []
    if compounds(reply) - compounds(prompt):
        findings.append('unrecognized-pencil-term')
    if any(tool in reply and tool not in prompt for tool in _BRUSHES):
        findings.append('possible-brush-switch')
    if any(tool in reply and tool not in prompt for tool in _PENS):
        findings.append('possible-pen-switch')
    if any(tool in reply and tool not in prompt for tool in _PAINT):
        findings.append('possible-paint-switch')
    return tuple(findings)


def _validate_terms(prompts, required_terms):
    if required_terms is None:
        return
    if (not isinstance(required_terms, tuple) or len(required_terms) != len(prompts)
            or not any(required_terms)):
        raise ValueError('Expected selected drawing terms aligned with the visible prompts')
    for prompt, terms in zip(prompts, required_terms, strict=True):
        if (not isinstance(terms, tuple) or len(terms) > len(prompt)
                or any(not isinstance(term, str) or not 2 <= len(term) <= len(prompt)
                       or not re.fullmatch(HAN + '+', term) or term not in prompt for term in terms)
                or len(set(terms)) != len(terms)):
            raise ValueError('Expected distinct drawing terms from this situation or question')


def term_findings(reply, terms):
    """Return one-based positions only. Literal presence cannot establish factual accuracy."""
    findings = []
    for index, term in enumerate(terms, 1):
        if term not in reply:
            findings.append((index, 'missing-term'))
        elif any(prefix + term in reply for prefix in ('没有', '不是', '并非', '不画', '不见')):
            findings.append((index, 'possible-negation'))
    return tuple(findings)


# Sender review only. A cast shadow may fall on the support even when the highlight cannot.
_OBJECT = re.compile(rf'上的({HAN}{{2,8}})(?=，光从)')
_HIGHLIGHT = re.compile(rf'高光(?:应当|应该|应|可|则)?(?:留|落|画|放)?在({HAN}{{1,12}}?)的[左右][上下]')

# Only the author fixes placement in this narrow exercise format. Keep these checks
# out of the probability rules so an existing public carrier remains decodable.
_SETUP = re.compile(rf'(.+)，光从([左右][上下])方照过来，({HAN}{{2,8}})的高光偏([左右][上下])，投影偏([左右][上下])。')
_RELIGHT = re.compile(r'光(?:线)?从|(?:选择|改用|调整|改变|移动|设置).{0,12}(?:光线|光照|光源)')
_MOVE = re.compile(r'左|右|中心|中央|正中|两侧|位置|移|挪|放|落|到|偏|朝|向|反转|(?:高光|投影).{0,5}在')


def fixed_light(opening):
    """Validate only an explicit setup, without inferring real-world lighting from the subject."""
    scene = context.situation(opening)
    if '光从' not in scene or not ('高光偏' in scene or '投影偏' in scene):
        return None
    match = _SETUP.fullmatch(scene)
    if not match:
        raise ValueError('Incomplete drawing setup')
    description, light, subject, highlight, shadow = match.groups()
    if (highlight != light or shadow != OPPOSITE[light] or subject not in description
            or subject not in context.focused.question(opening)):
        raise ValueError('Inconsistent drawing setup')
    return subject, highlight, shadow


def placement_review(opening, reply):
    layout = fixed_light(opening)
    if layout is None:
        return False
    subject, highlight, shadow = layout
    # Allow an exact restatement on its own. A matching substring inside a negation
    # or a clause naming another object is insufficient.
    restatements = {prefix + term + verb + direction + suffix
                    for term, direction in zip(SUBJECTS, (highlight, shadow), strict=True)
                    for prefix in ('', subject + '的') for verb in ('在', '偏', '') for suffix in ('', '方')}
    for clause in re.split('[，。！？；：、]', reply):
        if clause in restatements:
            continue
        if _RELIGHT.search(clause) or (_MOVE.search(clause) and any(term in clause for term in SUBJECTS)):
            return True
    return False


def _check_reply(index, opening, reply, required_terms):
    if required_terms is not None and term_findings(reply, required_terms[index]):
        raise ValueError('Review the selected drawing terms in this reply')
    if source_guard(opening)(reply):
        raise ValueError('Invalid drawing study reply')
    if pencil_review(opening, reply):
        raise ValueError('Review the drawing tools in this reply')
    if placement_review(opening, reply):
        raise ValueError('Review changes to the fixed drawing setup')
    positions = placement(opening)
    if not positions:
        return
    depicted = _OBJECT.search(context.situation(opening))
    if depicted and depicted[1] in context.focused.question(opening):
        if any(depicted[1] not in target for target in _HIGHLIGHT.findall(reply)):
            raise ValueError('Review the object receiving the highlight')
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


def check_candidate(text, sources, *, required_terms=None):
    """Only the sender requires a complete, separately stated placement for each subject."""
    sources = tuple(sources)
    context.check_candidate(text, sources)
    if required_terms is not None:
        _validate_terms(context.cues(sources).values(), required_terms)
    for index, (opening, block) in enumerate(zip(sources, text.split(context.SECTION_BREAK), strict=True)):
        reply = block.partition(context.PARAGRAPH_BREAK)[2]
        _check_reply(index, opening, reply, required_terms)


def encode(sources, model, salt, root_for_salt, seal, *, required_terms=None):
    sources = tuple(sources)
    _validate_terms(context.cues(sources).values(), required_terms)
    for opening in sources:
        fixed_light(opening)
    sender = context.PublicSender(model, header, source_guard)

    def review(index, opening, reply):
        _check_reply(index, opening, reply, required_terms)

    text = compact._encode(sources, sender, PROFILE, salt, root_for_salt, seal, review_section=review)
    context.check_candidate(text, sources)
    return text


def decode(carrier, model, root_for_salt, authenticate):
    if model.plain_profile != context.QWEN_BASE:
        raise ValueError('Expected the matching public Qwen3 profile')
    context.receiver_cues(carrier)

    def replay(prefix, body):
        return context.replay_section(model, prefix, body, make_header=header, guard_for=source_guard)

    return compact._decode(carrier, model, PROFILE, replay, root_for_salt, authenticate)
