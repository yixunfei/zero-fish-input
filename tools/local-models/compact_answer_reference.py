"""Host calibration with the existing compact passphrase fixture and fixed public reply leads."""

from hashlib import sha256

import context_question_reference as context
import locked_answer_reference as locked
import rolling_section_reference as rolling
from interval_reference import SALT_BYTES
from sectioned_reference import envelope_context
from topic_continuation_reference import PAIRED_PART_BYTES as PARTS


HEADER = bytes((1, 2))
SIZES = (88, 152, 216)
FIRST = (1, 13, 13, 13, 12, 12, 12, 12)
BASE = locked.predictor_fingerprint(context.QWEN_BASE)
PROFILE = sha256(b'ZeroInput compact public answers v1\0' + rolling.profile_for(BASE, PARTS)
                 + HEADER + bytes(SIZES) + bytes(FIRST)).digest()


def partition(size, parts):
    if parts != PARTS or type(size) is not int or size not in SIZES:
        raise ValueError('Invalid public compact envelope length or layout')
    return tuple(n + (size - SIZES[0]) // len(FIRST) for n in FIRST)


def binding(salt, source):
    if not isinstance(salt, bytes) or len(salt) != SALT_BYTES:
        raise ValueError('Invalid outer salt')
    return sha256(b'ZeroInput compact public answer binding v1\0' + PROFILE + salt + source).digest()


def validate_wire(wire):
    if not isinstance(wire, bytes) or len(wire) not in SIZES or not wire.startswith(HEADER):
        raise ValueError('Invalid public compact passphrase fixture')


def encode_fixture(sources, leads, model, salt, root_for_salt, seal, *, comparisons=None):
    sender = locked.PublicSender(model)
    sources, leads = tuple(sources), tuple(leads)
    comparisons = tuple(comparisons) if comparisons is not None else None
    openings = locked.preflight(sources, leads, comparisons)
    wire = seal(binding(salt, envelope_context(openings, part_bytes=PARTS)))
    validate_wire(wire)
    text = rolling._encode(openings, wire, salt, PROFILE, root_for_salt, sender, PARTS, partition(len(wire), PARTS))
    carrier = locked.display(text)
    locked.check_candidate(carrier, model, sources, leads, comparisons=comparisons)
    return carrier


def decode_fixture(carrier, model, root_for_salt, authenticate):
    projected = locked.checked_projection(carrier, model)

    def check(wire, salt, selected, source):
        if selected != PROFILE:
            raise ValueError('Unexpected public compact profile')
        validate_wire(wire)
        return authenticate(binding(salt, source), wire)

    return rolling._decode(projected, PROFILE, root_for_salt, model, check, PARTS, locked.reader(model), partition)
