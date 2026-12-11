"""Sectioned interval transport over the existing public observation grammar."""

from hashlib import sha256
from itertools import chain
from pathlib import Path
import re
from struct import unpack_from

import interval_reference as codec
from model_interval_rows import first_token_weights
import sectioned_reference as sections


ASSET = Path(__file__).resolve().parents[1] / 'themed-verse/android-test-profile/window-observation-v4.bin'
ASSET_SHA256 = '3a8b44dfe515c5d1498fa09cf9b07a0fdc41937598bc718feab9be1e6b01ca1d'
TOKEN_BASE = 0x110000
OPTIONS = 16
LONG_CLAUSE_OPTIONS = 128
LONG_CLAUSE_UNITS = 10
VARIED_CLAUSE_OPTIONS = 64
VARIED_LONG_CLAUSE_OPTIONS = 48
MIN_SENTENCE_UNITS = 16
PARAGRAPH_UNITS = 145
MIN_FINAL_PARAGRAPH_UNITS = 48
STOP = '。'
COMMA = '，'
QUESTION = '？'
PROMPTS = ('窗景观察短句：\n', '接续的窗景短句：\n')
ANCHOR = '窗外可见一棵树'


class WindowGrammar:
    def __init__(self):
        data = ASSET.read_bytes()
        if sha256(data).hexdigest() != ASSET_SHA256:
            raise ValueError('Unexpected public window grammar')
        count, states = unpack_from('>HH', data, 4)
        offset = 8
        words = []
        for _ in range(count):
            width = data[offset]
            offset += 1
            words.append(data[offset:offset + 2 * width].decode('utf-16-be'))
            offset += 2 * width
        self.sentences = self.reviewed_words(tuple(words))
        self.ids = {word: TOKEN_BASE + index for index, word in enumerate(self.sentences)}
        self.endings = []
        self.edges = []
        for _ in range(states):
            ending, groups = unpack_from('>BH', data, offset)
            offset += 3
            row = {}
            for _ in range(groups):
                _, target, size = unpack_from('>BHH', data, offset)
                offset += 5
                ids = unpack_from(f'>{size}H', data, offset)
                offset += 2 * size
                row.update((TOKEN_BASE + item, target) for item in ids)
            self.endings.append(bool(ending))
            self.edges.append(row)
        if offset != len(data):
            raise ValueError('Unexpected window grammar remainder')

    def reviewed_words(self, words):
        return words

    def word(self, token):
        index = token - TOKEN_BASE
        if not 0 <= index < len(self.sentences):
            raise ValueError('Unknown public clause')
        return self.sentences[index]

    def continuing_mark(self, token):
        return COMMA

    def follow(self, tokens):
        state, width = 0, 0
        visible = []
        used = set()
        for token in tokens:
            if token in used or token not in self.edges[state]:
                raise ValueError('Repeated or invalid public clause')
            target = self.edges[state][token]
            word = self.word(token)
            width += len(word)
            stop = self.endings[target] and (not self.endings[state] or width >= MIN_SENTENCE_UNITS)
            visible.append(word + (STOP if stop else self.continuing_mark(token)))
            width = 0 if stop else width + 1
            state = target
            used.add(token)
        return state, used, ''.join(visible)

    def available(self, state, used, *, preserve_follow_up):
        row = self.edges[state]
        if preserve_follow_up:
            targets = {target for target in row.values() if self.endings[target]
                       or sum(token not in used for token in self.edges[target]) >= 3}
            return tuple(token for token, target in row.items() if token not in used and target in targets)
        return tuple(token for token in row if token not in used)

    def allowed(self, state, used, position, *, preserve_follow_up=False):
        options = self.available(state, used, preserve_follow_up=preserve_follow_up)
        return spread_choices(options, position, OPTIONS)


def spread_choices(options, position, limit):
    if len(options) <= limit:
        return options
    # Keep candidates spread across the reviewed row. Cycle the offset using
    # only the number of visible, distinct clauses.
    step = len(options) // limit
    start = position % step
    return tuple(options[start + index * len(options) // limit] for index in range(limit))


class LongClauseWindowGrammar(WindowGrammar):
    """Prefer longer reviewed clauses in rows with enough distinct alternatives."""

    def __init__(self):
        super().__init__()
        self.long_clauses = frozenset(token for clause, token in self.ids.items() if len(clause) >= LONG_CLAUSE_UNITS)

    def allowed(self, state, used, position, *, preserve_follow_up=False):
        options = self.available(state, used, preserve_follow_up=preserve_follow_up)
        return self.prefer_long(options, position)

    def prefer_long(self, options, position):
        longer = tuple(token for token in options if token in self.long_clauses)
        # A required follow-up often has a small reviewed row. Preserve it.
        if len(longer) >= OPTIONS:
            options = longer
        return spread_choices(options, position, LONG_CLAUSE_OPTIONS)


class VariedLongClauseWindowGrammar(LongClauseWindowGrammar):
    """Rank reviewed choices against the clauses visible anywhere so far."""
    def __init__(self):
        super().__init__()
        self.fourgrams = {token: frozenset(word[index:index + 4] for index in range(len(word) - 3))
                          for word, token in self.ids.items()}

    def allowed(self, state, used, position, *, preserve_follow_up=False):
        options = self.available(state, used, preserve_follow_up=preserve_follow_up)
        return self.prefer_varied(options, state, used, position)

    def prefer_varied(self, options, state, used, position):
        if not used or not self.endings[state]:
            return self.prefer_long(options, position)
        observed = frozenset().union(*(self.fourgrams[token] for token in used))
        # Equal scores retain the frozen grammar order. The visible set affects
        # scores only, so sender and receiver can collect it independently.
        ranked = sorted(options, key=lambda token: len(self.fourgrams[token] & observed))
        longer = tuple(token for token in ranked if token in self.long_clauses)
        chosen = frozenset(ranked[:VARIED_CLAUSE_OPTIONS]).union(longer[:VARIED_LONG_CLAUSE_OPTIONS])
        return tuple(token for token in options if token in chosen)


class WindowModel:
    clause_breaks = re.compile('[。，]')

    def __init__(self, grammar, rank):
        self.grammar = grammar
        self.rank = rank

    def tokenize(self, text):
        opening, separator, body = text.partition(codec.PARAGRAPH_BREAK)
        if not separator:
            raise ValueError('Missing public paragraph boundary')
        prefix = tuple(map(ord, opening + separator))
        if not body:
            return prefix
        if not body.endswith(STOP):
            raise ValueError('Unfinished public section')
        parts = self.clause_breaks.split(body)
        if parts[-1] or any(word not in self.grammar.ids for word in parts[:-1]):
            raise ValueError('Unreviewed public wording')
        return prefix + tuple(self.grammar.ids[word] for word in parts[:-1])

    @staticmethod
    def split(tokens):
        index = next((i for i, token in enumerate(tokens) if token >= TOKEN_BASE), len(tokens))
        return ''.join(map(chr, tokens[:index])), tokens[index:]

    def render(self, tokens):
        opening, body = self.split(tokens)
        return opening + self.grammar.follow(body)[2]

    def predict(self, prefix, *, previous=None):
        opening, body = self.split(prefix)
        state, used, visible = self.grammar.follow(body)
        if previous is not None:
            if not used.isdisjoint(previous):
                raise ValueError('Public wording repeats an earlier section')
            used.update(previous)
        allowed = self.candidates(state, used, visible, len(body), preserve_follow_up=previous is not None)
        if len(allowed) < 2:
            return None
        choices = tuple((token, self.grammar.word(token)) for token in allowed)
        row = sorted(self.rank(opening, visible, choices))
        if tuple(token for token, _ in row) != tuple(sorted(allowed)):
            raise ValueError('Ranker changed the reviewed clause inventory')
        return row

    def candidates(self, state, used, visible, position, *, preserve_follow_up):
        return self.grammar.allowed(state, used, position, preserve_follow_up=preserve_follow_up)

    def without_earlier_clauses(self, earlier):
        previous = frozenset(chain.from_iterable(earlier))

        def predict(prefix):
            return self.predict(prefix, previous=previous)

        return predict


class ParagraphWindowModel(WindowModel):
    """Use only existing sentence boundaries to break up a dense public section."""

    def tokenize(self, text):
        opening, separator, body = text.partition(codec.PARAGRAPH_BREAK)
        return super().tokenize(opening + separator + body.replace(STOP + codec.PARAGRAPH_BREAK, STOP))

    def render(self, tokens):
        opening, path = self.split(tokens)
        body = self.grammar.follow(path)[2]
        blocks, pending = visible_paragraphs(body)
        if pending:
            if blocks and len(pending) < MIN_FINAL_PARAGRAPH_UNITS:
                blocks[-1] += pending
            else:
                blocks.append(pending)
        return opening + codec.PARAGRAPH_BREAK.join(blocks)


def visible_paragraphs(body):
    """Return completed blocks and the remainder using only visible sentences."""
    sentences = body.split(STOP)
    blocks = []
    pending = ''
    for sentence in sentences[:-1]:
        pending += sentence + STOP
        if len(pending) >= PARAGRAPH_UNITS:
            blocks.append(pending)
            pending = ''
    return blocks, pending + sentences[-1]


def balanced_weights(_, __, choices):
    weight, extra = divmod(codec.TOTAL, len(choices))
    return tuple((token, weight + int(index < extra)) for index, (token, _) in enumerate(sorted(choices)))


class FirstTokenRanker:
    """Rank a clause by its first model token under the visible opening and grammar phase."""

    def __init__(self, tokenize, render, selected_logits):
        self.tokenize = tokenize
        self.render = render
        self.selected_logits = selected_logits
        self.bins_by_prompt = {}

    def head(self, prompt, context, clause):
        visible = prompt + clause + STOP
        tokens = self.tokenize(visible)
        if len(tokens) <= len(context) or tokens[:len(context)] != context or self.render(tokens) != visible:
            raise ValueError('Noncanonical model token boundary for the reviewed clause')
        return tokens[len(context)]

    def __call__(self, opening, visible, choices):
        prompt = opening + PROMPTS[visible.endswith((COMMA, QUESTION))]
        context = self.tokenize(prompt)
        heads = tuple((identifier, self.head(prompt, context, clause)) for identifier, clause in choices)
        tokens = {head for _, head in heads}
        bins = self.prepare_bins(prompt, context, tokens)
        return first_token_weights(heads, {token: bins[token] for token in tokens})

    def prepare_bins(self, prompt, context, tokens):
        anchor = self.head(prompt, context, ANCHOR)
        bins = self.bins_by_prompt.setdefault(prompt, {anchor: 0})
        missing = sorted(tokens - bins.keys())
        batch_size = codec.MAX_CHOICES - 1
        for offset in range(0, len(missing), batch_size):
            batch = missing[offset:offset + batch_size]
            requested = {anchor, *batch}
            returned = self.selected_logits(context, tuple(sorted(requested)))
            if returned.keys() != requested or max(returned.values()) != 0:
                raise ValueError('Unexpected model scores for the selected first tokens')
            bins.update((head, returned[head] - returned[anchor]) for head in batch)
        return bins


def prepare_visible_rankings(carrier, grammar, ranker, *, distinct_sections=False, model_type=WindowModel):
    """Collect real first-token scores from the observed public paths before decoding."""
    by_prompt = {}

    def collect(opening, visible, choices):
        prompt = opening + PROMPTS[visible.endswith((COMMA, QUESTION))]
        context = ranker.tokenize(prompt)
        by_prompt.setdefault(prompt, set()).update(ranker.head(prompt, context, word) for _, word in choices)
        return balanced_weights(opening, visible, choices)

    scanner = model_type(grammar, collect)
    codec.visible_bytes(carrier)
    parts = carrier.split(sections.SECTION_BREAK, len(sections.PART_BYTES))
    if len(parts) != len(sections.PART_BYTES):
        raise ValueError('Unexpected public section count')
    earlier = []
    for index, part in enumerate(parts):
        visible = part if index == 0 else sections.HEADING + part
        _, prefix, path = sections.parse_section(visible, scanner)
        if len(path) > codec.MAX_TOKENS:
            raise ValueError('Section exceeds the public clause budget')
        predict = scanner.without_earlier_clauses(earlier) if distinct_sections else scanner.predict
        for offset, observed in enumerate(path):
            row = predict(prefix + path[:offset])
            if row is None or all(identifier != observed for identifier, _ in row):
                raise ValueError('Observed path left the reviewed choices')
        earlier.append(path)

    for prompt, tokens in by_prompt.items():
        ranker.prepare_bins(prompt, ranker.tokenize(prompt), tokens)
