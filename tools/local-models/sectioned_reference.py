"""Host-only arithmetic transport across independently conditioned public sections."""

from concurrent.futures import ThreadPoolExecutor, as_completed
from itertools import islice
from threading import Event

import interval_reference as codec


PART_BYTES = (36, 42, 42, 42)
ENVELOPE_BYTES = sum(PART_BYTES)
HEADING = '## '
SECTION_BREAK = '\n\n' + HEADING
SENTENCE_ENDS = '.!?。！？'
MAX_TAIL_TOKENS = 64
MAX_SECTIONS = 8
MAX_REFERENCE_WORKERS = 4


def checked_opening(opening):
    codec.visible_bytes(opening)
    heading, newline, paragraph = opening.partition('\n')
    if (not heading.startswith(HEADING) or not heading[len(HEADING):].strip() or not newline
            or not paragraph.strip() or '\n' in paragraph):
        raise ValueError('Expected a heading and one opening paragraph per public section')
    return opening.encode('utf-8')


def checked_parts(part_bytes):
    if (not isinstance(part_bytes, tuple) or not 2 <= len(part_bytes) <= MAX_SECTIONS
            or any(type(part) is not int or part < 0 for part in part_bytes) or part_bytes[0] == 0
            or sum(part_bytes) != ENVELOPE_BYTES):
        raise ValueError('Expected a bounded partition of the complete envelope')
    return len(part_bytes)


def envelope_context(openings, *, part_bytes=PART_BYTES):
    """Bind the exact opening bytes and their order inside the existing envelope."""
    count = checked_parts(part_bytes)
    if len(openings) != count or len(set(openings)) != count:
        raise ValueError('Expected distinct public openings for the selected section layout')
    codec.visible_bytes('\n\n'.join(openings))
    raw = tuple(checked_opening(opening) for opening in openings)
    domain = b'ZeroInput public section openings v1\0'
    if part_bytes != PART_BYTES:
        domain = b'ZeroInput public section openings v2\0' + bytes((count, *part_bytes))
    return domain + b''.join(len(item).to_bytes(4, 'big') + item for item in raw)


def initial_tokens(opening, model):
    initial = opening + codec.PARAGRAPH_BREAK
    prefix = tuple(model.tokenize(initial))
    if not 1 <= len(prefix) <= codec.MAX_TOKENS or model.render(prefix) != initial:
        raise ValueError('Noncanonical section opening tokenization')
    return prefix


def visible_tail(model, continuation):
    try:
        return model.render(continuation)
    except UnicodeDecodeError as failure:
        if failure.reason != 'unexpected end of data' or failure.end != len(failure.object):
            raise
        return None


def finish_section(model, prefix, encoded, predict, *, strict_tail=False):
    continuation = encoded
    for index in range(MAX_TAIL_TOKENS + 1):
        text = visible_tail(model, continuation)
        if text is not None and (text if strict_tail else text.rstrip()).endswith(tuple(SENTENCE_ENDS)):
            return continuation
        prediction = predict(prefix + continuation)
        if prediction is None:
            if strict_tail or text is None:
                raise codec.CarrierCapacityError('The model ended before a complete visible sentence')
            return continuation
        if index == MAX_TAIL_TOKENS:
            break
        row = codec.choices(lambda _: prediction, (), None, 0, 0)
        if text is None:
            if len(row) != 1:
                raise ValueError('A partial character requires one forced continuation token')
            token = row[0][0]
        elif strict_tail:
            ranked = sorted(row, key=lambda item: (-item[1], item[0]))
            token = next((candidate for candidate, _ in ranked
                          if not (visible_tail(model, continuation + (candidate,)) or '')[-1:].isspace()), None)
            if token is None:
                break
        else:
            token, _ = max(row, key=lambda item: (item[1], -item[0]))
        continuation += (token,)
    raise codec.CarrierCapacityError('The section did not finish within the tail budget')


def section_tokens(index, model, prefix, part, salt, key, predict, *, strict_tail=False):
    encoded = ()
    if index == 0:
        encoded = codec.encode_block(salt, predict, prefix)
        encoded += codec.encode_block(bytes([ENVELOPE_BYTES]), predict, prefix + encoded, key, layer=1)
    encoded += codec.encode_block(part, predict, prefix + encoded, key, layer=index + 2)
    return finish_section(model, prefix, encoded, predict, strict_tail=strict_tail)


def parse_section(visible, model, *, strict_tail=False, opening_only=False):
    if opening_only:
        checked_opening(visible)
        return visible, (), ()
    opening, separator, body = visible.partition(codec.PARAGRAPH_BREAK)
    checked_opening(opening)
    if not separator or not body.strip() or body.startswith(HEADING) or '\n' + HEADING in body:
        raise ValueError('Ambiguous or missing visible section body')
    if strict_tail and not body.endswith(tuple(SENTENCE_ENDS)):
        raise ValueError('Expected an exact visible sentence ending')
    _, prefix, suffix = codec.visible_inputs(visible, model.tokenize, model.render)
    return opening, prefix, suffix


def section_prediction(model, section_predictor, earlier):
    return model.predict if section_predictor is None else section_predictor(tuple(earlier))


def _encoding_jobs(openings, envelope, part_bytes):
    envelope_context(openings, part_bytes=part_bytes)
    if len(envelope) != ENVELOPE_BYTES:
        raise ValueError('Invalid fixture envelope length')
    jobs = []
    offset = 0
    for index, (opening, length) in enumerate(zip(openings, part_bytes, strict=True)):
        jobs.append((index, opening, envelope[offset:offset + length]))
        offset += length
    return jobs


def _encode_section(job, salt, key, model, *, section_predictor=None, earlier=(), strict_tail=False):
    index, opening, part = job
    if not part:
        return opening, ()
    prefix = initial_tokens(opening, model)
    predict = section_prediction(model, section_predictor, earlier)
    suffix = section_tokens(index, model, prefix, part, salt, key, predict, strict_tail=strict_tail)
    visible = model.render(prefix + suffix)
    if parse_section(visible, model, strict_tail=strict_tail) != (opening, prefix, suffix):
        raise ValueError('Noncanonical visible section')
    return visible, suffix


def _join_sections(sections):
    carrier = '\n\n'.join(sections)
    codec.visible_bytes(carrier)
    return carrier


def encode(openings, envelope, salt, profile, root_for_salt, model, *, section_predictor=None, part_bytes=PART_BYTES,
           strict_tail=False):
    jobs = _encoding_jobs(openings, envelope, part_bytes)
    key = codec.interval_key(root_for_salt(salt), salt, profile)
    sections = []
    earlier = []
    for job in jobs:
        visible, suffix = _encode_section(job, salt, key, model, section_predictor=section_predictor, earlier=earlier,
                                          strict_tail=strict_tail)
        sections.append(visible)
        earlier.append(suffix)
    return _join_sections(sections)


def encode_independent(openings, envelope, salt, profile, root_for_salt, model_factory, *, workers,
                       part_bytes=PART_BYTES, strict_tail=False):
    """Run independent public sections on isolated host reference sessions and join in authored order."""
    if type(workers) is not int or not 1 <= workers <= MAX_REFERENCE_WORKERS:
        raise ValueError('Expected a bounded number of host reference workers')
    jobs = _encoding_jobs(openings, envelope, part_bytes)
    visible_sections = [(index, opening) for index, opening, part in jobs if not part]
    jobs = [job for job in jobs if job[2]]
    key = codec.interval_key(root_for_salt(salt), salt, profile)
    worker_count = min(workers, len(jobs))
    stopped = Event()

    def run(group):
        completed = []
        try:
            with model_factory() as model:
                for job in group:
                    if stopped.is_set():
                        break
                    visible, _ = _encode_section(job, salt, key, model, strict_tail=strict_tail)
                    completed.append((job[0], visible))
        except Exception:
            stopped.set()
            raise
        return completed

    with ThreadPoolExecutor(max_workers=worker_count) as executor:
        tasks = [executor.submit(run, jobs[index::worker_count]) for index in range(worker_count)]
        for task in as_completed(tasks):
            visible_sections.extend(task.result())
    return _join_sections(visible for _, visible in sorted(visible_sections))


def visible_prediction(prefix, suffix, predict, replay):
    if replay is None:
        return predict
    if len(suffix) > codec.MAX_TOKENS:
        raise ValueError('Section exceeds the replay token budget')
    tape = prefix + suffix
    count = len(suffix) + 1
    rows = tuple(islice(replay(prefix, suffix), count + 1))
    if len(rows) != count:
        raise ValueError('Unexpected number of replayed section rows')

    def from_visible_path(tokens):
        offset = len(tokens) - len(prefix)
        if not 0 <= offset < count or tokens != tape[:len(tokens)]:
            raise ValueError('Prediction is outside the observed section')
        return rows[offset]

    return from_visible_path


def decode(carrier, profile, root_for_salt, model, authenticate, *, replay=None, section_predictor=None,
           part_bytes=PART_BYTES, strict_tail=False):
    """A selected replay backend may supply rows for exactly the observed section prefixes."""
    if replay is not None and section_predictor is not None:
        raise ValueError('Choose a scoped predictor or a replay backend')
    codec.visible_bytes(carrier)
    count = checked_parts(part_bytes)
    first, *rest = carrier.split(SECTION_BREAK, count)
    if len(rest) != count - 1:
        raise ValueError('Unexpected visible section count')
    visible_sections = (first, *(HEADING + item for item in rest))
    sections = tuple(parse_section(section, model, strict_tail=strict_tail, opening_only=length == 0)
                     for section, length in zip(visible_sections, part_bytes, strict=True))
    context = envelope_context(tuple(section[0] for section in sections), part_bytes=part_bytes)
    earlier = []
    _, prefix, suffix = sections[0]
    first_predict = visible_prediction(prefix, suffix, section_prediction(model, section_predictor, earlier), replay)
    salt, salt_tokens = codec.decode_block(suffix, codec.SALT_BYTES, first_predict, prefix)
    key = codec.interval_key(root_for_salt(salt), salt, profile)
    size, size_tokens = codec.decode_block(suffix[salt_tokens:], 1, first_predict, prefix + suffix[:salt_tokens], key, layer=1)
    if size != bytes([ENVELOPE_BYTES]):
        raise ValueError('Envelope length differs from the selected section layout')

    parts = []
    for index, ((_, prefix, suffix), length) in enumerate(zip(sections, part_bytes)):
        if length == 0:
            parts.append(b'')
            earlier.append(suffix)
            continue
        start = salt_tokens + size_tokens if index == 0 else 0
        if index == 0:
            predict = first_predict
        else:
            direct = section_prediction(model, section_predictor, earlier)
            predict = visible_prediction(prefix, suffix, direct, replay)
        part, _ = codec.decode_block(suffix[start:], length, predict, prefix + suffix[:start], key, layer=index + 2)
        if suffix != section_tokens(index, model, prefix, part, salt, key, predict, strict_tail=strict_tail):
            raise ValueError('Noncanonical visible section')
        parts.append(part)
        earlier.append(suffix)

    verified = authenticate(b''.join(parts), salt, profile, context)
    if verified is None:
        raise ValueError('Fixture authentication failed')
    return verified
