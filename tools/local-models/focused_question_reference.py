"""Host experiment with one self-contained discussion question per public opening."""

from hashlib import sha256
import re

import mandarin_source_reference as mandarin
import paired_question_reference as paired
from interval_reference import PARAGRAPH_BREAK
from sectioned_reference import SECTION_BREAK
from topic_continuation_reference import NUMERALS, PAIRED_PART_BYTES, authored_carrier_openings, validate_authored_openings


STYLE = (
    '你在给读者回信。用自然、具体的中文回答这个问题，约三百字。'
    '先给出你的建议，再结合不同情况解释原因。用“如果”引出假设。'
    '只讨论如何做选择，不要编造现场情况，不写具体数字、时刻、地点或手续。'
    '直接写正文，不加称呼、落款、标题、序号或列表。'
)
LIMIT = 96
# The general Mandarin guard already rejects Arabic digits and explicit measures.
# These phrases can also occur at token boundaries inside a longer reply.
EXTRA = re.compile(
    rf'[{NUMERALS}兩]+个?(?:时段|时间段|场次|小时|刻钟|號|号|楼|层)'
    rf'|[{NUMERALS}兩](?:至|到|—)(?:分钟|小时|秒钟|刻钟)'
)
RULES_SHA256 = sha256(
    b'ZeroInput independent final public question v1\0' + bytes.fromhex(paired.RULES_SHA256)
    + bytes((*PAIRED_PART_BYTES, LIMIT)) + '\0'.join((STYLE, EXTRA.pattern, '？')).encode()
).hexdigest()


def predictor_fingerprint(plain_profile):
    return sha256(paired.predictor_fingerprint(plain_profile) + bytes.fromhex(RULES_SHA256)).digest()


def question(opening):
    # Neither a title nor a different section supplies missing context.
    final = paired.final_sentence(opening)
    if (not final.endswith('？') or len(final) > LIMIT or not mandarin.PROSE.fullmatch(final)
            or mandarin.source_guard(opening)(final) or EXTRA.search(final)):
        raise ValueError('Expected a short standalone Mandarin question')
    return final


def source_guard(opening):
    prompt = question(opening)
    check = paired.source_guard(opening)

    def guard(text):
        if prompt in text:
            return 'copied-question'
        if EXTRA.search(text):
            return 'specific-measure'
        return check(text)

    return guard


def cues(openings):
    validate_authored_openings(openings, part_bytes=PAIRED_PART_BYTES)
    result = {opening: question(opening) for opening in openings}
    if len(set(result.values())) != len(result):
        raise ValueError('Repeated public question')
    return result


def receiver_cues(carrier):
    return cues(authored_carrier_openings(carrier, part_bytes=PAIRED_PART_BYTES))


def check_candidate(carrier, originals):
    """Reject known problems before human review. This check cannot certify meaning."""
    prompts = cues(originals)
    findings = mandarin.review_surface(carrier, originals)
    if findings:
        raise ValueError('Flagged public continuation')
    for block, opening in zip(carrier.split(SECTION_BREAK), prompts, strict=True):
        if source_guard(opening)(block.partition(PARAGRAPH_BREAK)[2]):
            raise ValueError('Invalid focused question continuation')
