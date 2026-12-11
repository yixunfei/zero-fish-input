"""Compare public window carrier surfaces with topic-matched control excerpts."""

import argparse
from hashlib import sha256
import json
from pathlib import Path
import re
import unicodedata

import interval_reference as codec
import sectioned_reference as sections
from window_interval_reference import ParagraphWindowModel, WindowGrammar, balanced_weights


EXACT_MARKERS = ('\u2063\u2060\u2063', '\u2063\u2061\u2063', '[ZIS1', '[ZIM1', '[ZIM2')
SENTENCE_END = re.compile('[。！？]')
CLAUSE_END = re.compile('[，。；！？]')
COMMA_AND_STOP = frozenset('，。')


def has_invisible_formatting(text):
    return any(unicodedata.category(char) == 'Cf' or '\ufe00' <= char <= '\ufe0f'
               or '\U000e0100' <= char <= '\U000e01ef' for char in text)


def surface_metrics(body):
    paragraphs = tuple(part.strip() for part in body.split(codec.PARAGRAPH_BREAK) if part.strip())
    if not paragraphs:
        raise ValueError('Expected an ordinary or carrier continuation')
    punctuation = {char for char in body if unicodedata.category(char).startswith('P')}
    sentences = [sentence.strip() for sentence in SENTENCE_END.split(body) if sentence.strip()]
    clauses = [clause.strip() for clause in CLAUSE_END.split(body) if clause.strip()]
    clause_lengths = list(map(len, clauses))
    fourgrams = [clause[index:index + 4] for clause in clauses for index in range(len(clause) - 3)]
    longest = max(map(len, paragraphs))
    visible = sum(map(len, paragraphs))
    return {
        'codepoints': len(body),
        'paragraphs': len(paragraphs),
        'longest_paragraph': longest,
        'punctuation_types': len(punctuation),
        'mean_clause_codepoints': round(sum(clause_lengths) / len(clause_lengths), 3) if clause_lengths else 0,
        'reused_clause_fourgram_share': round(1 - len(set(fourgrams)) / len(fourgrams), 3) if fourgrams else 0,
        'duplicate_sentences': len(sentences) - len(set(sentences)),
        'known_exact_marker': any(marker in body for marker in EXACT_MARKERS),
        'format_control_or_selector': has_invisible_formatting(body),
        'dominant_paragraph': 10 * longest >= 9 * visible,
        'comma_stop_only': punctuation == COMMA_AND_STOP,
    }


def read_control(directory, name, expected):
    if Path(name).name != name:
        raise ValueError('Expected a plain control file name')
    raw = (directory / name).read_bytes()
    if sha256(raw).hexdigest() != expected:
        raise ValueError('Control contents did not match the recorded digest')
    text = raw.decode('utf-8')
    codec.visible_bytes(text)
    return text


def carrier_sections(value):
    codec.visible_bytes(value)
    parts = value.split(sections.SECTION_BREAK)
    if len(parts) != len(sections.PART_BYTES):
        raise ValueError('Expected exactly four matched source sections')
    blocks = tuple((part if index == 0 else sections.HEADING + part).partition(codec.PARAGRAPH_BREAK)
                   for index, part in enumerate(parts))
    if any(not separator or not body for _, separator, body in blocks):
        raise ValueError('A source section has no ordinary continuation')
    return tuple((opening, body) for opening, _, body in blocks)


def excerpt(body, target_length):
    positions = [match.end() for match in SENTENCE_END.finditer(body)]
    if not positions:
        return None
    last = min(positions, key=lambda length: (abs(length - target_length), length))
    return body[:last] if 4 * target_length <= 5 * last <= 6 * target_length else None


def matched_excerpt(original_body, revised_body, opening, ordinary):
    source, separator, body = ordinary.partition(codec.PARAGRAPH_BREAK)
    if not separator or source != opening:
        raise ValueError('Ordinary control does not use the same authored opening')
    target_length = len(body)
    measurements = {
        'ordinary': surface_metrics(body),
        'whole_body_is_length_matched': 4 * len(original_body) <= 5 * target_length <= 6 * len(original_body),
        'whole_revised_body_is_length_matched': 4 * len(revised_body) <= 5 * target_length <= 6 * len(revised_body),
    }
    revised_prefix = excerpt(revised_body, target_length)
    if revised_prefix is not None:
        measurements['revised_excerpt'] = surface_metrics(revised_prefix)
    prefix = excerpt(original_body, len(body))
    if prefix is None:
        return measurements | {'status': 'no-comparable-excerpt'}
    paragraph = ParagraphWindowModel(WindowGrammar(), balanced_weights)
    path = paragraph.tokenize(opening + separator + prefix)
    _, _, reformatted = paragraph.render(path).partition(codec.PARAGRAPH_BREAK)
    return measurements | {'status': 'matched-excerpt', 'dense_excerpt': surface_metrics(prefix),
                           'paragraph_excerpt': surface_metrics(reformatted)}


def audit(reference, revised, ordinary_dir, grammar_dir):
    old = carrier_sections(reference.read_bytes().decode('utf-8'))
    new = carrier_sections(revised.read_bytes().decode('utf-8'))
    if tuple(opening for opening, _ in old) != tuple(opening for opening, _ in new):
        raise ValueError('The paragraph profile changed a public opening')
    ordinary = []
    for item in json.loads((ordinary_dir / 'manifest.json').read_text(encoding='utf-8')):
        index = item['section'] - 1
        if not 0 <= index < len(old):
            raise ValueError('Ordinary control section is out of range')
        opening, body = old[index]
        control = read_control(ordinary_dir, item['name'], item['sha256'])
        ordinary.append({'name': item['name'], 'section': index + 1, **matched_excerpt(body, new[index][1], opening, control)})
    grammar = []
    for item in json.loads((grammar_dir / 'manifest.json').read_text(encoding='utf-8')):
        if item['status'] != 'complete':
            grammar.append(item)
            continue
        measures = {}
        for variant, details in item['files'].items():
            blocks = carrier_sections(read_control(grammar_dir, details['name'], details['sha256']))
            if tuple(opening for opening, _ in blocks) != tuple(opening for opening, _ in old):
                raise ValueError('Ordinary grammar text changed a public opening')
            measures[variant] = [surface_metrics(body) for _, body in blocks]
        grammar.append({'seed': item['seed'], 'status': item['status'], **measures})
    return {
        'baseline': [surface_metrics(body) for _, body in old],
        'paragraph_layout': [surface_metrics(body) for _, body in new],
        'ordinary_excerpt_pairs': ordinary,
        'whole_length_ordinary_matches': sum(item['whole_body_is_length_matched'] for item in ordinary),
        'whole_length_revised_matches': sum(item['whole_revised_body_is_length_matched'] for item in ordinary),
        'same_grammar_controls': grammar,
    }


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('reference', 'revised', 'ordinary_dir', 'grammar_dir', 'report'):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    result = audit(args.reference, args.revised, args.ordinary_dir, args.grammar_dir)
    args.report.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
