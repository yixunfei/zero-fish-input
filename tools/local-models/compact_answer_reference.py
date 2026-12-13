"""Host calibration of compact public answers with or without author-supplied reply leads."""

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


def _profile(base):
    return sha256(b'ZeroInput compact public answers v1\0' + rolling.profile_for(base, PARTS)
                  + HEADER + bytes(SIZES) + bytes(FIRST)).digest()


PROFILE = _profile(BASE)
CONTEXT_PROFILE = _profile(context.predictor_fingerprint(context.QWEN_BASE))


def envelope_size(payload_bytes):
    """Match the compact frame's 28-byte first bucket and 64-byte increments."""
    if type(payload_bytes) is not int or not 1 <= payload_bytes <= 156:
        raise ValueError('Invalid compact payload size')
    return SIZES[0 if payload_bytes <= 28 else 1 + (payload_bytes - 29) // 64]


def partition(size, parts):
    if parts != PARTS or type(size) is not int or size not in SIZES:
        raise ValueError('Invalid public compact envelope length or layout')
    return tuple(n + (size - SIZES[0]) // len(FIRST) for n in FIRST)


def binding(salt, source):
    return _binding(PROFILE, salt, source)


def _binding(profile, salt, source):
    if not isinstance(salt, bytes) or len(salt) != SALT_BYTES:
        raise ValueError('Invalid outer salt')
    return sha256(b'ZeroInput compact public answer binding v1\0' + profile + salt + source).digest()


def validate_wire(wire):
    if not isinstance(wire, bytes) or len(wire) not in SIZES or not wire.startswith(HEADER):
        raise ValueError('Invalid public compact passphrase fixture')


def _encode(openings, sender, profile, salt, root_for_salt, seal, *, observe=None, review_section=None):
    wire = seal(_binding(profile, salt, envelope_context(openings, part_bytes=PARTS)))
    validate_wire(wire)
    return rolling._encode(openings, wire, salt, profile, root_for_salt, sender, PARTS,
                           partition(len(wire), PARTS), observe=observe, review_section=review_section)


def encode_fixture(sources, leads, model, salt, root_for_salt, seal, *, comparisons=None):
    sender = locked.PublicSender(model)
    sources, leads = tuple(sources), tuple(leads)
    comparisons = tuple(comparisons) if comparisons is not None else None
    openings = locked.preflight(sources, leads, comparisons)
    text = _encode(openings, sender, PROFILE, salt, root_for_salt, seal)
    carrier = locked.display(text)
    locked.check_candidate(carrier, model, sources, leads, comparisons=comparisons)
    return carrier


def decode_fixture(carrier, model, root_for_salt, authenticate):
    projected = locked.checked_projection(carrier, model)
    return _decode(projected, model, PROFILE, locked.reader(model), root_for_salt, authenticate)


def encode_context(sources, model, salt, root_for_salt, seal, *, comparisons=None):
    """The visible situation and question supply the full prompt. No hidden lead or other sender state."""
    sources = tuple(sources)
    context.cues(sources)
    carrier = _encode(sources, context.PublicSender(model), CONTEXT_PROFILE, salt, root_for_salt, seal)
    context.check_candidate(carrier, sources, comparisons=comparisons)
    return carrier


def decode_context(carrier, model, root_for_salt, authenticate):
    if model.plain_profile != context.QWEN_BASE:
        raise ValueError('Expected the matching public Qwen3 profile')
    context.receiver_cues(carrier)

    def replay(prefix, body):
        return context.replay_section(model, prefix, body)

    return _decode(carrier, model, CONTEXT_PROFILE, replay, root_for_salt, authenticate)


def _decode(projected, model, profile, replay, root_for_salt, authenticate):
    def check(wire, salt, selected, source):
        if selected != profile:
            raise ValueError('Unexpected public compact profile')
        validate_wire(wire)
        return authenticate(_binding(profile, salt, source), wire)

    return rolling._decode(projected, profile, root_for_salt, model, check, PARTS, replay, partition)
