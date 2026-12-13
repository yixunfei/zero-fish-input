"""Host-only compact public drawing replies with a medium constraint in both directions."""

from hashlib import sha256
import json

import compact_answer_reference as compact
import context_question_reference as context
import mandarin_source_reference as mandarin


STYLE = (
    '请用一百到一百二十个汉字回答读者的绘画问题。第一句直接写具体画法，然后结合画面举例说明理由。'
    '沿用原来的画具、材料和对象，不要替换。只写一段自然的中文，不加标题、序号或称呼。'
)
EXCLUDED = ('\n', '（', '）', '字数', '共计')
RULES = json.dumps([STYLE, mandarin.MEDIA.pattern, mandarin.MEDIUM_NAMES, EXCLUDED],
                   ensure_ascii=False, sort_keys=True, separators=(',', ':')).encode()
PROFILE = compact._profile(sha256(b'ZeroInput public drawing replies v1\0'
                                  + context.predictor_fingerprint(context.QWEN_BASE) + RULES).digest())


def header(model, opening):
    return context.header(model, opening, style=STYLE)


def source_guard(opening):
    base = context.source_guard(opening)
    declared = mandarin.media(context.situation(opening) + context.focused.question(opening))

    def check(text):
        violation = base(text)
        if violation:
            return violation
        # A second paragraph can turn into a word-count note after the reply is complete.
        if any(marker in text for marker in EXCLUDED):
            return 'reply-aside'
        if declared and mandarin.media(text) - declared:
            # A token can end inside 水彩笔. The next piece must complete it.
            if text.endswith('水彩') and '水彩笔' in declared and not mandarin.media(text[:-2]) - declared:
                return None
            return 'new-art-medium'
        return None

    return check


def encode(sources, model, salt, root_for_salt, seal):
    sources = tuple(sources)
    context.cues(sources)
    sender = context.PublicSender(model, header, source_guard)
    text = compact._encode(sources, sender, PROFILE, salt, root_for_salt, seal)
    context.check_candidate(text, sources)
    return text


def decode(carrier, model, root_for_salt, authenticate):
    if model.plain_profile != context.QWEN_BASE:
        raise ValueError('Expected the matching public Qwen3 profile')
    context.receiver_cues(carrier)

    def replay(prefix, body):
        return context.replay_section(model, prefix, body, make_header=header, guard_for=source_guard)

    return compact._decode(carrier, model, PROFILE, replay, root_for_salt, authenticate)
