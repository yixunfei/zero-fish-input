"""Capacity bound for a public fixture with independent, immutable bullet items."""

from math import factorial

from interval_reference import MAX_CHOICES, visible_bytes


def visible_items(carrier):
    """Recover the exact items, in visible order, without the sender's source."""
    visible_bytes(carrier)
    items = tuple(carrier.split('\n'))
    if not 2 <= len(items) <= MAX_CHOICES:
        raise ValueError('Invalid public item count')
    if any(not item.startswith('- ') or not item[2:] or item[2:].strip() != item[2:] for item in items):
        raise ValueError('Expected a public bullet list with one exact item per line')
    if len(set(items)) != len(items):
        raise ValueError('Expected distinct public items')
    return items


def byte_capacity(item_count):
    """Bound bytes recoverable for every frame when only the item order varies."""
    if type(item_count) is not int or not 2 <= item_count <= MAX_CHOICES:
        raise ValueError('Invalid public item count')
    return (factorial(item_count).bit_length() - 1) // 8


def minimum_items(frame_bytes):
    """Return the smallest allowed item count whose permutations can fit the frame."""
    if type(frame_bytes) is not int or not 1 <= frame_bytes <= byte_capacity(MAX_CHOICES):
        raise ValueError('Frame size exceeds the public item space')
    threshold = 1 << (8 * frame_bytes)
    permutations = 1
    for count in range(2, MAX_CHOICES + 1):
        permutations *= count
        if permutations >= threshold:
            return count
    raise AssertionError('Bounded frame has no capacity threshold')
