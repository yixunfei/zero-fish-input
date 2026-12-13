"""Host-only public fixtures with arithmetic blocks spanning visible sections."""

from hashlib import sha256

import interval_reference as codec
import sectioned_reference as sections


SECTION_LIMIT = 512
SOFT_LIMIT = SECTION_LIMIT - sections.MAX_TAIL_TOKENS
# The two single-stage AES frame sizes that fit the existing one-byte length.
AES_SIZES = (sections.ENVELOPE_BYTES, sections.ENVELOPE_BYTES + 64)


def profile_for(base, parts=sections.PART_BYTES):
    count = sections.checked_parts(parts)
    if len(base) != 32:
        raise ValueError('Expected a frozen base predictor fingerprint')
    return sha256(b'ZeroInput balanced public sections v1\0' + base + bytes((count, *parts))
                  + SECTION_LIMIT.to_bytes(2, 'big') + bytes([sections.MAX_TAIL_TOKENS])).digest()


def sized_profile_for(base, parts=sections.PART_BYTES):
    """Bind both public frame sizes and the base layout before deriving any key."""
    return sha256(b'ZeroInput sized public sections v1\0' + profile_for(base, parts) + bytes(AES_SIZES)).digest()


def sized_parts(size, parts=sections.PART_BYTES):
    """Share the extra padding block across active sections in visible order."""
    sections.checked_parts(parts)
    if type(size) is not int or size not in AES_SIZES:
        raise ValueError('Unsupported public AES envelope size')
    share, remainder = divmod(size - sections.ENVELOPE_BYTES, sum(length > 0 for length in parts))
    lengths = []
    for length in parts:
        if not length:
            lengths.append(0)
            continue
        lengths.append(length + share + int(remainder > 0))
        if remainder:
            remainder -= 1
    return tuple(lengths)


class VisibleRows:
    """Read only the current section, with a stop decision for every visible prefix."""

    def __init__(self, replay, prefix, body):
        self.tape = prefix + body
        self.position = len(prefix)
        self.rows = iter(replay(prefix, body))

    def take(self, prefix):
        if self.position > len(self.tape) or prefix != self.tape[:self.position]:
            raise ValueError('Replay left the observed token path')
        item = next(self.rows, None)
        if not isinstance(item, tuple) or len(item) != 2:
            raise ValueError('Missing replay prediction or end decision')
        row, ended = item
        if type(ended) is not bool or (ended and row is not None):
            raise ValueError('Invalid replay end decision')
        self.position += 1
        return row, ended

    def finish(self):
        # A sentence cut at the block target may not need the final prediction.
        if self.position == len(self.tape):
            self.take(self.tape)
        exhausted = object()
        if self.position != len(self.tape) + 1 or next(self.rows, exhausted) is not exhausted:
            raise ValueError('Unexpected number of replayed section rows')


class SectionPath:
    """Consume one forward-only token stream. Model calls see just the current visible section."""

    def __init__(self, openings, parts, model, observed=None, replay=None, *, review_section=None):
        if review_section is not None and (observed is not None or replay is not None):
            raise ValueError('Only the sender may review finished sections')
        self.review_section = review_section
        self.model = model
        self.openings = tuple(openings)
        self.context = sections.envelope_context(self.openings, part_bytes=parts)
        self.active = iter(index for index, length in enumerate(parts) if length)
        self.observed = observed
        self.replay = replay
        self.output = list(self.openings)
        self.start = 0
        self.completed_block = -1
        self._advance()

    def _advance(self):
        self.index = next(self.active, None)
        if self.index is None:
            raise codec.CarrierCapacityError('All public sections exhausted')
        self.prefix = sections.initial_tokens(self.openings[self.index], self.model)
        self.visible_rows = None
        if self.replay is not None:
            self.visible_rows = VisibleRows(self.replay, self.prefix, self.observed[self.index])

    def _prediction(self, prefix):
        if self.visible_rows is None:
            row = self.model.predict(prefix)
            return row, row is None and self.model.natural_end(prefix)
        # A missing row may also mean all candidates were filtered. Only the
        # explicit stop at this exact visible prefix permits an early cut.
        return self.visible_rows.take(prefix)

    def _close(self, body):
        if self.observed is not None and self.observed[self.index] != body:
            raise ValueError('Noncanonical section boundary')
        if self.visible_rows is not None:
            self.visible_rows.finish()
        text = self.model.render(self.prefix + body)
        opening = self.openings[self.index]
        if sections.parse_section(text, self.model, strict_tail=True) != (opening, self.prefix, body):
            raise ValueError('Noncanonical rolling section')
        if opening.partition('\n')[2] in self.model.render(body):
            raise codec.CarrierCapacityError('Continuation copied its complete source paragraph')
        if self.review_section is not None:
            # Review the actual visible text, including any context-dependent rendering.
            self.review_section(self.index, opening, text.partition(codec.PARAGRAPH_BREAK)[2])
        self.output[self.index] = text

    def predict(self, tape):
        body = tape[self.start:]
        if self.observed is not None and body != self.observed[self.index][:len(body)]:
            raise ValueError('Token path left the observed section')
        current = self.prefix + body
        # A short preceding section may leave us behind the nominal byte partition.
        # Keep mapping until we catch up, see a real model end or reach the section limit.
        if (self.index <= self.completed_block or len(body) >= SOFT_LIMIT) and self._sentence_end(body):
            return self._next_row(body)
        if len(body) >= SECTION_LIMIT:
            raise codec.CarrierCapacityError('Section did not reach a sentence boundary')
        row, ended = self._prediction(current)
        if row is not None:
            return row
        if not ended or not self._sentence_end(body):
            raise codec.CarrierCapacityError('No complete natural section ending')
        return self._next_row(body)

    def _sentence_end(self, body):
        tail = sections.visible_tail(self.model, body) if body else None
        return bool(tail and tail.endswith(tuple(sections.SENTENCE_ENDS)))

    def _next_row(self, body):
        self._close(body)
        self.start += len(body)
        self._advance()
        return self._prediction(self.prefix)[0]

    def finish(self, tape):
        body = tape[self.start:]
        if self.observed is not None and body != self.observed[self.index][:len(body)]:
            raise ValueError('Noncanonical final section')

        def tail_row(prefix):
            suffix = prefix[len(self.prefix):]
            if len(suffix) >= SECTION_LIMIT:
                raise codec.CarrierCapacityError('Section tail exceeds its token budget')
            if self.observed is not None and suffix != self.observed[self.index][:len(suffix)]:
                raise ValueError('Noncanonical sentence tail')
            return self._prediction(prefix)[0]

        complete = sections.finish_section(self.model, self.prefix, body, tail_row, strict_tail=True)
        self._close(complete)
        if next(self.active, None) is not None:
            raise codec.CarrierCapacityError('Missing visible continuation at an active opening')
        return sections._join_sections(self.output)


def encode(openings, envelope, salt, base, root_for_salt, model, *, parts=sections.PART_BYTES):
    if len(envelope) != sections.ENVELOPE_BYTES:
        raise ValueError('Invalid rolling fixture frame')
    return _encode(openings, envelope, salt, profile_for(base, parts), root_for_salt, model, parts, parts)


def encode_sized(openings, envelope, salt, base, root_for_salt, model, *, parts=sections.PART_BYTES):
    lengths = sized_parts(len(envelope), parts)
    return _encode(openings, envelope, salt, sized_profile_for(base, parts), root_for_salt, model, parts, lengths)


def _check_layout(size, parts, lengths):
    if (not 1 <= size <= codec.MAX_WIRE_BYTES or len(parts) != len(lengths)
            or any(type(n) is not int or not 0 <= n <= codec.MAX_BYTES or bool(n) != bool(part)
                   for n, part in zip(lengths, parts)) or sum(lengths) != size):
        raise ValueError('Invalid rolling block layout')


def _encode(openings, envelope, salt, profile, root_for_salt, model, parts, lengths, *,
            observe=None, review_section=None):
    if len(salt) != codec.SALT_BYTES:
        raise ValueError('Invalid rolling fixture frame')
    _check_layout(len(envelope), parts, lengths)
    path = SectionPath(openings, parts, model, review_section=review_section)
    key = codec.interval_key(root_for_salt(salt), salt, profile)
    # A prediction can move into a new section before the current block finishes.
    def selected(layer, choices, weight, complete):
        observe(path.index, layer, choices, weight, complete)

    report = selected if observe is not None else None
    tape = codec.encode_block(salt, path.predict, observe=report)
    tape += codec.encode_block(bytes([len(envelope)]), path.predict, tape, key, layer=1, observe=report)
    offset = 0
    for index, length in enumerate(lengths):
        if length:
            tape += codec.encode_block(envelope[offset:offset + length], path.predict, tape, key,
                                       layer=index + 2, observe=report)
            path.completed_block = index
            offset += length
    return path.finish(tape)


def _read_block(path, tokens, offset, length, key=None, layer=0):
    rows = []
    prefix = tokens[:offset]

    def predict(tape):
        row = path.predict(tape)
        rows.append(row)
        return row

    value, count = codec.decode_block(tokens[offset:offset + codec.MAX_TOKENS], length, predict, prefix, key, layer)

    def replay(tape):
        index = len(tape) - offset
        if not 0 <= index < count or tape != tokens[:len(tape)]:
            raise ValueError('Noncanonical rolling token path')
        return rows[index]

    if codec.encode_block(value, replay, prefix, key, layer) != tokens[offset:offset + count]:
        raise ValueError('Noncanonical rolling block')
    return value, offset + count


def decode(carrier, base, root_for_salt, model, authenticate, *, parts=sections.PART_BYTES, replay=None):
    return _decode(carrier, profile_for(base, parts), root_for_salt, model, authenticate, parts, replay, None)


def decode_sized(carrier, base, root_for_salt, model, authenticate, *, parts=sections.PART_BYTES, replay=None):
    return _decode(carrier, sized_profile_for(base, parts), root_for_salt, model, authenticate, parts, replay, sized_parts)


def _decode(carrier, profile, root_for_salt, model, authenticate, parts, replay, partition):
    codec.visible_bytes(carrier)
    count = sections.checked_parts(parts)
    first, *rest = carrier.split(sections.SECTION_BREAK, count)
    if len(rest) != count - 1:
        raise ValueError('Unexpected number of rolling sections')
    openings, observed = [], []
    for text, length in zip((first, *(sections.HEADING + item for item in rest)), parts, strict=True):
        opening, _, body = sections.parse_section(
            text, model, opening_only=codec.PARAGRAPH_BREAK not in text, strict_tail=True)
        if len(body) > SECTION_LIMIT or bool(length) != bool(body):
            raise ValueError('Invalid rolling section length')
        openings.append(opening)
        observed.append(body)
    path = SectionPath(openings, parts, model, observed, replay)
    tokens = tuple(token for body in observed for token in body)
    salt, offset = _read_block(path, tokens, 0, codec.SALT_BYTES)
    key = codec.interval_key(root_for_salt(salt), salt, profile)
    size, offset = _read_block(path, tokens, offset, 1, key, 1)
    if partition is None and size != bytes([sections.ENVELOPE_BYTES]):
        raise ValueError('Unexpected rolling envelope size')
    lengths = partition(size[0], parts) if partition else parts
    _check_layout(size[0], parts, lengths)
    blocks = []
    for index, length in enumerate(lengths):
        if length:
            block, offset = _read_block(path, tokens, offset, length, key, index + 2)
            path.completed_block = index
            blocks.append(block)
    if path.finish(tokens[:offset]) != carrier:
        raise ValueError('Noncanonical rolling carrier')
    verified = authenticate(b''.join(blocks), salt, profile, path.context)
    if verified is None:
        raise ValueError('Fixture authentication failed')
    return verified
