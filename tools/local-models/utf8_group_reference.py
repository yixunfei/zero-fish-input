"""Host-only predictor for canonical text containing split UTF-8 characters."""

import interval_reference as codec
from topic_continuation_reference import (CONTINUATION_LIMIT, PRIMARY_RAW_CHOICES, WIDER_RAW_CHOICES,
                                          condition_wider_row)


MAX_CHARACTER_TOKENS = 4
MAX_SPLIT_STARTS_PER_ROW = 2


def missing_bytes(error):
    if error.reason != 'unexpected end of data' or error.end != len(error.object):
        return 0
    first = error.object[error.start]
    width = 2 if first < 0xe0 else 3 if first < 0xf0 else 4
    return width - (error.end - error.start)


class CompleteCharacterRows:
    """Admit a split first token only after finding a legal canonical completion."""

    def __init__(self, opening_prefix, ranked, tokenize, render, guard):
        self.opening_prefix = opening_prefix
        self.ranked = ranked
        self.tokenize = tokenize
        self.render = render
        self.guard = guard

    def predict(self, prefix, *, counts=None):
        """Optionally add inspected rank outcomes to a Counter, excluding speculative lookahead."""
        raw = self.render(prefix)
        if not raw.startswith(self.opening_prefix):
            raise ValueError('Grouped prediction changed its visible opening')
        body = raw[len(self.opening_prefix):]
        try:
            body.decode('utf-8', errors='strict')
        except UnicodeDecodeError as failure:
            if not missing_bytes(failure):
                raise ValueError('Invalid UTF-8 on the grouped token path') from failure
            row = self._forced_row(prefix)
            if counts is not None:
                counts['forced-piece' if row else 'invalid-piece'] += 1
            return row
        row, _ = self._row_at_boundary(prefix, body, counts)
        return row

    def _row_at_boundary(self, prefix, body, counts=None):
        attempted = {}

        def complete_split(token, failure):
            if token not in attempted and len(attempted) < MAX_SPLIT_STARTS_PER_ROW and missing_bytes(failure):
                attempted[token] = self._complete(prefix + (token,), failure.object, missing_bytes(failure))
            return attempted.get(token) is not None

        row = condition_wider_row(prefix, self.opening_prefix, body, self.ranked(prefix), self.tokenize, self.render,
                                  guard=self.guard, split_character=complete_split, counts=counts)
        return row, attempted

    def _complete(self, path, body, missing):
        extra = ()
        for _ in range(MAX_CHARACTER_TOKENS - 1):
            row = self.ranked(path + extra)
            if len(row) != WIDER_RAW_CHOICES + 1 or row[0] not in ('end=0', 'end=1'):
                raise ValueError('Expected the full wider native prediction row')
            if row[0] == 'end=1':
                return None
            for entry in row[1:PRIMARY_RAW_CHOICES + 1]:
                token = int(entry.partition('=')[0])
                piece = self.render((token,))
                if (not 1 <= len(piece) <= missing or len(body) + len(piece) > CONTINUATION_LIMIT
                        or any(not 0x80 <= byte <= 0xbf for byte in piece)):
                    continue
                candidate = body + piece
                try:
                    text = candidate.decode('utf-8', errors='strict')
                except UnicodeDecodeError as failure:
                    remaining = missing_bytes(failure)
                    if not remaining:
                        continue
                    extra += (token,)
                    body, missing = candidate, remaining
                    break
                try:
                    codec.visible_bytes(text)
                except ValueError:
                    continue
                if (not text[-1].isspace() and not self.guard(text)
                        and self.tokenize(self.opening_prefix + candidate) == path + extra + (token,)):
                    return extra + (token,)
            else:
                return None
        return None

    def _forced_row(self, prefix):
        for count in range(1, min(len(prefix), MAX_CHARACTER_TOKENS - 1) + 1):
            root = prefix[:-count]
            visible = self.render(root)
            if not visible.startswith(self.opening_prefix):
                break
            body = visible[len(self.opening_prefix):]
            try:
                body.decode('utf-8', errors='strict')
            except UnicodeDecodeError:
                continue
            row, groups = self._row_at_boundary(root, body)
            first, *emitted = prefix[-count:]
            continuation = groups.get(first)
            if (row and first in dict(row) and continuation and len(emitted) < len(continuation)
                    and tuple(emitted) == continuation[:len(emitted)]):
                return ((continuation[len(emitted)], codec.TOTAL),)
            break
        return None
