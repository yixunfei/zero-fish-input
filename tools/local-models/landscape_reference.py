"""Host-only public fictional landscape exercise with eight distinct visible subjects."""

from hashlib import sha256
import json
import re

import compact_answer_reference as compact
import context_question_reference as context
from topic_continuation_reference import HAN


STYLE = (
    '按读者的要求写一段虚构的中文写景短文，约一百到一百二十字。用具体的细节描写眼前景物，'
    '保留题目中引号里的词语，不要加引号。只写一个自然段，不加标题、字数或写作建议，不添加人物、地名或事件。'
)
SUBJECT = re.compile(rf'“({HAN}{{2,8}})”')
EXCLUDED = ('\n', '（', '）', '字数', '共计', '“', '”', '可以这样写', '建议你')
RULES = json.dumps([STYLE, SUBJECT.pattern, EXCLUDED], ensure_ascii=False, separators=(',', ':')).encode()
PROFILE = compact._profile(sha256(b'ZeroInput public fictional landscape v1\0'
                                  + context.predictor_fingerprint(context.QWEN_BASE) + RULES).digest())


def cues(openings):
    prompts = context.cues(openings)
    subjects = {}
    for opening, prompt in prompts.items():
        match = SUBJECT.search(context.situation(opening))
        if not match or prompt.count('“') != 1 or prompt.count('”') != 1:
            raise ValueError('Expected a single quoted landscape subject')
        subjects[opening] = match[1]
    for opening, prompt in prompts.items():
        if any(other != opening and subject in prompt for other, subject in subjects.items()):
            raise ValueError('Overlapping landscape subjects')
    return subjects


def header(model, opening):
    return context.header(model, opening, style=STYLE)


def source_guard(opening):
    base = context.source_guard(opening)

    def check(text):
        violation = base(text)
        if violation:
            return violation
        if any(marker in text for marker in EXCLUDED):
            return 'landscape-aside'
        return None

    return check


def review(text, sources):
    """Report literal discrepancies for the sender. These checks cannot assess meaning."""
    subjects = cues(sources)
    if tuple(context.receiver_cues(text)) != tuple(subjects):
        raise ValueError('Changed landscape source')
    findings = []
    seen = set()
    for n, (opening, block) in enumerate(zip(subjects, text.split(context.SECTION_BREAK), strict=True), 1):
        reply = block.partition(context.PARAGRAPH_BREAK)[2]
        subject = subjects[opening]
        violation = source_guard(opening)(reply)
        if violation:
            findings.append((n, violation))
        if subject not in reply:
            findings.append((n, 'missing-subject'))
        elif any(word + subject in reply for word in ('没有', '不见', '并非', '不是')):
            findings.append((n, 'possible-negation'))
        if any(other != opening and noun in reply for other, noun in subjects.items()):
            findings.append((n, 'other-subject'))
        repeated = False
        for clause in re.findall(rf'{HAN}{{6,}}', reply):
            repeated |= clause in seen
            seen.add(clause)
        if repeated:
            findings.append((n, 'repeated-clause'))
    return tuple(findings)


def check_candidate(text, sources):
    sources = tuple(sources)
    context.check_candidate(text, sources)
    if review(text, sources):
        raise ValueError('Flagged landscape continuation')


def encode(sources, model, salt, root_for_salt, seal):
    sources = tuple(sources)
    cues(sources)
    sender = context.PublicSender(model, header, source_guard)
    text = compact._encode(sources, sender, PROFILE, salt, root_for_salt, seal)
    check_candidate(text, sources)
    return text


def decode(carrier, model, root_for_salt, authenticate):
    if model.plain_profile != context.QWEN_BASE:
        raise ValueError('Expected the matching public Qwen3 profile')
    cues(context.receiver_cues(carrier))

    def replay(prefix, body):
        return context.replay_section(model, prefix, body, make_header=header, guard_for=source_guard)

    return compact._decode(carrier, model, PROFILE, replay, root_for_salt, authenticate)
