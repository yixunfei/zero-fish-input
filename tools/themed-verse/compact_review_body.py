"""Body selection for the public seven-character review profile."""
import zlib

from binary_prototype import decode_text, deflate
from metrical_budget_probe import CREDENTIAL_OVERHEAD, original_bucket_frame
from prepare_android_verse import DICTIONARY_SHA, FIXTURES, MAPPING_SHA, gb_mapping, verified
from prose_ngram import CapacityError
from scene_word_model import decode_body, encode_body


def review_dictionary():
    verified(gb_mapping(), MAPPING_SHA)
    return verified((FIXTURES / "gb18030.zdict").read_bytes(), DICTIONARY_SHA)


def valid_body(raw):
    if not 1 <= len(raw) <= 2048 or b"\0" in raw:
        raise ValueError("invalid public body")
    return raw.decode("utf-8")


def read_packet(packet, model, dictionary):
    if not 4 <= len(packet) <= 2048:
        raise ValueError("body packet size")
    if packet[0] == 4:
        if len(packet) < 9 or not packet[4] & 32:
            raise ValueError("missing preset dictionary")
        try:
            raw = decode_text("dict-gb", packet[3:], int.from_bytes(packet[1:3], "big"), None,
                              {"gb18030": dictionary})
        except zlib.error as error:
            raise ValueError("invalid compressed body") from error
    else:
        raw = decode_body(packet, *model)
    valid_body(raw)
    return raw


def word_packet_or_none(raw, model):
    try:
        return encode_body(raw, *model)
    except CapacityError:
        return None


def select_packet(raw, model, dictionary, suite, guaranteed):
    text = valid_body(raw)
    original = word_packet_or_none(raw, model)
    if original and CREDENTIAL_OVERHEAD[suite] + original_bucket_frame(len(original)) <= guaranteed:
        return original

    try:
        encoded = text.encode("gb18030")
    except UnicodeEncodeError:
        if original is None:
            raise CapacityError("no exact body fits either packet") from None
        return original
    stream = deflate(encoded, dictionary)
    alternative = bytes([4]) + len(raw).to_bytes(2, "big") + stream
    if len(alternative) <= 2048 and (original is None or
            original_bucket_frame(len(alternative)) < original_bucket_frame(len(original))):
        if read_packet(alternative, model, dictionary) == raw:
            return alternative
    if original is None:
        raise CapacityError("no exact body fits either packet")
    return original
