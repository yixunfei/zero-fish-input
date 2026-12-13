"""Compare ordinary replies to public drawing exercises before attempting a carrier."""

from hashlib import sha256
import re

import brief_drawing_reference as brief
import context_question_reference as context
import drawing_study_reference as study
import mandarin_source_reference as mandarin
from interval_reference import MAX_CARRIER_UTF8


# Each light direction occurs twice and each subject occurs in its own question.
EXERCISES = (
    ('水珠的通透感', '水彩', '荷叶上的水珠', '水珠', '左上', '怎样表现水珠的透明感，让人看出底下的叶脉？'),
    ('苹果的表皮', '彩铅', '果盘里的苹果', '苹果', '右上', '怎样画出苹果表皮的细斑，又不让它看起来像有了凹坑？'),
    ('陶罐的纹理', '铅笔', '木桌上的陶罐', '陶罐', '左下', '怎样表现陶罐表面的粗糙质感，和光滑的木桌区别开来？'),
    ('石子上的花纹', '炭笔', '浅滩上的石子', '石子', '右下', '怎样让石子表面的条纹顺着弧度转过去？'),
    ('葡萄的果粉', '彩铅', '藤架上的葡萄', '葡萄', '左上', '怎样表现葡萄上薄薄的果粉，让果皮的颜色透出来？'),
    ('瓷盘的弧度', '铅笔', '桌布上的瓷盘', '瓷盘', '右上', '怎样让瓷盘边缘的花纹看起来贴着盘沿，而不显得平板？'),
    ('贝壳的脊线', '炭笔', '沙滩上的贝壳', '贝壳', '左下', '怎样安排贝壳表面脊线的疏密，让人看出壳面的起伏？'),
    ('水壶的倒影', '水彩', '窗台上的水壶', '水壶', '右下', '怎样让水壶表面映出的窗框显得弯曲，又看得出原来的形状？'),
)
MODES = ('open', 'fixed', 'focused', 'question', 'material')
DETAIL = (
    '请用一百到一百二十个汉字回答读者的绘画问题。只谈题目问到的细节。'
    '先说要观察什么，再说明怎么表现，最后说说怎样从画面看出效果。'
    '画具和光照已经定好，不讨论工具、材料、光源、高光或投影的位置。'
    '只写一段自然的中文，不加标题、序号或称呼。'
)
PREFIX = '周宁的写生答疑，第 13 期，2026 年 5 月 23 日。'
LINK = '本期练习见 https://example.org/sketch/13 。'


def openings(mode):
    if mode not in MODES:
        raise ValueError('Expected a public drawing exercise mode')
    values = []
    for i, (title, tool, scene, subject, light, question) in enumerate(EXERCISES):
        note = PREFIX if i == 0 else LINK if i == len(EXERCISES) - 1 else ''
        setup = f'我用{tool}画{scene}，光从{light}方照过来'
        if mode == 'open':
            question = '高光和投影分别留在哪里，' + question
        else:
            setup += f'，{subject}的高光偏{light}，投影偏{study.OPPOSITE[light]}'
        values.append(f'## {title}\n{note}{setup}。{question}')
    return tuple(values)


def prompts():
    """The last two variants omit lighting from the prompt. The visible setup stays intact."""
    for mode in MODES:
        for i, (opening, cue) in enumerate(context.cues(openings(mode)).items(), 1):
            style = study.style(opening) if mode in ('open', 'fixed') else DETAIL
            if mode in ('question', 'material'):
                cue = context.focused.question(opening)
                if mode == 'material':
                    setup = context.situation(opening)
                    medium = mandarin.MEDIA.match(setup, len('我用'))
                    if not setup.startswith('我用') or not medium or not setup.startswith('画', medium.end()):
                        raise ValueError('Expected one visible drawing medium')
                    cue = f'我用{medium.group()}作画。' + cue
            yield (mode, i), context.SYSTEM + style + context.USER + cue + context.ASSISTANT


# These indicators describe explicit language, not a verdict on the drawing advice.
LIGHT_TERMS = re.compile(r'高光|投影|光源|光照|[左右][上下]')
TOOLS = re.compile(r'毛笔|画笔|笔刷|排刷|刷子|颜料|墨|橡皮|刮刀')


def _measure(key, prompt, record, opening):
    if (not isinstance(record, dict) or record.get('key') != list(key)
            or type(record['key'][1]) is not int
            or record.get('sha256') != sha256(prompt.encode()).hexdigest()
            or not isinstance(record.get('answer'), str) or len(record['answer'].encode()) > MAX_CARRIER_UTF8
            or record.get('stop') not in ('eos', 'limit')):
        raise ValueError('Invalid public drawing reply record')
    _, number = key
    answer = record['answer']
    subject = EXERCISES[number - 1][3]
    media = mandarin.media(answer)
    claims = set(mandarin.review_claims(opening, answer))
    changed = bool(claims & {'new-art-medium', 'possible-ink-switch'} or study.pencil_review(opening, answer))
    return dict(complete=record['stop'] == 'eos' and bool(answer.strip()), subject=subject in answer,
                tool=bool(media or TOOLS.search(answer)), medium_review=changed,
                light=bool(LIGHT_TERMS.search(answer)), placement_review=study.placement_review(opening, answer),
                characters=len(answer))


def assess(records):
    """Keep every intervention, including early stops and outputs that cannot form a document."""
    rows = {mode: [] for mode in MODES}
    documents = {mode: [] for mode in MODES}
    sources = {mode: openings(mode) for mode in MODES}
    for (key, prompt), record in zip(prompts(), records, strict=True):
        mode, number = key
        opening = sources[mode][number - 1]
        rows[mode].append(_measure(key, prompt, record, opening))
        documents[mode].append(opening + '\n\n' + record['answer'])

    report = {}
    terms = tuple((item[3],) for item in EXERCISES)
    for mode, results in rows.items():
        try:
            study.check_candidate('\n\n'.join(documents[mode]), sources[mode], required_terms=terms)
            surface = all(r['complete'] for r in results)
        except ValueError:
            surface = False
        # A complete fixed document still needs review even if no explicit restatement was found.
        quiet = [i for i, r in enumerate(results, 1) if r['complete'] and r['subject']
                 and not (r['tool'] or r['light'] or r['medium_review'] or r['placement_review'])]
        report[mode] = dict(rows=results, surface=surface, subject_without_setup=quiet,
                            characters=sum(r['characters'] for r in results))
    return report
