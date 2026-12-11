"""Public observation questions with the original linked answers."""

from hashlib import sha256
import re

from scene_window_reference import SceneParagraphModel, SceneWindowGrammar
from window_interval_reference import COMMA, QUESTION


QUESTION_FORMS = (
    ('窗框挡着{item}', '隔着窗框还能看全{item}吗'),
    ('窗框遮住了半边{item}', '被窗框挡住的{item}还能看全吗'),
    ('玻璃泛光看不清{item}', '玻璃泛着光还能看清{item}吗'),
    ('隔着反光难认{item}', '隔着反光还能认出{item}吗'),
    ('阳光正晃眼看不清{item}', '迎着太阳还能看清{item}吗'),
    ('眼前太亮没能看清{item}', '这么亮还能辨出{item}吗'),
    ('远远只能看出{item}的外形', '远处还能看清{item}的细节吗'),
    ('只见到{item}的外轮廓', '只看出轮廓时还能辨出{item}的细节吗'),
)
QUESTIONS_PER_SECTION = 2
QUESTION_RULES_SHA256 = sha256(b'ZeroInput public observation questions v1\0' + bytes((QUESTIONS_PER_SECTION,))
                               + '\0'.join(form for pair in QUESTION_FORMS for form in pair).encode('utf-8')).hexdigest()


class QuestionWindowGrammar(SceneWindowGrammar):
    def __init__(self):
        super().__init__()
        self.question_ids = frozenset(self.ids[question] for question in self.questions)
        reachable = set()
        for state, row in enumerate(self.edges):
            for token, target in row.items():
                if token in self.question_ids:
                    if not self.endings[state] or self.endings[target]:
                        raise ValueError('A public observation question requires a linked answer')
                    reachable.add(token)
        if reachable != self.question_ids:
            raise ValueError('A public observation question is unreachable')

    def reviewed_words(self, words):
        alternatives = {}
        for source, question in QUESTION_FORMS:
            before, after = source.split('{item}')
            matcher = re.compile(re.escape(before) + r'([\u4e00-\u9fff]{2,4})' + re.escape(after))
            matches = {word: question.format(item=match[1]) for word in words if (match := matcher.fullmatch(word))}
            if not matches or alternatives.keys() & matches.keys():
                raise ValueError('Missing or ambiguous observation question wording')
            alternatives.update(matches)
        rewritten = tuple(alternatives.get(word, word) for word in words)
        if len(set(rewritten)) != len(words):
            raise ValueError('Duplicate observation question wording')
        self.questions = frozenset(alternatives.values())
        return rewritten

    def continuing_mark(self, token):
        return QUESTION if token in self.question_ids else COMMA


class QuestionParagraphModel(SceneParagraphModel):
    clause_breaks = re.compile('[。，？]')

    def candidates(self, state, used, visible, position, *, preserve_follow_up):
        choices = super().candidates(state, used, visible, position, preserve_follow_up=preserve_follow_up)
        if visible.count(QUESTION) >= QUESTIONS_PER_SECTION:
            return tuple(token for token in choices if token not in self.grammar.question_ids)
        return choices

    def render(self, tokens):
        opening, path = self.split(tokens)
        visible = super().render(tokens)
        if visible[len(opening):].count(QUESTION) > QUESTIONS_PER_SECTION:
            raise ValueError('Too many questions in a public observation section')
        # The section writer can inspect a partial path while finishing a
        # sentence. Its final question still needs a linked answer.
        if path and visible.endswith(QUESTION):
            return visible[:-1] + COMMA
        return visible
