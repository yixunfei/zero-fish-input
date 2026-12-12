"""Public model continuations conditioned on topic instead of protected facts."""

from collections import Counter
from hashlib import sha256
import re
import unicodedata

import interval_reference as codec
from model_interval_rows import probability_row
from sectioned_reference import HEADING, SECTION_BREAK, checked_opening, checked_parts, envelope_context


PRIMARY_RAW_CHOICES = 64
WIDER_RAW_CHOICES = 256
GUARD_REASONS = frozenset((
    'numeric-character', 'specific-detail-or-markup', 'control-character', 'asserted-procedure',
    'specific-duration', 'plain-prose-format', 'repeated-punctuation', 'simplified-only-character',
    'latin-letter', 'enumerated-line', 'non-mandarin-prose', 'specific-measure', 'unmentioned-procedure',
))


TOPICS = {
    '## 河畔图书馆活动时间': (
        '比较公开活动的可选时段。依次谈到出门和抵达的弹性、等待成本、临时变动的应对，'
        '以及按个人需要选择时段的方法。讨论一般原则。'),
    '## 工作室物料分发': (
        '比较公平分配工作室物料的方法。谈均分与按需求分配各有什么得失，'
        '如何利用可共用和会用完的不同物料，以及实际分配之前怎样确认需求。'),
    '## 展厅签到路线': (
        '比较参观场所的步行路线。谈路线指示、通行方便程度和对场地的熟悉程度，'
        '也谈如何根据现场能看到的信息判断路程和改选路线。'),
    '## 工具归还安排': (
        '比较集中归还和随用随还的工具管理方式。谈工具交接、核对状态、'
        '物品不齐时的处理，以及使用区和归还处之间的协调。'),
}
COMPANION_TOPICS = (
    ('## 等待与行程变动\n这一节补充讨论等待和调整行程的一般做法。',
     '就参加公共活动写一段完整的讨论。谈出发前怎样预留调整余地，'
     '到场后怎样判断继续等待是否合适，以及事后怎样改进下一次的安排。'),
    ('## 共用物料的周转\n这一节补充讨论短缺和借用的一般处理方法。',
     '写一段关于手工工作室的物料周转说明。谈如何识别常用与偶尔使用的工具，'
     '物料不够时如何保留替代方案，以及如何观察新的分配方法是否有效。'),
    ('## 路线的现场核对\n这一节补充讨论核对路线时可以观察的线索。',
     '写一段关于在陌生的展示场所寻找路线的说明。谈先确定方向再看标识的好处，'
     '如何辨认走错的迹象，以及怎样把现场观察与已经知道的路线结合起来。'),
    ('## 归还时的状态核对\n这一节补充讨论物品交接的一般检查。',
     '写一段关于共用物品如何保持可用状态的说明。谈归还时怎样分辨物品是否完整，'
     '怎样确认交接，以及怎样避免影响后来的使用者。'),
)
PAIRED_PART_BYTES = (7, 23, 22, 22, 22, 22, 22, 22)
PROMPT_STYLE = (
    '写一篇连贯的中文说明文，围绕指定主题深入讨论一般做法。分多个自然段，每段从不同角度展开。'
    '用可观察的现象和条件推理支撑判断。不要为具体活动设定日期、时段、数量、地点或规章，'
    '也不要假定读者所在场地有某种安排。直接写正文，保留正常的行文标点。'
    '避免编号、标题、列表、重复和写作过程说明。'
)
CANDIDATE_LIMIT = 24
CONTINUATION_LIMIT = 6_000
NUMERALS = '〇零一二两三四五六七八九十百千万'
SPECIFIC = (
    r'(?m)^[ \t]*(?:[#>`*~]|[-+](?:\s|$))',
    rf'(?:上午|中午|下午|凌晨|晚上|傍晚)[{NUMERALS}]+[点时]',
    rf'[{NUMERALS}]+(?:月[初{NUMERALS}]|号(?:室|门|台)|张纸|把剪刀|盒彩笔|把尺子)',
    r'(?:周|星期)[一二三四五六日天]|[东西南北](?:门|侧|厅)',
    r'(?:无需|不用|不需要|不必|免于|未要求|免)(?:(?:提前|事先|预先))?(?:登记|签到|预约|付费)',
    r'(?i:https?://|www\.)',
)
SPECIFIC_PATTERNS = tuple(re.compile(value) for value in SPECIFIC)
TOPIC_RULES_SHA256 = sha256(
    b'ZeroInput fact-isolated public topics v1\0'
    + CANDIDATE_LIMIT.to_bytes(2, 'big') + CONTINUATION_LIMIT.to_bytes(2, 'big')
    + '\0'.join((PROMPT_STYLE, *SPECIFIC, *(value for pair in TOPICS.items() for value in pair))).encode('utf-8')
).hexdigest()
PAIRED_TOPIC_RULES_SHA256 = sha256(
    b'ZeroInput paired public topics v1\0' + bytes.fromhex(TOPIC_RULES_SHA256) + bytes(PAIRED_PART_BYTES)
    + '\0'.join(value for pair in COMPANION_TOPICS for value in pair).encode('utf-8')
).hexdigest()
PROCEDURAL_STYLE = PROMPT_STYLE + (
    '涉及资格、限制或必须达到的条件时，只讨论需要核对哪些信息，以及怎样找到可信的说明。'
    '可以比较做法和观察结果。场所的实际要求以可查的原文为准。'
)
PROCEDURAL_ACTION = r'(?:归还|借用|换领|补领|领取|分发|入场|进场|签到|参与|参加)'
BETWEEN_WORDS = r'[^。！？；，、：\n]'
PROCEDURAL_CLAIMS = (
    rf'{PROCEDURAL_ACTION}{BETWEEN_WORDS}{{0,6}}(?:资格|条件|要求|标准|门槛)(?:之一)?(?:包括|如下|为|是|有)',
    rf'{PROCEDURAL_ACTION}{BETWEEN_WORDS}{{0,6}}(?:必须|务必|一律|仅限|只允许|禁止|不得)',
    rf'(?:必须|务必|一律){BETWEEN_WORDS}{{0,8}}{PROCEDURAL_ACTION}',
    rf'(?:不允许|不可以|禁止|拒绝|不得|仅限|只允许)(?:直接|自行)?{PROCEDURAL_ACTION}',
    rf'(?:方可|方能|才能|才可)(?:予以|办理|完成)?{PROCEDURAL_ACTION}',
)
PROCEDURAL_PATTERNS = tuple(re.compile(rule) for rule in PROCEDURAL_CLAIMS)
PROCEDURAL_TOPIC_RULES_SHA256 = sha256(
    b'ZeroInput public procedure discussion v1\0' + bytes.fromhex(PAIRED_TOPIC_RULES_SHA256)
    + '\0'.join((PROCEDURAL_STYLE, *PROCEDURAL_CLAIMS)).encode('utf-8')
).hexdigest()
PLAIN_PROSE_STYLE = PROCEDURAL_STYLE + (
    '使用连续的普通文字，不使用强调标记、编号或多余空行。'
    '将具体时长留给已给出的事实和正式说明。可以讨论适当留出余地。'
)
DURATION = rf'[{NUMERALS}半几]+(?:多|余)?(?:个?小时|分钟|秒钟?|刻钟|天|周|个月|年)'
DURATION_PATTERN = re.compile(DURATION)
INLINE_MARKUP = frozenset('*_`#')
REPEATED_MARK = re.compile(r'([^\w\s])(?:\s*\1){7}')
PLAIN_TOPIC_RULES_SHA256 = sha256(
    b'ZeroInput plain public continuation with exact sentence tail v1\0'
    + bytes.fromhex(PROCEDURAL_TOPIC_RULES_SHA256)
    + '\0'.join((PLAIN_PROSE_STYLE, DURATION, ''.join(sorted(INLINE_MARKUP)))).encode('utf-8')
).hexdigest()
AUTHORED_TOPIC_STYLE = PLAIN_PROSE_STYLE + (
    '举例时只使用题目场景里常见的事物，不转换场所，也不借其他场景作类比。'
)
AUTHORED_TITLE_CUE = '公开主题为「{}」。说明在这一场景里可怎样观察、判断和处理。'
AUTHORED_TITLE_LIMIT = 32
HAN = r'[\u3400-\u4dbf\u4e00-\u9fff]'
AUTHORED_TITLE_PATTERN = re.compile(rf'{HAN}+(?:[ 、]{HAN}+)*')
AUTHORED_TOPIC_RULES_SHA256 = sha256(
    b'ZeroInput authored public titles with exact sentence tail v1\0'
    + bytes.fromhex(PLAIN_TOPIC_RULES_SHA256) + bytes((AUTHORED_TITLE_LIMIT, *PAIRED_PART_BYTES))
    + '\0'.join((HEADING, AUTHORED_TITLE_PATTERN.pattern, AUTHORED_TOPIC_STYLE, AUTHORED_TITLE_CUE)).encode('utf-8')
).hexdigest()


def public_cue(opening, *, paired=False):
    checked_opening(opening)
    title = opening.partition('\n')[0]
    if title in TOPICS:
        return TOPICS[title]
    if paired:
        for companion, cue in COMPANION_TOPICS:
            if opening == companion:
                return cue
    raise ValueError('No matching public topic for the selected profile')


def paired_openings(openings):
    if tuple(opening.partition('\n')[0] for opening in openings) != tuple(TOPICS):
        raise ValueError('Expected the four authored topics in profile order')
    return tuple(value for original, (companion, _) in zip(openings, COMPANION_TOPICS, strict=True)
                 for value in (original, companion))


def authored_title(opening):
    checked_opening(opening)
    title = opening.partition('\n')[0][len(HEADING):]
    if len(title) > AUTHORED_TITLE_LIMIT or not AUTHORED_TITLE_PATTERN.fullmatch(title):
        raise ValueError('Invalid authored public section title')
    return title


def authored_cue(opening):
    """Use the visible title verbatim. The opening paragraph stays outside inference."""
    return AUTHORED_TITLE_CUE.format(authored_title(opening))


def validate_authored_openings(openings, *, part_bytes=PAIRED_PART_BYTES):
    envelope_context(openings, part_bytes=part_bytes)
    if len({authored_title(opening) for opening in openings}) != len(openings):
        raise ValueError('Expected distinct authored public section titles')


def authored_carrier_openings(carrier, *, part_bytes=PAIRED_PART_BYTES):
    """Validate the visible layout before passing any section to a replay backend."""
    codec.visible_bytes(carrier)
    count = checked_parts(part_bytes)
    first, *rest = carrier.split(SECTION_BREAK, count)
    if len(rest) != count - 1:
        raise ValueError('Unexpected authored section count')
    openings = []
    for block, length in zip((first, *(HEADING + part for part in rest)), part_bytes, strict=True):
        if length == 0:
            openings.append(block)
            continue
        opening, separator, body = block.partition(codec.PARAGRAPH_BREAK)
        if not separator or not body.strip():
            raise ValueError('Expected a visible continuation in every active authored section')
        openings.append(opening)
    validate_authored_openings(openings, part_bytes=part_bytes)
    return tuple(openings)


def continuation_violation(text):
    if any(unicodedata.category(char).startswith('N') for char in text):
        return 'numeric-character'
    if any(pattern.search(text) for pattern in SPECIFIC_PATTERNS):
        return 'specific-detail-or-markup'
    if any(unicodedata.category(char).startswith('C') and char != '\n' for char in text):
        return 'control-character'
    return None


def procedural_violation(text):
    violation = continuation_violation(text)
    if violation:
        return violation
    if any(pattern.search(text) for pattern in PROCEDURAL_PATTERNS):
        return 'asserted-procedure'
    return None


def plain_prose_violation(text):
    violation = procedural_violation(text)
    if violation:
        return violation
    if DURATION_PATTERN.search(text):
        return 'specific-duration'
    if (any(char in INLINE_MARKUP or '\ufe00' <= char <= '\ufe0f' or '\U000e0100' <= char <= '\U000e01ef'
            for char in text) or (text and text[0].isspace()) or '\n\n\n' in text):
        return 'plain-prose-format'
    return None


def repeated_punctuation_violation(text):
    if any(unicodedata.category(match[1]).startswith('P') for match in REPEATED_MARK.finditer(text)):
        return 'repeated-punctuation'
    return None


def _candidate_status(token, prefix, opening_prefix, body, tokenize, render, guard, split_character):
    suffix = render((token,))
    if not suffix:
        return 'empty'
    if len(body) + len(suffix) > CONTINUATION_LIMIT:
        return 'byte-limit'
    try:
        text = (body + suffix).decode('utf-8', errors='strict')
    except UnicodeDecodeError as failure:
        if split_character is not None and split_character(token, failure):
            return 'admitted-split'
        return 'incomplete-utf8' if failure.reason == 'unexpected end of data' else 'invalid-utf8'
    try:
        codec.visible_bytes(text)
    except ValueError:
        return 'visibility'
    violation = guard(text)
    if violation:
        return violation if violation in GUARD_REASONS else 'guard'
    if tokenize(opening_prefix + body + suffix) != prefix + (token,):
        return 'retokenization'
    return 'admitted'


def condition_row(prefix, opening_prefix, body, raw_row, tokenize, render, *, guard=continuation_violation,
                  allow_forced=False, split_character=None, counts=None):
    """Filter native logits on the visible body and keep canonical token boundaries."""
    if not raw_row or raw_row[0] not in ('end=0', 'end=1'):
        raise ValueError('Expected a bounded native prediction row')
    if raw_row[0] == 'end=1':
        if counts is not None:
            counts['natural-end'] += 1
        return None
    candidates = []
    for entry in raw_row[1:]:
        token, delta = map(int, entry.split('='))
        status = _candidate_status(token, prefix, opening_prefix, body, tokenize, render, guard, split_character)
        if counts is not None:
            counts[status] += 1
        if status not in ('admitted', 'admitted-split'):
            continue
        candidates.append((token, delta))
        if len(candidates) == CANDIDATE_LIMIT:
            break
    if len(candidates) == 1 and allow_forced:
        # Completing a constrained token sequence consumes a visible position without narrowing the interval.
        return ((candidates[0][0], codec.TOTAL),)
    if len(candidates) < 2:
        return None
    top = max(delta for _, delta in candidates)
    return probability_row((token, delta - top) for token, delta in candidates)


def condition_wider_row(prefix, opening_prefix, body, raw_row, tokenize, render, *, guard=continuation_violation,
                        split_character=None, counts=None):
    """Use the wider native ranking only after the primary ranking has no legal token."""
    if len(raw_row) != WIDER_RAW_CHOICES + 1:
        raise ValueError('Expected the full wider native prediction row')
    # The wider pass rechecks the primary candidates. Count each inspected rank once.
    primary_counts = Counter() if counts is not None else None
    primary = condition_row(prefix, opening_prefix, body, raw_row[:PRIMARY_RAW_CHOICES + 1], tokenize, render,
                            guard=guard, allow_forced=True, split_character=split_character, counts=primary_counts)
    if primary is not None or raw_row[0] == 'end=1':
        if counts is not None:
            counts.update(primary_counts)
        return primary
    return condition_row(prefix, opening_prefix, body, raw_row, tokenize, render, guard=guard, allow_forced=True,
                         split_character=split_character, counts=counts)
