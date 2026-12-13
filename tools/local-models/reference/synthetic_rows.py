"""Synthetic four-choice predictor for public transport checks without any sender fixtures."""

import context_question_reference as context
from model_interval_rows import probability_row


CHOICES = tuple((ord(token), 0 if token == '。' else -12) for token in '。丙乙甲')
ROW = ('end=0', *(f'{token}={delta}' for token, delta in CHOICES),
       *(f'{token}=-20' for token in range(33, 93)))


class Replay:
    plain_profile = context.QWEN_BASE
    tokenize = staticmethod(lambda surface: tuple(map(ord, surface)))
    trusted = tokenize
    render = staticmethod(lambda tokens: ''.join(map(chr, tokens)))
    tokenize_raw = staticmethod(lambda raw: Replay.tokenize(raw.decode()))
    predict = staticmethod(lambda _: probability_row(CHOICES))

    @staticmethod
    def render_raw(tokens):
        if len(tokens) != 1:
            raise AssertionError('Expected exactly one token per piece lookup')
        return Replay.render(tokens).encode()

    def __init__(self, extra=0):
        self.extra = extra
        self.prompts = []

    def replay_rows(self, first, tokens):
        self.prompts.append(self.render(tokens[:first + 1]))
        return (ROW for _ in range(len(tokens) - first + self.extra))
