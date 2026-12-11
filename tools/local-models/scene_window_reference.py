"""Public window paragraphs constrained by the location motifs already visible."""

from hashlib import sha256
import re

import interval_reference as codec
from window_interval_reference import (
    PARAGRAPH_UNITS, ParagraphWindowModel, VariedLongClauseWindowGrammar, visible_paragraphs,
)


# Scenery shared across locations, such as walls, steps and clouds, leaves the
# location open. These curated terms encode compatibility for this fixture.
SCENE_TERMS = (
    '阁楼 旧楼 大楼 高楼 大厦 摩天大楼 楼房 钟楼 房顶 楼顶 烟囱 高塔 塔楼 水塔 屋檐 '
    '车站 地铁站 咖啡馆 公路 大街 大道 行车道 车道 街道 铁路 马路 轿车 汽车 电车 货车 自行车',
    '石桥 拱桥 小桥 河面 湖面 水面 池面 水潭 水塘 水池 水沟 运河 河岸 海岸 堤岸 石岸 堤坝 '
    '海滩 沙滩 石滩 水浪 浪头 浪花 细浪 水光 波纹 涟漪 潮水 对岸 海峡 桥洞 桥墩 灯塔',
    '山腰 山岭 山峰 山头 山脚 山坡 坡脚 坡地 山脊 山谷 山丘 缓坡 洼地 青山 高山 高峰 '
    '陡坡 小山 高原 草原 竹林 树林 杉林 灌木 丛林 森林 农田 小径',
)
ALL_SCENES = (1 << len(SCENE_TERMS)) - 1
MIN_SCENE_FOLLOW_UPS = 3
SCENE_RULES_SHA256 = sha256(b'ZeroInput visible paragraph scenes v1\0'
                            + bytes((PARAGRAPH_UNITS, MIN_SCENE_FOLLOW_UPS))
                            + '\0'.join(SCENE_TERMS).encode('utf-8')).hexdigest()
TERM_SCENES = {}
for index, words in enumerate(SCENE_TERMS):
    for term in words.split():
        TERM_SCENES[term] = TERM_SCENES.get(term, 0) | (1 << index)
TERM_PATTERN = re.compile('|'.join(sorted(TERM_SCENES, key=lambda term: (-len(term), term))))


def scene_mask(text):
    """Find the settings shared by the recognized motifs in public text."""
    compatible = ALL_SCENES
    for match in TERM_PATTERN.finditer(text):
        compatible &= TERM_SCENES[match[0]]
    return compatible


class SceneWindowGrammar(VariedLongClauseWindowGrammar):
    def __init__(self):
        super().__init__()
        self.clause_scenes = {token: scene_mask(clause) for clause, token in self.ids.items()}

    def scene_options(self, state, used, position, compatible, *, preserve_follow_up):
        choices = []
        follow_ups = {}
        for token, target in self.edges[state].items():
            next_scenes = compatible & self.clause_scenes[token]
            if token in used or not next_scenes:
                continue
            if preserve_follow_up and not self.endings[target]:
                key = target, next_scenes
                if key not in follow_ups:
                    follow_ups[key] = {candidate for candidate in self.edges[target]
                                       if candidate not in used and self.clause_scenes[candidate] & next_scenes}
                outcomes = follow_ups[key]
                if len(outcomes) - (token in outcomes) < MIN_SCENE_FOLLOW_UPS:
                    continue
            choices.append(token)
        return self.prefer_varied(tuple(choices), state, used, position)


class SceneParagraphModel(ParagraphWindowModel):
    def candidates(self, state, used, visible, position, *, preserve_follow_up):
        _, current = visible_paragraphs(visible)
        compatible = scene_mask(current)
        if not compatible:
            raise ValueError('Incompatible reviewed paragraph location')
        return self.grammar.scene_options(state, used, position, compatible, preserve_follow_up=preserve_follow_up)

    def render(self, tokens):
        opening, path = self.split(tokens)
        blocks, pending = visible_paragraphs(self.grammar.follow(path)[2])
        if pending:
            blocks.append(pending)
        if any(not scene_mask(block) for block in blocks):
            raise ValueError('Incompatible reviewed paragraph location')
        # The next mask resets after this boundary. Never merge the last block
        # into its predecessor, as doing so could combine different locations.
        return opening + codec.PARAGRAPH_BREAK.join(blocks)
