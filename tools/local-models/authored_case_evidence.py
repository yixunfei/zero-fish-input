"""Stage public authored cases only after their capture and controls verify."""

import argparse
from hashlib import sha256
from pathlib import Path

from audit_window_surfaces import SENTENCE_END
from authored_source_corpus import (ID, INVENTORY_KIND, SECTION_COUNT, VERSION, bounded_file, canonical_json,
                                    locked_openings, normalized_key, read_json)
from carrier_corpus_audit import AUTHORED_LAYOUT, SHA256_HEX, SPLITS, document_parts, read_surface
from interval_reference import MAX_CARRIER_UTF8, PARAGRAPH_BREAK, visible_bytes
from sectioned_reference import ENVELOPE_BYTES


PLATFORMS = ('android', 'windows')
ORDINARY_SEED = 1301
REPLAY_FIELDS = ('profile', 'carrier_sha256', 'carrier_bytes', 'envelope_bytes', 'envelope_sha256', 'sections')
COMMON_REPLAY_CHECKS = (
    'wrong_mapping_and_envelope_passphrases_rejected', 'wrong_profile_rejected',
    'extra_boundary_whitespace_rejected_before_replay',
)
REPLAY_CHECKS = COMMON_REPLAY_CHECKS + ('changed_fact_reached_authentication_with_original_ciphertext_and_failed',)
DEFAULT_FACT_CHALLENGE = 'authenticated-context'
SOURCE_CONDITIONED_FACT_CHALLENGE = 'source-conditioned'
FACT_CHALLENGE_CHECKS = {
    DEFAULT_FACT_CHALLENGE: REPLAY_CHECKS,
    SOURCE_CONDITIONED_FACT_CHALLENGE: COMMON_REPLAY_CHECKS + (
        'changed_fact_changed_model_input', 'changed_fact_rejected_without_plaintext',
    ),
}


def sentence_prefix(body, target):
    ends = [match.end() for match in SENTENCE_END.finditer(body)]
    if not ends:
        raise ValueError('A matched control needs a complete visible sentence')
    return body[:min(ends, key=lambda offset: (abs(offset - target), offset))]


def matched_control(openings, targets, bodies):
    selected = tuple(sentence_prefix(body, len(target)) for target, body in zip(targets, bodies, strict=True))
    control_length, carrier_length = sum(map(len, selected)), sum(map(len, targets))
    if not 4 * carrier_length <= 5 * control_length <= 6 * carrier_length:
        raise ValueError('Control body length differs from its carrier by more than 20 percent')
    return visible_bytes('\n\n'.join(f'{opening}\n\n{body}' for opening, body in zip(openings, selected, strict=True)))


def ordinary_bodies(folder, openings):
    entries, digest = read_json(folder / 'ordinary-controls.json')
    selected = sorted((entry for entry in entries if entry['seed'] == ORDINARY_SEED), key=lambda entry: entry['case'])
    if [entry['case'] for entry in selected] != list(range(1, SECTION_COUNT + 1)):
        raise ValueError('Expected all ordinary controls for the locked seed')
    bodies = []
    for opening, entry in zip(openings, selected, strict=True):
        raw = read_surface(folder, {'name': entry['file'], 'sha256': entry['sha256']})
        visible_bytes(raw)
        front, separator, body = raw.partition(PARAGRAPH_BREAK)
        if front != opening or not separator or len(body) != entry['codepoints']:
            raise ValueError('The ordinary control changed its source opening')
        bodies.append(body)
    return bodies, digest


def public_document(raw):
    text = raw.decode('utf-8')
    visible_bytes(text)
    return document_parts(text, AUTHORED_LAYOUT)


def validate_sender(sender, profile, raw, bodies):
    if (sender['released'] is not True or sender['profile'] != profile or sender['envelope_bytes'] != ENVELOPE_BYTES
            or not SHA256_HEX.fullmatch(sender['envelope_sha256']) or sender['carrier_bytes'] != len(raw)
            or sender['carrier_sha256'] != sha256(raw).hexdigest()):
        raise ValueError('Sender evidence does not match the selected public carrier')
    if len(sender['sections']) != SECTION_COUNT:
        raise ValueError('Sender evidence must cover every section')
    for index, (body, section) in enumerate(zip(bodies, sender['sections'], strict=True), 1):
        if (section['section'] != index or section['bytes'] != len(body.encode('utf-8'))
                or type(section['tokens']) is not int or section['tokens'] < 1
                or not SHA256_HEX.fullmatch(section['row_sha256'])):
            raise ValueError('Sender section evidence does not match the visible continuation')


def validate_receiver(sender, receiver, *, fact_challenge=DEFAULT_FACT_CHALLENGE):
    checks = FACT_CHALLENGE_CHECKS.get(fact_challenge) if isinstance(fact_challenge, str) else None
    if checks is None:
        raise ValueError('Unknown protected fact challenge')
    if (any(receiver.get(field) != sender[field] for field in REPLAY_FIELDS)
            or receiver.get('sender_openings_fixture_present') is not False
            or any(receiver.get(check) is not True for check in checks)):
        raise ValueError('Independent replay evidence does not verify the carrier and rejection cases')
    if (fact_challenge == SOURCE_CONDITIONED_FACT_CHALLENGE
            and receiver.get('receiver_fixture_inputs') != ['topic-carrier.txt']):
        raise ValueError('The source-conditioned receiver must record the carrier as its sole fixture input')


def capture_case(inventory, sources, folder, selected, profile, *, fact_challenge=DEFAULT_FACT_CHALLENGE):
    name = selected['id']
    sender, sender_digest = read_json(folder / f"{selected['sender']}-send.json")
    if sender['released'] is False:
        raise ValueError('The sender withheld this carrier')
    titles, _ = read_json(folder / 'authored-titles.json')
    expected = locked_openings(inventory, sources, name, titles)
    frozen = bounded_file(folder / 'sender' / 'frozen-author-openings.txt', MAX_CARRIER_UTF8)
    raw = bounded_file(folder / 'topic-carrier.txt', MAX_CARRIER_UTF8)
    openings, bodies = public_document(raw)
    if (sha256(expected).hexdigest() != selected['openings_sha256'] or frozen != expected
            or openings != tuple(expected.decode('utf-8').rstrip('\n').split(PARAGRAPH_BREAK))):
        raise ValueError('The sender or carrier changed the locked public source bytes')
    validate_sender(sender, profile, raw, bodies)
    receiver, receiver_digest = read_json(folder / f"{selected['receiver']}-receive.json")
    validate_receiver(sender, receiver, fact_challenge=fact_challenge)
    ordinary, ordinary_digest = ordinary_bodies(folder, openings)
    rewritten, rewrite_digest = read_json(folder / f"{selected['rewrite']}-rewrite.json")
    rewrite = bounded_file(folder / 'native-ordinary-rewrite.txt', MAX_CARRIER_UTF8)
    rewrite_openings, rewrite_bodies = public_document(rewrite)
    if (rewritten['profile'] != profile or rewritten['sections'] != SECTION_COUNT or rewritten['bytes'] != len(rewrite)
            or rewritten['rewrite_sha256'] != sha256(rewrite).hexdigest() or rewrite_openings != openings):
        raise ValueError('The rewrite differs from the declared profile or the locked opening')
    docs = {'carrier': raw, 'ordinary': matched_control(openings, bodies, ordinary),
            'rewrite': matched_control(openings, bodies, rewrite_bodies)}
    if len(set(docs.values())) != len(docs):
        raise ValueError('The carrier and its two controls must be distinct documents')
    evidence = {'sender_sha256': sender_digest, 'receiver_sha256': receiver_digest,
                'ordinary_manifest_sha256': ordinary_digest, 'rewrite_sha256': rewrite_digest,
                'source_openings_sha256': sha256(expected).hexdigest()}
    return docs, evidence


def assemble(inventory, sources, captures, plan_path, destination):
    data, inventory_digest = read_json(inventory)
    plan, plan_digest = read_json(plan_path)
    if (data['version'] != VERSION or data['kind'] != INVENTORY_KIND or plan['version'] != VERSION
            or plan['inventory_sha256'] != inventory_digest or not SHA256_HEX.fullmatch(plan['profile'])):
        raise ValueError('Expected a plan for one exact public inventory and model profile')
    fact_challenge = plan.get('fact_challenge', DEFAULT_FACT_CHALLENGE)
    if not isinstance(fact_challenge, str) or fact_challenge not in FACT_CHALLENGE_CHECKS:
        raise ValueError('Unknown protected fact challenge in the case plan')
    selected = plan['cases']
    by_id = {row['id']: row for row in data['records']}
    if (not selected or len({case['id'] for case in selected}) != len(selected)
            or any(not ID.fullmatch(case['id']) or case['id'] not in by_id
                   or not SHA256_HEX.fullmatch(case['openings_sha256'])
                   or any(case[role] not in PLATFORMS for role in ('sender', 'receiver', 'rewrite')) for case in selected)):
        raise ValueError('Expected distinct selected works and known capture platforms')
    if {by_id[case['id']]['split'] for case in selected} != set(SPLITS):
        raise ValueError('Lock a case plan covering both source splits')
    complete, pending, rejected = [], [], []
    for case in selected:
        name = case['id']
        try:
            docs, evidence = capture_case(inventory, sources, captures / name, case, plan['profile'],
                                          fact_challenge=fact_challenge)
        except FileNotFoundError as error:
            pending.append({'id': name, 'missing': Path(error.filename).name})
        except (KeyError, TypeError, ValueError) as error:
            rejected.append({'id': name, 'reason': str(error)})
        else:
            complete.append((by_id[name], docs, evidence))
    result = {'version': VERSION, 'profile': plan['profile'], 'inventory_sha256': inventory_digest, 'plan_sha256': plan_digest,
              'ready': [{'id': row['id'], **evidence} for row, _, evidence in complete],
              'pending': pending, 'rejected': rejected, 'complete_plan': not pending and not rejected}
    if 'fact_challenge' in plan:
        result['fact_challenge'] = fact_challenge
    destination.mkdir(parents=True, exist_ok=False)
    if result['complete_plan']:
        materialize(plan['profile'], complete, destination)
    (destination / 'cohort-status.json').write_bytes(canonical_json(result))
    return result


def materialize(profile, completed, destination):
    cases = []
    for split in SPLITS:
        (destination / split).mkdir()
    for row, docs, _ in completed:
        name, split = row['id'], row['split']
        entry = {'id': name, 'split': split, 'source_group': row['source'],
                 'template_group': normalized_key(row['template_group']), 'envelope_bytes': ENVELOPE_BYTES,
                 'payload_bytes': len(b'public sectioned password')}
        for role, data in docs.items():
            filename = f'{name}-{role}.txt'
            (destination / split / filename).write_bytes(data)
            entry[role] = {'name': filename, 'sha256': sha256(data).hexdigest()}
        cases.append(entry)
    manifest = {'version': VERSION, 'profile': profile, 'layout': AUTHORED_LAYOUT, 'language': 'zh', 'cases': cases}
    (destination / 'manifest.json').write_bytes(canonical_json(manifest))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for argument in ('inventory', 'sources', 'captures', 'plan', 'output'):
        parser.add_argument(argument, type=Path)
    args = parser.parse_args()
    result = assemble(args.inventory, args.sources, args.captures, args.plan, args.output)
    print(f"Verified cases: {len(result['ready'])}. Pending: {len(result['pending'])}. Rejected: {len(result['rejected'])}.")


if __name__ == '__main__':
    main()
