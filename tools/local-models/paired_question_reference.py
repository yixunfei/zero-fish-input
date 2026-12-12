"""Host-only paired discussion of public Mandarin questions recovered from the carrier."""

from hashlib import sha256
import re

import mandarin_source_reference as mandarin
from topic_continuation_reference import PAIRED_PART_BYTES, authored_title, validate_authored_openings


STYLE = (
    '请用自然的中文回答读者提出的具体问题，写一篇约四百字的分析。读者已经看过原文。'
    '只在题目的场景内讨论，紧扣原有的选择，说明各自对谁合适，为什么。'
    '可以分段举例说明不同条件如何影响判断。例子要明确是假设，不编造原文中没有的事实。'
    '原有的安排不变。不能新增或复述时间、数量、人名、地名、规定和手续。'
    '缺少依据时说清楚无法判断的原因。直接写正文，不加标题、列表或序号。'
)
PRIMARY = '主题：{}\n读者的问题：{}\n请围绕问题中的做法逐项比较，结合实际困难解释取舍。'
FOLLOW_UP = '主题：{}\n读者的问题：{}\n补充主题：{}\n{}\n请在原来的场景里展开这个补充话题，具体说明怎么做。'
SENTENCES = re.compile(r'[^。！？]+[。！？]')
# Never turn an unfinished sentence or a fragment after a comma into a standalone instruction.
RULES_SHA256 = sha256(
    b'ZeroInput public Mandarin paired questions v2 reject exact paragraph copies in rows\0' + bytes.fromhex(mandarin.RULES_SHA256)
    + bytes(PAIRED_PART_BYTES) + '\0'.join((STYLE, PRIMARY, FOLLOW_UP, SENTENCES.pattern)).encode('utf-8')
).hexdigest()


def predictor_fingerprint(plain_profile):
    if not isinstance(plain_profile, bytes) or len(plain_profile) != 32:
        raise ValueError('Expected a frozen model fingerprint')
    return sha256(plain_profile + bytes.fromhex(RULES_SHA256)).digest()


def _final_sentence(opening):
    # Apply the existing byte, title, control and role delimiter checks to the entire opening.
    mandarin.source_cue(opening)
    paragraph = opening.partition('\n')[2]
    sentences = SENTENCES.findall(paragraph)
    if ''.join(sentences) != paragraph or not sentences or any(not item[:-1].strip() for item in sentences):
        raise ValueError('Expected a complete public Mandarin paragraph')
    return sentences[-1]


def source_guard(opening):
    """Exclude the token that completes a copy, even inside a longer continuation."""
    _final_sentence(opening)
    paragraph = opening.partition('\n')[2]
    check = mandarin.source_guard(opening)

    def guard(text):
        if paragraph in text:
            return 'copied-paragraph'
        return check(text)

    return guard


def cues(openings):
    """Use only the visible pair. No lookup by a known title or access to previous model output."""
    validate_authored_openings(openings, part_bytes=PAIRED_PART_BYTES)
    result = {}
    for main, follow_up in zip(openings[::2], openings[1::2], strict=True):
        subject = authored_title(main)
        question = _final_sentence(main)
        result[main] = PRIMARY.format(subject, question)
        result[follow_up] = FOLLOW_UP.format(subject, question, authored_title(follow_up), _final_sentence(follow_up))
    return result


def receiver_cues(carrier):
    return cues(mandarin.authored_carrier_openings(carrier, part_bytes=PAIRED_PART_BYTES))
