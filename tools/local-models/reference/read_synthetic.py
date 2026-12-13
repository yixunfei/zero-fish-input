"""Isolated receiver for the compact public transport test. Only a digest may leave this process."""

from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from compact_answer_reference import decode_context
from interval_reference import MAX_CARRIER_UTF8
from reference.replay import oracle
from reference.synthetic_rows import Replay


def recover(raw, classpath):
    if len(raw) > MAX_CARRIER_UTF8:
        raise ValueError('Public carrier exceeds the limit')

    def derive(salt):
        return oracle(classpath, 'derive', salt, drawing=True)

    def authenticate(binding, wire):
        return oracle(classpath, 'check', binding + wire, drawing=True)

    return decode_context(raw.decode('utf-8'), Replay(), derive, authenticate)


if __name__ == '__main__':
    if len(sys.argv) != 2:
        raise SystemExit(2)
    try:
        result = recover(sys.stdin.buffer.read(MAX_CARRIER_UTF8 + 1), sys.argv[1])
    except ValueError:
        raise SystemExit(1) from None
    sys.stdout.buffer.write(result)
