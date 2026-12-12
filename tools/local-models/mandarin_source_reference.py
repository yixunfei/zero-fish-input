"""Host-only Mandarin commentary on visible public source paragraphs."""

from hashlib import sha256
import re
import unicodedata

from interval_reference import PARAGRAPH_BREAK
from sectioned_reference import SECTION_BREAK, SENTENCE_ENDS
from topic_continuation_reference import (AUTHORED_TOPIC_RULES_SHA256, HAN, NUMERALS, PAIRED_PART_BYTES,
                                          REPEATED_MARK, authored_carrier_openings, authored_title,
                                          plain_prose_violation, repeated_punctuation_violation)


STYLE = (
    '用自然的中文写一篇约四百字的实用短文。分成几个互相衔接的自然段，具体解释每个选择的理由和局限。'
    '从读者日常遇到的问题写起。选取题目所说的场景，比较不同做法。假设情况发生变化，再分析取舍会怎样改变。'
    '只讨论判断方法。不能自行补充具体时间、数量、人名、地点、规定或办理手续。实际要求以原文为准。'
    '直接写正文，不加标题、序号或列表，避免重复和空话。'
)
CUE = '主题：{}。哪些条件会影响选择？请结合常见情形展开说明，并指出哪些信息还需要核实。'
MAX_SOURCE_BYTES = 1024
RESERVED = ('<|', '|>')
PROSE = re.compile(rf'(?:{HAN}|[，。！？：；、（）“”‘’《》—…\n])+')
MEASURE = re.compile(
    rf'[{NUMERALS}兩半几][个個多来余]?(?:小[時时]|[分秒刻][钟鐘]?|天|周|星期|月|年|[點点時时]|场|名|位|人|组|份|次|件|元|米|公里|成|倍|张|把|盒|只|台)'
    rf'|[{NUMERALS}兩](?:到|至)?[{NUMERALS}兩]|(?:上午|下午|中午|晚间|晚上|早晨|凌晨)[{NUMERALS}兩]'
)
FORMALITIES = (
    '签字', '签名', '签收', '签章', '盖章', '登记', '注册', '预约', '报名', '申请', '填表', '审批', '审核',
    '排号', '取号', '领号', '取票', '购票', '验票', '出示', '身份证', '证件', '押金', '收费', '缴费', '罚款',
    '专人', '管理员', '工作人员', '负责人', '主办方', '组织方', '管理团队', '管理系统',
)
RULES_SHA256 = sha256(
    b'ZeroInput Mandarin title commentary with forced rows v1\0' + bytes.fromhex(AUTHORED_TOPIC_RULES_SHA256)
    + MAX_SOURCE_BYTES.to_bytes(2, 'big')
    + '\0'.join((STYLE, CUE, *RESERVED, PROSE.pattern, MEASURE.pattern, REPEATED_MARK.pattern, *FORMALITIES)).encode()
).hexdigest()


def predictor_fingerprint(plain_profile):
    """Bind the selected model's plain topic profile before applying the rolling layout."""
    if not isinstance(plain_profile, bytes) or len(plain_profile) != 32:
        raise ValueError('Expected a frozen model fingerprint')
    return sha256(plain_profile + bytes.fromhex(RULES_SHA256)).digest()


def source_cue(opening):
    """Never put a protected paragraph or its literal quantities into the prompt."""
    title = authored_title(opening)
    paragraph = opening.partition('\n')[2]
    if (len(paragraph.encode()) > MAX_SOURCE_BYTES or any(marker in paragraph for marker in RESERVED)
            or any(unicodedata.category(char).startswith('C') for char in paragraph)):
        raise ValueError('Invalid Mandarin public source paragraph')
    return CUE.format(title)


def source_guard(opening):
    """Apply only to generated prose. Quoted facts stay in the authenticated original."""
    source_cue(opening)
    paragraph = opening.partition('\n')[2]
    absent = tuple(term for term in FORMALITIES if term not in paragraph)

    def guard(text):
        violation = plain_prose_violation(text) or repeated_punctuation_violation(text)
        if violation:
            return violation
        if not PROSE.fullmatch(text):
            return 'non-mandarin-prose'
        if MEASURE.search(text):
            return 'specific-measure'
        if any(term in text for term in absent):
            return 'unmentioned-procedure'
        return None

    return guard


def review_surface(carrier, originals, *, parts=PAIRED_PART_BYTES):
    """Sender-side review of a finished public sample. Passing still requires an independent fact check."""
    openings = authored_carrier_openings(carrier, part_bytes=parts)
    if openings != tuple(originals):
        raise ValueError('The protected source paragraphs or titles changed')
    findings = []
    for number, (block, opening, length) in enumerate(
            zip(carrier.split(SECTION_BREAK), openings, parts, strict=True), 1):
        if not length:
            continue
        body = block.partition(PARAGRAPH_BREAK)[2]
        if not body.endswith(tuple(SENTENCE_ENDS)):
            findings.append((number, 'unfinished-sentence'))
        if opening.partition('\n')[2] in body:
            findings.append((number, 'verbatim-source'))
        violation = source_guard(opening)(body)
        if violation:
            findings.append((number, violation))
    return tuple(findings)
