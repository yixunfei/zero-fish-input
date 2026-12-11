"""Host-only continuation rules for the public authored Traditional Chinese profile."""

from hashlib import sha256
import re
import unicodedata

from topic_continuation_reference import (AUTHORED_TOPIC_RULES_SHA256, NUMERALS, PRIMARY_RAW_CHOICES, REPEATED_MARK,
                                          WIDER_RAW_CHOICES, authored_title, plain_prose_violation,
                                          repeated_punctuation_violation)
from utf8_group_reference import MAX_CHARACTER_TOKENS, MAX_SPLIT_STARTS_PER_ROW


CHARACTER_TABLE_HASHES = {
    'STCharacters.txt': '9207708da9f2e2a248f39c457b2fccad26ec42e7efaf47a860e6900464f4cac5',
    'TSCharacters.txt': '6b5a0a799bea2bb22c001f635eaa3fc2904310f0c08addbff275477a80ecf09a',
}
TRADITIONAL_TOPIC_STYLE = (
    '用繁體中文寫連貫的說明文。第一句直接說明題目中的現象，從不同角度寫成自然段。'
    '舉例只用題目場景裡常見的事物。說明觀察所見及其意義，保留質疑與核對的餘地。'
    '採用常用中文詞語和標點，不加標題、編號、列表、英文或排版符號。'
    '不要自行補定日期、數量、時長、地點、資格或規則。涉及具體值或要求時，以可查的原文為準。'
)
TRADITIONAL_TITLE_CUE = '公開主題是「{}」。說明此處值得觀察的現象，以及可怎樣理解。'
TRADITIONAL_EDITOR_STYLE = (
    '你是繁體中文編輯。依讀者給出的題目寫一篇可直接刊登的說明短文。'
    '第一句交代具體內容，再從不同角度說明原因、影響和限制，每個角度都用一個完整的自然段。'
    '只寫正文，使用自然的繁體中文詞語和標點。'
    '以一般情境為例，保留不確定性。日期、數量、地點與規定以原資料為準。'
)
TRADITIONAL_SOURCE_STYLE = (
    '你是繁體中文編輯。依題目與公開原文續寫一篇完整的說明文章，充分展開成幾個互有銜接的自然段。'
    '先解釋原文的重點，再把原文提到的原因、意義或限制各自說清楚。'
    '使用原文的專業術語，保留原文的確定程度。只寫正文，避免重述題目或逐字改寫原文。'
    '不補充原文未提到的程序、結論或數值。'
)
TRADITIONAL_SOURCE_CUE = '題目：{}\n原文：{}'
TRADITIONAL_SOURCE_LIMIT = 1024
TRADITIONAL_SOURCE_MARKERS = ('<|', '|>')
LATIN_LETTER = re.compile(r'[A-Za-z\u00c0-\u00d6\u00d8-\u00f6\u00f8-\u024f\uff21-\uff3a\uff41-\uff5a]')
ENUMERATED_LINE = re.compile(rf'(?m)^[ \t　]*[（(]?[{NUMERALS}兩]+[、.．）)]')
ASCII_IDENTIFIER = re.compile(r'[A-Za-z][A-Za-z0-9_-]*')
SOURCE_ACRONYM = re.compile(r'[A-Z]{2,12}(?:-[A-Z]{2,12})?')
TRADITIONAL_TOPIC_RULES_SHA256 = sha256(
    b'ZeroInput authored traditional public prose v1\0' + bytes.fromhex(AUTHORED_TOPIC_RULES_SHA256)
    + '\0'.join((TRADITIONAL_TOPIC_STYLE, TRADITIONAL_TITLE_CUE, LATIN_LETTER.pattern, ENUMERATED_LINE.pattern,
                 *(value for entry in CHARACTER_TABLE_HASHES.items() for value in entry))).encode('utf-8')
).hexdigest()
TRADITIONAL_EDITOR_RULES_SHA256 = sha256(
    b'ZeroInput authored traditional title-only cue v1\0' + bytes.fromhex(TRADITIONAL_TOPIC_RULES_SHA256)
    + TRADITIONAL_EDITOR_STYLE.encode('utf-8')
).hexdigest()
TRADITIONAL_SOURCE_RULES_SHA256 = sha256(
    b'ZeroInput authored traditional exact public citation v1\0' + bytes.fromhex(TRADITIONAL_TOPIC_RULES_SHA256)
    + TRADITIONAL_SOURCE_LIMIT.to_bytes(2, 'big')
    + '\0'.join((TRADITIONAL_SOURCE_STYLE, TRADITIONAL_SOURCE_CUE, *TRADITIONAL_SOURCE_MARKERS)).encode('utf-8')
).hexdigest()
TRADITIONAL_SOURCE_ACRONYM_RULES_SHA256 = sha256(
    b'ZeroInput public source acronyms with exact sentence ending v1\0'
    + bytes.fromhex(TRADITIONAL_SOURCE_RULES_SHA256)
    + '\0'.join((ASCII_IDENTIFIER.pattern, SOURCE_ACRONYM.pattern)).encode('ascii')
).hexdigest()
TRADITIONAL_SOURCE_FORCED_RULES_SHA256 = sha256(
    b'ZeroInput source acronyms with full-weight forced tokens v1\0'
    + bytes.fromhex(TRADITIONAL_SOURCE_ACRONYM_RULES_SHA256)
).hexdigest()
TRADITIONAL_SOURCE_PUNCTUATION_RULES_SHA256 = sha256(
    b'ZeroInput source continuation without repeated punctuation v1\0'
    + bytes.fromhex(TRADITIONAL_SOURCE_FORCED_RULES_SHA256)
    + b'\0Unicode category P\0' + REPEATED_MARK.pattern.encode('ascii')
).hexdigest()
TRADITIONAL_SOURCE_WIDER_ROW_RULES_SHA256 = sha256(
    b'ZeroInput source continuation with a wider empty-row search v1\0'
    + bytes.fromhex(TRADITIONAL_SOURCE_PUNCTUATION_RULES_SHA256)
    + PRIMARY_RAW_CHOICES.to_bytes(2, 'big') + WIDER_RAW_CHOICES.to_bytes(2, 'big')
).hexdigest()
TRADITIONAL_SOURCE_GROUPED_UTF8_RULES_SHA256 = sha256(
    b'ZeroInput source continuation with deterministic UTF-8 groups v1\0'
    + bytes.fromhex(TRADITIONAL_SOURCE_WIDER_ROW_RULES_SHA256)
    + bytes((MAX_CHARACTER_TOKENS, MAX_SPLIT_STARTS_PER_ROW))
).hexdigest()


def traditional_cue(opening):
    return TRADITIONAL_TITLE_CUE.format(authored_title(opening))


def traditional_editor_cue(opening):
    return authored_title(opening)


def traditional_source_cue(opening):
    title = authored_title(opening)
    paragraph = opening.partition('\n')[2]
    if (len(paragraph.encode('utf-8')) > TRADITIONAL_SOURCE_LIMIT
            or any(marker in paragraph for marker in TRADITIONAL_SOURCE_MARKERS)
            or any(unicodedata.category(char).startswith('C') for char in paragraph)):
        raise ValueError('Invalid public source paragraph for this profile')
    return TRADITIONAL_SOURCE_CUE.format(title, paragraph)


def verified_character_table(directory, name):
    raw = (directory / name).read_bytes()
    if sha256(raw).hexdigest() != CHARACTER_TABLE_HASHES[name]:
        raise ValueError(f'The pinned OpenCC character table differs: {name}')
    return {source: tuple(targets.split()) for source, targets in
            (line.split('\t') for line in raw.decode('utf-8').splitlines())}


def _followed_by_mark(match):
    return match.end() < len(match.string) and unicodedata.category(match.string[match.end()]).startswith('M')


class TraditionalProse:
    def __init__(self, simplified_to_traditional, traditional_to_simplified):
        traditional_forms = {target for targets in simplified_to_traditional.values() for target in targets}
        traditional_forms.update(traditional_to_simplified)
        self.simplified_only = frozenset(simplified_to_traditional).difference(traditional_forms)
        self.for_lexical_checks = str.maketrans({source: targets[0] for source, targets in traditional_to_simplified.items()})

    @classmethod
    def from_opencc(cls, directory):
        return cls(verified_character_table(directory, 'STCharacters.txt'),
                   verified_character_table(directory, 'TSCharacters.txt'))

    def violation(self, text):
        return self._violation(text, ())

    def source_acronym_guard(self, opening, *, reject_repeated_punctuation=False):
        """Accept exact acronyms from the visible opening, including a pending final prefix."""
        traditional_source_cue(opening)
        paragraph = opening.partition('\n')[2]
        acronyms = frozenset(match[0] for match in ASCII_IDENTIFIER.finditer(paragraph)
                             if SOURCE_ACRONYM.fullmatch(match[0]) and not _followed_by_mark(match))

        def guard(text):
            violation = self._violation(text, acronyms)
            if not violation and reject_repeated_punctuation:
                return repeated_punctuation_violation(text)
            return violation

        return guard

    def _violation(self, text, acronyms):
        if not self.simplified_only.isdisjoint(text):
            return 'simplified-only-character'
        if LATIN_LETTER.search(text) and not self._uses_only_source_acronyms(text, acronyms):
            return 'latin-letter'
        if ENUMERATED_LINE.search(text):
            return 'enumerated-line'
        return plain_prose_violation(text.translate(self.for_lexical_checks))

    @staticmethod
    def _uses_only_source_acronyms(text, acronyms):
        if not acronyms:
            return False

        def unreviewed(match):
            word = match[0]
            if _followed_by_mark(match):
                return word
            if word in acronyms or (match.end() == len(text) and any(term.startswith(word) for term in acronyms)):
                return ''
            return word

        return LATIN_LETTER.search(ASCII_IDENTIFIER.sub(unreviewed, text)) is None
