from contextlib import contextmanager
import hashlib
import hmac
from threading import Barrier, Lock, get_ident
import unittest

import interval_reference as codec
import sectioned_reference as sections
from check_full_envelope import PUBLIC_KEY, SALT, public_root


OPENINGS = (
    '## Schedule\nThe library opens on Friday at 9 a.m.',
    '## Capacity\nThe room holds 12 visitors.',
    '## 入场\n东侧服务台提供登记。',
    '## 场地\n活动使用二号活动室。',
)
PROFILE = hashlib.sha256(b'ZeroInput sectioned public reference unit test').digest()
PAYLOAD = bytes(range(sections.ENVELOPE_BYTES - 32))


class Model:
    @staticmethod
    def tokenize(surface):
        return tuple(map(ord, surface))

    @staticmethod
    def render(tokens):
        return ''.join(map(chr, tokens))

    @staticmethod
    def predict(_):
        return tuple((ord(token), codec.TOTAL // 4) for token in '.abc')


def frame(openings, profile, *, part_bytes=sections.PART_BYTES):
    context = sections.envelope_context(openings, part_bytes=part_bytes)
    tag = hmac.digest(PUBLIC_KEY, profile + SALT + context + PAYLOAD, 'sha256')
    return PAYLOAD + tag


def verify(envelope, salt, profile, context):
    content, tag = envelope[:-32], envelope[-32:]
    if hmac.compare_digest(tag, hmac.digest(PUBLIC_KEY, profile + salt + context + content, 'sha256')):
        return content


class SectionedReferenceTest(unittest.TestCase):
    def test_fresh_receiver_rebuilds_openings_and_authenticates_all_parts(self):
        carrier = sections.encode(OPENINGS, frame(OPENINGS, PROFILE), SALT, PROFILE, public_root, Model())
        self.assertEqual(hashlib.sha256(carrier.encode('utf-8')).hexdigest(),
                         '654a2d24b6989f9080ba0562cdc065fa056e6ede298bb02a313006860f41305e')
        self.assertEqual(sections.decode(carrier, PROFILE, public_root, Model(), verify), PAYLOAD)
        for block, original in zip(carrier.split(sections.SECTION_BREAK), OPENINGS):
            self.assertIn(original.removeprefix(sections.HEADING) + '\n\n', block)

    def test_changed_opening_and_reencoded_alternate_profile_fail_authentication(self):
        carrier = sections.encode(OPENINGS, frame(OPENINGS, PROFILE), SALT, PROFILE, public_root, Model())
        altered = carrier.replace('12 visitors', '13 visitors', 1)
        with self.assertRaisesRegex(ValueError, 'authentication failed'):
            sections.decode(altered, PROFILE, public_root, Model(), verify)

        alternate_profile = bytes(32)
        reencoded = sections.encode(OPENINGS, frame(OPENINGS, PROFILE), SALT, alternate_profile, public_root, Model())
        with self.assertRaisesRegex(ValueError, 'authentication failed'):
            sections.decode(reencoded, alternate_profile, public_root, Model(), verify)

    def test_missing_duplicate_reordered_and_noncanonical_sections_release_nothing(self):
        carrier = sections.encode(OPENINGS, frame(OPENINGS, PROFILE), SALT, PROFILE, public_root, Model())
        blocks = carrier.split(sections.SECTION_BREAK)
        variants = (
            sections.SECTION_BREAK.join(blocks[:-1]),
            sections.SECTION_BREAK.join((*blocks, blocks[1])),
            sections.SECTION_BREAK.join((blocks[0], blocks[2], blocks[1], blocks[3])),
            carrier + '.',
            carrier.replace('\n\n', '\r\n\r\n', 1),
        )
        for modified in variants:
            with self.subTest(modified=modified[:50]), self.assertRaises(ValueError):
                sections.decode(modified, PROFILE, public_root, Model(), verify)

    def test_an_early_end_aborts_without_returning_the_previous_sections(self):
        class EarlyEnd(Model):
            def predict(self, prefix):
                public = self.render(prefix)
                if public.startswith(OPENINGS[1]) and len(public) > len(OPENINGS[1]) + 8:
                    return None
                return super().predict(prefix)

        with self.assertRaisesRegex(codec.CarrierCapacityError, 'natural end'):
            sections.encode(OPENINGS, frame(OPENINGS, PROFILE), SALT, PROFILE, public_root, EarlyEnd())

    def test_bounds_and_exact_section_shape(self):
        invalid = (OPENINGS[:-1], OPENINGS[:-1] * 2, OPENINGS[:3] + (OPENINGS[0],),
                   OPENINGS[:3] + (OPENINGS[3] + '\nExtra line',))
        for openings in invalid:
            with self.subTest(openings=openings), self.assertRaises(ValueError):
                sections.encode(openings, frame(OPENINGS, PROFILE), SALT, PROFILE, public_root, Model())
        with self.assertRaisesRegex(ValueError, 'envelope length'):
            sections.encode(OPENINGS, b'ABC', SALT, PROFILE, public_root, Model())

    def test_decoder_can_replay_the_observed_sections_without_live_prediction(self):
        encoder = Model()
        carrier = sections.encode(OPENINGS, frame(OPENINGS, PROFILE), SALT, PROFILE, public_root, encoder)

        class ReplayOnly(Model):
            def predict(self, prefix):
                raise AssertionError('Unexpected non-replay prediction')

        used = []

        def replay(prefix, suffix):
            used.append(encoder.render(prefix))
            return (encoder.predict(prefix + suffix[:offset]) for offset in range(len(suffix) + 1))

        self.assertEqual(sections.decode(carrier, PROFILE, public_root, ReplayOnly(), verify, replay=replay), PAYLOAD)
        self.assertEqual(used, [opening + '\n\n' for opening in OPENINGS])
        with self.assertRaisesRegex(ValueError, 'number of replayed'):
            sections.decode(carrier, PROFILE, public_root, ReplayOnly(), verify, replay=lambda *_: ())

    def test_replay_checks_forced_source_tokens_before_authentication(self):
        openings = tuple(opening + ' CLT' for opening in OPENINGS)

        class SourceTokens(Model):
            def predict(self, prefix):
                opening, _, body = self.render(prefix).partition('\n\n')
                acronym = opening.rsplit(' ', 1)[1]
                if len(body) < len(acronym):
                    return ((ord(acronym[len(body)]), codec.TOTAL),)
                return super().predict(prefix)

        carrier = sections.encode(openings, frame(openings, PROFILE), SALT, PROFILE, public_root, SourceTokens(),
                                  strict_tail=True)
        self.assertEqual(carrier.count('\n\nCLT'), len(openings))
        receiver = SourceTokens()

        def replay(prefix, suffix):
            return (receiver.predict(prefix + suffix[:offset]) for offset in range(len(suffix) + 1))

        self.assertEqual(sections.decode(carrier, PROFILE, public_root, receiver, verify, replay=replay,
                                         strict_tail=True), PAYLOAD)
        changed = carrier.replace('\n\nCLT', '\n\nCLX', 1)
        with self.assertRaisesRegex(ValueError, 'outside the frozen profile'):
            sections.decode(changed, PROFILE, public_root, receiver,
                            lambda *_: self.fail('A changed forced token reached authentication'), replay=replay,
                            strict_tail=True)

    def test_replayed_rows_cannot_be_used_for_an_unobserved_prefix(self):
        row = Model.predict(())
        predict = sections.visible_prediction((101,), (102, 103), Model.predict, lambda *_: (row,) * 3)
        self.assertEqual(predict((101, 102)), row)
        for prefix in ((), (102,), (101, 104), (101, 102, 103, 104)):
            with self.subTest(prefix=prefix), self.assertRaisesRegex(ValueError, 'outside the observed section'):
                predict(prefix)

    def test_oversized_section_is_rejected_before_replaying_rows(self):
        suffix = (102,) * (codec.MAX_TOKENS + 1)
        with self.assertRaisesRegex(ValueError, 'replay token budget'):
            sections.visible_prediction((101,), suffix, Model.predict,
                                        lambda *_: self.fail('An oversized section reached the backend'))

    def test_eight_part_frame_preserves_original_openings_and_binds_the_partition(self):
        openings = tuple(value for index, original in enumerate(OPENINGS)
                         for value in (original, f'## Companion {index}\nAn independent public perspective.'))
        sizes = (7, 23, 22, 22, 22, 22, 22, 22)
        alternative = (8, 22, 22, 22, 22, 22, 22, 22)
        carrier = sections.encode(openings, frame(openings, PROFILE, part_bytes=sizes), SALT, PROFILE,
                                  public_root, Model(), part_bytes=sizes)
        self.assertEqual(sections.decode(carrier, PROFILE, public_root, Model(), verify, part_bytes=sizes), PAYLOAD)
        with self.assertRaises(ValueError):
            sections.decode(carrier, PROFILE, public_root, Model(), verify, part_bytes=alternative)
        with self.assertRaises(ValueError):
            sections.decode(carrier.replace('Companion 2', 'Companion III'), PROFILE, public_root, Model(), verify,
                            part_bytes=sizes)
        for invalid in (sizes + (0,), (0, *sizes[1:]), (8, *sizes[1:])):
            with self.assertRaisesRegex(ValueError, 'bounded partition'):
                sections.decode(carrier, PROFILE, public_root, Model(), verify, part_bytes=invalid)

    def test_opening_only_section_preserves_source_and_authenticates_the_complete_envelope(self):
        sizes = (36, 0, 63, 63)
        excluded = OPENINGS[1]
        envelope = frame(OPENINGS, PROFILE, part_bytes=sizes)

        class ModelWithoutExcludedSection(Model):
            def predict(self, prefix):
                if self.render(prefix).startswith(excluded):
                    raise AssertionError('The opening-only section reached model inference')
                return super().predict(prefix)

        @contextmanager
        def factory():
            yield ModelWithoutExcludedSection()

        model = ModelWithoutExcludedSection()
        carrier = sections.encode(OPENINGS, envelope, SALT, PROFILE, public_root, model,
                                  part_bytes=sizes, strict_tail=True)
        parallel = sections.encode_independent(OPENINGS, envelope, SALT, PROFILE, public_root, factory,
                                               workers=4, part_bytes=sizes, strict_tail=True)
        self.assertEqual(parallel, carrier)
        self.assertEqual(sections.HEADING + carrier.split(sections.SECTION_BREAK)[1], excluded)
        played = []

        def replay(prefix, suffix):
            played.append(model.render(prefix))
            return (model.predict(prefix + suffix[:offset]) for offset in range(len(suffix) + 1))

        self.assertEqual(sections.decode(carrier, PROFILE, public_root, model, verify, replay=replay,
                                         part_bytes=sizes, strict_tail=True), PAYLOAD)
        self.assertEqual(played, [opening + '\n\n' for opening in OPENINGS if opening != excluded])

        def reject_modified_source(value, salt, profile, context):
            self.assertEqual(value, envelope)
            return verify(value, salt, profile, context)

        changed = carrier.replace('12 visitors', '13 visitors', 1)
        with self.assertRaisesRegex(ValueError, 'authentication failed'):
            sections.decode(changed, PROFILE, public_root, model, reject_modified_source, part_bytes=sizes,
                            strict_tail=True)
        with self.assertRaisesRegex(ValueError, 'one opening paragraph'):
            sections.decode(carrier.replace(excluded, excluded + '\n\nMore text.', 1), PROFILE, public_root, model,
                            lambda *_: self.fail('An unexpected continuation reached authentication'),
                            part_bytes=sizes, strict_tail=True)
        for incompatible in ((36, 1, 62, 63), (0, 36, 63, 63)):
            with self.assertRaises(ValueError):
                sections.decode(carrier, PROFILE, public_root, model, verify, part_bytes=incompatible)

    def test_strict_tail_completes_visible_sentence_without_removing_payload_tokens(self):
        model = Model()
        prefix = sections.initial_tokens(OPENINGS[0], model)
        carried = model.tokenize('正文。\n\n')

        def predict(tokens):
            if tokens[-1] == ord('续'):
                return ((ord('。'), codec.TOTAL - 1), (ord('句'), 1))
            return ((ord('\n'), codec.TOTAL - 3), (ord('续'), 2), (ord('句'), 1))

        self.assertEqual(sections.finish_section(model, prefix, carried, predict), carried)
        completed = sections.finish_section(model, prefix, carried, predict, strict_tail=True)
        self.assertEqual(completed[:len(carried)], carried)
        self.assertEqual(model.render(completed), '正文。\n\n续。')
        with self.assertRaisesRegex(codec.CarrierCapacityError, 'ended before a complete visible sentence'):
            sections.finish_section(model, prefix, carried, lambda _: None, strict_tail=True)

    def test_strict_receiver_rejects_added_boundary_whitespace_before_authentication(self):
        carrier = sections.encode(OPENINGS, frame(OPENINGS, PROFILE), SALT, PROFILE, public_root, Model(),
                                  strict_tail=True)
        self.assertEqual(sections.decode(carrier, PROFILE, public_root, Model(), verify, strict_tail=True), PAYLOAD)
        malformed = carrier.replace(sections.SECTION_BREAK, '\n\n' + sections.SECTION_BREAK, 1)
        with self.assertRaisesRegex(ValueError, 'exact visible sentence ending'):
            sections.decode(malformed, PROFILE, public_root, Model(), self.fail, strict_tail=True)

    def test_isolated_workers_produce_the_same_eight_section_frame_in_source_order(self):
        openings = tuple(value for index, original in enumerate(OPENINGS)
                         for value in (original, f'## Reference {index}\nA public companion section.'))
        sizes = (7, 23, 22, 22, 22, 22, 22, 22)
        envelope = frame(openings, PROFILE, part_bytes=sizes)
        expected = sections.encode(openings, envelope, SALT, PROFILE, public_root, Model(),
                                   part_bytes=sizes, strict_tail=True)
        running = Barrier(2, timeout=5)
        lock = Lock()
        threads = set()
        closed = set()
        derivations = []

        class Worker(Model):
            def __init__(self):
                self.thread = get_ident()
                self.first = True

            def predict(self, prefix):
                self.assert_owner()
                if self.first:
                    self.first = False
                    running.wait()
                return super().predict(prefix)

            def assert_owner(self):
                if self.thread != get_ident():
                    raise AssertionError('The model escaped its reference worker')

        @contextmanager
        def factory():
            model = Worker()
            with lock:
                threads.add(model.thread)
            try:
                yield model
            finally:
                model.assert_owner()
                with lock:
                    closed.add(model.thread)

        def derive(salt):
            derivations.append((get_ident(), salt))
            return public_root(salt)

        actual = sections.encode_independent(openings, envelope, SALT, PROFILE, derive, factory, workers=2,
                                             part_bytes=sizes, strict_tail=True)
        self.assertEqual(actual, expected)
        self.assertEqual(len(threads), 2)
        self.assertEqual(closed, threads)
        self.assertEqual(derivations, [(get_ident(), SALT)])
        self.assertEqual(sections.decode(actual, PROFILE, public_root, Model(), verify,
                                         part_bytes=sizes, strict_tail=True), PAYLOAD)

    def test_worker_failure_releases_sessions_and_withholds_the_document(self):
        active = Barrier(2, timeout=5)
        lock = Lock()
        closed = []

        class EarlyEnd(Model):
            def predict(self, prefix):
                if self.render(prefix).startswith(OPENINGS[1]):
                    return None
                return super().predict(prefix)

        @contextmanager
        def factory():
            try:
                active.wait()
                yield EarlyEnd()
            finally:
                with lock:
                    closed.append(get_ident())

        with self.assertRaisesRegex(codec.CarrierCapacityError, 'natural end'):
            sections.encode_independent(OPENINGS, frame(OPENINGS, PROFILE), SALT, PROFILE, public_root, factory,
                                        workers=2, strict_tail=True)
        self.assertEqual(len(set(closed)), 2)

    def test_invalid_parallel_bounds_fail_before_model_acquisition(self):
        envelope = frame(OPENINGS, PROFILE)
        for workers in (0, sections.MAX_REFERENCE_WORKERS + 1, True):
            with self.subTest(workers=workers), self.assertRaisesRegex(ValueError, 'bounded number'):
                sections.encode_independent(OPENINGS, envelope, SALT, PROFILE, self.fail, self.fail, workers=workers)
        with self.assertRaisesRegex(ValueError, 'envelope length'):
            sections.encode_independent(OPENINGS, b'short', SALT, PROFILE, self.fail, self.fail, workers=2)
