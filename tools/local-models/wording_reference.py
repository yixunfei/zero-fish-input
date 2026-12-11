"""Host-only transport where the model can rank only reviewed wording."""

from math import prod

import interval_reference as codec
from sectioned_reference import HEADING, PART_BYTES, SECTION_BREAK, envelope_context


class PublicWording:
    def __init__(self, alternatives):
        if len(alternatives) != len(PART_BYTES):
            raise ValueError('Expected a wording inventory for each public section')
        self.alternatives = tuple(tuple(row) for row in alternatives)
        for row in self.alternatives:
            if not 2 <= len(row) <= codec.MAX_CHOICES or len(set(row)) != len(row):
                raise ValueError('Expected distinct bounded alternatives')
            for sentence in row:
                codec.visible_bytes(sentence)
                if sentence.strip() != sentence or '\n' in sentence or sentence.startswith(HEADING):
                    raise ValueError('Expected a single reviewed line')

    def capacity_bits(self):
        """Upper bound for arbitrary frames, even with ideal row weights."""
        return prod(len(row) for row in self.alternatives).bit_length() - 1

    def render(self, openings, selected):
        envelope_context(openings)
        if len(selected) != len(self.alternatives):
            raise ValueError('Expected one selected line per section')
        sections = []
        for opening, row, index in zip(openings, self.alternatives, selected, strict=True):
            if type(index) is not int or not 0 <= index < len(row):
                raise ValueError('Line outside the reviewed wording inventory')
            sections.append(opening + codec.PARAGRAPH_BREAK + row[index])
        carrier = codec.PARAGRAPH_BREAK.join(sections)
        codec.visible_bytes(carrier)
        return carrier

    def parse(self, carrier):
        codec.visible_bytes(carrier)
        sections = carrier.split(SECTION_BREAK)
        if len(sections) != len(self.alternatives):
            raise ValueError('Unexpected section count')
        openings = []
        selected = []
        for index, (section, row) in enumerate(zip(sections, self.alternatives, strict=True)):
            opening, _, sentence = section.partition(codec.PARAGRAPH_BREAK)
            if sentence not in row:
                raise ValueError('Line outside the reviewed wording inventory')
            openings.append(opening if index == 0 else HEADING + opening)
            selected.append(row.index(sentence))
        envelope_context(openings)
        return tuple(openings), tuple(selected)

    def predictor(self, openings, rank):
        rows = []
        for opening, options in zip(openings, self.alternatives, strict=True):
            row = codec.choices(lambda _: rank(opening, options), (), None, 0, 0)
            if tuple(index for index, _ in row) != tuple(range(len(options))):
                raise ValueError('Ranking must include exactly the reviewed alternatives')
            rows.append(row)

        def predict(prefix):
            return rows[len(prefix)] if len(prefix) < len(rows) else None

        return predict

    def check_capacity(self, byte_count):
        if type(byte_count) is not int or not 1 <= byte_count <= codec.MAX_WIRE_BYTES:
            raise ValueError('Invalid public frame length')
        if byte_count * 8 > self.capacity_bits():
            raise codec.CarrierCapacityError('Reviewed wording has insufficient capacity')

    def encode(self, openings, data, rank):
        self.check_capacity(len(data))
        envelope_context(openings)
        return self.render(openings, self.select(data, self.predictor(openings, rank)))

    def select(self, data, predict):
        selected = codec.encode_block(data, predict)
        while len(selected) < len(self.alternatives):
            row = predict(selected)
            selected += (max(row, key=lambda item: (item[1], -item[0]))[0],)
        return selected

    def decode(self, carrier, byte_count, rank, authenticate):
        self.check_capacity(byte_count)
        openings, selected = self.parse(carrier)
        predict = self.predictor(openings, rank)
        data, _ = codec.decode_block(selected, byte_count, predict)
        if selected != self.select(data, predict):
            raise ValueError('Noncanonical wording fixture')
        result = authenticate(data, envelope_context(openings))
        if result is None:
            raise ValueError('Public wording authentication failed')
        return result
