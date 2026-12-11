"""Integer row weights for the public model-conditioned carrier experiment."""

from collections import Counter
from decimal import Context, Decimal, ROUND_HALF_EVEN, localcontext
from fractions import Fraction
from functools import cache
from itertools import islice

from interval_reference import MAX_CHOICES, TOTAL


MIN_EXP_BIN = -260


@cache
def exponential_masses():
    with localcontext(Context(prec=64, rounding=ROUND_HALF_EVEN)):
        return tuple(
            int(((Decimal(delta) / 16).exp() * (1 << 24)).to_integral_value())
            for delta in range(MIN_EXP_BIN, 1)
        )


def probability_row(candidates):
    """Convert token IDs and relative 1/16-logit bins to positive integer weights."""
    candidates = tuple(islice(candidates, MAX_CHOICES + 1))
    if not 2 <= len(candidates) <= MAX_CHOICES:
        raise ValueError("Invalid probability row size")
    if any(type(token) is not int or not 0 <= token < 2**32 or type(delta) is not int or delta > 0
           for token, delta in candidates):
        raise ValueError("Invalid token or relative logit bin")
    if max(delta for _, delta in candidates) != 0 or len({token for token, _ in candidates}) != len(candidates):
        raise ValueError("Expected distinct tokens and a zero maximum bin")

    table = exponential_masses()
    masses = [(token, table[max(delta, MIN_EXP_BIN) - MIN_EXP_BIN]) for token, delta in candidates]
    available = TOTAL - len(masses)
    total_mass = sum(mass for _, mass in masses)
    allocations = []
    for token, mass in masses:
        weight, remainder = divmod(mass * available, total_mass)
        allocations.append((remainder, token, weight + 1))

    extra = TOTAL - sum(weight for _, _, weight in allocations)
    allocations.sort(key=lambda row: (-row[0], row[1]))
    return tuple(sorted((token, weight + int(rank < extra)) for rank, (_, token, weight) in enumerate(allocations)))


def first_token_weights(heads, bins):
    """Split first-token probability among reviewed clauses and mix in half uniform mass."""
    heads = tuple(heads)
    counts = Counter(token for _, token in heads)
    if (not 2 <= len(heads) <= MAX_CHOICES or len({choice for choice, _ in heads}) != len(heads)
            or bins.keys() != counts.keys() or any(type(logit) is not int for logit in bins.values())
            or any(type(value) is not int or not 0 <= value < 2**32 for pair in heads for value in pair)):
        raise ValueError('Invalid reviewed choices or first-token weights')
    if len(counts) == 1:
        masses = {next(iter(counts)): TOTAL}
    else:
        peak = max(bins.values())
        masses = dict(probability_row((token, logit - peak) for token, logit in bins.items()))

    uniform = Fraction(1, len(heads))
    allocations = []
    for choice, token in heads:
        conditional = Fraction(masses[token], TOTAL * counts[token])
        whole, remainder = divmod((uniform + conditional) * (TOTAL - len(heads)) / 2, 1)
        allocations.append((remainder, choice, whole + 1))
    extra = TOTAL - sum(weight for _, _, weight in allocations)
    allocations.sort(key=lambda entry: (-entry[0], entry[1]))
    return tuple(sorted((choice, weight + int(rank < extra))
                        for rank, (_, choice, weight) in enumerate(allocations)))
