from decimal import Decimal
import hashlib
import itertools
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest

import rope_fixture


class TestRopeFixture(unittest.TestCase):
    def test_binary32_halfway_uses_even_significand(self):
        first_midpoint = Decimal.from_float(1.0 + 2**-24)
        second_midpoint = Decimal.from_float(1.0 + 3 * 2**-24)
        self.assertEqual(rope_fixture.round_to_word(first_midpoint), 0x3F800000)
        self.assertEqual(rope_fixture.round_to_word(second_midpoint), 0x3F800002)
        self.assertEqual(rope_fixture.round_to_word(second_midpoint.copy_negate()), 0xBF800002)

    def test_first_cross_platform_disagreement_uses_the_reference_rounding(self):
        rows = list(itertools.islice(rope_fixture.iter_rows(), 7))
        self.assertEqual(rows[0], (0x3F800000, 0) * 64)
        # This pair produced two adjacent single-precision sine values on the
        # reviewed Windows and Android libm builds.
        self.assertEqual(rows[6][28:30], (0x3F752676, 0x3E937A16))

    def test_complete_little_endian_table_has_a_frozen_digest(self):
        with TemporaryDirectory() as directory:
            output = Path(directory) / "fixed-rope.inc"
            digest = rope_fixture.write_include(output)
            self.assertEqual(digest, "55bf6aa7bfd29a676e72e8d60746d70f0db130ca04840cf44d92bf8bd05b613f")
            lines = output.read_text(encoding="ascii").splitlines()
            self.assertEqual(lines[1], "static const uint32_t zi_fixture_rope[256][128] = {")
            rows = [line.strip().removeprefix("{").removesuffix("},").split(", ") for line in lines[2:-1]]
            self.assertEqual(len(rows), rope_fixture.POSITIONS)
            self.assertTrue(all(len(values) == rope_fixture.DIMENSIONS for values in rows))
            payload = b"".join(struct.pack("<I", int(word.removesuffix("u"), 16)) for row in rows for word in row)
            self.assertEqual(hashlib.sha256(payload).hexdigest(), digest)
