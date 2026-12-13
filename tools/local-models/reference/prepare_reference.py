"""Create reference-only translation units in the probe build tree."""

from hashlib import sha256
import argparse
import json
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from rope_fixture import write_include


def source(path, expected):
    raw = path.read_bytes()
    if sha256(raw).hexdigest() != expected:
        raise ValueError('Unexpected reference CPU source')
    return raw.decode('utf8')


def replace_once(text, target, substitute):
    if text.count(target) != 1:
        raise ValueError('Unexpected reference CPU source layout')
    return text.replace(target, substitute)


def prepare(cpu, build):
    ops = source(cpu / 'ops.cpp', '0c6cf596d7e8a1a52115e57c17c889ec58d812bd500ae0f7c50f5a53aae9ea93')
    vec = source(cpu / 'vec.cpp', '6c16d7e955a99fd362ec684727cdbf38677ed8ba1f568b150c3a7ad592d3bfcd')
    if build.resolve() in (cpu.resolve(), Path(__file__).resolve().parent):
        raise ValueError('Keep generated files separate from the source tree')
    build.mkdir(parents=True, exist_ok=True)
    table = build / 'fixed-rope-coefficients.inc'
    if write_include(table, 2048) != 'dae708936b18c4c93418d6b746717a7fd926d28b7eaca726b1ac317bbd99e525':
        raise ValueError('Unexpected public rotation coefficients')

    pos = 'const int32_t * pos = (const int32_t *) src1->data;'
    ops = replace_once(ops, pos, pos + '''
    GGML_ASSERT(!mrope_used && forward && mode == GGML_ROPE_TYPE_NEOX);
    GGML_ASSERT(freq_base == 1000000.0f && freq_scale == 1.0f &&
        ext_factor == 0.0f && attn_factor == 1.0f && freq_factors == nullptr);
    GGML_ASSERT(n_dims == 128 && ne0 == n_dims && sizeof(float) == sizeof(uint32_t));''')
    ops = replace_once(ops,
        'ggml_rope_cache_init(p, freq_scale, freq_factors, corr_dims, ne0, ext_factor, attn_factor, cache, sin_sign, theta_scale);',
        '''GGML_ASSERT(p >= 0 && p < 2048);
                std::memcpy(cache, zi_fixture_rope[p], sizeof(zi_fixture_rope[p]));''')
    header = '#include <cstdint>\n#include <cstring>\n#include "fixed-rope-coefficients.inc"\n'
    (build / 'ops-fixed.cpp').write_text(header + ops, encoding='utf8', newline='\n')

    # Replace whole bodies of four functions in the exact pinned file. Retain upstream signatures.
    for name, expression in (
        ('dot_f32', 'reference_dot(n, s, x, y, nrc)'),
        ('silu_f32', 'reference_silu(n, y, x, nullptr)'),
        ('swiglu_f32', 'reference_silu(n, y, x, g)'),
        ('soft_max_f32', 'return reference_softmax(n, y, x, max)'),
    ):
        start = vec.index('{', vec.index(' ggml_vec_' + name + '('))
        end = vec.index('\n}', start)
        vec = vec[:start] + '{\n    ' + expression + ';' + vec[end:]
    vec = replace_once(vec, '#include "vec.h"', '#include "vec.h"\n#include "reference-math.hpp"')
    (build / 'vec-fixed.cpp').write_text(vec, encoding='utf8', newline='\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('build', type=Path)
    tools = Path(__file__).resolve().parents[1]
    spec = json.loads((tools / 'native-sources.lock.json').read_bytes())['llama']
    llama = tools.parents[1] / 'build/local-model-sources' / spec['directory']
    prepare(llama / 'ggml/src/ggml-cpu', parser.parse_args().build)
