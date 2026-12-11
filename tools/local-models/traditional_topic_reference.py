"""Host-only continuation rules for the public authored Traditional Chinese profile."""

from hashlib import sha256
import re

from topic_continuation_reference import AUTHORED_TOPIC_RULES_SHA256, NUMERALS, authored_title, plain_prose_violation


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
LATIN_LETTER = re.compile(r'[A-Za-z\u00c0-\u00d6\u00d8-\u00f6\u00f8-\u024f\uff21-\uff3a\uff41-\uff5a]')
ENUMERATED_LINE = re.compile(rf'(?m)^[ \t　]*[（(]?[{NUMERALS}兩]+[、.．）)]')
TRADITIONAL_TOPIC_RULES_SHA256 = sha256(
    b'ZeroInput authored traditional public prose v1\0' + bytes.fromhex(AUTHORED_TOPIC_RULES_SHA256)
    + '\0'.join((TRADITIONAL_TOPIC_STYLE, TRADITIONAL_TITLE_CUE, LATIN_LETTER.pattern, ENUMERATED_LINE.pattern,
                 *(value for entry in CHARACTER_TABLE_HASHES.items() for value in entry))).encode('utf-8')
).hexdigest()


def traditional_cue(opening):
    return TRADITIONAL_TITLE_CUE.format(authored_title(opening))


def verified_character_table(directory, name):
    raw = (directory / name).read_bytes()
    if sha256(raw).hexdigest() != CHARACTER_TABLE_HASHES[name]:
        raise ValueError(f'The pinned OpenCC character table differs: {name}')
    return {source: tuple(targets.split()) for source, targets in
            (line.split('\t') for line in raw.decode('utf-8').splitlines())}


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
        if not self.simplified_only.isdisjoint(text):
            return 'simplified-only-character'
        if LATIN_LETTER.search(text):
            return 'latin-letter'
        if ENUMERATED_LINE.search(text):
            return 'enumerated-line'
        return plain_prose_violation(text.translate(self.for_lexical_checks))
