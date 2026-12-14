"""Matched, public ordinary replies. The sampler receives visible openings only."""
from collections import Counter
import random
from statistics import median
from time import monotonic_ns

from carrier_corpus_audit import surface_scores
from model_interval_rows import probability_row, TOTAL
from reference.art.check_prefix import activate, fixed_instruction
from reference.art.prepare import SHORT_STYLE
from reference.art.trials import SCENES
from reference.replay import context, open_probe, stage_android


class Incomplete(Exception):
    pass


def sample(raw, rng):
    context.validate_row(raw)
    if raw[0] == 'end=1':
        return None
    row = probability_row(tuple(map(int, entry.split('='))) for entry in raw[1:25])
    point = rng.randrange(TOTAL)
    for token, weight in row:
        point -= weight
        if point < 0:
            return token
    raise ValueError('Invalid public probability row')


def ordinary(probe, openings, scene, deadline):
    bodies = []
    for i, opening in enumerate(openings):
        rng = random.Random(1301 + 8 * scene + i)
        header = context.header(probe, opening, style=SHORT_STYLE)
        body = ()
        for _ in range(512):
            if monotonic_ns() >= deadline:
                raise Incomplete('expired')
            token = sample(probe.raw_prediction(header + body), rng)
            if token is None:
                if not body:
                    raise Incomplete('empty')
                bodies.append(probe.render(body))
                break
            body += (token,)
        else:
            raise Incomplete('no_stop')
    return bodies


def scores(openings, bodies, scene):
    if len(openings) != 8 or len(bodies) != 8 or any(not body.strip() for body in bodies):
        raise Incomplete('incomplete')
    text = '\n\n'.join(o + '\n\n' + b for o, b in zip(openings, bodies, strict=True))
    if len(text.encode()) > 16384 or len(text.encode('utf-16le')) > 16384:
        raise Incomplete('oversize')
    subject = SCENES[scene][2]
    claims = Counter()
    for opening, body in zip(openings, bodies, strict=True):
        claims.update(context.mandarin.review_claims(opening, body))
    return dict(chars=sum(map(len, bodies)), mentions=sum(subject in body for body in bodies),
                review=dict(claims), fourgram_bp=surface_scores(text, bodies)['fourgram_reuse'])


def compare(serial, probe, model, prefix, scene, source, carrier):
    openings = source.decode().split('\n\n')
    report = {}
    if carrier is not None:
        encoded = [part.partition('\n\n')[2] for part in carrier.decode().split('\n\n## ')]
        report['encoded'] = scores(openings, encoded, scene)
    with stage_android(serial, probe, model) as (_, adb, directory):
        cmd = adb + ['shell', '-T', directory + '/probe', directory + '/public.gguf']
        start = monotonic_ns()
        deadline = start + 120_000_000_000
        try:
            with open_probe(cmd, timeout=120) as reader:
                if prefix:
                    activate(reader, fixed_instruction(reader))
                replies = ordinary(reader, openings, scene, deadline)
            if monotonic_ns() >= deadline:
                raise Incomplete('expired')
            report.update(status='complete', ordinary=scores(openings, replies, scene))
        except Incomplete as error:
            report.update(status=str(error))
        except UnicodeDecodeError:
            report.update(status='invalid_text')
        except (ValueError, OSError, RuntimeError):
            if monotonic_ns() < deadline:
                raise
            report.update(status='expired')
        report.update(ordinary_ms=(monotonic_ns() - start) // 1_000_000)
    return report


def summarize(results):
    """Compare only the intersection. An unpaired completion still counts in its own arm."""
    outcomes = Counter(row.get('comparison', {}).get('status', 'unverified') for row in results)
    pairs = [row['comparison'] for row in results if row['status'] == 'delivered'
             and row.get('comparison', {}).get('status') == 'complete']
    report = dict(attempted=len(results), ordinary_outcomes=dict(outcomes), paired=len(pairs))
    for side in ('encoded', 'ordinary'):
        if not pairs:
            report[side] = None
            continue
        scores = [pair[side] for pair in pairs]
        flags = Counter()
        for item in scores:
            flags.update(item['review'])
        report[side] = dict(median_chars=median(item['chars'] for item in scores),
                            median_fourgram_bp=median(item['fourgram_bp'] for item in scores),
                            mentions=sum(item['mentions'] for item in scores),
                            sections=8 * len(pairs), review=dict(flags))
    return report
