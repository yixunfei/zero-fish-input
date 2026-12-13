"""Calibrate and test simple detectors on matched public Mandarin model carriers."""

import argparse
from hashlib import sha256
import json
from math import sqrt
from pathlib import Path
import re
import unicodedata

import brief_drawing_reference as drawing
import compact_answer_reference as compact
import drawing_study_reference as study
import landscape_reference as landscape
import context_question_reference as context
import sectioned_reference as sections
from audit_window_surfaces import CLAUSE_END, COMMA_AND_STOP, EXACT_MARKERS, has_invisible_formatting, surface_metrics
from interval_reference import MAX_CARRIER_UTF8, PARAGRAPH_BREAK
from scene_window_reference import TERM_PATTERN
from topic_continuation_reference import PAIRED_PART_BYTES, validate_authored_openings


VERSION = 1
MIN_PAIRS = 1_000
WINDOW_LAYOUT = 'window-four'
AUTHORED_LAYOUT = 'authored-eight'
PARTITIONS = {WINDOW_LAYOUT: sections.PART_BYTES, AUTHORED_LAYOUT: PAIRED_PART_BYTES}
ROLES = ('carrier', 'ordinary', 'rewrite')
SPLITS = ('calibration', 'holdout')
FIXED = ('exact_marker', 'invisible_character', 'confusable_identifier', 'comma_stop_only')
SCORED = ('resource_clause_share', 'short_clause_share', 'punctuation_share', 'fourgram_reuse')
IDENTIFIER = re.compile(r'[A-Za-z0-9\u0370-\u052f\uff10-\uff19\uff21-\uff3a\uff41-\uff5a]+')
HOMOGLYPHS = frozenset('ΑΒΕΖΗΙΚΜΝΟΡΤΥΧοϲАВЕКМНОРСТУХаеорсухіј')
IDENTIFIER_ASCII = frozenset('ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789')
SHA256_HEX = re.compile('[0-9a-f]{64}')
COMPACT_CONTEXTS = (compact.CONTEXT_PROFILE.hex(), drawing.PROFILE.hex(), study.PROFILE.hex(), landscape.PROFILE.hex())


def audit_partition(layout, part_bytes=None):
    if part_bytes is None:
        return PARTITIONS[layout]
    if layout != AUTHORED_LAYOUT or not isinstance(part_bytes, (list, tuple)):
        raise ValueError('Only the authored layout accepts an explicit byte partition')
    partition = tuple(part_bytes)
    if sections.checked_parts(partition) != len(PAIRED_PART_BYTES):
        raise ValueError('Expected the complete authored section count')
    return partition


def document_parts(text, layout=WINDOW_LAYOUT, *, part_bytes=None):
    partition = audit_partition(layout, part_bytes)
    blocks = text.split(sections.SECTION_BREAK)
    count = len(partition)
    if len(blocks) != count:
        raise ValueError(f'Expected one complete public document with {count} sections')
    openings, bodies = [], []
    for index, (block, length) in enumerate(zip(blocks, partition, strict=True)):
        full = block if index == 0 else sections.HEADING + block
        opening, separator, body = full.partition(PARAGRAPH_BREAK)
        if bool(length) != bool(separator and body.strip()) or (not length and separator):
            raise ValueError('The visible body does not match the selected section partition')
        if not opening.startswith(sections.HEADING):
            raise ValueError('Expected an authored section heading')
        openings.append(opening)
        bodies.append(body)
    if layout == AUTHORED_LAYOUT:
        validate_authored_openings(tuple(openings), part_bytes=partition)
    return tuple(openings), tuple(bodies)


def has_confusable_identifier(text):
    for match in IDENTIFIER.finditer(text):
        symbols = set(match[0])
        if symbols & IDENTIFIER_ASCII and (symbols & HOMOGLYPHS
                                           or any(0xff10 <= ord(char) <= 0xff5a for char in symbols)):
            return True
    return False


def surface_scores(raw, bodies):
    body = '\n\n'.join(paragraph for paragraph in bodies if paragraph)
    surface = surface_metrics(body)
    punctuation = [char for char in body if unicodedata.category(char).startswith('P')]
    clauses = [clause.strip() for clause in CLAUSE_END.split(body) if clause.strip()]
    count = len(clauses)
    if not count:
        raise ValueError('Expected prose rather than punctuation alone')
    return {
        'exact_marker': int(any(marker in raw for marker in EXACT_MARKERS)),
        'invisible_character': int(has_invisible_formatting(raw)),
        'confusable_identifier': int(has_confusable_identifier(raw)),
        'comma_stop_only': int(set(punctuation) == COMMA_AND_STOP),
        'resource_clause_share': 10_000 * sum(bool(TERM_PATTERN.search(clause)) for clause in clauses) // count,
        'short_clause_share': 10_000 * sum(len(clause) < 10 for clause in clauses) // count,
        'punctuation_share': 10_000 * len(punctuation) // sum(not char.isspace() for char in body),
        'fourgram_reuse': round(10_000 * surface['reused_clause_fourgram_share']),
    }


def read_surface(directory, specification):
    name, digest = specification['name'], specification['sha256']
    if not name.endswith('.txt') or '/' in name or '\\' in name or ':' in name or not SHA256_HEX.fullmatch(digest):
        raise ValueError('Expected a plain text file name and SHA-256')
    path = directory / name
    if path.resolve().parent != directory.resolve() or not path.is_file():
        raise ValueError('Surface file is outside the corpus directory')
    with path.open('rb') as source:
        data = source.read(MAX_CARRIER_UTF8 + 1)
    if len(data) > MAX_CARRIER_UTF8 or sha256(data).hexdigest() != digest:
        raise ValueError('Surface file exceeds the limit or does not match its digest')
    return data.decode('utf-8')


def corpus(manifest):
    raw = manifest.read_bytes()
    data = json.loads(raw)
    if data['version'] != VERSION or data['language'] != 'zh' or not SHA256_HEX.fullmatch(data['profile']):
        raise ValueError('Expected a versioned public Mandarin corpus with one exact profile')
    layout = data.get('layout', WINDOW_LAYOUT)
    if not isinstance(layout, str) or layout not in PARTITIONS:
        raise ValueError('Unknown public document layout')
    if 'part_bytes' in data and not isinstance(data['part_bytes'], list):
        raise ValueError('Expected an array for the authored byte partition')
    partition = audit_partition(layout, data.get('part_bytes'))
    compact_context = data['profile'] in COMPACT_CONTEXTS
    if compact_context and (layout != AUTHORED_LAYOUT or partition != compact.PARTS):
        raise ValueError('The compact context profile requires its exact authored layout')
    if data['profile'] == compact.PROFILE.hex():
        raise ValueError('Compact replies with author-supplied leads are outside this audit')
    identifiers, digests, groups = set(), set(), {}
    for case in data['cases']:
        split = case['split']
        if split not in SPLITS or not case['id'] or case['id'] in identifiers:
            raise ValueError('Expected a distinct case ID and known split')
        identifiers.add(case['id'])
        envelope_size, payload_size = case['envelope_bytes'], case['payload_bytes']
        if type(envelope_size) is not int or type(payload_size) is not int or not 0 <= payload_size < envelope_size:
            raise ValueError('Expected payload and authenticated envelope sizes')
        expected_size = compact.envelope_size(payload_size) if compact_context else sum(partition)
        if layout == AUTHORED_LAYOUT and envelope_size != expected_size:
            raise ValueError('The authored layout requires the complete authenticated envelope')
        for kind in ('source_group', 'template_group'):
            group = case[kind]
            if not group or groups.setdefault((kind, group), split) != split:
                raise ValueError('Source and template groups may not cross splits')
        for role in ROLES:
            digest = case[role]['sha256']
            if digest in digests:
                raise ValueError('Surface is reused within the corpus')
            digests.add(digest)
    if {case['split'] for case in data['cases']} != set(SPLITS):
        raise ValueError('Expected both calibration and holdout cases')
    return data, sha256(raw).hexdigest()


def unordered_digest(values):
    source = json.dumps(sorted(values), ensure_ascii=False, separators=(',', ':')).encode('utf-8')
    return sha256(source).hexdigest()


def source_digest(openings):
    """Identify the same set of source paragraphs after a title or order change."""
    return unordered_digest(opening.partition('\n')[2] for opening in openings)


def echoed_sections(openings, bodies):
    """Report one-based sections whose continuation contains its whole original paragraph verbatim."""
    result = []
    for index, (opening, body) in enumerate(zip(openings, bodies, strict=True), 1):
        paragraph = opening.partition('\n')[2]
        if paragraph and paragraph in body:
            result.append(index)
    return result


def echo_rates(cases):
    return {role: proportion(sum(bool(row['echoed_sections'][role]) for row in cases), len(cases))
            for role in ROLES}


def measure(corpus_directory, cases, layout=WINDOW_LAYOUT, *, part_bytes=None, profile=None):
    rows, _ = _measure_split(corpus_directory, cases, layout, part_bytes=part_bytes, profile=profile)
    return rows


def _measure_split(corpus_directory, cases, layout, *, part_bytes, profile):
    partition = audit_partition(layout, part_bytes)
    measured, openings_used, sources_used = [], set(), set()
    prompts_used = set()
    for case in cases:
        surfaces = {role: read_surface(corpus_directory, case[role]) for role in ROLES}
        blocks = {role: document_parts(text, layout, part_bytes=part_bytes) for role, text in surfaces.items()}
        openings, body = blocks['carrier']
        if openings in openings_used:
            raise ValueError('The authored document is reused within this split')
        openings_used.add(openings)
        body_length = sum(map(len, body))
        for role in ('ordinary', 'rewrite'):
            control_openings, control_body = blocks[role]
            if control_openings != openings or not 4 * body_length <= 5 * sum(map(len, control_body)) <= 6 * body_length:
                raise ValueError('Controls must preserve openings and match total body length within 20%')
        row = {
            'case': case['id'], 'payload_bytes': case['payload_bytes'], 'envelope_bytes': case['envelope_bytes'],
            'surface_utf8_bytes': {role: len(text.encode('utf-8')) for role, text in surfaces.items()},
            'body_codepoints': {role: sum(map(len, paragraphs)) for role, (_, paragraphs) in blocks.items()},
            'scores': {role: surface_scores(surfaces[role], paragraphs) for role, (_, paragraphs) in blocks.items()},
            'opening_sha256': sha256(sections.envelope_context(openings, part_bytes=partition)).hexdigest(),
        }
        if layout == AUTHORED_LAYOUT:
            source = source_digest(openings)
            if source in sources_used:
                raise ValueError('The source paragraphs are reused within this split')
            sources_used.add(source)
            row['source_sha256'] = source
            row['echoed_sections'] = {role: echoed_sections(*blocks[role]) for role in ROLES}
        if profile in COMPACT_CONTEXTS:
            if profile == landscape.PROFILE.hex():
                landscape.cues(openings)
            # The model sees only each final situation and question, without titles or earlier facts.
            prompts = context.cues(openings).values()
            # One repeated scene/question is leakage even if the seven other sections differ.
            sections_seen = {sha256(prompt.encode()).digest() for prompt in prompts}
            if len(sections_seen) != len(openings) or not prompts_used.isdisjoint(sections_seen):
                raise ValueError('The same model prompts are reused within this split')
            prompts_used.update(sections_seen)
            row['prompt_sha256'] = unordered_digest(prompts)
            row['wire_partition'] = list(compact.partition(case['envelope_bytes'], partition))
        measured.append(row)
    return measured, prompts_used


def hits(data, role, feature, threshold):
    return sum(row['scores'][role][feature] >= threshold for row in data)


def plan(manifest, corpus_directory):
    data, digest = corpus(manifest)
    result, _ = _calibrate(data, digest, corpus_directory)
    return result


def _calibrate(data, digest, corpus_directory):
    layout = data.get('layout', WINDOW_LAYOUT)
    calibration = [case for case in data['cases'] if case['split'] == 'calibration']
    cases, prompts = _measure_split(corpus_directory, calibration, layout, part_bytes=data.get('part_bytes'),
                                    profile=data['profile'])
    threshold = dict.fromkeys(FIXED, 1)
    for feature in SCORED:
        ordinary = sorted((row['scores']['ordinary'][feature] for row in cases), reverse=True)
        threshold[feature] = ordinary[len(ordinary) // 100] + 1
    # Prefer the strongest measured signal at 1% empirical false positives.
    eligible = [key for key, value in threshold.items() if 100 * hits(cases, 'ordinary', key, value) <= len(cases)]
    selected = min(eligible, key=lambda key: (-hits(cases, 'carrier', key, threshold[key]),
                                               hits(cases, 'ordinary', key, threshold[key]), key))
    result = {'version': VERSION, 'manifest_sha256': digest, 'profile': data['profile'], 'layout': layout,
              'thresholds': threshold, 'selected_detector': selected,
              'calibration_openings': sorted(row['opening_sha256'] for row in cases),
              'calibration': rates(cases, threshold)}
    if layout == AUTHORED_LAYOUT:
        result['calibration_sources'] = sorted(row['source_sha256'] for row in cases)
        result['calibration_echo_rates'] = echo_rates(cases)
    if data['profile'] in COMPACT_CONTEXTS:
        result['calibration_prompts'] = sorted(row['prompt_sha256'] for row in cases)
    return result, prompts


def proportion(count, total):
    observed = count / total
    z = 1.959963984540054
    denominator = 1 + z**2 / total
    center = observed + z**2 / (2 * total)
    radius = z * sqrt((observed * (1 - observed) + z**2 / (4 * total)) / total)
    return {'count': count, 'total': total, 'rate': observed,
            'wilson_95': [max(0, (center - radius) / denominator), min(1, (center + radius) / denominator)]}


def rates(cases, threshold):
    return {feature: {role: proportion(hits(cases, role, feature, value), len(cases)) for role in ROLES}
            for feature, value in threshold.items()}


def plan_bytes(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), allow_nan=False).encode('utf-8')


def evaluate(manifest, corpus_directory, calibrated, *, calibration_directory=None):
    data, digest = corpus(manifest)
    layout = data.get('layout', WINDOW_LAYOUT)
    selected = calibrated['selected_detector']
    threshold = calibrated['thresholds']
    if (calibrated['version'] != VERSION or calibrated['manifest_sha256'] != digest
            or calibrated['profile'] != data['profile'] or calibrated.get('layout', WINDOW_LAYOUT) != layout
            or set(threshold) != set(FIXED + SCORED)
            or selected not in threshold or any(type(value) is not int for value in threshold.values())):
        raise ValueError('Threshold plan does not identify this exact corpus')
    source_digests = calibrated.get('calibration_sources', [])
    if layout == AUTHORED_LAYOUT:
        count = sum(case['split'] == 'calibration' for case in data['cases'])
        if (not isinstance(source_digests, list) or len(source_digests) != count
                or any(not isinstance(value, str) or not SHA256_HEX.fullmatch(value) for value in source_digests)
                or len(set(source_digests)) != count):
            raise ValueError('Threshold plan is missing distinct calibration sources')
    raw_plan = plan_bytes(calibrated)
    actual, calibration_prompts = _calibrate(data, digest, calibration_directory or corpus_directory)
    # The original four-window plans omitted the default layout.
    if layout == WINDOW_LAYOUT and 'layout' not in calibrated:
        del actual['layout']
    if plan_bytes(actual) != raw_plan:
        raise ValueError('Calibration does not match the frozen plan')
    held_cases = [case for case in data['cases'] if case['split'] == 'holdout']
    cases, held_prompts = _measure_split(corpus_directory, held_cases, layout, part_bytes=data.get('part_bytes'),
                                        profile=data['profile'])
    if set(calibrated['calibration_openings']).intersection(row['opening_sha256'] for row in cases):
        raise ValueError('The authored document is reused across splits')
    if layout == AUTHORED_LAYOUT and set(source_digests).intersection(row['source_sha256'] for row in cases):
        raise ValueError('The source paragraphs are reused across splits')
    if not calibration_prompts.isdisjoint(held_prompts):
        raise ValueError('The same model prompts are reused across splits')
    held_rates = rates(cases, threshold)
    operating_point = held_rates[selected]
    result = {'profile': data['profile'], 'language': data['language'], 'layout': layout, 'manifest_sha256': digest,
            'threshold_plan_sha256': sha256(raw_plan).hexdigest(),
            'corpus_pairs': len(data['cases']), 'minimum_pairs': MIN_PAIRS,
            'enough_pairs': len(data['cases']) >= MIN_PAIRS, 'holdout_pairs': len(cases),
            'holdout_source_groups': len({case['source_group'] for case in held_cases}),
            'holdout_template_groups': len({case['template_group'] for case in held_cases}),
            'selected_detector': selected, 'thresholds': threshold, 'holdout_rates': held_rates,
            'selected_operating_point_within_limits': (20 * operating_point['carrier']['count'] <= len(cases)
                                                       and 100 * operating_point['ordinary']['count'] <= len(cases)),
            'holdout': cases}
    if layout == AUTHORED_LAYOUT:
        result['holdout_echo_rates'] = echo_rates(cases)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('phase', choices=('calibrate', 'evaluate'))
    for name in ('manifest', 'corpus_directory', 'output'):
        parser.add_argument(name, type=Path)
    parser.add_argument('--threshold-plan', type=Path)
    parser.add_argument('--calibration-directory', type=Path, help='Calibration files if separate from holdout')
    args = parser.parse_args()
    if (args.phase == 'evaluate') != (args.threshold_plan is not None):
        parser.error('Provide --threshold-plan only for evaluation')
    if args.phase == 'calibrate':
        if args.calibration_directory is not None:
            parser.error('Provide --calibration-directory only for evaluation')
        result = plan(args.manifest, args.corpus_directory)
    else:
        result = evaluate(args.manifest, args.corpus_directory, json.loads(args.threshold_plan.read_bytes()),
                          calibration_directory=args.calibration_directory)
    args.output.write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')


if __name__ == '__main__':
    main()
