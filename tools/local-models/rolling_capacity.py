"""Measure interval shrinkage on public host experiments, including exhausted paths."""

from dataclasses import asdict, dataclass
from math import log2

import interval_reference as codec
import sectioned_reference as sections


@dataclass
class Counts:
    tokens: int = 0
    forced: int = 0
    information_bits: float = 0.0

    def add(self, choices, weight):
        self.tokens += 1
        self.forced += int(choices == 1)
        self.information_bits += log2(codec.TOTAL / weight)


class Capacity:
    """One public encoding attempt. No token IDs, input bytes, keys or model text are retained."""

    def __init__(self, wire_partition):
        if (not 2 <= len(wire_partition) <= sections.MAX_SECTIONS
                or any(type(n) is not int or not 0 <= n <= codec.MAX_BYTES for n in wire_partition)
                or not wire_partition[0] or sum(wire_partition) > codec.MAX_WIRE_BYTES):
            raise ValueError('Invalid public wire partition')
        self.targets = [codec.SALT_BYTES * 8, 8, *(n * 8 for n in wire_partition)]
        self.sections = [Counts() for _ in wire_partition]
        self.blocks = [Counts() for _ in self.targets]
        self.pending = 0
        self.last_section = 0

    def observe(self, section, layer, choices, weight, complete):
        if (not self.last_section <= section < len(self.sections) or not self.targets[section + 2]
                or layer != self.pending or layer >= len(self.targets)
                or not 1 <= choices <= codec.MAX_CHOICES or not 1 <= weight <= codec.TOTAL
                or (choices == 1) != (weight == codec.TOTAL)):
            raise ValueError('Inconsistent public interval observation')
        self.sections[section].add(choices, weight)
        self.blocks[layer].add(choices, weight)
        self.last_section = section
        if complete:
            self.pending += 1
            while self.pending < len(self.targets) and not self.targets[self.pending]:
                self.pending += 1

    def report(self):
        # Only the integer interval check proves completion. A narrow range may still straddle a boundary.
        blocks = [dict(asdict(count), target_bits=target, complete=index < self.pending)
                  for index, (count, target) in enumerate(zip(self.blocks, self.targets, strict=True)) if target]
        completed = sum(row['target_bits'] for row in blocks if row['complete'])
        return {
            'required_bits': sum(self.targets),
            'completed_bits': completed,
            'information_bits': sum(row['information_bits'] for row in blocks),
            'boundary_overhead_bits': sum(row['information_bits'] for row in blocks if row['complete']) - completed,
            'remaining_width_bits': sum(max(0.0, row['target_bits'] - row['information_bits'])
                                        for row in blocks if not row['complete']),
            'sections': [asdict(count) for count in self.sections],
            'blocks': blocks,
        }
