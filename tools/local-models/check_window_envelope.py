"""Exercise the public window grammar with a complete authenticated fixture."""

import argparse
from hashlib import sha256
import json
from pathlib import Path

from check_full_envelope import MESSAGE, PUBLIC_KEY, SALT, public_root, request_envelope
import interval_reference as codec
import sectioned_reference as sections
from window_interval_reference import ASSET_SHA256, OPTIONS, WindowGrammar, WindowModel, balanced_weights


OPENINGS = (
    '## 窗边观察练习\n公开写作课定在 12 月 12 日上午 10:00，地点是二号教室。'
    '下文的窗景短句为练习笔记，每句取自独立的想象画面。',
    '## 远处的轮廓\n第二份练习由林晨整理。索引保留在 https://example.org/window。'
    '这里的窗景短句仍是想象画面的示例。',
    '## 光线的变化\n第三份练习限十二人，交稿时间为下午 2:30。'
    '示例描写不同画面的光线，随段保留稿件分类。',
    '## 收束练习\n练习稿的固定文案为「练习完成后请保留原稿」。'
    '以下仍为独立画面的模拟笔记。',
)
PROFILE = sha256(b'ZeroInput public balanced window grammar fixture v1\0'
                 + bytes.fromhex(ASSET_SHA256) + bytes([OPTIONS])).digest()


def fixture_model(rank=balanced_weights):
    return WindowModel(WindowGrammar(), rank)


def check(binary, output):
    context = sections.envelope_context(OPENINGS)
    envelope = request_envelope(binary, 'seal', MESSAGE, SALT, PROFILE, context)
    carrier = sections.encode(OPENINGS, envelope, SALT, PROFILE, public_root, fixture_model())

    def verify(data, salt, profile, context):
        return request_envelope(binary, 'open', data, salt, profile, context)

    if sections.decode(carrier, PROFILE, public_root, fixture_model(), verify) != MESSAGE:
        raise RuntimeError('The full reviewed carrier did not authenticate')
    for before, after in (('10:00', '09:00'), ('林晨', '林溪'), ('example.org', 'example.com'),
                          ('限十二人', '限十三人'), ('保留原稿', '丢弃原稿')):
        edited = carrier.replace(before, after, 1)
        try:
            sections.decode(edited, PROFILE, public_root, fixture_model(), verify)
        except ValueError as failure:
            if str(failure) != 'Fixture authentication failed':
                raise
        else:
            raise RuntimeError('Editing the public facts released the fixture message')
    for altered, key in ((envelope[:-1] + bytes([envelope[-1] ^ 1]), PUBLIC_KEY), (envelope, bytes(32))):
        surface = sections.encode(OPENINGS, altered, SALT, PROFILE, public_root, fixture_model())
        try:
            sections.decode(surface, PROFILE, public_root, fixture_model(),
                            lambda data, salt, profile, context: request_envelope(binary, 'open', data, salt, profile, context, key))
        except ValueError as failure:
            if str(failure) != 'Fixture authentication failed':
                raise
        else:
            raise RuntimeError('Invalid fixture tag or key released the message')

    output.write_bytes(codec.visible_bytes(carrier))
    model = fixture_model()
    paths = []
    for index, text in enumerate(carrier.split(sections.SECTION_BREAK)):
        visible = text if index == 0 else sections.HEADING + text
        recovered, _, body = sections.parse_section(visible, model)
        if recovered != OPENINGS[index] or len(set(body)) != len(body):
            raise RuntimeError('Original facts changed or a clause repeated in a section')
        paths.append(body)
    return {'ciphertext_sha256': sha256(envelope).hexdigest(), 'envelope_bytes': len(envelope),
            'carrier_sha256': sha256(output.read_bytes()).hexdigest(), 'carrier_utf8_bytes': output.stat().st_size,
            'full_frame_bytes': len(envelope) + codec.SALT_BYTES + 1, 'opened': True,
            'clauses_per_section': [len(body) for body in paths],
            'unique_clauses': len(set().union(*paths)), 'clauses': sum(map(len, paths))}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('binary', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    print(json.dumps(check(args.binary.resolve(), args.output)))
