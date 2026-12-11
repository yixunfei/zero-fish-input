"""Freeze public source spans for an authored-title corpus before generating any carriers."""

import argparse
from collections import Counter
from hashlib import sha256
from itertools import accumulate
import json
from pathlib import Path
import re
import sys

from interval_reference import MAX_CARRIER_UTF8
from topic_continuation_reference import PAIRED_PART_BYTES, validate_authored_openings

sys.path.append(str(Path(__file__).resolve().parents[1] / 'themed-verse'))
from binary_prototype import bounded_file
from p2_corpus import (Excerpt, ID, JSON_LIMIT, canonical_json, duplicate, normalized_key, shingles,
                       LONG_MATCH, SHINGLE_WIDTH)


VERSION = 1
INVENTORY_KIND = 'authored-eight-source-inventory'
SPLITS = ('calibration', 'holdout')
SELECTION_SEED = b'ZeroInput authored public source inventory v1\0'
SOURCE_LIMIT = 64 * 1024
SECTION_COUNT = len(PAIRED_PART_BYTES)
PROTECTED_LIMIT = MAX_CARRIER_UTF8 // 3
HAN = re.compile(r'[\u3400-\u4dbf\u4e00-\u9fff]')
SENTENCE = re.compile(r'[^\r\n。！？]+[。！？]+[」』”）》】]*')
DETACHED_END = frozenset('」』”）》】')


def read_json(path):
    raw = bounded_file(path, JSON_LIMIT)
    return json.loads(raw), sha256(raw).hexdigest()


def source_spans(raw):
    """Return eight whole source spans as byte ranges without rewriting the text."""
    text = raw.decode('utf-8')
    if '\r' in text or '\0' in text:
        raise ValueError('Expected UTF-8 source text with LF line endings')
    offsets = tuple(accumulate((len(character.encode('utf-8')) for character in text), initial=0))
    selected = []
    previous = set()
    for match in SENTENCE.finditer(text):
        fragment = match.group().lstrip()
        start, end = offsets[match.end() - len(fragment)], offsets[match.end()]
        normalized = normalized_key(fragment)
        if fragment[0] in DETACHED_END or len(HAN.findall(fragment)) < 12 or normalized in previous:
            continue
        if end - start > PROTECTED_LIMIT // SECTION_COUNT:
            continue
        selected.append({'start_byte': start, 'end_byte': end, 'sha256': sha256(raw[start:end]).hexdigest()})
        previous.add(normalized)
        if len(selected) == SECTION_COUNT:
            return selected
    return []


def source_assignment(plan, known_sources):
    if plan['version'] != VERSION or set(plan['splits']) != set(SPLITS):
        raise ValueError('Expected calibration and holdout source policy')
    sources, publishers, templates = {}, {}, {}
    for split, mapping in plan['splits'].items():
        if not mapping:
            raise ValueError('Expected at least one publisher source per split')
        for source, template in mapping.items():
            provenance = known_sources.get(source, {})
            publisher = normalized_key(provenance.get('name', ''))
            if source in sources or not publisher or not provenance.get('license') or not provenance.get('notice'):
                raise ValueError('Each publisher source needs one split and a license record')
            if publishers.setdefault(publisher, split) != split:
                raise ValueError('A publisher may not cross splits under another dataset name')
            family = normalized_key(template) if isinstance(template, str) else ''
            if not family or templates.setdefault(family, split) != split:
                raise ValueError('A template family may not cross splits')
            sources[source] = split, template
    return sources


def candidate(row, folder, split, template):
    authors = tuple(sorted({normalized_key(author) for author in row['authors']}))
    if not authors or '' in authors or not row['work_group'] or not row['source_url'].startswith('https://'):
        raise ValueError('Expected attributed public works with secure source URLs')
    raw = bounded_file(folder / (row['id'] + '.txt'), SOURCE_LIMIT)
    spans = source_spans(raw)
    if not spans:
        return None
    excerpt = b'\n'.join(raw[span['start_byte']:span['end_byte']] for span in spans)
    normalized = normalized_key(excerpt.decode('utf-8'))
    protected_bytes = sum(span['end_byte'] - span['start_byte'] for span in spans)
    meta = dict(row, split=split, template_group=template, author_groups=authors,
                source_text_sha256=sha256(raw).hexdigest(), source_text_bytes=len(raw), opening_spans=spans,
                protected_bytes=protected_bytes)
    return Excerpt(meta, excerpt, normalized, shingles(normalized, SHINGLE_WIDTH), shingles(normalized, LONG_MATCH))


def candidates(index_path, plan_path):
    index, index_digest = read_json(index_path)
    plan, plan_digest = read_json(plan_path)
    assigned = source_assignment(plan, index['sources'])
    by_id = {row['id']: row for row in index['records']}
    if len(by_id) != len(index['records']) or any(not ID.fullmatch(name) for name in by_id):
        raise ValueError('Expected distinct safe public work IDs')
    prior = plan.get('previously_reviewed', [])
    if not isinstance(prior, list) or any(name not in by_id for name in prior):
        raise ValueError('Previously reviewed public works must identify source records')
    used_authors = {normalized_key(author) for name in prior for author in by_id[name]['authors']}
    used_works = {by_id[name]['work_group'] for name in prior}
    reviewed = [item for name in prior if (item := candidate(by_id[name], index_path.parent, 'reviewed', 'reviewed'))]
    chosen, excluded, reserved = [], Counter(), Counter()
    ordered = sorted(by_id, key=lambda name: (sha256(SELECTION_SEED + name.encode()).digest(), name))
    for name in ordered:
        row = by_id[name]
        if row['source'] not in assigned:
            reserved[row['source']] += 1
            continue
        if used_authors.intersection(normalized_key(author) for author in row['authors']) or row['work_group'] in used_works:
            excluded['author-or-work-reused'] += 1
            continue
        item = candidate(row, index_path.parent, *assigned[row['source']])
        if item is None:
            excluded['fewer-than-eight-usable-spans'] += 1
            continue
        overlap = next((reason for other in (*reviewed, *chosen) if (reason := duplicate(item, other))), None)
        if overlap:
            excluded[overlap] += 1
            continue
        chosen.append(item)
        used_authors.update(item.metadata['author_groups'])
        used_works.add(row['work_group'])
    counts = {split: sum(item.metadata['split'] == split for item in chosen) for split in SPLITS}
    return {'version': VERSION, 'kind': INVENTORY_KIND, 'source_index_sha256': index_digest,
            'policy_sha256': plan_digest, 'sources': {name: index['sources'][name] for name in sorted(assigned)},
            'candidate_counts': counts, 'exclusions': dict(excluded), 'reserved_sources': dict(reserved),
            'records': [item.metadata for item in chosen]}


def locked_openings(inventory_path, source_directory, work_id, titles):
    inventory, _ = read_json(inventory_path)
    if inventory['version'] != VERSION or inventory['kind'] != INVENTORY_KIND or not ID.fullmatch(work_id):
        raise ValueError('Expected an authored source inventory and a safe work ID')
    matching = [row for row in inventory['records'] if row['id'] == work_id]
    if len(matching) != 1:
        raise ValueError('Expected one selected public work')
    if not isinstance(titles, list) or len(titles) != SECTION_COUNT or any(not isinstance(title, str) for title in titles):
        raise ValueError('Provide one authored title per selected span')
    row = matching[0]
    raw = bounded_file(source_directory / (work_id + '.txt'), SOURCE_LIMIT)
    if len(raw) != row['source_text_bytes'] or sha256(raw).hexdigest() != row['source_text_sha256']:
        raise ValueError('The source text differs from the inventory')
    spans = source_spans(raw)
    if len(spans) != SECTION_COUNT or spans != row['opening_spans']:
        raise ValueError('The source ranges differ from the inventory')
    parts = tuple(raw[span['start_byte']:span['end_byte']].decode('utf-8') for span in spans)
    openings = tuple(f'## {title}\n{part}' for title, part in zip(titles, parts, strict=True))
    validate_authored_openings(openings)
    return ('\n\n'.join(openings) + '\n').encode('utf-8')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    freeze = commands.add_parser('freeze')
    for name in ('source_index', 'source_policy', 'output'):
        freeze.add_argument(name, type=Path)
    fixture = commands.add_parser('openings')
    fixture.add_argument('inventory', type=Path)
    fixture.add_argument('source_directory', type=Path)
    fixture.add_argument('work_id')
    fixture.add_argument('titles', type=Path)
    fixture.add_argument('output', type=Path)
    args = parser.parse_args()
    if args.command == 'freeze':
        inventory = candidates(args.source_index, args.source_policy)
        data = canonical_json(inventory)
    else:
        titles, _ = read_json(args.titles)
        data = locked_openings(args.inventory, args.source_directory, args.work_id, titles)
    with args.output.open('xb') as output:
        output.write(data)
    if args.command == 'freeze':
        print(json.dumps(inventory['candidate_counts']))


if __name__ == '__main__':
    main()
