"""Host experiment with exact integer arithmetic and an explicit EOF for short UTF-8."""
from prose_ngram import CapacityError
from scene_word_model import decode_body, encode_body
from word_context_codec import Distribution, MessageContext, TOTAL


MODE = 10
MAX_RAW = 64
MAX_STREAM = 128
MODEL_BITS = TOTAL.bit_length() - 1
EOF = 31  # One unit out of 32. A continuing token uses the other 31 units.


class Interval:
    def __init__(self):
        self.low, self.width, self.bits = 0, 1, 0

    def narrow(self, start, width, bits):
        self.low = (self.low << bits) + self.width * start
        self.width *= width
        self.bits += bits

    def finish(self):
        # Choose the first whole-byte binary prefix entirely inside the interval.
        unit = 1 << self.bits
        minimum_bits = self.bits - (self.width.bit_length() - 1)
        for size in range(max(1, (minimum_bits + 7) // 8), MAX_STREAM + 1):
            shift = 8 * size
            first = ((self.low << shift) + unit - 1) >> self.bits
            if (first + 1) * unit <= (self.low + self.width) << shift:
                return first.to_bytes(size, "big")
        raise CapacityError("short arithmetic stream exceeds limit")


class Point:
    def __init__(self, stream):
        self.value = int.from_bytes(stream, "big")
        self.scale = 1 << (8 * len(stream))

    def slot(self, bits):
        return (self.value << bits) // self.scale

    def take(self, start, width, bits):
        self.value = (self.value << bits) - self.scale * start
        self.scale *= width

    def uniform(self, bits):
        value = self.slot(bits)
        self.take(value, 1, bits)
        return value


def encode(raw, word, tables):
    if not 1 <= len(raw) <= MAX_RAW:
        raise ValueError("short body size")
    state = Interval()
    context = MessageContext(tables.bigram, None, ())
    for literal, part in word.tokenize(raw):
        state.narrow(0, EOF, 5)
        symbol = tables.token_id(literal, part)
        start, width = Distribution(tables, *context.predict()).interval(symbol)
        state.narrow(start, width, MODEL_BITS)
        if literal:
            state.narrow(len(part) - 1, 1, 4)
            for byte in part:
                state.narrow(byte, 1, 8)
        context.advance(symbol, part)
    state.narrow(EOF, 1, 5)
    return state.finish()


def decode(stream, word, tables):
    if not 1 <= len(stream) <= MAX_STREAM:
        raise ValueError("short stream size")
    point = Point(stream)
    context = MessageContext(tables.bigram, None, ())
    raw = bytearray()
    while point.slot(5) != EOF:
        point.take(0, EOF, 5)
        dist = Distribution(tables, *context.predict())
        symbol = dist.symbol(point.slot(MODEL_BITS))
        point.take(*dist.interval(symbol), MODEL_BITS)
        length = len(tables.symbols[symbol]) if symbol else point.uniform(4) + 1
        if len(raw) + length > MAX_RAW:
            raise ValueError("short body expansion")
        part = tables.symbols[symbol] if symbol else bytes(point.uniform(8) for _ in range(length))
        raw.extend(part)
        context.advance(symbol, part)
    result = bytes(raw)
    if encode(result, word, tables) != stream:
        raise ValueError("noncanonical short body")
    return result


def select(raw, word, codecs, wrapped_size):
    original = encode_body(raw, word, codecs)
    original_size = wrapped_size(len(original))
    if len(raw) > MAX_RAW or original_size == wrapped_size(2):
        return original
    try:
        candidate = bytes([MODE]) + encode(raw, word, codecs[7].tables)
    except CapacityError:
        return original
    return candidate if wrapped_size(len(candidate)) < original_size else original


def open_packet(packet, word, codecs):
    if packet[:1] == bytes([MODE]):
        return decode(packet[1:], word, codecs[7].tables)
    return decode_body(packet, word, codecs)
