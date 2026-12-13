"""Host experiment with one self-contained discussion question per public opening."""

from collections import Counter
from hashlib import sha256
import re

import mandarin_source_reference as mandarin
import paired_question_reference as paired
from interval_reference import PARAGRAPH_BREAK
from sectioned_reference import SECTION_BREAK
from topic_continuation_reference import HAN, NUMERALS, PAIRED_PART_BYTES, authored_carrier_openings, validate_authored_openings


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


# Sender review only. Never change the prediction rows or the receiver based
# on these signals. Comparisons must stay within a single question and reply.
_EITHER_OR = re.compile(r'在[^。！？]{1,40}[和与或][^。！？]{1,40}之间(?:做出?|作出?)?选择')
_YES_NO = re.compile(r'选择(?:是否|要不要|能否)')
_EQUAL = re.compile(rf'(?:平分|均分|平均分配)({HAN}{{1,6}})(?=[，：、]|$)')
_SHARE_ACTION = re.compile(
    r'(?<![不没非])(?:平分|均分|平均分配)(?:时|的时候|的过程中)，?'
    r'(?:可能|就|会|还|建议|应该|应当|需要|可以|可|应|要|适当){0,4}[多少]分(?:配)?给'
)
_ACTION_PAIR = re.compile(rf'([随边即])({HAN})\1({HAN})')
_LEAD = re.compile(rf'^[“‘（\s]*({HAN}{{2}})')


def _repeated_action(prompt, body):
    # In e.g. 随借随还 the two verbs describe different steps.
    for marker, first, second in _ACTION_PAIR.findall(prompt):
        if first == second:
            continue
        for verb in (first, second):
            repeated = (marker + verb) * 2
            if repeated in body and repeated not in prompt:
                return True
    return False


def review_replies(questions, replies):
    """Return section numbers and reason codes, without including any source text."""
    starts = []
    findings = []
    for index, (prompt, body) in enumerate(zip(questions, replies, strict=True), 1):
        lead = _LEAD.match(body)
        starts.append(lead[1] if lead else None)
        if _EITHER_OR.search(prompt) and not _YES_NO.search(prompt) and _YES_NO.search(body):
            findings.append((index, 'changed-choice'))
        if _repeated_action(prompt, body):
            findings.append((index, 'repeated-action'))
        if re.search('平分|均分|平均分配', prompt) and _SHARE_ACTION.search(body):
            findings.append((index, 'unequal-share'))
            continue
        for clause in re.split('[。！？；\n]', body):
            equal = _EQUAL.search(clause)
            if not equal or equal[1] not in prompt:
                continue
            # Match the stated allocation itself, not a difference in demand or usage.
            rest = clause[equal.end():]
            unequal = re.search(equal[1] + r'(?:数?量|份额)(?:不一(?!定)|不同|不均|有差异)', rest)
            if unequal and not re.search('避免|防止|不会|并非|并不|按需|按实际', rest[:unequal.start()]):
                findings.append((index, 'unequal-share'))
                break
    frequencies = Counter(starts)
    findings.extend((i, 'repeated-lead') for i, lead in enumerate(starts, 1)
                    if lead and frequencies[lead] > 1 and frequencies[lead] * 2 > len(starts))
    return tuple(findings)


def check_candidate(carrier, originals):
    """Reject known problems before human review. This check cannot certify meaning."""
    prompts = cues(originals)
    findings = mandarin.review_surface(carrier, originals)
    if findings:
        raise ValueError('Flagged public continuation')
    replies = tuple(block.partition(PARAGRAPH_BREAK)[2] for block in carrier.split(SECTION_BREAK))
    for opening, reply in zip(prompts, replies, strict=True):
        if source_guard(opening)(reply):
            raise ValueError('Invalid focused question continuation')
    if review_replies(prompts.values(), replies):
        raise ValueError('Flagged reply consistency or repetition')
