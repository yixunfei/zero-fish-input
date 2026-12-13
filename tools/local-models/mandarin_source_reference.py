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


# The brief drawing experiment also binds this vocabulary to its own predictor.
MEDIA = re.compile(r'水彩笔|水彩|水粉|油彩|油画颜料|丙烯颜料|彩色铅笔|彩铅|铅笔|炭笔|粉彩|油画棒')
MEDIUM_NAMES = {'油画颜料': '油彩', '彩色铅笔': '彩铅'}


def media(text):
    return {MEDIUM_NAMES.get(term, term) for term in MEDIA.findall(text)}


# Ink may describe a visual resemblance. Keep it in sender review only.
_INK = re.compile(r'墨迹|墨水|墨汁|墨色|[水浓淡焦泼蘸用]墨')


_REVIEW_TERMS = (
    ('identity-or-record', ('身份', '实名', '冒名', '录入', '建档', '个人信息', '个人资料')),
    ('permission-or-proof', ('许可', '授权', '凭证', '证明文件', '证明材料', '批准书', '通行证', '法规')),
    ('payment-or-benefit', ('付费', '付款', '支付', '补贴', '补助', '报销', '退款', '保证金')),
)
_MARKING = re.compile(r'(?:放|贴|写|打|做|留|加|画)(?:上|下|出|一个|一处|一格)?(标记)|贴上?(标签)|(编上?号)')
_FIXED_TIME = re.compile(r'(?:时间|时段|时长|日程|场次)(?:已经|已|是)?固定|固定的?(?:时间|时段|时长|日程|场次)')
_COUNT_CHARS = rf'{NUMERALS}兩\d'
_SCHEDULE_COUNT = re.compile(
    rf'(?<![第{_COUNT_CHARS}])([{_COUNT_CHARS}]+)[个個]?(?:不同的?)?(时间段|时段|场次|场(?=活动|会议|演出|课程))'
)
_INCOMPLETE_DURATION = re.compile(
    rf'[{_COUNT_CHARS}]\s*(?:至|到|—)\s*(?:[分秒刻][钟鐘]|[个個]?小[时時])'
)
_STATEMENT = re.compile(r'[^。！？\n]+[。！？\n]?')
_NEW_RULE = re.compile(
    r'(?<![无没未不])(?<!没有)(?<!并非)(?<!是否)规定(?!的|中|外|内|上|下|了哪些|吗|时间内)(?=[\u3400-\u9fff：])'
    r'|(?<![非不])(?<!是否)(?:仅限|只允许|一律)(?=[\u3400-\u9fff])'
)
_ASSURANCE = re.compile(
    r'(?<!是否)(?<![不未难怎岂])(?<!无法)(?<!不可)(?:能够|可以|能|可)(?:保证(?!金)|确保)'
    r'|(?<!是否)(?<![不未难])一定(?:会|能|有|是|不会)'
)
_SCHEDULE_CHANGE = re.compile(
    r'(?:活动|会议|课程|演出|开放|营业|闭馆|开场|结束)(?:开始|结束|持续)?(?:时间|时段|时长)?'
    r'(?:可能|可以|应当|应该|需要|适当|建议|会|要|可|需|应|更){0,4}(?:提前|推迟|延长|缩短|调整|变更|改期|灵活)'
    r'|(?:提前|推迟|延长|缩短|调整|变更)(?:活动|会议|课程|演出|开放|营业|闭馆|开场|结束)(?:时间|时段|时长)'
)


def review_claims(opening, body):
    """Flag possible new premises for human review, including conditional statements."""
    paragraph = opening.partition('\n')[2]
    declared = media(paragraph)
    if declared and media(body) - declared:
        yield 'new-art-medium'
    if declared and _INK.search(body) and not _INK.search(paragraph):
        yield 'possible-ink-switch'
    for category, terms in _REVIEW_TERMS:
        if any(term in body and term not in paragraph for term in terms):
            yield category
    if set(_MARKING.findall(body)) - set(_MARKING.findall(paragraph)):
        yield 'new-marking'
    if _FIXED_TIME.search(paragraph):
        if _SCHEDULE_CHANGE.search(body):
            yield 'fixed-schedule-change'
        if set(_SCHEDULE_COUNT.findall(body)) - set(_SCHEDULE_COUNT.findall(paragraph)):
            yield 'new-schedule-count'
    if _INCOMPLETE_DURATION.search(body):
        yield 'incomplete-duration'
    # Match complete statements so that dropping a condition before a comma
    # or changing a source question into an assertion still triggers review.
    supported = set(_declarations(paragraph))
    added = set(_declarations(body)) - supported
    for category, pattern in (('new-rule', _NEW_RULE), ('new-assurance', _ASSURANCE)):
        if any(pattern.search(statement) for statement in added):
            yield category


def _declarations(text):
    for match in _STATEMENT.finditer(text):
        if not match[0].endswith('？'):
            yield match[0].rstrip('。！\n')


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
        findings.extend((number, reason) for reason in review_claims(opening, body))
    return tuple(findings)
