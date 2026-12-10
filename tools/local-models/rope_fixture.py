"""Generate public RoPE coefficients for the Qwen3-0.6B portability experiment."""

import argparse
from decimal import Context, Decimal, ROUND_HALF_EVEN, localcontext
import hashlib
from pathlib import Path
import struct


POSITIONS = 256
SUPPORTED_POSITIONS = (POSITIONS, 512, 2048)
DIMENSIONS = 128
THETA_SCALE_WORD = 0x3F4E4BAC
PI = Decimal("3.1415926535897932384626433832795028841971693993751058209749445923078164062862089986280348253421170679")
TERM_LIMIT = Decimal("1e-94")


def word_to_float(word):
    return struct.unpack("<f", struct.pack("<I", word))[0]


def float_to_word(value):
    return struct.unpack("<I", struct.pack("<f", value))[0]


def round_to_word(value):
    # A double approximation locates the nearby binary32 values. Compare
    # distances in Decimal so a second rounding cannot choose the wrong side.
    magnitude = value.copy_abs()
    nearest = float_to_word(float(magnitude))
    candidates = range(max(0, nearest - 1), nearest + 2)
    best = min(candidates, key=lambda candidate: (
        abs(magnitude - Decimal.from_float(word_to_float(candidate))), candidate & 1,
    ))
    return best | (0x80000000 if value.is_signed() else 0)


def rotation_words(theta):
    angle = Decimal.from_float(theta) % (2 * PI)
    if angle > PI:
        angle -= 2 * PI
    negative_square = -(angle * angle)
    sin_term = sin_sum = angle
    cos_term = cos_sum = Decimal(1)
    index = 1
    while max(abs(sin_term), abs(cos_term)) >= TERM_LIMIT:
        even = 2 * index
        sin_term = sin_term * negative_square / (even * (even + 1))
        cos_term = cos_term * negative_square / ((even - 1) * even)
        sin_sum += sin_term
        cos_sum += cos_term
        index += 1
    return round_to_word(cos_sum), round_to_word(sin_sum)


def require_positions(positions):
    if type(positions) is not int or positions not in SUPPORTED_POSITIONS:
        raise ValueError("Unsupported fixture position count")


def iter_rows(positions=POSITIONS):
    require_positions(positions)
    scale = word_to_float(THETA_SCALE_WORD)
    for position in range(positions):
        with localcontext(Context(prec=104, rounding=ROUND_HALF_EVEN)):
            theta = float(position)
            row = []
            for _ in range(DIMENSIONS // 2):
                row.extend(rotation_words(theta))
                # The product of two binary32 significands fits in binary64.
                theta = word_to_float(float_to_word(theta * scale))
        yield tuple(row)


def write_include(destination, positions=POSITIONS):
    require_positions(positions)
    digest = hashlib.sha256()
    with destination.open("w", encoding="ascii", newline="\n") as output:
        output.write("// Generated public fixture. Do not edit.\n")
        output.write(f"static const uint32_t zi_fixture_rope[{positions}][{DIMENSIONS}] = {{\n")
        for row in iter_rows(positions):
            digest.update(struct.pack(f"<{DIMENSIONS}I", *row))
            output.write("    {" + ", ".join(f"0x{word:08x}u" for word in row) + "},\n")
        output.write("};\n")
    return digest.hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("destination", type=Path)
    parser.add_argument("--positions", type=int, choices=SUPPORTED_POSITIONS, default=POSITIONS)
    args = parser.parse_args()
    print(write_include(args.destination, args.positions))


if __name__ == "__main__":
    main()
