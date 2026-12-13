# Model-conditioned carrier experiment

The host reference maps public fixture bytes. The shipping steganography
workspace has no model-conditioned decoder. Profile review, carrier quality and
cross-device interoperability are open gates.

The token fixture uses a profile-owned prefix. The visible-text fixture fixes
a different rule. The first paragraph and its two LF characters are the exact
public context, recovered from the carrier. The paragraph remains visible and
unchanged. The receiver checks the independently tokenized opening is a prefix
of the full token sequence. Both sequences must render to their original text.
The complete visible carrier is bounded at 16,384 UTF-8 bytes and 8,192 UTF-16
code units. The reference performs no normalization or separator repair.

The visible fixture's envelope authenticator receives the exact UTF-8 opening
including both LFs as associated data, in addition to the selected profile and
salt. The sender authenticates the same bytes before generating a carrier. An
edited opening can preserve valid numerical intervals when the predictor gives
those openings identical rows. Authentication must still reject the edit. This
fixture uses a public deterministic authenticator. The shipping envelope has a
separate review and remains unchanged.

The reference uses manual profile selection. An 8-bit marker is too short to
authenticate profile selection, and adding a longer marker would require separate
transport and naturalness evidence.

An ordinary prediction row has 2–256 distinct unsigned token IDs and positive
integer weights summing to 65,536. A profile that enables forced tokens can
emit one token with weight 65,536. The predictor sees only the public prefix
and emitted tokens. Fixed point quantization and vocabulary selection for a
real model still need to be frozen and compared on each ABI. The reference
orders bootstrap rows by token ID. It orders payload rows by HMAC-SHA-256
output, with token ID as the tie breaker. HKDF-SHA-256 derives the interval order
key from the Argon2id envelope root and the public salt, with the complete
32-byte profile fingerprint in the expand information. The intended profile
binds tokenizer and runtime digests,
model shards, prompt template, probability processing and codec revision.

The row fixture takes distinct candidate token IDs and relative logit bins in
units of 1/16. The largest bin is zero. `model_interval_rows.py` maps bins
from -260 through zero to `round_even(exp(bin / 16) * 2^24)` and uses the
first entry for lower bins. The 261 little-endian unsigned 32-bit masses have
SHA-256 `71fd95d26b142f0fbcf168355a3fa78faf9379c2b4b22882d13bd386dcef48f7`.
Each candidate receives one unit, and the remaining units are allocated in
proportion to the masses. Integer quotients set the initial shares. The
largest remainders receive the leftover units, with ties resolved by ascending
token ID. The resulting weight rows enter the existing interval codec.

For each block of `n` bytes, regard its big-endian value `b` as a bin of size
`2^(-8n)`. Start with the half-open interval `[0, 1)`. The encoder follows the
token subinterval containing the midpoint `(b + 1/2) / 2^(8n)`. The decoder uses
observed tokens to perform the same interval refinements. When the complete
remaining interval lies within a single bin, that bin supplies the block bytes.
Stop at the first such token. The bootstrap is exactly 16 random salt bytes.
The predictor returns `None` when the current prefix has reached its natural
ending. If some frame bytes still require tokens, encoding or decoding raises
`CarrierCapacityError`. The visible encoder only renders the full carrier
after all blocks complete. A decoder that encounters an early ending stops
before invoking the authenticator.

The next block is one byte encoding the envelope length. The original
fixtures retain their limit of 128 bytes. A selected research profile can set
a different bound up to 255 bytes. The receiver checks it before processing
the envelope block. The length and envelope use separate HMAC ordering
domains. The receiver obtains both blocks from the visible carrier.

The eight-byte notice vectors need 25 encoded bytes including salt and length.
The existing [single-stage AES envelope vector](../../security/src/test/resources/message/rustcrypto-v1.txt)
is 162 bytes, including its own authenticated header, padded frame and tags.
It exceeds the original fixture's 128-byte envelope limit. Carrying it intact
with the same outer salt and length requires 179 encoded bytes. Both short
notices and both held-out, longer notices reached the model's natural ending
before the 25-byte public frame completed. Two short notices completed when forced to
continue, with unsupported factual claims in English and repeated commentary
in Chinese. A release candidate needs evidence that it can preserve the source
while transporting a full authenticated envelope.

## Independent public sections

`sectioned_reference.py` uses four independently conditioned sections for a
162-byte research envelope. Each starts with a visible Markdown heading and
one exact opening paragraph. The blank line after the opening separates it
from the model continuation. A blank line followed by the next heading begins
the next section. Extra section headings in a continuation make the surface
invalid. The receiver reconstructs the four openings and their order directly
from the selected carrier.

The first section contains the salt, the one-byte length and 36 envelope
bytes. Each of the other three contains 42 envelope bytes. Each envelope part
uses a distinct HMAC ordering domain. The model receives just the current
section's visible context. After mapping that part, the encoder follows the
highest integer weight to sentence punctuation or the model's end, with a
64-token tail bound. Ties use ascending token ID. The receiver verifies the
canonical output including this tail. An unfinished section aborts encoding of
the whole carrier.

The envelope context contains the domain and four length-prefixed UTF-8
openings in carrier order. The receiver reassembles all envelope parts and
verifies that context and the selected profile before returning the result.
The visible headings carry no model identifier. The synthetic test freezes a
full carrier digest and checks missing, duplicate, swapped and edited sections,
along with authentication of the reassembled ciphertext.

A fixed partition may assign zero bytes to a later section if its public
paragraph should stand alone. That section has only its original heading and
paragraph, with no generated body or model replay. Its exact bytes and its
position still enter the authenticated envelope context. The first section
must carry the salt and length, and the active parts still carry the full
162-byte envelope. The receiver uses the selected profile's partition and
rejects a generated body at a zero-byte position.

The Mandarin public fixture generated a 6,037-byte carrier with the reviewed
Qwen3-0.6B weights on Android x86_64. A fresh Windows process recovered all 162
envelope bytes and authenticated the public message. The recovered ciphertext
had the same SHA-256 as the sender's input. The reference run took 258 seconds
to encode and 600 seconds to decode. Manual review found that the continuation
changed the two library session times even though the four original opening
paragraphs remained exact. This sample failed the factual preservation gate.

The sectioned decoder can receive rows from a selected replay backend. It
requests one row per visible prefix, including the opening and the complete
section. The supplied row count must match exactly. Recovery and canonical
regeneration both use the observed prefix path. A different prefix aborts
the operation, including during tail regeneration. The complete envelope
still passes through the existing authenticator. Reference tests exercise
both the ordinary predictor and the explicit replay path. The replay checks
the existing per-section token bound before asking the backend to compute rows.

On the same Mandarin carrier, the Android single-token replay and the batch-32
replays on Android and Windows produced matching CDF digests across all 939
observed rows, including end decisions. All three authenticated the same
162-byte ciphertext. Android took 282.413 s with single-token evaluation and
235.969 s with batch-32. The Windows batch replay took 546.997 s, compared
with 599.817 s for the earlier live Windows receiver. These results apply to
the measured fixed-kernel x86_64 fixture.

## Complete envelope and kernel checks

The single-continuation decoder regenerates all three blocks and compares the
exact carrier tokens. It returns only the complete value from the delegated
authenticator. The fixture substitutes a fixed public root and a deterministic
authenticator, so it verifies the transport and failure boundary. The application
must reuse the existing authenticated envelope for real messages. The interval
ordering provides no additional encryption strength.

`check_full_envelope.py` connects the 162-byte research profile to the existing
RustCrypto `verse-envelope` tool. It binds the exact visible opening, selected
profile and outer salt in the envelope context. It encodes the complete
envelope with synthetic integer rows, then decodes the surface and opens the
envelope through the oracle. Re-encoded changes to the AES tag, a different
profile, an edited opening and a wrong public key each reach the oracle and
fail authentication. The four-symbol surface is intended for transport
tests. The frozen AES vector from `rustcrypto-v1.txt` also recovers byte-for-byte
and retains a fixed carrier digest in the reference tests.

```powershell
cargo build --manifest-path tools/stego-vectors/Cargo.toml --locked --bin verse-envelope
python -B tools/local-models/check_full_envelope.py tools/stego-vectors/target/debug/verse-envelope.exe public-carrier.txt
```

Run the frozen vector and negative cases from the repository root.

```powershell
python -B -m unittest discover -s tools/local-models -p 'test_*.py'
```

The public Qwen3-0.6B RoPE fixture provides the binary32 rotation coefficients
for 256, 512 or 2,048 positions, 128 dimensions and a frequency base of 1,000,000.
It fixes the per-pair scale to the binary32 word `3f4e4bac`. The
generator advances the angle in binary32, evaluates sine and cosine in
decimal arithmetic, and rounds each coefficient to the nearest binary32 word
with ties to even. Rows are position-major with cosine followed by sine for
each pair. The little-endian tables have the following SHA-256 digests.

| Positions | Bytes | SHA-256 |
| --- | ---: | --- |
| 256 | 131,072 | `55bf6aa7bfd29a676e72e8d60746d70f0db130ca04840cf44d92bf8bd05b613f` |
| 512 | 262,144 | `6a4d2a47618dd6589005686269a4f745082373bf60d12ede87a1da1b55f13024` |
| 2,048 | 1,048,576 | `dae708936b18c4c93418d6b746717a7fd926d28b7eaca726b1ac317bbd99e525` |

Run `python -B tools/local-models/rope_fixture.py <output.inc> --positions 512`
to emit the extended table for the offline native comparison. The 2,048-row
table preserves the first 512 rows. Validate the pinned model and the
rotation parameters before using the table. Compare the same public token
prefixes on each backend and verify all probability intervals. An exact match
at one rotation node is evidence for that node only.

Two longer public writing exercises used the 2,048-position table and tried
to carry the complete 162-byte envelope. Both completed the outer salt and
length before the model preferred to end. The English Windows run produced
589 visible continuation tokens and determined 705 of the 1,296 envelope
bits. The Chinese Android x86_64 run produced 431 tokens and determined
603 bits. The model contexts held 938 and 740 tokens respectively at the
end. Both encoders withheld a carrier. The result measures the capacity of
one natural continuation for each exercise.

In the first Windows and Android x86_64 replay, the table matched the layer
zero query and key rotations. The next differing node was the attention dot
product. Using the same scalar accumulation order then matched that node and
moved the first discrepancy to attention softmax. The replay still requires
agreement on every interval before it can support a carrier profile.

## Capacity with immutable public items

An order-only comparison uses a list of distinct independent items. The
receiver recovers the same exact items from the visible bullet lines. Changing
an item's wording introduces another channel and is outside this comparison.
With `n` items, at most `n!` orders can represent different values. A frame of
`b` bytes needs at least `2^(8b)` distinct orders to encode every possible
value. Model-weighted intervals and additional restrictions on natural order
can reduce capacity further. They are subject to the same upper bound.

| Exact encoded bytes | Minimum independent items at the permutation bound |
| ---: | ---: |
| 1 | 6 |
| 25 | 48 |
| 162 | 207 |
| 179 | 225 |

`item_order_capacity.py` checks this bound using integer arithmetic. The longer
English and Chinese notices contain seven and six independent public items
after splitting the original sentences into bullet lines. Each allows at
most one whole byte, before any weight or fluency constraints. This rules out
an order-only carrier for these notices at the authenticated envelope size.

## Reviewed wording with immutable public paragraphs

`wording_reference.py` keeps the same four exact headings and opening
paragraphs. Each opening is followed by one whole line from a small, reviewed
inventory for that section. The predictor receives the visible opening and
weights the available lines. Its output must contain exactly those options.
The receiver parses the headings, paragraphs and option indices directly from
the carrier, then rebuilds the ordered opening context. An unknown line or an
edited canonical tail fails before authentication. An edited opening changes
the context passed to the authenticator.

This comparison uses four groups of sixteen Mandarin transition sentences.
The original library hours and tool-return instructions remained exact. The
earlier free continuation containing conflicting hours and an unsupported
registration claim failed the new grammar. The resulting four-section sample
still uses repeated transitions and requires a separate naturalness review.
An independent Windows receiver reproduced all four Android integer rows and
recovered three selected public bytes from the visible carriers. The frozen
rows, source paragraphs and surface digests are in
`fixtures/mandarin-reviewed-wording.json`. This one-byte experiment measures
transport capacity without fitting an authenticated envelope.

The Cartesian product has 65,536 surfaces, an absolute ceiling of 16 bits
before weighting. The fixed Qwen3-0.6B Android x86_64 rows encode 208 of the
256 one-byte values. A comparison that mixes in `114/256` uniform weight
reduces the widest leaf below `1/512` and recovers all 256 public one-byte
values from those recorded rows. The ceiling remains 16 bits. A complete
carrier needs 1,296 envelope bits, or 1,432 with the salt and length. The
prototype checks the counting bound before asking the model to rank anything.

## Complete public frames in a reviewed observation grammar

`window_interval_reference.py` adapts the pinned Debug observation grammar to
the existing sectioned reference. Each selected symbol is a complete reviewed
clause. The graph preserves required follow-ups, and an observed path cannot
repeat a clause within its section. Up to sixteen unused alternatives are
sampled evenly from the ordered graph row. The offset rotates using the
number of visible clauses. Punctuation is reconstructed from the active
grammar state, and a section may only finish at a full stop.

`FirstTokenRanker` tokenizes each candidate after the exact visible public
opening and one of two frozen grammar prompts. The prompt switches after a
comma. A fixed public anchor converts selected 1/16-logit differences to a
common origin, even when new tokens are requested together later. Clauses
with the same first model token share its mass equally. The final integer
row mixes equal parts of that model distribution and the uniform clause
distribution, reserves one count for each entry, and distributes remaining
counts by descending remainder and ascending clause ID. The sender and
receiver use the existing sectioned HMAC interval ordering on these rows.
The model adapter receives the visible opening and reviewed choices.

The scoped profile also excludes the clauses in every earlier visible
section. It avoids transitions into a required follow-up with fewer than
three unused alternatives. The receiver builds the exclusion set in carrier
order after validating each prior section's canonical path. The scoped
profile has a distinct binding and cannot select a separate replay backend.

For receive, `prepare_visible_rankings` can scan the observed grammar paths
without running inference, then request each prompt's needed token scores in
batches from the same fixed model. The prepared bins produce the same exact
integer rows as live requests. On the 11,428-byte baseline Android carrier,
the fresh Windows receiver authenticated the same 162-byte ciphertext with
all 419 rows matching. Grouping the requests by prompt reduced observed
Windows receive time from 459.366 s to 64.482 s on that carrier.

The scoped Mandarin carrier occupies 11,296 bytes and contains 417 reviewed
clauses, all distinct. It preserves all four authored opening paragraphs.
Android produced it with reviewed Qwen3-0.6B weights. A fresh Windows receiver
with grouped requests matched all 417 rows and opened the public envelope in
66.698 s. A fresh Android receiver matched the same rows in 39.298 s.
The continuation consists of declared fictional practice notes.
It still requires independent evaluation of readability, factual consistency
outside this narrow structure, and resistance to detection.

`check_window_envelope.py` uses balanced weights and the existing RustCrypto
oracle to round trip the complete 162-byte envelope, 16-byte salt and length.
It exercises authentication after changes to the preserved time, name, URL,
head count and quoted text, and after a changed tag or wrong public key.
The test uses a declared fictional practice passage alongside the verbatim
facts. The scope is this grammar and fixture, with naturalness and broader
source compatibility still requiring independent evaluation.

The scoped grammar also carried the production passphrase envelope with real
model scores. Android generated the 11,680-byte carrier after the JVM fixture
sealed the public message with Argon2id. The Windows receiver derived its own
mapping key from the visible carrier and public fixture passphrase, matched
all 427 integer rows, and recovered the same 162 ciphertext bytes. Both a
wrong mapping passphrase and a wrong envelope passphrase were rejected.
All 427 visible clauses were distinct and the four openings were exact. The
receiver took 70.299 s, including both negative cases.

```powershell
python -B tools/local-models/check_window_envelope.py <verse-envelope.exe> <public-carrier.txt>
```

## Android ARM64 reference arithmetic

The first native ARM64 comparison used an NDK-built, statically linked
`arm64-v8a` probe compiled for `armv8-a` and run through local CPU emulation.
The Windows and ARM64 tokenizers agreed for the public prompt. The default
ARM64 quantized kernel produced different bins for eleven of its twelve
selected first tokens. A graph trace first diverged at layer zero's `Qcur-0`
matrix multiply, after matching embeddings, normalization and scaling.

`portable-quants.c` provides three test link wrappers. Compile it with the
pinned llama.cpp `ggml/include`, `ggml/src` and `ggml/src/ggml-cpu` headers,
using `-ffp-contract=off -fno-fast-math`. Link the ARM64 reference probe
statically with `--wrap` for `ggml_vec_dot_q4_K_q8_K`,
`ggml_vec_dot_q6_K_q8_K` and `quantize_row_q8_K`. The wrappers call the
pinned generic routines for those operations. Use the existing fixed RoPE,
float dot, exponential and gated activation calculations as on x86_64.
This arrangement leaves the application inference build independent of the
carrier reference arithmetic. The modified probe matched all 160 sampled
Windows tensor digests and both sets of first-prompt logit bins.

The corrected ARM64 probe independently opened the complete public
passphrase carrier. All 427 integer row digests matched both the Android
x86_64 sender and Windows receiver, and the 162 recovered ciphertext bytes
had the same SHA-256. Invalid mapping and envelope passphrases were rejected.
The NDK executable ran under CPU emulation. The production JVM performed
only the public passphrase and envelope operations. This reproduction uses
the frozen Qwen3-0.6B profile and one carrier, so physical Android ARM64
interop and other supported device configurations remain to be checked.

## Canonical paragraphs and a matched-excerpt pilot

`ParagraphWindowModel` uses the same reviewed clause paths. It starts a new
paragraph at a sentence boundary after at least 145 visible units, and folds
a last block shorter than 48 units into the preceding paragraph. The receiver
reconstructs the exact layout before decoding. Removing a canonical break
fails the surface check. The public research profile binds both layout
constants, and the plain layout remains available for its existing vectors.

The distinct-clause passphrase fixture produced an 11,827-byte carrier with
four unchanged openings. Windows and the emulated Android ARM64 reference
both matched the 431 row digests from the Android x86_64 sender, authenticated
the complete 162-byte ciphertext and rejected invalid passphrases. The
longest body paragraph fell from 1,065 units in the prior carrier to 171 in
the new one.

`audit_window_surfaces.py` measures the original and paragraph layouts, four
non-encoding samples drawn from the same model-weighted grammar, and ordinary
Qwen responses using the same public openings. On eight comparable-length
excerpts, a single paragraph held at least 90% of the text in eight dense
excerpts, zero with the new layout and zero ordinary Qwen3-0.6B responses.
The ordinary grammar samples showed the same effect before any payload was
encoded. Median mean clause length was 7.58 code points in the carrier
excerpts and 10.08 in the ordinary responses. None of the 24 ordinary
generation attempts across the two models and the staged comparison matched
whole-section length. The staged comparison also repeated sentences. These
counts come from one group of public writing exercises, and independent
reading and the full evaluation cohort remain open.

## Longer clauses with a wider reviewed candidate row

The distinct public profile using `LongClauseWindowGrammar` considers up to
128 reviewed alternatives. It prefers clauses of at least ten units when the
current row has at least sixteen such clauses. The original eligibility checks
continue to apply, including to short required follow-ups. Candidate selection
and its limits are bound to the selected profile.

The balanced-weight comparison tested the same eight full-size fixtures per
policy. The original sixteen-choice policy produced a median 10,370 visible
bytes. At 128 choices with the length preference, all eight opened and the
median was 9,316 bytes. With real Qwen3-0.6B ranking and the production public
passphrase envelope, the longer-clause carrier was 9,936 bytes and used 294
distinct clauses. This compares with 11,827 bytes and 431 distinct clauses in
the earlier paragraph-profile example. The Windows and emulated Android ARM64
receivers matched all 294 Android x86_64 row digests and authenticated all 162
ciphertext bytes. Both wrong passphrase paths failed.

Eight ordinary Qwen3-1.7B controls in the same group of four fictional writing
exercises matched the new sections within 20% in length. Three matched the
previous profile's sections. The median of the section mean clause lengths
was 9.69 code points for the new carrier and 9.66 for the ordinary controls.
The median share of reused clause four-grams was 30.8% on the new carrier,
8.8% in the ordinary controls and 33.4% in the non-encoding outputs of the
same longer-clause grammar. The grammar therefore still has substantial
phrase repetition. These comparisons use one source group.

An exploratory balanced-weight lookback filter reduced median four-gram
reuse from 28.4% to 24.7% on eight full-size public frames. All eight opened.
Its phrase diversity and performance with real model weights remain open.

## Clause diversity across visible sections

`VariedLongClauseWindowGrammar` collects the four-grams of all reviewed
clauses visible so far, including completed sections. At a state that can
end a sentence the candidate score counts distinct four-grams already seen.
It keeps the 64 lowest-scoring clauses and includes up to 48 of the
lowest-scoring clauses of at least ten code points. The frozen review order
breaks ties. The profile binds these rules. At a state requiring a follow-up
it uses the earlier eligibility rule, including its shorter phrases.
Sender and receiver compute the same set from visible clauses.

In the balanced-weight comparison, all eight complete public frames opened
for each of six candidate policies. The selected rule reduced the median
within-section share of repeated four-grams from 28.6% to 6.2% and the
whole-document share from 51.5% to 17.5%. Median carrier size decreased from
9,329 to 6,694 bytes. Selecting only by repetition yielded shorter clauses.
Keeping the longer-clause inventory reduced within-section reuse to 22.4%
at its best tested setting. These measurements come from one public source
group and measure lexical diversity.

With real Qwen3-0.6B scores and the application passphrase envelope, the
Android x86_64 sender's carrier was 7,391 bytes, compared with 9,936 bytes
for the preceding profile. All four authored openings stayed byte-exact.
Windows and the emulated Android ARM64 probe matched all 267 integer rows
and independently authenticated all 162 ciphertext bytes. Both receivers
rejected wrong mapping and envelope passphrases. All 60 host reference tests
passed.
Within-section four-gram reuse fell from 30.8% to 6.4%, and whole-document
reuse from 50.8% to 18.9%. The mean clause length across sections fell from
9.69 to 7.44 code points when measured by the median of section means. Four
ordinary outputs drawn from the same grammar had 7.3% median within-section
reuse. The carrier still repeatedly switches among the same kinds of
observation. A 12-section blind packet pairs each full carrier section with
an ordinary Qwen3-1.7B control and a non-encoding grammar control. Independent
ratings and source-separated examples remain open.

## Location consistency within public paragraphs

`SceneParagraphModel` adds a frozen lexicon for street, water and hill
settings to the varied-clause research profile. Each matching term narrows
the settings compatible with the visible paragraph. Shared scenery can
leave several settings open. The sender restricts reviewed candidates to
those compatible with the current paragraph. A candidate requiring a linked
follow-up is eligible only if at least three unused compatible outcomes are
available. The mask resets after a complete sentence at the existing
145-unit paragraph threshold. The final short block keeps its own boundary.
The receiver derives the current mask from the visible prefix, validates
the exact paragraph breaks and rejects a conflicting location.

Thirty-two balanced frames with different salts and four authored exercise
groups recovered in full. All 128 authored openings stayed byte-exact. The
complete carriers used 6,261 to 6,832 UTF-8 bytes. The frozen terms constrained
460 paragraphs and left ten neutral. The real Qwen3-0.6B Android x86_64
sample used 7,048 bytes. Windows and the emulated ARM64 receiver matched its
265 integer rows and independently opened its 162 ciphertext bytes using the
application passphrase envelope. Both refused invalid mapping and envelope
credentials. All 62 reference tests passed and five preceding fixture outputs
matched their recorded bytes.

A separate terminology check on the real sample found terms associated with
more than one setting in four of sixteen paragraphs, down from fifteen of
fifteen in the preceding sample. The constrained terms found zero mixed
paragraphs in the new carrier.
The extra terms measure gaps in lexical coverage. They cannot decide whether
two observations can plausibly occur in the same place. The frozen terms
appeared in all 16 carrier paragraphs and only three of 28 paragraphs in the
matched ordinary Qwen3-1.7B responses. These authored exercises and lexical
measurements still require independent quality review and source-separated
evaluation.

## Matched document detector audit

`carrier_corpus_audit.py` measures complete Mandarin documents. A version 1
manifest uses `window-four` by default. Set `layout` to `authored-eight` for
the authored-title format. Its usual authenticated envelope is 162 bytes. Each case
supplies a carrier, an ordinary continuation and a rewrite sampled from the
same model rules without a payload. The three documents must preserve all
exact openings for the selected layout. Each control's total body length
must be within 20% of the carrier's. The manifest declares the exact profile,
plaintext and authenticated envelope sizes, and the SHA-256 of every document.
The tool rejects reused digests, duplicate authored openings and source or
template group labels that cross calibration and holdout. For `authored-eight`,
it also checks the title syntax and rejects reused sets of exact source
paragraphs even when titles or section order change.

For compact Mandarin situations and questions, use `authored-eight` with
the exact `compact_answer_reference.CONTEXT_PROFILE.hex()`,
`brief_drawing_reference.PROFILE.hex()` or
`drawing_study_reference.PROFILE.hex()` for the selected experiment.
Keep the original eight `part_bytes` values for the source binding or omit
them to use the default. Payloads of 1–28, 29–92 and 93–156 bytes require
88, 152 and 216 envelope bytes respectively. The report includes the
actual `wire_partition` for each held-out case. The audit also checks the
visible situation and final question in each section. Reusing even one
such pair within a split or across splits invalidates the comparison.
Individual prompt hashes are recomputed from the verified files in memory.
The plan still records the digest of each full set of eight prompts.
This catches exact reuse after reordering or editing introductory facts.
It cannot detect paraphrases or establish independence of the topics.
The separate compact experiment with author-supplied leads is unsupported.
These checks validate metadata and matching only. Recovery, authentication
and factual review still need independent evidence.

Run `carrier_corpus_audit.py calibrate MANIFEST CORPUS PLAN` before
`carrier_corpus_audit.py evaluate MANIFEST CORPUS REPORT --threshold-plan PLAN`.
Calibration reads only its documents and binds the thresholds to the layout
and complete corpus manifest. Evaluation recomputes the plan and checks it
against the frozen copy before reading any holdout documents. When the
splits live in separate directories, pass the holdout directory as `CORPUS`
and add `--calibration-directory CALIBRATION` to the evaluation command.
The fixed scans measure exact markers,
invisible formatting and selectors, mixed identifiers with a limited set of
lookalikes, and a comma-and-period-only body. The scored scans measure punctuation density,
short clauses, repeated four-grams and occurrence of the reviewed scene words.
The plan chooses the detector with the most calibration carrier hits at
most 1% false positives on ordinary controls. Holdout reports give counts,
rates and 95% Wilson intervals for carriers, ordinary text and sampled
rewrites separately, plus payload sizes and feature values per case.
Group labels and matching lengths support a split audit. The documents and
their provenance still require review to establish independence.

The pilot has one calibration case and two holdout cases with distinct
authored topics and prompts. Both holdout carriers used actual Qwen3-0.6B
scores and recovered and authenticated the complete 162-byte envelope with
the public 25-byte payload. The frozen comma-and-period detector flagged
both carriers, neither ordinary Qwen3-1.7B continuation and both unencoded
grammar rewrites. The 95% Wilson intervals are 34.2% to 100% for carrier
hits and 0% to 65.8% for ordinary false positives. The pattern occurs without
a payload and is therefore present in the grammar's output. This pilot fails
the proposed observed 5% detection limit and falls short of the planned
1,000 independent matched cases. All 66 reference tests passed.

## Reviewed observation questions

`QuestionParagraphModel` rewrites 360 reviewed observation leads in four
families covering a window frame, reflection, glare and distant detail. The
new questions name the same object and retain the exact required answer row.
Only eligible observation leads can become questions. The profile limits
them to two per section and ranks the visible question wording with the same
model. A question selects the follow-up prompt and requires its linked answer
before the section or paragraph can finish. The receiver reconstructs these
visible marks and rejects edits. The profile binds the templates and the
section limit.

All 32 balanced trials across four authored exercise groups recovered the
complete public frame, and all 128 authored openings stayed byte-exact.
Carriers used 6,249 to 6,764 bytes. The reference suite includes the case
where the arithmetic payload ends just after a question. The writer must
still add the linked answer. Both the older scene profile and a comma in
place of the required question mark reject the revised carrier.

The real Qwen3-0.6B Android sender's four-question carrier used 6,967 bytes.
Windows and the emulated ARM64 reference matched all 261 integer rows and
authenticated all 162 ciphertext bytes. Both rejected the wrong mapping and
envelope passphrases. All 68 tests passed, and six preceding reference
outputs matched byte for byte.

The revised profile reused the previous pilot's two ordinary controls and
its frozen thresholds. The comma-and-period detector recorded zero hits on
the revised carriers and sampled rewrites. Punctuation density and scene-word
usage still flagged both carriers and both rewrites, with zero hits on the ordinary
controls. An exploratory scan for any question mark also flagged both
carriers and rewrites, with zero hits on the ordinary controls. The
comparison isolates a remaining grammar pattern in two previously seen case
groups. Independent holdout evaluation and human review of the new wording
remain required.

## Fact-isolated public topic continuation

The earliest free continuation contradicted the preserved library schedule
and added a registration exemption. This profile authenticates the exact
authored opening paragraphs but sends the model only a fixed qualitative cue
selected by each visible heading. The cue and the already generated body
are the model context. The source paragraph, key and plaintext stay outside
this context. The research policy filters explicit numeric characters,
reviewed time and location patterns, registration exemptions, links,
format controls and markup. Each surviving candidate must round-trip to the
same visible token prefix before its relative score enters the integer row.
This policy is lexical. Qualitative assertions still need human review.

The four-topic profile reached the model's natural end in the first section
after 207 native prediction rows and withheld the incomplete surface. A
second profile adds one complementary visible heading and short public
introduction to each of the four topics. Its eight envelope parts hold 7,
23 and six runs of 22 bytes. The first topic also carries the 17-byte salt
and length bootstrap. The eight-part envelope context binds the partition
and all eight opening paragraphs. The receiver finds the original headings
and their fixed companion openings in the carrier. No sender-side record is
required. The earlier four-part profile retains its original byte format.

The paired Android x86_64 sender finished all eight sections with the real
Qwen3-0.6B weights and the application passphrase envelope. The 6,735-byte
carrier retained all four original and four companion openings. The copy of
the original schedule is exact and the prose omitted the earlier exemption
from registration. Manual review found an unsupported suggestion that tools
generally must be unused to be eligible for return. Sixteen
ordinary completions under the same prompts were longer than the matching
carrier section. Their length-matched excerpts showed similar median clause
length and three punctuation types. Three of sixteen ordinary continuations
matched the section length after the model was asked for a short response.
These samples are from one public set of source exercises. Naturalness and
factual consistency remain open.

The independent Android x86_64, Windows and emulated ARM64 receivers matched
the 901 observed integer rows and authenticated the full envelope. All rejected
wrong mapping and envelope passphrases. The ARM64 reference used the Android
NDK batch probe with generic quantized kernels and took 1,397.230 seconds
under CPU emulation. Handset timing remains open. The reference test suite passed
73 tests, including the frozen four-part digest and rejection of a different
eight-part partition or altered companion opening.

## Procedural claims in public continuations

The revised eight-part profile asks for ways to find the applicable rule and
compare observed practices. It filters common forms that give definite
eligibility, prerequisites or prohibitions for participation, entry, check-in,
borrowing and return. This filter runs on each complete candidate prefix with
the prior lexical rules. The prompt and patterns have a separate fingerprint.
An exploratory check flagged the unsupported return rule in the previous
carrier's eighth section and left its other seven sections unflagged.

The real Android sender completed the full envelope in the revised profile.
Its 6,246-byte carrier preserved the same eight openings and omitted the
unsupported unused-item rule. Independent Android x86_64 and Windows
receivers matched all 805 integer rows, authenticated the 162 ciphertext
bytes and rejected both wrong-passphrase paths. All 75 reference tests
passed. Manual reading found an unsourced suggestion
to reserve about fifteen minutes, inline markup and excess blank lines.
The authored challenge set contains ten unsupported statements and ten
ordinary statements. The filter flagged five unsupported and two ordinary
statements. A separate offline Qwen3-1.7B review flagged two unsupported
statements and zero ordinary ones. The union flagged six unsupported and two
ordinary statements. These are authored pilot labels and two fixed checks.
The revised example also ended each original topic with two extra line breaks
relative to its companion. Whole-carrier fact and readability checks remain
open before production use.

## Exact sentence endings in public continuations

The plain-prose profile adds a lexical check for written quantities with
common duration units, inline Markdown markers, variation selectors, leading
whitespace and runs of more than two line breaks. Its prompt asks for
qualitative discussion and refers readers to the stated source for amounts.
The profile uses a distinct fingerprint and keeps the paired layout.

At the end of each encoded part, the strict profile preserves the tokens
carrying the arithmetic frame. It follows the highest-weight candidate with
a non-whitespace ending until the surface ends on sentence punctuation. It
uses the existing 64-token tail bound and fails if the model stops before the
ending. Final section parsing rejects trailing whitespace before replay or
envelope authentication. Internal paragraph breaks stay part of the visible
body. Earlier profiles retain their format and termination rule.

The real Android sample used 6,748 bytes for the 162-byte authenticated
envelope. All eight openings matched the earlier source. Its bodies ended
exactly at sentence boundaries and omitted the previous specific time advice
and inline markup. Android x86_64 and Windows independently matched all 918
integer rows and authenticated the envelope. Both rejected altered separator
whitespace before replay, as well as wrong mapping and envelope passphrases.
The 78 reference tests passed. The selected tails used seven to twenty-four tokens. This
sample's arithmetic portions did not end in line breaks. A synthetic vector
tests retaining arithmetic line breaks and completing the visible sentence.
Independent ordinary generation yielded three full length-matched sections
and fourteen matching excerpts out of sixteen attempts. Median clause lengths
were 13.56 and 12.36 code points for carriers and the matched excerpts.
The venue continuation still used an ill-fitting traffic-light example.
Only one authored opening set was used in this pilot.

## Public titles selected by the author

The eight-part authored-title profile uses the exact visible title of each
section as its public topic cue. It accepts distinct titles of up to 32
characters. Titles use Han characters in Unicode blocks U+3400–U+4DBF and
U+4E00–U+9FFF, with an optional single space or `、` between runs. The profile
specifies the title syntax, cue, prose prompt and partition of the 162-byte
envelope. The opening paragraph remains outside the model prompt. The
existing envelope authentication binds the complete opening bytes and the
section order. The receiver reconstructs the cues from the visible carrier
using the selected profile and does not depend on the author's source file
or a registry of previously used titles.

A real Qwen3-0.6B Android sender produced a 5,671-byte carrier with eight
new exhibition topics. The original paragraphs, including names, dates,
quotations, amounts, identifiers and links, remained byte-exact. Sixteen
ordinary continuations from the same prompts produced zero whole-section
length matches and sixteen sentence-bounded matches within 20% in length.
All matched excerpts and their carrier counterparts began with `在`. The
carrier counterparts used `首先` in 14 of 16 observations, compared with
6 of 16 ordinary excerpts. Two seeds share each of the eight carrier
bodies. Manual reading found a passage that shifts from identifying
narration to identifying listeners by clothing, and another that suggests
increasing volume in dim light. The result does not establish naturalness
or factual quality of the generated body.

With the sender fixture absent at its input path, the independent Android
x86_64 and Windows receivers matched all 897 sender rows and authenticated
all 162 ciphertext bytes. Changing the authored date while keeping the title
yielded the original ciphertext and failed envelope authentication on both.
Both rejected the wrong profile, wrong passphrases and altered section
whitespace. All 81 reference tests passed.

The first full authored-layout audit calibrated on the exhibition case and
held out a separate published green-building abstract. Qwen3-0.6B carried
its eight original sentences in 6,073 bytes on Android x86_64. The independent
Android receive run matched all 910 rows and authenticated the 162-byte
envelope. Changing the year failed authentication with the original recovered
ciphertext. Both control documents preserve the original sentences and use
the nearest complete sentence prefix for each matched body length. The second
control was sampled from the profile's native integer rows without payload.

The selected short-clause detector hit the held-out carrier and both controls.
The body lengths were 1,489, 1,427 and 1,430 code points for the carrier,
ordinary continuation and rewrite. The measured operating point fails the
proposed limits. One calibration case and one holdout case cannot estimate
the required rates. The generated holdout body mixed traditional and simplified
Chinese, used some English terms and introduced an enumerated list. All 85
reference tests passed for the eight-section auditor, and the saved four-section
plan reproduced its previous results with a layout field in the report.

## Traditional Chinese authored continuation

This host-only profile keeps the eight public headings and the complete
authenticated envelope. Its prompt requests Traditional Chinese prose and
derives the cue from the exact visible title. The profile binds the prompt,
cue, lexical patterns and the same fixed OpenCC `STCharacters.txt` and
`TSCharacters.txt` used by the Rime build. The host verifies both file hashes
before evaluating rows. A character is classified as simplified-only when it
is a simplified source in the tables and occurs neither as a traditional
target nor as a traditional source. Forms shared across scripts stay eligible.

Each candidate keeps its original token identity. The guard checks for
simplified-only characters, common Latin letters and the defined Chinese
enumerated-line patterns. The earlier procedure and specific-detail guards
also inspect a temporary first-mapping Simplified Chinese copy. The
authored openings and generated bytes are preserved verbatim.

The Android sender repeated the previously reviewed green-building sample.
The new 5,654-byte carrier preserves all eight openings. The previous body
contained 149 table-classified simplified-only characters, 31 Latin letters
and two enumerated lines. The new body contains zero of all three measured
features. Shared characters still produce expressions such as `建筑` and
`在于`. Five of eight sections repeat the topic cue, and the final section
introduces an unsupported connection between labels and resource depletion.
Sixteen same-prompt length-matched ordinary excerpts still contain five
table-classified simplified-only characters, with zero Latin letters and
enumerated lines. The pilot repeats the already-reviewed source once per
profile. Independent readings and a separate corpus remain necessary.

With the sender fixture moved out of its input path, both Android x86_64 and
Windows matched all 905 integer rows and authenticated the 162-byte envelope.
Both rejected the previous profile fingerprint and the wrong passphrases.
Changing the year in the visible opening yielded the original ciphertext and
failed authentication. All 90 reference tests passed.

## Frozen source spans for authored-title evaluation

`authored_source_corpus.py freeze SOURCE_INDEX POLICY INVENTORY` reads the
prepared local public research corpus. A version 1 policy assigns publisher
datasets and named template families to `calibration` or `holdout`, and lists
the IDs of previously reviewed works. Publisher names and template families
are checked after normalization. The inventory retains at most one work per
credited author or work group and applies the existing P2 normalized text
overlap checks to selected and previously reviewed excerpts.

Each record identifies eight complete sentence spans by source byte offset
and SHA-256, and retains the original attribution and license references.
Selection uses source order and a fixed seed for work order. A single span
must contain at least twelve Han characters and fit within one eighth of the
protected byte budget. The inventory records candidate counts independently
of the carrier and control counts in `carrier_corpus_audit.py`.

`authored_source_corpus.py openings INVENTORY SOURCE_DIR WORK_ID TITLES OUTPUT`
accepts a JSON array of eight authored titles and recreates the exact sender
fixture. It checks the complete source digest, recomputes all eight spans and
validates the visible titles. Sender fixtures retain the original excerpt
bytes and use the shared eight-section input contract.

The fixed local prepared index produced 32 calibration and 22 holdout
candidates. Calibration uses the building research institute. Holdout uses
the Examination Yuan and the National Development Council. The single local
collection of historical fiction remains reserved for a future comparison
with another publisher. The inventory and the first holdout fixture both
reproduced byte-exactly through the two commands.

The first selected holdout used the same Traditional Chinese profile on a new
public-service research source. Qwen3-0.6B produced a 5,385-byte carrier.
Independent Android x86_64 and Windows receivers matched all 865 integer
rows and authenticated the 162-byte envelope. They rejected a changed source
date after recovering the original ciphertext. Five generated sections repeat
the topic cue. The 94 reference tests passed.

The first pilot using that profile and a publisher-separated holdout used
the earlier green-building example for calibration. The frozen comma-and-period
detector flagged zero of the single held-out carrier, zero of its ordinary
continuation and zero of its same-rule rewrite. Their body lengths were
1,234, 1,204 and 1,183 code points. All three Wilson 95% interval upper bounds
were 79.3%. The rewrite retained its last complete sentence in one section
after the model stopped mid-sentence. Release evidence still requires the
specified independent matched pairs and independent quality review.

### Dated public notice snapshots

`authored_notice_sources.py MODA_CSV TAIPEI_JSON DESTINATION` prepares two
licensed plaintext exports for the existing inventory. It decodes character
references in the municipal feed, normalizes line endings and retains the
source row, archive and prepared-text digests at their respective stages.
It leaves contact fields outside the text and skips records with embedded
contact details, conflicting stable identities or fewer than eight complete
source spans. Platform records that simply announce a dataset listing are
counted separately. [Open data platform notices](https://data.gov.tw/dataset/15947) ·
[Taipei municipal press releases](https://data.gov.tw/dataset/128337) ·
[Open government data license](https://data.gov.tw/license)

The archived public snapshots supplied 71 platform notices and 23 municipal
releases before corpus deduplication. The existing single-work-per-author
rule retained one platform notice and 12 municipal releases. The expanded,
source-separated inventory has 32 calibration and 32 holdout candidates
after excluding the three newly reviewed works. The two inventories freeze
separately. Repeating the original freeze and repeating the expanded freeze
each yielded identical bytes for their respective inputs. These counts are
source readiness counts. A case still needs an authenticated carrier and
two matched controls to enter a detection report.

The first municipal pilot used a previously unseen astronomy notice. A
Windows sender generated 5,024 UTF-8 bytes. An Android receiver with no
sender opening fixture matched all 901 integer rows and authenticated the
162-byte test envelope. The receiver rejected a wrong password, the wrong
profile, a protected date edit and extra boundary whitespace. The fixed
source spans survived byte-for-byte. The added body misdescribed apparent
stationary motion as dust and changing light on the surface of a planet.
It also confused apparent prograde and retrograde motion with walking
direction. These factual errors keep the sample out of release-quality
evidence. Both matched controls completed, with 1,242 and 1,161 body code
points against 1,225 in the carrier. The short-clause shares were 30.48% in
the carrier, 29.26% in the ordinary control and 30.48% in the native rewrite.
All 106 reference tests passed.

## Bounded parallel encoding for public reference runs

`encode_independent` partitions the authenticated envelope with the serial
section rules and derives the interval key before opening any model session.
It accepts up to four isolated model contexts through a factory. Each context
handles complete sections and closes when its work ends. The output joins
only after every section completes, in the original visible order. A failed
worker aborts the document. Each worker checks the stop flag before starting
another section. Sections with a predictor derived from earlier bodies use
the serial entry point.

The benchmark freezes one public authenticated envelope and supplies the
same input to both encoders. It compares exact carrier bytes and all integer
prediction rows each encoder observed. A separate Android replay process
then authenticates the carrier using only the visible text, matching profile
and fixture password. These tools run outside the application model-session
coordinator.

On the two-vCPU Android x86_64 emulator, one serial run took 184.265 seconds
and the two-worker run took 180.948 seconds. Both produced an identical
5,656-byte carrier and all 951 observed rows matched. Serial encoding included
the initial derivation of the public interval root. A separate derivation
timing was 0.542 seconds. The observed aggregate PSS was 897,955 KiB with
one process and 1,415,576 KiB with both workers. These are snapshots from
one case, and serial encoding stays the emulator default. The separate
Android replay authenticated all 162 ciphertext bytes, and changing the
source date failed authentication after recovering the original ciphertext.

On the Windows host, four isolated workers took 149.253 seconds and one
serial model took 442.710 seconds for the frozen frame, a 2.97-fold measured
speedup. The Windows runs matched each other on all 951 prediction rows,
and the carrier and each section's row digest also matched Android. Both
Windows runs used a pre-derived interval root. The parallel run went first
and overlapped the Android receiver, while the serial run followed. These
are single-run reference measurements of encoding. All 97 reference tests
passed.

## Completed case evidence for authored cohorts

`authored_case_evidence.py INVENTORY SOURCE_DIR CAPTURE_DIR PLAN OUTPUT`
checks a version 1 plan tied to the exact source inventory digest and model
profile. Each selected work names its sender, receiver, and rewrite capture
platforms and the digest of its authored openings. The assessor recreates
the openings from the locked source byte ranges. It checks the carrier and
sender report, all section row digests against the independent receiver,
the receiver's rejection checks, and the absence of the sender fixture at
its receiver input path as reported by that run.

Ordinary controls use the locked seed. The native rewrite uses the same
profile. Both preserve every opening and use complete sentence prefixes
matched to the carrier body lengths. The assessor reads the stored
captures without rerunning inference. Every selected case is either ready,
pending evidence, or rejected. A status report includes the verified input
digests. A complete plan also stages the two splits in separate directories
and writes a manifest for `carrier_corpus_audit.py`. Incomplete plans keep
their original case selection and yield only a status report. These checks
use the reports produced by the actual model runs. Human naturalness review
and the corpus size gate still apply to the resulting documents.

An authored plan can declare its eight-entry `part_bytes` array. A zero-byte
section must remain verbatim in the carrier and both controls. Its sender
and receiver report zero generated tokens and the digest of an empty row
list. The receiver also checks that changing a fact in a verbatim section
reconstructs the original ciphertext and fails authentication. The staged
manifest carries the same partition so both scoring splits use the seven
active sections in the opening-only pilot. The complete envelope remains
162 bytes.

The three-work locked Traditional Chinese cohort advanced from one verified
case and two pending cases to all three verified. For the new building
research calibration, Android produced a 6,531-byte carrier with 931 matching
integer rows. For the labor outlook holdout, two Windows workers produced a
5,909-byte carrier with 908 matching rows on the independent Android receiver.
Both recovered the complete 162-byte authenticated envelope and rejected a
changed original date after reconstructing the same ciphertext. Both have
ordinary controls and native rewrites matched by body length. The first
carrier preserved its encoded line breaks through the strict sentence tail.

Calibration read only the building research case. The two withheld cases
came from the Examination Yuan and the National Development Council. The
selected short-clause detector flagged both held-out carriers, both ordinary
controls and one same-rule rewrite. This small study fails the proposed
operating point. The three completed cases have an anonymous reading packet
with the source openings intact. All 100 reference tests passed.

### Blinded reading of the matched documents

Run `python tools/local-models/carrier_reading.py prepare COHORT PACKET`
once per reader. The cohort directory needs the manifest, calibration
and holdout folders and the locked `threshold-plan.json`. The tool checks
calibration against that plan before reading the holdout. It reuses the
corpus checks for source separation, identical openings, control lengths
and exact document hashes. Use a new output directory for each packet.

Only `PACKET/reading/` is intended for the reader. It contains anonymous
UTF-8 texts, Chinese instructions and a tab-separated score sheet.
Keep `private.json`, the source cohort and any assessment results separate.
Each opaque document label comes from a fresh packet nonce and the
document digest. This conceals assigned roles from filenames and order.
It cannot prevent guesses based on writing style or prior exposure.

Put each reader's returned `ratings.tsv` back into the corresponding
reading folder. Run
`python tools/local-models/carrier_reading.py assess COHORT PACKET [PACKET ...]`
to write a JSON report to standard output. Include every issued packet,
including those with no ratings. The assessor rejects missing rows,
duplicate packets or labels, mismatched documents and invalid responses.
Three dashes in separate fields mark an unread document. A complete
response has two scores from 1 to 5 and either an explicit no-issue
response or section-specific findings.

Naturalness and relevance are summarized by the median across readers
for each document, then the median across complete matched triples in
each split. Unresolved facts, intent changes and other flags stay visible
even for incomplete triples. No ratings yield null scores and flag counts.
The tool cannot verify reader independence, determine whether an issue
is resolved or establish release eligibility. Count rejected encoding
attempts separately when reporting practical usability.

## Title-only cue pilot

The prior Traditional Chinese cue repeated two stock phrases at the start of
many sections. The `traditional_editor_cue` variant sends only the visible
title as the user message. Its system instruction asks for a short article
with complete paragraphs. The instruction and title-only cue version are
bound to a distinct rules digest. The protected source paragraph stays
outside inference and remains part of the authenticated context. The pilot
used the previously examined building-research calibration work and kept
the character and lexical checks. A first prompt asking for one paragraph
hit the native end of generation before filling the envelope and produced
no carrier.

The multi-paragraph prompt produced a 6,751-byte carrier through two Windows
workers. The independent Android receiver matched all 959 integer rows and
authenticated the 162-byte test envelope using the carrier, passphrase and
matching profile. It rejected a wrong passphrase, the previous Traditional
Chinese profile, an edited original date, and extra boundary whitespace.
All eight protected openings matched the original bytes. The generated
sentence characterizing a lab fire-resistance experiment as a periodic
inspection during building use lacked support in the authored source.

The old cue wording appeared within the first 40 code points of seven carrier
sections, eight ordinary-control sections and four native rewrite sections.
It appeared in zero sections of each title-only variant. Seven sections of
each title-only variant started with the visible title verbatim. The short
clause shares moved from 16.21% to 30.23% in the carrier, 15.94% to 23.59% in
the matched ordinary control, and 20.48% to 15.71% in the native rewrite.
This is one reused calibration work. Independent holdout tests and review
of the added statements remain pending. All 101 reference tests passed.

## Public source conditioning pilot

The source-conditioned cue uses the exact section title and public opening
paragraph already visible in the carrier. It requires one bounded paragraph
and rejects control characters and ChatML delimiter fragments. The
instruction, public cue format, source bound and delimiter rule are bound
to the profile digest. The source bytes remain in the authenticated context.
A mutation changes the model input, so the receiver can reject it during
replay before reaching authentication. The previous title-only profile uses
the original probability rows after a protected date mutation and rejects it
at authentication.

Both source-conditioned prompts withheld the reused building-research
calibration carrier. The first stopped at native EOS before it encoded the
complete frame. The second reached the section's sentence-tail token limit.
There was no complete carrier for independent Android replay. The same-prompt
ordinary samples still expanded CLT into bamboo. The second sample also
changed the cited year and reversed a thermal-conductance statement. Trial
reports retain the exact source and ordinary-control digests alongside the
failure receipts and the sampled claims. These results leave both capacity
and source fidelity unresolved. All 103 reference tests passed.

### Source acronyms

The source prompt asked the model to reuse technical terms. The Traditional
Chinese letter guard excluded acronyms, including `CLT` and `RC` from the
protected opening. The new reference profile recognizes uppercase ASCII
acronyms from that section's visible source paragraph. It accepts an exact
acronym and permits a trailing prefix while the acronym is being generated.
The next token must either extend that prefix or follow a complete acronym.
The receiver rebuilds the same allowed terms from the carrier. The numeric,
control-character and exact sentence-ending checks still apply.

A separate profile also enables full-weight forced tokens. If a native row
contains exactly one legal canonical token after filtering, that token
advances the visible prefix and the row position. The arithmetic interval
keeps the same bounds. A substituted token fails before authentication.
The encoder and replay still enforce their token budgets and require a
complete authenticated envelope.

The reused calibration case used the same visible openings and source prompt
with Qwen3-1.7B. Both the all-Latin rejection variant and the source-acronym
variant without forced tokens stopped before producing a complete carrier.
The captured native rows for two sections were both still active after `CL`.
Each row had one canonical token that passed the guard, `T`.
The eight unencoded Qwen3-1.7B controls included a continuation that described
CLT as bamboo. Verbatim acronym handling establishes a lexical property.
Factual and naturalness review of the generated prose remains required.
All 111 reference tests passed. The replay tests cover forced tokens inside
a synthetic authenticated 162-byte frame and reject a changed forced token before
authentication.

With forced tokens enabled, the real Qwen3-1.7B run reached the last section
of both workers. Section seven exhausted its 2,048-token context while
carrying a 22-byte part. The incomplete continuation repeated the closing
quotation mark 869 times in one run and described a two-hour fire-resistance
target as two layers. The sender withheld the complete carrier. This result
motivated a separate calibration profile with the seventh opening kept
verbatim and a fixed byte partition of `(7, 26, 25, 26, 26, 26, 0, 26)`.
That profile still carries 162 bytes and has its own fingerprint.

A separate source-conditioned profile rejects eight adjacent copies of the
same Unicode punctuation mark in generated prose, allowing for whitespace
between copies. The filter runs on the full candidate continuation and leaves
the visible source opening byte-exact. Each choice that survives still has to
round-trip as the original token. A row with no surviving choices ends that
section under the existing capacity rule. The captured 869-mark failure
triggers the rule. No paragraph among the 72 generated sections of the
three earlier carriers and their matched controls triggered it. In a replay
of the captured Qwen3-1.7B prefix with the pinned native model, the first
offending `」` followed 119 body tokens. The old row admitted that token.
The filtered row dropped it and still admitted 24 canonical choices, the
same number as the original row. All eight ordinary continuations from the
same prompt passed the filter. Android x86_64 batched replay matched the
Windows logit bins and both integer rows exactly at that position. A full
carrier and factual review for this profile are still pending.

The opening-only Qwen3-1.7B trial stopped naturally in the fifth section
after 1,695.876 seconds. It withheld the complete carrier. Its partial body
identified CLT as bamboo although the original described a CLT exterior wall
system. The isolated receiver remained idle because it had no carrier.

With the same source prompts and seed, the pinned two-shard Qwen3-4B produced
309 and 268 visible characters in its ordinary continuations for the fifth
and seventh sections. Qwen3-1.7B produced 638 and 660. Both models reached
their own stopping token in both comparisons. The Qwen3-4B samples retained
CLT, prefabrication, life-cycle assessment, and the planned two-hour fire
test with both board specifications. They echoed part of the source, and the
fifth section included a Simplified Chinese character. These ordinary
samples establish neither carrying capacity nor naturalness.

The Qwen3-4B capacity check kept the fifth source opening and used its
26-byte assignment from the production passphrase envelope. The model
reached a prediction with no legal continuation after 135 rows and
582.170 seconds. It produced no completed section. The probe classified the
stop as a filtered row and did not retain the candidate tokens, so the
specific rejection reason is unverified.

The wider-row experiment has a separate source-conditioned fingerprint. It
requests the model's first 256 ranked tokens and first applies the existing
rules to the first 64. If those rules accept any token, the row is unchanged.
When all 64 are rejected, the same rules inspect the wider ranking. The
limit of 24 weighted choices and the natural end decision both remain part
of the profile. The tests cover unchanged primary rows, forced tokens, row
bounds, and exact interval recovery for a synthetic 26-byte slice. The host
trial logs the public prefix and candidate tokens whenever it searches the
wider ranking. Factual fidelity and the capacity of a complete carrier still
require separate evidence.

With the wider-row fingerprint and the frozen synthetic 26-byte slice,
Qwen3-4B reached its natural end after 237 observed rows in the same fifth
section. Every preceding row admitted a token among the first 64, so this
run never needed the wider ranking and still produced no complete section.
The earlier filtered-row failure remains open. Comparing the effect of
widening requires replaying the same input under a fixed fingerprint.

An independent Android x86_64 replay matched Windows on all 85 raw native
rankings and all 85 integer rows from a two-sentence ordinary control of
the published source.
The Android input directory contained only the visible text and the fixed
profile. The model admitted the first 16 of 84 observed body tokens under
the carrier rules. At position 17 the tokenizer emitted bytes `e9 91`.
The next token adds `84`, completing the Traditional Chinese character
`鑄`, which passes the prose rules. Filtering each token as a complete
UTF-8 string prevents this ordinary wording from following the model's
canonical token path. A continuation that admits such byte groups needs
to establish a legal complete character before consuming payload bits.

The grouped-character reference assigns a separate profile fingerprint.
At a complete UTF-8 boundary, it considers at most two split starts per row.
Each lookahead may complete only the pending character, using at most four
tokens total. The complete text must satisfy the existing prose checks and
round-trip to the same token path. After an admitted start, subsequent byte
pieces use forced rows with full weight. The receiver reconstructs the
completion from the visible token prefix and its own model rows. The tail
finishes a pending group even when the payload was identified on its first
token. Tests exercise four-byte characters, end-of-text and forbidden
completions, and an independently authenticated synthetic 162-byte envelope.

On the reviewed Qwen3-4B path, Windows ranked both pieces of `鑄` first at
their respective positions. Offline Android x86_64 then admitted the first
piece with weight 65,513 out of 65,536 and derived one forced continuation
from the same visible prefix. Both filters supplied 24 weighted choices at
the character boundary. The native witness covers that character, while
the synthetic tests cover the full envelope and canonical tail.

The next offline Android x86_64 run sealed a public 162-byte passphrase
envelope with the application credential code. It used the reviewed Qwen3-4B
shards, the same eight frozen openings and the grouped-character profile.
The sender tried the fifth section's 26-byte assignment first. A forced
character continuation appeared within its first 64 visible rows. The
section stopped at a filtered row after 93 visible rows, 144 native predictions
including lookahead, and 172.760 seconds. The receipt does not identify the
terminal rejected candidates. The sender completed no section and produced
no carrier for the independent Windows receiver. The earlier wider-row run
used a different profile and input slice, so the comparison cannot measure
the effect of grouping on capacity.

In a paired check, offline Android replayed the same 84-token ordinary
excerpt under both rules. Its 85 native rankings matched the prior Android
and Windows runs. The previous rules admitted 16 observed tokens, with
0.292909 bits of cumulative observed information. Grouping admitted all 84
with 30.313482 bits on this exact path. It changed 34 integer rows and used
51 additional native rankings for lookahead. This fixed-path measurement
demonstrates that the character boundary blocked a real continuation. It
does not establish that a sender can encode an arbitrary 26-byte payload.

### Fixed public slice and verbatim source checks

The grouped Windows run used section five of the same public source and
the wider experiment's synthetic 26-byte slice, SHA-256
`8bf35c620948898d4d74961de65785121cca58bdb69dab08fdbfd4389fb323d4`.
The grouped profile was
`01aa3a1bfd06d622a99470715dfce52a0170240fbc723f6e5a6ac7761f3094bd`.
Qwen3-4B ended naturally on row 217 after 335 native predictions including
lookahead. Replaying the stored rankings with the same tokenizer and
mapping placed the target midpoint inside all 216 emitted intervals.
Seven rows were forced, including three UTF-8 continuations. In 96 rows
the most likely token had at least 99% of the mass. The final interval
width corresponds to 113.625403 bits. Checking both interval endpoints
identified only 13 whole prefix bytes of the required 26. The section
failed. There was no complete carrier or independent recovery. This
synthetic slice cannot reproduce the earlier randomized envelope.

The optional `counts` Counter on the grouped predictor classifies inspected
ranks once, even when a wider pass revisits the primary candidates.
It counts forced character pieces separately and omits speculative rows.
A natural stop contributes one end event without classifying any ranks.
Guard labels outside the known vocabulary are counted under `guard`.

The 302-character partial continuation copied all 70 original characters
at its start. Neither ordinary control for sections five and seven copied
its entire source paragraph. The authored corpus audit reports one-based
section numbers for verbatim copies anywhere in the corresponding body.
It reports document rates separately for carriers, ordinary controls and
rewrites in both splits. Keep these cases in the denominators and flag
copies for quality review independently of detector selection. The partial
continuation above is excluded from matched carrier counts because the
encoder never finished.

### Arithmetic blocks across visible sections

`rolling_section_reference.py` defines a separate host-only public profile.
Derive its fingerprint with `profile_for(base, parts)` before sealing. It
binds the base model profile, ordered partition, 512-token section limit and
64-token tail allowance. Authenticate the existing length-prefixed public
openings and partition with this fingerprint. The original sectioned profile
retains its exact format.

The salt, length and all 162 envelope bytes use the existing arithmetic
blocks and HMAC domains. A positive partition entry defines a logical block
size and makes that opening available to the predictor. Zero keeps an
opening verbatim. A visible section can end in the middle of any block,
including the salt or length. The interval, token index and keyed order
continue unchanged. Only the model prompt resets at the next active opening.

When more arithmetic tokens are needed, the first complete sentence ending
after the section's cumulative block target closes the section. A short
section can leave later sections with more bytes to carry. Even if the
target is unmet, the first sentence ending at or after 448 tokens closes
the section. Earlier cuts before the target require both sentence
punctuation and the model's explicit natural stop at that prefix. A filtered
row, partial character at a stop, unfinished sentence at 512 tokens or
exhaustion of all openings aborts the entire send. Once the final block is
complete, the existing strict sentence tail finishes within both bounds.
Only zero-byte openings can lack a continuation. An exact copy of
the opening paragraph anywhere in its continuation fails this profile.

The reader reconstructs the openings and observed token paths from the
visible surface. It verifies each section cut against the model, re-encodes
each logical block against the observed rows, regenerates the final tail
and checks the entire carrier before invoking the envelope authenticator.
There is no external section-length table, implicit retry or marker.
The synthetic short-section vector crosses a boundary during the salt,
another during the length and several during the payload. Its fifth section
provides only 13 bytes of information. The complete vector's UTF-8 SHA-256 is
`aa89a4aea2cd1f2229fa89ab85439d18d455d85fefe0c1a4c160bc53ada83d5c`.
It exercises transport only. No quality or device gate is satisfied by that
synthetic result.

The optional `replay` argument on the rolling readers changes only the
inference schedule. For each active opening, call `replay(prefix, body)`
with the exact tokenized opening and observed continuation from the
carrier. Return a forward iterator of `(row, ended)` pairs at offsets
zero through the body length inclusive. The row at offset `i` must be
causal, using only the opening and the first `i` observed tokens.
The predictor receives no salt, key, plaintext or sender-side token log.
The single-section cursor requests only the current prefix, so the
backend may stream early rows before batching later ones. It checks the
terminal prediction and exact count even at a sentence cut that needs
no more arithmetic tokens.

Only `(None, True)` indicates a natural model stop. A filtered or
unavailable row is `(None, False)` and cannot authorize a cut.
Successful predictions carry `False`. A cached result must bind this
decision to the exact prefix under the selected profile. Reusing a
single mutable last-stop reason across sections is invalid. Missing
or surplus predictions, an inconsistent stop decision or a divergent
token path cannot trigger a fallback to another predictor. The normal
block regeneration, full surface check and authentication still apply.

Two public Qwen3-0.6B runs used the application passphrase envelope with
Windows inference for sending and a fresh offline Android x86_64 API 29
model process for receiving. The host reference retained responsibility
for interval arithmetic and the JVM credential calls. The only fixture
supplied to the receiver was the carrier. Both runs authenticated the
same 162 envelope bytes as their respective senders. The preliminary
layout used three natural ends across 783 predictions but used up all
data in four of eight sections. It left the last four without prose.

The cumulative-target profile above
(`693f879e3793537adee99fee397489c8c676958f61dea1620cb583d5d770bd93`)
produced a 6,361-byte carrier with eight continuations of 95–242 code
points and eight unchanged openings. The sender and reader each used
814 original predictions. No early natural stop occurred on this second
path. Wrong mapping and envelope passphrases, a different profile and
trailing punctuation yielded no plaintext. Changing the library opening
day from Friday to Saturday took another 130 predictions, recovered the
original envelope and failed authentication with the modified context.

The sample fails prose and fact review. The second section added an
unsupported one-to-two-hour margin in mixed Chinese and English. The
seventh described a signature procedure absent from the source. The
lexical checks missed both. These experiments establish no handset
result and do not qualify the profile for a release or a held-out cohort.

### Mandarin title experiment

`mandarin_source_reference.py` uses the title as the only variable prompt
input from each public opening. The entire opening stays visible and
authenticated. The paragraph is limited to 1,024 UTF-8 bytes and excludes
control characters and role delimiters. A section-specific filter rejects
selected procedure terms absent from that paragraph, numeric patterns and
characters outside a narrow Chinese prose alphabet. The sender checks
the finished surface against every original opening. Call
`predictor_fingerprint` with the plain topic profile before applying
`rolling_section_reference.profile_for`. Keep forced rows enabled.

Three public Qwen3-0.6B trials used different profiles and envelopes.
Putting the source paragraph in the prompt produced a 6,200-byte
authenticated carrier, but changed a limit of twelve people into a range
and confused sheets of paper with tables. A shorter title-only prompt
exhausted all eight sections after 637 predictions without a carrier.
The longer title-only prompt above flagged both earlier lexical failures
and three sections of the full-paragraph sample when its filter was
applied retrospectively.

The longer prompt produced a 6,213-byte carrier with eight unchanged
openings and continuations of 107–213 code points. The profile was
`ffe5312947783346b12110b7379db159832a4626f4d4264fcaf40056e87dc171`.
Windows and offline Android x86_64 inference each used 784 predictions
for this carrier. The host reader authenticated the same 162 bytes and
rejected the wrong mapping, wrong profile, wrong envelope password and
extra punctuation. Changing Friday to Saturday required 121 additional
predictions and failed authentication with the original ciphertext.

The carrier passed the lexical
checks but repeated words and shifted an indoor route discussion to city
traffic. One of two ordinary no-payload controls failed the alphabet
check solely because it used a slash between two pronouns. These checks
can miss substantive errors and reject ordinary prose. The fixtures are
calibration examples and do not qualify for a held-out quality evaluation.

### Two public AES envelope sizes

The host-only `encode_sized` and `decode_sized` entry points use a separate
profile. The single-stage AES v1 envelope has 98 bytes of overhead plus
a frame of `64 * ceil((36 + payload_bytes) / 64)` bytes. The existing
application rejects empty plaintext. A 1–28 byte public UTF-8 message needs
162 envelope bytes. At 29–92 bytes the envelope grows to 226 bytes.
A 93-byte message needs 290 bytes and exceeds the one-byte transport
length. These bounds describe the experimental transport. Actual text
capacity also depends on the model and the available sections.

The new fingerprint is SHA-256 over ASCII
`ZeroInput sized public sections v1`, a zero byte, the previous 32-byte
rolling profile digest and the two bytes `a2 e2` in that order. Both
sizes share this fingerprint. The base partition still sums to 162.
It binds the opening context and identifies which sections have bodies.
The sender and receiver use the same salt bootstrap and keyed length
block as before. A length other than 162 or 226 stops decoding immediately.
For 226, divide the additional 64 bytes equally among active sections,
giving one more byte to each of the first remainder sections. Keep the
original section indices for key ordering and the same rolling sentence
cuts. The receiver takes no size, cut table or original paragraphs from
the sender. It does not try another profile on failure.

The [frozen public vectors](../../security/src/test/resources/message/rolling-public-v1.txt)
use only the literal public test phrase `public fixture passphrase`.
`PublicRollingEnvelopeTest` checks the standard Argon2id derivations and
authenticates the four ciphertexts with the existing JVM implementation.
`test_sized_sections.py` verifies the exact cover digest, envelope and
visible SHA-256 for each row with a synthetic four-symbol model. The
cover is lowercase hexadecimal SHA-256 of the ASCII domain
`ZeroInput public password envelope fixture v1`, a zero byte, the profile,
outer salt and base opening context. The public test roots are for these
vectors only. The receiver derives the root from its passphrase and the
recovered salt. Model inference uses neither root nor passphrase.

A separate Qwen3-0.6B calibration used the Mandarin title experiment with
profile `d8f9def33838cfcc21ac143e8b577da245f9d96ce2ad6614547fdde384f78a7e`.
The 92-byte public message used 226 envelope bytes with nominal parts
15, 31 and six parts of 30. Windows produced a 7,214-byte carrier.
The initial reader received that carrier file and used fresh offline
Android x86_64 inference with the same public model and profile. Host
Python ran the transport and the JVM supplied the credential operations.
The shared topic module included four matching companion paragraphs from
the earlier fixed-topic experiment. This run alone cannot establish that
those paragraphs were unavailable to the reader. The message and envelope
digests matched. Each side used 976 predictions. The reader
rejected wrong mapping and envelope passwords, a wrong profile, appended
punctuation and a Friday-to-Saturday edit. The edit reached authentication
with the original ciphertext after 164 additional predictions.

The earlier prompts and companion paragraphs now live in
`fixed_topic_fixtures.py`. Only the fixed-topic helpers load that module.
The authored reader uses the two frozen ancestor digests. Regression
tests reconstruct them from the earlier prompts and rules, then check
that the Mandarin profile can be derived without those fixtures.

An isolated rerun used the same 7,214-byte carrier (SHA-256
`cbc7acc8e6108e330f32f1262e0e6002730111cca8628005ca72c33f9110ae91`).
The only fixture file in the reader directory was the carrier. Neither the
eight opening paragraphs nor the expected message appeared in the reader
code. Three fresh offline Android x86_64 prediction processes ran in order.
A wrong passphrase failed the canonical block check after 59 predictions.
A one-bit change to the predictor fingerprint yielded an unsupported
frame size after 57 predictions. Neither attempt invoked envelope opening
or had access to a previous successful prediction cache. The matching
profile authenticated the 226-byte envelope after 976 predictions. The
92-byte result matched the separate public message digest. The JVM and
interval code still ran on the host. This does not establish recovery on
a standalone ARM64 device.

The prose introduced identity checks and transportation permits absent
from the public exercise. This sample fails quality review. It is excluded
from the held-out corpus. The existing authored case collector remains
limited to its original 162-byte envelope experiment.

After encoding, `review_surface` now checks each continuation for new
references to identity or record keeping, permissions or proof, payments
or benefits, and proposed changes to fixed event times. The sender uses
the original paragraph in the same section for these checks. A title or
another section cannot establish support. Findings identify sections for
review. They can include hypothetical statements. These checks leave the
model prompt, candidate rows, profile fingerprint and decoding unchanged.

Rechecking the 7,214-byte calibration carrier flagged sections 1, 5, 6
and 8. The change from material allocation to material selection in
section 3 went undetected. The 6,213-byte sample still drew no flags
despite its change of topic. The added checks flagged none of 54 distinct
no-payload control sections from previous experiments. These are reused
public samples. They cannot establish a false-positive rate or replace
independent evaluation of factual accuracy and relevance.

An authored case plan can declare the protected fact challenge for its exact
profile. The default challenge requires a modified opening to reproduce the
original ciphertext and fail authentication. A `source-conditioned` plan
requires evidence that the opening edit changed the input to the model and
returned no plaintext. Its receiver receipt lists the carrier as the only
fixture input alongside the selected model and passphrase. Both plans require
independent matching replay, absence of the sender's fixture, and rejection
of the wrong passphrase, wrong profile and extra boundary whitespace.

### Paired Mandarin questions

`paired_question_reference.py` tests whether a visible question can keep
a follow-up discussion on topic. The eight authored openings are four
ordered pairs. In each pair, the main cue uses the main title and the
final sentence of the main opening paragraph. Its follow-up uses the
same title and question, plus its own title and final sentence. Each
paragraph must pass the existing Mandarin byte, control character and
role delimiter checks. Its complete text must split into nonempty sentences
ending in `。`, `！` or `？`. A final sentence can itself contain facts.
The instructions apply only to public fixtures.

The receiver recovers all eight openings from the visible surface before
constructing the same cues. It takes no external list of questions.
Generated prose from a preceding section never enters the follow-up cue.
Version 2 of the paired experiment rejects any candidate completing an
exact copy of its own opening paragraph anywhere in a continuation. Apply
`paired_question_reference.source_guard` in `condition_row` on both sides
with forced rows allowed. The existing Mandarin checks still apply.
Retain the final whole-section copy check even when conditioning rows.
The authenticated context covers all opening bytes, including
facts outside the cue. The synthetic tests separately change a name,
location, time, weekday, quantity and URL without changing any prompt.
Each edit must fail authentication.

The Qwen3-0.6B experiment starts from the plain continuation fingerprint
`8fd655b82d968992a5e69b769c90e651c069b9a011a39b43ed01566fbd5ce57c`.
Apply `predictor_fingerprint` from this module, then `sized_profile_for`
with `PAIRED_PART_BYTES`. The resulting profile is
`0b7f7640df09a2778069d4a03e3e037f9bfa2fd014dbb4ae1ed4ec87679dafd5`.
The earlier title-only profile stays distinct.

The first public Qwen3-0.6B trial used the same prompts and only the
original Mandarin row guard. After 1,186 predictions the last section
copied its opening paragraph. The final check rejected the entire
sample. There was no carrier to replay. Ordinary generation with one
fixed seed per opening also produced unsupported claims, including a
mandatory system audit for returned tools. The route question sometimes
became a question about choosing visitors. Word overlap alone cannot
establish that a continuation preserves the intent of the source.

Version 2 produced one 7,583-byte public carrier. No candidate triggered
the extra copy filter in this run. The independent reader reconstructed
the same 226-byte envelope and authenticated the 92-byte fixture using
1,104 offline API 29 x86_64 predictions, host interval arithmetic and a
JVM credential oracle. Wrong passphrase, the earlier title-only profile
and a change of weekday outside the question returned no plaintext.

The eight openings matched exactly. The generated library commentary
still turned two fixed sessions into three and invented an incomplete
waiting time. A follow-up again discussed selecting visitors. This fails
factual review. The 7,170-byte length-matched ordinary control uses the
same eight prompts. This is one calibration pair, insufficient for a
naturalness estimate or for authorizing any product mode.

The sender now flags new count and unit combinations in fixed schedules
and durations missing the upper bound of a range. Compare the literal
quantity and unit with the same opening paragraph only. Alternate
spellings may require review. Applied to the unchanged carrier, the
checks flagged sections 1 and 2. They added no findings to the matched
control or the earlier 7,214-byte carrier. The checks have no effect on
the frozen profile. They cannot establish who is choosing a route.

### Independent Mandarin reader questions

The preliminary Windows screen used eight public openings and no payload.
For each opening, Qwen3-0.6B and Qwen3-1.7B each ran once with the paired
cue and once with the full main paragraph and an optional follow-up.
Both full-paragraph trials gave incorrect library advice. The smaller
model recommended an earlier event to someone arriving after closing.
The larger one admitted readers before the library opened. The 32 samples
used ordinary llama.cpp CPU generation, top 24, temperature 1, seed 1301
and a limit of 350 tokens. The two styles differed, so the screen does
not isolate the effect of the paragraph. These are diagnostic samples
outside the fixed arithmetic profile.

`focused_question_reference.py` uses a new set of public openings.
The author writes a complete, standalone question at the end of each
opening. The visible text already includes this question before encoding.
Only that final sentence is the user turn of the model prompt. A reader
does not need the author's draft or a table of prompts. Both sides recover
the sentence using the paired paragraph parser. Require a final `？`,
at most 96 code points including punctuation, the Mandarin prose alphabet
and the measure and procedure checks in `question`. Reject duplicate
questions. These syntactic checks cannot decide whether a question is
self-contained or contains a name. Only public synthetic inputs are used.

Use the same plain Qwen3-0.6B base as for paired questions. Apply the
focused `predictor_fingerprint`, then `sized_profile_for` with
`PAIRED_PART_BYTES`. The expected profile is
`1935bfdd61c2ec5f4096d28a6fe9f7cb1b83a12711c9540858f8b8071499f00c`.
Use `source_guard` with forced rows allowed. It rejects copies of the
question, additional measures and incomplete durations even when split
across tokens. All eight exact headings and paragraphs remain authenticated.
A change to background text may affect the candidate filter even when
the question stays identical.

After encoding, run `check_candidate` with the sender's original openings
before submitting a sample for human review. It rejects any findings from
the Mandarin document check and rechecks each complete reply. For example,
a qualifier between a count and its unit can pass the incremental filter
but change a fixed schedule. This veto does not resample a carrier, change
the decoder or establish semantic fidelity. Rejected samples can still
be studied for transport failures.

With the same eight public questions and one fresh credential fixture
per size, the Windows Qwen3-0.6B sender exhausted all sections after
888 predictions on the 226-byte envelope (92-byte public message).
It emitted no carrier. The 162-byte envelope (25-byte public message)
produced a 6,045-byte carrier in 743 predictions. The ordinary control
uses the same eight prompts, fixed CPU arithmetic and seed 1301 per
section without filtering the model rows. Its length-matched version
is 5,795 bytes. The generated bodies have 1,212 and 1,154 code points
respectively. These two trials cannot predict capacity for another
message or salt.

The isolated reader used offline Android API 29 x86_64 for prediction,
host arithmetic and the JVM credential oracle. With only the visible
carrier as fixture input, it matched the 743 predictions by count and
recovered the identical envelope and public message. The wrong passphrase
and the previous title-only profile stopped after 55 predictions and one
prediction respectively. Changing Friday to Saturday left the question
and recovered ciphertext unchanged but failed authentication in a fresh
process. No negative case returned plaintext. An earlier diagnostic
reusing rows across decodes stopped before authentication because its
local adapter remembered only the last end-of-generation reason. A
cached terminal row needs the reason for that exact prefix.

The short sample passed the original automatic checks but failed reading. It
suggested that sharing paper equally would leave unequal amounts at
different tables. It also changed a question about choosing between
signs and a floor plan into one about whether to sign in first. Seven
of eight replies opened with the same conditional word, as did all
eight ordinary replies. A single calibration pair cannot support a
detection rate. This experiment does not qualify for product use.

A follow-up replay used the same 6,045-byte public carrier, with SHA-256
`f2264df5e07d1c006500583a251f7919283a93c873edddacb7d1d56efc395bb3`.
The offline API 29 x86_64 probe computed predictions serially, in
batches of up to 32, and on demand for the first section followed by
batches for the rest. Each section had the same digest of integer
rows and stop decisions under all three schedules. The row counts
were 81, 71, 106, 108, 104, 91, 110 and 78, including terminal rows
that the live decoder could skip. Sections two, three and five ended
with an explicit model stop. The envelope and 25 public message bytes
matched the earlier isolated run. A weekday edit with cached results
for unchanged sections still failed at authentication.

Computing the entire first section before reading it cost 81 positions
even for the wrong profile or passphrase. The demand-driven first
section stopped at one and 55 positions respectively. These results
cover a single public vector and one emulated ABI. The reader still
uses the host codec and JVM credentials. The carrier remains unsuitable
for the naturalness cohort.

### Sender review and ordinary answer comparison

The sender now vetoes a candidate if a strict majority of replies start
with the same two Han characters, ignoring opening quotes, parentheses
and whitespace. Only generated replies count. Two narrow Mandarin checks
also flag an equal split followed by unequal amounts of the same item in
one sentence, and a switch from choosing between alternatives to a yes/no
choice. These are reasons to withhold a sample. They cannot establish its
meaning. None affects the frozen prompt, prediction rows, fingerprint or
reader. The 6,045-byte carrier now fails on replies three and five and
seven repeated starts. The ordinary control fails on eight repeated starts.

An exploratory CPU run compared the eight public questions alone with
the same questions and a prefilled first sentence per answer. Both arms
asked for about 200 Chinese characters of practical advice with reasons
and limitations, without prescribing a conditional opening. Each used
ordinary llama.cpp sampling with seed 1301, temperature 1, top-k 24,
top-p 1, min-p 0, no repetition penalty and a 256-token limit. The
table counts reported generation tokens and replies flagged by the
existing complete-reply source guard, excluding the prefilled sentence.

| Qwen3 Q4_K_M | Tokens without lead | Flagged of 8 | Tokens with lead | Flagged of 8 |
| --- | ---: | ---: | ---: | ---: |
| 0.6B | 957 | 2 | 748 | 1 |
| 1.7B | 906 | 3 | 570 | 2 |
| 4B | 1,098 | 4 | 936 | 2 |

The new sender checks raised no findings on these six sets. Reading
still found a shift from session choice to arrival time, and a 4B
continuation switched from a paper workshop to sewing fabric. The
reader question alone did not convey all the protected background.
False alarms also occurred, including the measure pattern matching
the middle of “统一分配”. Keep that prediction filter frozen. These
ordinary outputs provide no new profile, capacity or acceptance evidence.

### A visible situation before each Mandarin question

`context_question_reference.py` is a public calibration experiment.
Use the same eight-section layout and standalone question rules. In each
author-supplied opening, the complete sentence immediately before the
question must end with `。` and occupy at most 64 code points including the
period. Apply the Mandarin prose and source checks and the focused measure
check to it. Reject missing or invalid sentences. The user turn is the
exact concatenation of that sentence and the question. There is no inserted
space, inferred subject, lookup by title or preceding answer. Earlier facts
are bound in the authenticated opening bytes. These checks cannot identify
all names or validate the truth of the situation.

Apply `predictor_fingerprint` to the same plain Qwen3-0.6B base, then
`sized_profile_for` with `PAIRED_PART_BYTES`. The resulting fingerprint is
`408ed546cf6b86b2fb5f022976f7b646002885fb0bd4e97bc089ce0035a66e21`.
Both sides use the module's fixed style and source guard, including the
ban on copying the whole situation or question. Forced rows are allowed.
Only the frozen chat delimiters use special-token parsing.

The host reader `decode_fixture` requires the matching base from an adapter
that has verified the public weights and runtime. It reconstructs each
prompt from the carrier. The adapter supplies the canonical tokenizer,
token pieces and causal prediction rows starting at the last prompt
token and ending after the last visible answer token. Each row has an
end decision and 64 distinct ordinary tokens in descending bin order
with ascending token IDs for ties. Validate the entire row before filtering.
The native fixture accepts individual piece lookups. Start the answer at
zero bytes and append each observed piece before processing the next row.
The model has no access to the credential callbacks. The existing rolling
decoder checks canonical form and requires authentication before returning
the synthetic payload.

On Windows the sender requested 730 predictions. The isolated reader used
an offline x86_64 API 29 emulator for 733 predictions including terminal
rows, host arithmetic and a JVM credential oracle. The input directory
contained the reader code and carrier only. The received 162-byte envelope
digest matched and authentication recovered all 25 public bytes. A wrong
profile stopped before prediction and a wrong passphrase failed during
the first section. This comparison does not establish ARM64 equivalence.

With eight public situations and the same eight questions, ordinary
Qwen3-0.6B sampling used seed 1301 per question and the top 24 bins,
with a 512-token ceiling. All replies stopped naturally. With the situation
the replies used 676 tokens, with one guard finding. Omitting only the
situation used 735 tokens, with zero findings. Without the situation one
answer suggested signing in on the floor plan. With it another recommended
using scissors to draw an outline. The 6,611-byte carrier passed automatic
review but repeated a verb in place of the tool return instruction and
introduced an unsupported marking procedure. The 6,182-byte matched
ordinary control failed automatic review. This recipe fails the quality
gate. Keep both samples out of the held-out set.

### Frozen Mandarin context vector

The [live Android check](reference/README.md) rebuilds the prediction
rows from the visible carrier with the pinned Qwen3-0.6B CPU reference.
It checks the full ordered trace, including unselected alternatives,
before invoking the existing JVM credential implementation.

The [public trace](fixtures/mandarin-context-v1.json) records the eight
sections of the rejected calibration sample above. It is a transport
regression fixture. Rejoin the visible `text` fields with two LF characters.
For each section, concatenate its `prefix` and `body` token IDs and split
the UTF-8 bytes at the recorded token widths. A piece can end within a
character. The prefix includes the paragraph break before the answer.
Row zero predicts the first answer token. Each subsequent row follows
one more answer token. An `end` marks an explicit model stop. The remaining
rows are lists of token ID and integer frequency pairs after conditioning
and before keyed ordering. Each list has total frequency 65,536.

Windows x86_64 replay with Qwen3-0.6B Q4_K_M and batches of 32 supplied
726 such lists and seven stops. The eight row counts were 89, 88, 108,
90, 100, 89, 99 and 70. The independent Windows and Android x86_64
recoveries agreed on the SHA-256 of the 162-byte envelope and the 25
public payload bytes. This comparison does not establish equality of
every logit or frequency on those platforms.

The [public envelope vector](../../security/src/test/resources/message/mandarin-context-v1.txt)
uses the same test passphrase and field order as `rolling-public-v1.txt`.
The Python tests reproduce the exact surface from the recorded rows,
recover the exact envelope and check its context binding. They also
require sender review to reject this surface. The JVM tests independently
derive the public root and authenticate the recovered envelope, including
negative cases for a changed binding, damaged tag and wrong passphrase.
Neither test requires the original sender workspace. Recorded predictions
are test inputs only. A live receiver must reconstruct the rows with the
selected profile and installed model.

```powershell
python -B -m unittest discover -s tools/local-models -p 'test_mandarin_context_vector.py'
./gradlew.bat :security:testDebugUnitTest :security:testReleaseUnitTest
```

### Sender review of selected alternatives

For public comparisons, `check_candidate` accepts an optional entry per
section. An entry is either absent (`None`) or a pair of distinct phrases
selected from the final question. Each must include a Han character,
occur exactly once and occupy a disjoint span. Both strings must occur
in the corresponding reply. A mention in the opening or another reply
does not count. This literal check is for explicitly selected wording.
It can reject synonyms and cannot establish that an answer is true.
It changes neither the prediction rows nor the profile. No selections or
originals are needed by the reader.

A separate host screen used ordinary llama.cpp CPU sampling on Qwen3
Q4_K_M with seed 1301, top-k 24, top-p 1, min-p 0, temperature 1, no
repetition penalty and a 512-token limit. All 60 answers stopped naturally.
Each model saw the same eight questions with and without the situation.
For four comparisons a third run kept the situation and added only Chinese
quotation marks around each selected phrase in the public question.
The pairs were 先参加 / 晚些参加, 按桌平分纸张 / 按实际需求分纸,
看平面图 / 沿指示牌找路 and 集中归还 / 随用随还.

Each cell gives the number of replies out of four that retained both
phrases, followed by the number that also passed the source guard.

| Qwen3 | Question alone | With situation | With situation and quotes |
| --- | ---: | ---: | ---: |
| 0.6B | 1 / 1 | 0 / 0 | 2 / 0 |
| 1.7B | 1 / 1 | 2 / 2 | 2 / 1 |
| 4B | 1 / 1 | 1 / 1 | 3 / 3 |

The 4B response to the quoted paper question retained both phrases but
suggested giving more paper to a table when dividing the supply equally.
The smaller models also changed the return action or omitted a choice.
The 6,611-byte arithmetic sample above lacks selected wording in sections
1, 5 and 7. Withhold the sample. The screen measures exact wording only
and provides no evidence of stronger model interoperability.

### Review of actions and newly introduced instructions

The sender checks the completed reply for a repeated action in a paired
expression from its question. For example, replacing 随用随还 with 随用随用
loses the return step. Where a question discusses equal allocation, a
reply directly suggesting a larger or smaller share during equal allocation
also requires review. A new instruction to add a mark, stick on a label or
assign a number is compared with that section's opening. These checks
do not participate in token prediction, profile selection or recovery.

The 6,611-byte calibration carrier triggered the action check in section
7 and the marking check in section 8, even without selected phrases.
In the 60 ordinary controls above, the added checks flagged two 0.6B
replies about returning tools and one 4B reply about dividing paper.
The first marking rule had also flagged an optional map annotation in a
1.7B reply. The narrower rule excludes that wording. Both the rules and
the examples were examined together. These counts do not estimate error
rates on new data. Passing the checks does not establish factual accuracy.

### Can the model verify a public answer?

`mandarin_fact_probe.py` uses only the rejected public Mandarin vector.
Eight pairs change the answer while keeping the source fixed. Four other
pairs change the evidence while keeping the answer fixed. Each judgment
runs twice with the letter meanings exchanged. The eight generated
answers are reported separately. Neither labels nor edits enter the codec.

Iterate over `prompts()` on the host. Give the local model only the
returned prompt text, with Qwen3 chat boundaries already included.
Predict one greedy token per prompt with no conversation history. Pass
`assess()` the 64 records in order, each containing `key` (the returned
key as a list), `sha256` (lowercase hex over the UTF-8 prompt) and
`label` (exact A, B or ? for any other output). A correct pair requires
consistent judgments in both orders on each side. An abstention or a
change with the letter order does not count as detecting an error.

The local llama.cpp CPU run used Q4_K_M, a 2,048-token window, flash
attention off, temperature zero and seed 1301. The first two counts are
correct pairs. The last counts explicit objections to supported answers.

| Qwen3 | Changed answer / 8 | Changed evidence / 4 | Incorrect objections / 12 |
| --- | ---: | ---: | ---: |
| 0.6B | 0 | 0 | 0 |
| 1.7B | 0 | 0 | 0 |
| 4B | 3 | 2 | 1 |

The smallest model accepted every answer. The largest accepted swapped
entrances in both tests. It rejected both the correct and the incorrect
location for returning the pens. No verdict authorizes a candidate.

In a separate ordinary generation screen, the same three models each
answered all eight questions with the complete public paragraph, with
that paragraph and a shorter advice instruction, and with the situation,
question and an author-written first sentence. All 72 replies ended
naturally with the sampling settings of the selected-alternatives screen.
Even with the first sentence fixed, 4B gave an incorrect arithmetic
example and suggested marking a box. These public experiments do not
change what the frozen predictor receives.

The sender now flags some newly asserted rules and guarantees. It compares
complete declarations within the section, preserving conditions before
a comma. A source question cannot support a declaration. The 6,611-byte
carrier triggers these checks in sections two and three. They flag three
altered answers and none of the twelve positive answers in this calibration
set. Across the 72 ordinary replies, they flag 19, including 10 beyond
the prior prose and claim checks. These findings require reading. For
example, they also flag a reasonable statement that equal shares give each
table the same resources. The rules miss paraphrases and do not verify
arithmetic or infer causality. These are calibration results only.

### Authenticated first answer sentences

`locked_answer_reference.py` fixes an author's first sentence in each of
the eight replies. The carrier displays the public paragraph ending in
a question, two LF characters, then the author's sentence followed directly
by the continuation. The sentence contains Han text, optional Chinese
commas and a final Chinese full stop, with at most 64 code points in all.
Any selected alternatives must already occur in that sentence. Sender
review compares the final answer with both the original and the approved
lead. It withholds the candidate on a finding.

For the rolling codec move the sentence before the two LFs without
changing any other byte. The final question mark in that combined
opening recovers the boundary. Authenticate all eight combined openings
in order. Only continuation tokens carry bits. Both layouts must tokenize
canonically, with exactly the same continuation tokens after splitting
off the lead. The predictor sees the visible situation and question in
the user turn and the lead as ordinary tokens in the assistant turn.
It excludes another copy of the lead. The reader requires no author
list or review decisions. The sized Qwen3-0.6B research fingerprint is
`78afa074dbef6f636f17efd14c70bbafe09b79d9c39791bea737bc748846da3f`.

Synthetic rows carried the full public test frame. Changing the name,
time, URL, situation or lead failed authentication even with unchanged
interval rows. On a separate Windows CPU run with Qwen3-0.6B, the public
JVM credential produced a 162-byte envelope. The eighth section ended
naturally after 389 predictions in total, before all bytes fit. The
sender returned no carrier. Neither extending the text nor retrying with
another salt was part of this run.

On eight ordinary completions, all lead boundaries matched. Batched
conditioning processed 366 rows including terminal decisions. A separate
serial process matched all 24 sampled rows and stop decisions (first,
middle and last in each section). Four observed tokens were unavailable
in the conditioned rows. Ordinary generations cannot simply be supplied
as encoded answers. The result does not demonstrate real-model message
recovery for this profile or qualify it for the application.

### Compact public answers

This host calibration uses the original bucket sizes of the existing
compact verse passphrase fixture. There is no raw or compression flag.
The first two bytes are 01 02. The only accepted envelope lengths are
88, 152 and 216 bytes. The outer 16-byte salt is independent of the
envelope salt. The profile commits to the locked predictor, section
layout, header, allowed lengths and initial partition. The authenticated
binding covers that profile, the outer salt and every ordered source
and answer lead. There is no extra input for the recipient.

For the shortest bucket the eight blocks carry 1, 13, 13, 13, 12, 12,
12 and 12 bytes. The first section also starts the 16-byte salt and the
one-byte length. Each additional bucket adds eight bytes per block.
The [synthetic vector](fixtures/compact-public-answers-v1.json) fixes
the public Rust envelope and the visible carrier digest. See the
[offline cross-check](reference/README.md#compact-envelope-calibration-on-the-host)
for the JVM reader and independent boundary checks.

For a 25-byte message this reduces the total from 179 to 105 bytes.
One Windows CPU Qwen3-0.6B trial still exhausted the eight public
sections after 324 predictions in 282.2 seconds. The sender returned
no carrier. This trial used fresh randomness and cannot isolate a
timing or quality effect. The synthetic result provides no evidence
of successful real-model recovery with this profile.

### Compact public answers from the visible question

This separate host profile uses the same compact envelope, salt, length,
partition and binding rules with the [visible situation and question](#a-visible-situation-before-each-mandarin-question)
predictor. Each reply starts at its first predicted token. No answer
lead is supplied or moved. The profile fingerprint is
`675015319060bc24ba257b155e4178218bd8f1f5a0954ebed1eab750a6eefc8c`.
The receiver requires an exact profile match and never tries another
prompt layout after a failure.

The [compact boundary vectors](fixtures/compact-context-boundaries-v1.json)
exercise this transport with a four-choice synthetic predictor. They freeze
one outer salt, Rust envelope and carrier digest at each of seven lengths.
The sender reconstructs the eight public openings from the test corpus.
The [isolated receiver](reference/read_synthetic.py) reads only the visible
document and uses the fixed public test credential. The interval layer
recovers the outer salt and one-byte wire length. The JVM accepts only
88, 152 or 216 wire bytes, authenticates the complete frame and then reads
the two-byte payload length inside it. Only the sender and the outer test
harness know the expected length. A successful receipt returns a digest
of the verified public sample. See the [host check](reference/README.md#compact-envelope-calibration-on-the-host)
for the independent process and failure cases.

The visible carrier and unauthenticated size byte are untrusted. The
receiver bounds input before tokenization and rejects any unrecognized
size class. Changing a visible time can leave every synthetic prediction
unchanged, so the authenticated binding must still cover the ordered
openings. The size class remains observable to a reader with the public
fixture credential. A separate interpreter tests data dependencies and
does not sandbox the host. The fixed credential and digest output are
for public test data only.

On Windows x86_64 the Qwen3-0.6B CPU sender used 402 predictions in
244 seconds to carry the 88-byte envelope for 25 public bytes. The
visible document occupied 3,002 UTF-8 bytes. An independent receiver
with the visible document, matching model and public test credential
recomputed 410 rows in batches of 32, including a final prediction for
each section. Authentication completed in about 315 seconds including
model work. The [public regression trace](fixtures/compact-mandarin-context-v1.json)
follows the [earlier row format](#frozen-mandarin-context-vector).
The [offline checker](reference/README.md#compact-envelope-calibration-on-the-host)
also opens the recovered wire in Rust and the JVM and verifies byte-exact
reconstruction of the carrier. It requires no sender draft.

The [Android replay](reference/README.md#compact-drawing-questions-on-android)
recomputed the eight sections on an offline API 29 x86_64 emulator.
The Android ARM64 reference executable ran separately under CPU emulation.
Both matched the frozen digest over all 410 conditioned predictions,
including unused alternatives and the eight terminal rows. Neither run
produced an explicit model stop. The host JVM authenticated the same
88-byte envelope in each case and rejected the wrong passphrase, changed
binding and damaged tag. These are reference results for one public
sample. Physical ARM64 interoperability remains unverified.

The sample fails review. All eight openings survived, including the name,
date, issue number and URL. In section six the question specified
watercolour but the answer introduced gouache and oil paint. The first
answer repeats a phrase and several responses stop before giving useful
advice. The sender now flags a new drawing medium when the original
paragraph names one. It can flag legitimate comparisons or miss
unrecognized terms. This check changes neither interval rows nor decoding.

An ordinary control used the same eight prompts, seed 1301 per question
and the first 24 ranked entries. All answers stopped naturally. Its
second answer suggested watercolour for a pencil exercise. The ordinary
answers totalled 1,352 code points, versus 571 in the carrier. The pair
fails the 20% length constraint. Neither document counts toward holdout
evidence. This profile has no independent security or handset approval.

### One-paragraph drawing replies

The [drawing reference](brief_drawing_reference.py) is a host experiment
using only public calibration inputs. It uses the same compact frame and
eight source bindings. Its profile is
`3b17a88677e00af455b1f3a03595758a9ffb46cf81c727bbdcdfcc02d2d948ec`.
The model sees the final situation and question with a request to start
with a drawing technique, explain it with an example and keep the reply
to one paragraph of about 100 to 120 Chinese characters. This is a prompt
target. Short answers are never padded.

Both directions apply the original context filters before admitting a
candidate. If the situation and question mention a recognized drawing
medium, any recognized medium in the growing reply must belong to that
set. The check uses the visible text including the proposed token, so
word boundaries can cross tokens. A trailing 水彩 is allowed to continue
as 水彩笔 when the latter is the only declared medium. A stop after 水彩
alone cannot complete a sentence. The vocabulary includes aliases for
colour pencils and oil paints. The filter also excludes line breaks,
fullwidth parentheses and two explicit count expressions. The prompt,
terms, aliases and exclusions are bound to the new profile. The receiver
never guesses which predictor was used.

Replaying the original sixth question on Windows Qwen3-0.6B with the
original prompt reproduced the recorded path through the eighth decision.
The token 粉 (99742) would complete 水粉 after 水. The new guard alone
removed it from that row and retained 24 alternatives. This comparison
isolates the guard. It does not recover the old carrier with new rules.
Unrecognized terms and indirect contradictions still require human
review. The earlier samples remain rejected.

Two preliminary runs explain the length and paragraph choices. A request
for 70 to 90 characters exhausted all eight sections in 305 predictions
without carrying the full 25-byte public message. The ordinary control
had 438 reply characters and substituted oil paint for watercolour.
The longer prompt without the paragraph filter stopped after 67 predictions.
A replay with the same public fixture confirmed a model stop after an
extra parenthesized word count. The incomplete ending was rejected.

With the one-paragraph filter and fresh public test randomness, the
Qwen3-0.6B sender exhausted eight sections in 388 predictions (233.2 s).
There was no carrier to authenticate. At the same prompt, all eight
ordinary top-24 controls stopped naturally with seed 1301 per question.
The 416 answer tokens produced 589 characters. A pencil answer mentioned
ink marks. The sender now flags possible ink substitutions for review
without changing the prediction rows. The reference tests with synthetic
predictions cover the three envelope sizes and wrong-profile rejection.
They do not establish real-model capacity. None of these calibration
attempts counts towards the paired corpus.

### Measuring capacity on a public path

The [host counter](rolling_capacity.py) receives the visible section,
block index, candidate count, selected frequency and completion decision
after each interval update. It keeps only aggregate counters. At a section
transition, the next token belongs to the new section even if it continues
the previous block. An explicit model stop contributes no token. A forced
token narrows no interval. Completing the final sentence after the last
block carries no bits and is excluded.

For a selected frequency `w`, the interval shrinks by a factor of
`w / 65536`. The counter sums `log2(65536 / w)` for the realized path.
Only the exact integer boundary check completes a block. For each
completed block, any shrinkage beyond its target is spent at the boundary
and does not transfer to the next block. For unresolved blocks the report
sums the remaining positive difference between target and shrinkage.
This is a lower bound on further shrinkage along that path. A narrow
interval can still straddle a boundary. It is neither a count of recoverable
secret bits nor a prediction for a new message. Floating point values
in this report never influence prediction, token choice or authentication.

Both compact public experiments required 840 bits (16 salt bytes, one
length byte and 88 authenticated bytes). The earlier frozen drawing
vector used 401 interval tokens and one final sentence token. It spent
13.56 of its 853.56 bits at block boundaries. The instrumented sender
reconstructed exactly the same bytes after independent Rust and JVM
authentication.

Replaying the unsuccessful one-paragraph fixture with its original
public salt and authenticated test frame produced the same 388 model
decisions, including eight natural stops. None of the 380 selected
tokens was forced. The sections supplied 73.95, 62.80, 72.87, 115.28,
98.67, 95.88, 154.13 and 106.78 bits respectively. Completed blocks
accounted for 744 bits plus 17.69 bits of boundary overhead. Only six
tokens were available for the final 96-bit block. They supplied 18.66
bits, leaving at least 77.34 bits of shrinkage. Even all 780.35 bits
of this path would fall short of 840. The partial text preserved the
watercolour medium but recommended the pasted-on reflections and paper
texture the questions sought to avoid. It is ineligible on both grounds.

### Botanical drawing vector and two controls

The [public botanical trace](fixtures/compact-botanical-v1.json) exercises
the same one-paragraph profile on eight new questions about plants.
The openings include a name, issue number, date and URL. No facts from
the failed drawing sample were edited to create a pass. A Windows CPU
run with the pinned Qwen3-0.6B model made 451 predictions in 277.5 s.
The 433 interval tokens supplied 859.40 bits, including 19.40 bits at
block boundaries. The resulting public transport vector is 3,331 UTF-8
bytes. A fresh reader with only the visible document, reviewed model,
profile and public test credential regenerated 457 rows including four
natural stops. It recovered all 25 public bytes. Rust and JVM independently
opened the 88-byte frame and the recorded rows rebuilt the exact text.
On an offline API 29 x86_64 emulator the
[Android reference probe](reference/README.md#one-paragraph-botanical-questions-on-android)
matched all 457 predictions and four stops. The host JVM checked the
recovered bytes and rejected the wrong credential, binding and tag.
The static Android ARM64 reference executable under CPU emulation
recomputed all eight sections from the visible document. Its trace,
envelope and payload digests matched the x86_64 run. The four isolated
workers used the same public model and replayed two sections each.
Physical ARM64 interoperability remains unverified.

The [two controls](fixtures/botanical-controls-v1.json) use the same
openings, model, prompt and seed 1301 per question, without a payload.
The ordinary control samples from the top 24 ranked entries. The rewrite
samples after the profile's token filters. Both stop naturally. The
carrier, ordinary control and rewrite have 577, 630 and 635 answer
characters respectively. Both controls meet the 20% length tolerance.

This is a negative calibration case. In section four the reply suggests
dark ink for a pencil sketch. Section two also gives questionable shadow
directions for light from the upper left. The sender review now includes
references to dark and pale ink, which can also describe an appearance.
It flags the fourth reply. The ordinary control has potential medium
changes in sections one, two and six. The rewrite passes the lexical
check only. This triple provides no holdout or independent human evidence.

### Drawing study with an explicit light placement

The [public drawing study](drawing_study_reference.py) keeps the compact
frame and the original sources. It uses a separate experimental profile
`f85960f81141cae5dc1c5119eefcba5a71fcaf20a3cf8f93f25c5c80ffaeba03`.
The final visible situation and question determine the model prompt.
When the last clause states a light source at one of four corners and
the question names both highlight and cast shadow, the prompt specifies
a drawing exercise with the highlight toward that corner and the shadow
toward the opposite corner. This is a composition convention for these
exercises. It does not model light transport.

Both sides apply the prior drawing filter and check the growing reply
before assigning intervals. They exclude adjacent repetitions of two to
six Han characters and the character 墨 when the prompt names a recognized
medium without that character. For the placement exercise, the filter
also excludes conflicting corner names, central positions and symmetric
placements after the relevant subject. The sender separately checks
that the reply states both placements and flags possible negations.
These lexical restrictions can withhold valid comparisons and miss
indirect contradictions. They do not change the older profiles.

With the original prompts and frozen Windows Qwen3-0.6B weights, replay
of the old second and fourth answers reproduced the original rows at
decisions 23 and 22 respectively. Applying just the new filter removed
tokens 99488 and 101241, leaving 24 alternatives in each row. This
isolates the effect of the filter from the changed prompt and binding.

The [frozen public documents](fixtures/drawing-study-controls-v1.json)
reuse the botanical questions for calibration. The Windows Qwen3-0.6B
sender made 460 predictions in 306.4 s. It used 441 interval tokens
for 840 bits with 32.60 bits of boundary overhead. The 3,361-byte
document and its two controls contain 587, 613 and 636 reply characters.
Both controls used the same per-question prompt and seed 1301. The
ordinary control sampled the top 24 ranked entries and the rewrite
sampled the conditioned distribution. Both reached eight natural stops.

A fresh Windows reader reconstructed 468 rows including five stops from
the visible text and matching public profile. The trace SHA-256 was
`d1a535b9a4291ad5eac5d765ef7fbba6448271db1b649bf33587a3306fdb9153`.
Rust and JVM recovered the 25 public bytes from the same 88-byte envelope.
The recorded rows reconstructed the exact carrier. A wrong root and
the prior profile failed before authentication. This run has no Android
or physical device result.

The second reply states the intended corners. The initial automatic
checks missed 铅油 in the first reply, 铅坠笔法 in the third and a
brush in the fourth pencil drawing. The sender now flags unfamiliar
compounds containing 铅 and possible changes to a brush in pencil-only
exercises. This can also flag legitimate terms such as a colour name.
The rewrite triggers the pencil check in its first reply. The ordinary
control changes the medium in two replies. All three are withheld.
This calibration adds zero independent cases to the quality evaluation.

### Review of selected subjects before generating later replies

For the drawing study, the sender can require literal terms from a visible
situation or question in its own reply. The optional `required_terms`
tuple has one tuple per section in document order. An empty inner tuple
leaves that section without selected terms. Each selection must be a
distinct sequence of at least two Han characters in that section's
prompt. The sender checks the selections before sealing. Titles, earlier
metadata and terms in other sections cannot supply a selection.

After checking that a section has a canonical tokenization and a complete
ending, the sender reviews the visible answer before predicting another
section. A missing term or a direct negation such as 没有 followed by the
term ends the attempt. The sender also checks the drawing tools and light
directions. For a named object on a surface, a highlight explicitly placed
on a different object requires review. Its shadow may fall on the surface.
These checks can flag synonyms and miss indirect contradictions. Final
document checks still cover the whole source and cross-section repetition.
Selections never enter the prompt, interval mapping or receiver. They only
reject candidates. There is no automatic retry or partial carrier.

The [regression tests](test_drawing_study_reference.py) select 17 terms
across the eight public exercises. The frozen drawing carrier omits 月季,
紫葡萄 and 银杏叶 in replies 1, 5 and 8. On Windows the live reference
Qwen3-0.6B sender reproduced the first reply and stopped after 61 predictions
instead of continuing through all 460. It used the existing authenticated
public sample. No new envelope or model profile was created.

For comparison, the same eight situation and question pairs and drawing
instructions ran on three Qwen3 Q4_K_M models with ordinary CPU sampling.
Each prompt started with seed 1301 and was repeated with seed 1302. The
llama.cpp sampler applied top-k 24 and temperature 1, with a 512-token
limit. All 48 replies reached a natural stop. These runs used ordinary
model inference, separate from the fixed reference probability rows.

| Model | Seed | Reply characters | Replies missing a selected term | Replies flagged by any per-reply drawing check |
| --- | ---: | ---: | ---: | ---: |
| 0.6B | 1301 | 553 | 2 | 3 |
| 1.7B | 1301 | 1,342 | 0 | 3 |
| 4B | 1301 | 791 | 2 | 4 |
| 0.6B | 1302 | 623 | 2 | 2 |
| 1.7B | 1302 | 1,258 | 0 | 1 |
| 4B | 1302 | 783 | 2 | 2 |

These counts include false positives. For instance the frozen duration
rule matched 四周 in a description of branches extending in all directions.
The 1.7B replies kept the selected terms but one added ink and another
placed a water drop's highlight on the leaf. Selections were made after
seeing the first run. The second run reused the same questions and
informed the highlight check. These are calibration observations only.
No independent cases, human ratings or larger-model transport results
can be inferred.

### Fictional landscape exercise

The [host reference](landscape_reference.py) uses compact profile
`99feddd71e13effcbce2a22d5d6f32fcfd6b25014d851a7ec17f3b776da4b347`.
It asks for fictional scenery to reduce the risk of inventing practical
advice. The last scene sentence of each of the eight visible openings
names a single subject in Chinese double quotes. The subject has two to
eight Han characters and must be absent from the other seven prompt
pairs. Both sides validate these constraints before model inference.
The prompt contains only that scene and its question under the fixed
writing instruction. The complete source, including titles, earlier
facts and links, remains bound to the authenticated envelope.

The predictor excludes paragraph breaks, Chinese parentheses and double
quotes, word count notes and two common introductions to writing advice.
The sender also checks for a missing subject, possible negation,
another section's subject and repeated clauses of at least six contiguous
Han characters. These literal checks can miss paraphrases and can flag
legitimate repetitions. Only the sender applies editorial review.
The receiver needs no external subject list or sender review state.
The corpus audit compares the actual prompt pairs across splits, so
renaming a title or changing the publication date cannot create a new
independent example.

One Windows CPU Qwen3-0.6B run exhausted all eight sections after
322 interval tokens. Only 352 of the required 840 bits were in complete
blocks. The sum of interval information was 442.82 bits, which includes
boundary overhead and an incomplete block. No carrier was returned for
the 25-byte public payload and 88-byte envelope. There was no receiver
run, padding or second salt for this attempt.

The [public controls](fixtures/landscape-controls-v1.json) used the
same openings, style and seed 1301 per prompt. Ordinary top-24 sampling
and sampling from the conditioned rows both reached eight natural stops,
with 387 and 380 reply characters respectively. Both omitted the exact
sixth subject 竹林 while mentioning bamboo shadows. The ordinary control
also placed rain on the underside of the leaf. The literal check alone
cannot distinguish a plausible paraphrase from a changed fact. This
experiment contributes zero matched cases to the quality evaluation.

### Landscape replies with a visible first sentence

The [host study](landscape_lead_reference.py) reuses the eight fictional
scenes and their questions. An author supplies a short first sentence for
each reply that includes the quoted subject. The sender checks these
sentences together before sealing the public sample. The model receives
the visible scene, question and first sentence under a fixed instruction
requesting another 150 to 200 characters of scenery. The new host profile
is `86d478bf8b903f007581685f96cae45ad1230128642afc353a9e899c3f3d886b`.

The first full stop in each reply separates the authored sentence from
the generated text. Both sides require an exact token boundary there.
The existing authenticated opening covers the sentence, including its
punctuation. Only the continuation contributes capacity. The reader
reconstructs all eight prompts from the document itself. It needs no
separate list of first sentences, subjects or original questions.
The sender also checks the complete replies for repetitions and changes
to the subject. A literal match in a fixed sentence cannot establish that
the continuation addresses the question.

One Windows Qwen3-0.6B Q4_K_M attempt with a fresh salt completed
840 bits in 456 interval tokens (864.68 bits of interval information).
The eight replies contained 173 authored and 588 generated characters.
The sender took 401.4 seconds. In a separate process the four-worker
host probe and JVM checker recovered the 25 public bytes in 108.2
seconds and rejected the wrong phrase, modified binding and modified
tag. The timings include other concurrent work on the host.

The [rejected sample](fixtures/landscape-lead-rejected-v1.txt) kept all
eight literal subjects. It still described a submerged stone moving in
the wind and introduced rice in the wheat scene. Sender review now flags
an additional crop when a prompt mentioning wheat or rice names only
one of them. This heuristic may flag legitimate comparisons and misses
the implausible stone movement. It changes no receiver probabilities.

Ordinary top-24 sampling with seed 1301 per prompt produced 814
continuation characters after the same 173 authored characters. All
eight replies ended naturally. The review rejected the document for
an extra paragraph and flagged reeds from another prompt in the stream
scene. Measure checks also flagged ordinary descriptive phrases.
These reused prompts supply no independent evaluation cases. Neither
document qualifies for product use or a new device acceptance vector.

### Ordinary wording choices under changed evidence

The [public wording screen](mandarin_choice_probe.py) tests how much of
a proposed Mandarin reply the model can supply reliably before attempting
interval encoding. Eight new editing questions each have two mutually
exclusive options. For example, the reader has either opened an attachment
or searched the mailbox without finding it. For each question the screen
swaps the two options, changes the situation to favor the opposite answer,
then tests both orders again. Each variant keeps four correct options in
each position. The original name, issue number, date and link stay in the
visible openings outside the model prompt.

On a host, iterate over `prompts()` with a fresh context for each prompt.
The text already includes the Qwen3 chat delimiters. Supply all 32 records
to `assess()` in that order, including failures to follow instructions.
Use the three integers returned as the key in a JSON array named `key`,
the lowercase SHA-256 of the UTF-8 prompt as `sha256`, the unedited reply
as `answer` and `eos` or `limit` as `stop`. A missing or misaligned reply
invalidates the run. The screen has no credential, model profile selection
or payload input.

The literal check requires a natural stop, one paragraph and the expected
phrase in Chinese double quotes at the start. Both exact alternatives
must appear in those quotes, with no other quoted terms. The screen also
reports whether the words occur anywhere, regardless of punctuation.
The existing public situation and question checks apply separately to
each assembled document. None of these checks verifies the explanation.
For example, a reply can open by quoting the option it goes on to reject.

The Windows CPU run used the reviewed Qwen3 Q4_K_M files in increasing
download size, four threads, no flash attention and a 2,048-token context.
Each request used seed 1301, top 24, temperature 1 and a 512-token output
limit. All 96 replies stopped naturally.

| Model | Both terms present | Exact Chinese quotes | All literal checks | Intended choice | Opposite choice | Conflicting or unclear |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 0.6B | 21 | 4 | 4 | 12 | 11 | 9 |
| 1.7B | 29 | 0 | 0 | 19 | 11 | 2 |
| 4B | 32 | 15 | 8 | 23 | 9 | 0 |

The last three columns are a single unblinded assistant assessment of
the recommendation in the whole reply. Clear paraphrases count in the
direction selected. Explicit endorsement of both conflicting options or
no identifiable selection counts as unresolved. A recommendation of the
wrong option still counts as opposite when its explanation repeats the
right facts. This assessment does not establish the quality of the reasons.

The 1.7B model frequently used straight quotation marks. In the 4B
computer repair example, reversing the order changed the recommendation
to 全部停用 even though the answer said that some computers remained
available. All three models missed at least one of the four variants of
every scenario. No complete document passed the existing surface checks.
These are ordinary calibration replies to related prompts. They supply no
matched carrier pairs, independent ratings or evidence of channel capacity.
Do not use term presence or the first quoted phrase to certify a choice.

### Separating drawing details from a fixed lighting exercise

The [drawing screen](drawing_detail_probe.py) uses eight public questions,
four light directions and four drawing media. The first arm asks where
to put the highlight and shadow as well as how to draw a detail. The
other arms keep the same final question about the detail. Their identical
visible setup states the author's chosen medium, light, object, highlight
and cast shadow. Opposite quadrants are a convention for these exercises.

Run each string from `prompts()` in a fresh Qwen3 chat context using
the delimiters already included. For each model, call `assess()` on
all 40 ordered records. Include the returned mode and section number as
a two-element JSON array in `key`, the UTF-8 prompt digest in `sha256`,
the unedited `answer` and `stop` set to `eos` or `limit`. Missing records,
changed prompts and reordered replies invalidate the comparison.

The first four arms used ordinary Windows CPU sampling with Q4_K_M,
four threads, flash attention off, a 2,048-token context, seed 1301,
top 24, temperature 1 and a limit of 512 generated tokens. The final
arm used the same settings after inspection of the earlier 0.6B results.
All 120 replies ended naturally. Each table cell reports the number of
replies mentioning the selected subject, a lighting term and a possible
medium change, in that order. There are eight replies per cell. Lighting
terms include 高光, 投影, 光源, 光照 and the four diagonal directions.
The medium checks were refined using these samples.

| Prompt | 0.6B | 1.7B | 4B |
| --- | --- | --- | --- |
| Open question with placement hint | 8 / 8 / 0 | 8 / 8 / 2 | 8 / 8 / 0 |
| Fixed setup and detail question | 8 / 8 / 1 | 8 / 8 / 1 | 6 / 6 / 1 |
| Same setup with detail instruction | 8 / 8 / 0 | 8 / 8 / 0 | 8 / 6 / 0 |
| Detail instruction and question only | 8 / 3 / 1 | 8 / 2 / 0 | 8 / 0 / 1 |
| Follow-up adding just the medium | 8 / 2 / 0 | 8 / 0 / 2 | 8 / 0 / 0 |

The [drawing study sender](drawing_study_reference.py) checks the explicit
setup in the final situation sentence before sealing or inference. It
requires the subject to occur in both the description and question and
checks both directions. After each reply it flags possible repositioning
and new pens, paint or brushes in dry-media exercises. A bare restatement
of the assigned direction is allowed. These are sender reviews only.
The existing predictor and receiver remain unchanged. The alternative
prompts above are confined to ordinary generation.

Before the changes seven of the fifteen documents passed the sender's
text checks. Three passed after review. The 0.6B pen substitution in the
charcoal scene and thick paint in the pencil scene now fail. The checks
can also flag legitimate wording such as 水彩笔触 when using watercolour.
In the follow-up the 0.6B model stopped suggesting thick paint but still
replaced the kettle's reflection with ripples on water. Its document passed
the text checks. The 4B open-question document also passed but assigned
red skin to grapes whose colour was unspecified. These observations do
not establish semantic accuracy or independent naturalness ratings.
No new interval profile, encrypted sample or qualifying corpus pair was
produced.

Before integration, reject token sequences that fail byte-exact round trips
and evaluate at least 1,000
independent covers and paired ordinary controls per enabled language. Measure
preservation of facts, numbers, names, links and frozen spans. Keep the mode
unavailable until the existing naturalness, security and real-device gates pass.
