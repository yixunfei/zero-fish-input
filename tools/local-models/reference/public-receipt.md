# Independent receipt of public compact answers

This is the test contract for the existing Mandarin context profile of
[compact answers](../compact_answer_reference.py). It is a restricted
experiment using public synthetic bytes and disposable public credentials.
It does not allocate a new wire version or enable a keyboard format.

## Inputs and reconstruction

Select profile `675015319060bc24ba257b155e4178218bd8f1f5a0954ebed1eab750a6eefc8c`
explicitly on both ends. Recompute it with `compact.CONTEXT_PROFILE` at build
time. Use the single Qwen3-0.6B Q4_K_M file, embedded vocabulary, pinned
llama.cpp source, fixed CPU kernels and single-worker path in the
[build instructions](README.md#build). The [probe](context-probe.cpp)
uses a 2048-token context, F32 caches and no flash attention. Verify the
model length and SHA-256 on each side. Check the trusted executable
separately per ABI. The legacy profile hash alone cannot attest the
runtime, build flags or Java port. Reject any mismatch. No automatic
profile search, normalization, terminal marker or correction.

The receiver needs only the exact UTF-8 document and the test passphrase
with this installation. Reject malformed UTF-8, CR, NUL, more than 16384
bytes or 8192 UTF-16 units. Split before each following `## ` on two LF.
Require eight sections, each with a distinct heading beginning with
`## `, one LF, a single opening paragraph, two LF and a nonempty answer.
Titles have at most 32 characters matching the existing Mandarin title
grammar. Limit paragraphs to 1024 UTF-8 bytes, excluding Unicode category
C and the reserved role fragments. Limit replies to 6000 UTF-8 bytes
and reject an initial LF.
Bind all eight ordered openings including the heading. The paragraph
ends in a situation ending in 。 and a distinct question ending in ？
(at most 64 and 96 characters respectively). Earlier visible facts can
include times or links. Only these final two sentences enter the prompt.
The test author supplies all openings. There are no private cut positions.

Reconstruct the [prompt](../context_question_reference.py) with trusted
role delimiters, ordinary tokenization of the fixed style and visible
situation plus question, and no conversation history. Reset per section.
For each step predict from this context and prior visible answer tokens.
The model never takes the payload, mapping state, credential or frame.
Round finite logits of magnitude at most 1024 to sixteenths with lround.
Stop when the best end score ties or beats the best non-control candidate.
Rank the first 64 ordinary choices by descending rounded score then ID.
Keep at most 24 complete UTF-8 pieces passing the existing Mandarin
filters and exact incremental retokenization of opening, two LF and
answer. Fail on an empty row. Use the pinned exponential table on
differences from the best survivor, reserve one unit per token and divide
the remaining 65536 minus row size proportionally, largest remainder
first with lower ID first on ties. A singleton consumes no information.

## State and budgets

1. Generate a fresh 16-byte public salt. Encode it in ID order. Recover
   it first, then derive the mapping root with Argon2id STANDARD (65536
   KiB, three iterations) on the exact ASCII test passphrase and salt.
   Extract with HMAC-SHA-256 keyed by that salt. Expand one block over
   `ZeroInput model intervals v1`, NUL, profile bytes and byte 1.
2. In subsequent blocks order by unsigned HMAC-SHA-256 of
   `ZeroInput token interval v1`, NUL, layer byte, zero-based step and
   token ID (both big-endian u32), then ID. Layer 1 carries one unsigned
   length byte. Layers 2 through 9 carry the complete compact envelope.
   For 1–28, 29–92 and 93–156 payload bytes require respectively 88,
   152 and 216 envelope bytes (840, 1352 and 1864 total bits).
   Partition as 1,13,13,13,12,12,12,12 plus 0, 8 or 16 per part.
3. Use [CompactSevenReview](../../themed-verse/CompactSevenReview.java)
   suite 2 unchanged. Its binding is SHA-256 over
   `ZeroInput compact public answer binding v1`, NUL, profile, outer salt,
   `ZeroInput public section openings v2`, NUL, byte 8, the **binding**
   bytes 7,23,22,22,22,22,22,22 and each opening prefixed by its big-endian
   u32 byte length. Header 1,2 precedes an independent random 16-byte
   Argon2id salt and 24-byte nonce. The existing root, HKDF, XChaCha20
   authenticated encryption and random padded length frame apply.
   No inner field is needed to decode the outer mapping.
4. Start each block at [0,1). For an unsigned big-endian value x of b
   bits the point is (2x+1)/2^(b+1). Track lower numerator L = 0 and
   width W = 1, denominator 65536^n after n tokens. A child with
   cumulative start s and mass m maps (L,W) to (65536L+sW,mW).
   Select the child containing the point, excluding its right endpoint.
   Use exact unbounded integers with the step limit below. Stop at the first interval
   contained in one value bin. Check midpoint membership on receipt.
   Limit each block to 2048 steps. At a sentence end advance when the
   corresponding part has finished, at 448 tokens or on model stop.
   Reject a premature stop, exhausted sections or over 512 tokens per
   answer. Finish the last sentence with up to 64 highest-mass non-LF-ending
   choices, lower ID first. Require the exact tail and end of input.
5. Independently render and retokenize the complete visible sections,
   replay receiver rows in batches of 32, check all transitions and authenticate
   before returning a single result. The nested midpoint check, exact
   rendering, earliest stop and deterministic tail jointly validate
   generated bytes without a circular dependency on future ciphertext.

The [sender timing comparison](README.md#previously-unseen-public-messages)
may reuse this operation's unpermuted prediction rows after matching the
entire retokenized path. It cannot validate a second inference path locally.
This option never affects the receiver or the wire.

## Prediction agreement

The external judge compares SHA-256 digests computed independently by each
role over every emitted answer token, including the canonical tail. For
each token hash a zero-based section byte and candidate count byte, then
each candidate ID and inclusive cumulative mass in ascending ID order,
both big-endian u32. Use the full public distribution before keyed
reordering. The last mass must be 65536. Exclude model stops and unused
lookahead rows, which emit no token. Stop and boundary rules are checked
separately during interval recovery.

Only a successful public process returns this measurement on its diagnostic
pipe. The judge keeps it in memory and reports equality. Neither role
receives the other digest. This check can detect computation differences
even when the selected tokens still recover the same bytes. It has no
role in authentication, profile selection or the visible carrier.

## Short prompt variant

The isolated short profile is
`1007913659c526fda92d10fecfae2b222da7a2fd1173bf554f9843007f9b2d72`.
It replaces only the system style with `用一段中文给出具体建议和理由，不加标题。`.
The eight situations and questions, model, integer row rules, termination
and size limits are unchanged. The reference tokenizer takes 13 tokens
for this style and 68 for the original, saving 440 prompt tokens in
each full pass over the eight sections.

Compute SHA-256 over the ASCII label `ZeroInput compact public short prompt v1`,
NUL, the original 32-byte context profile, the 32-byte model digest and
the following six UTF-8 fields joined by NUL with no trailing delimiter.
Use the trusted system delimiter, exact short style, trusted user and
assistant delimiters from [context](../context_question_reference.py),
the llama directory from the [source lock](../native-sources.lock.json)
and `cpu-fixed-f32-ctx2048-batch32-thread1`. The build checks the
result against the pinned ID. Mapping and authenticated binding both
use this new ID. Only one ID is compiled into each test role. Selection
is out of band. The old vectors retain their original ID and prompt.

The shorter instruction omits advice about preserving details. Evaluate
invented facts and other wording defects separately from transport cost.

For timed short trials the CPU probe can retain the fixed instruction
within one document. Before the first prediction, `F` declares exactly
the trusted system delimiter, short style and trusted user delimiter
(21 tokens here, bounded at 32). The first section starts empty. Every
later section must match those tokens. Remove the entire suffix, verify
the remaining position range and preserve absolute batch boundaries.
No question, answer or generated row is reused across sections. Refuse
a second declaration, a different prefix or a request for a retained
logit. This optimization changes no profile field and is off by default.
Require the [cold comparisons](README.md#public-question-groups-and-instruction-reuse)
and independent recovery before counting a result.

## Per-section public trial

Select this experimental profile explicitly on both sides. Its ID is
`f49655fa2d3ea922d25d6c0c8de246099bbb769a0748759404f5348d61c6f1f2`.
[The build](art/prepare.py) hashes the ASCII label
`ZeroInput public section allocations v2`, NUL, the 32-byte short profile
and the exact ASCII rule string in `sectioned_profile()`. Both mapping
and authentication use the new ID. The prompt, opening grammar, envelope
and partition sizes above stay the same.

Start the salt, length and first part in section one. Each successive
section is responsible for the next part. Apply these boundary rules
in place of the 448-token transition and last-only completion rule.

* After completing the part assigned to the current section, close the
  sentence at the first ending from `.!?。！？`. If needed, append up to
  64 highest-mass non-LF-ending choices, breaking ties by lower ID.
  These tokens carry no further data. Start the next part in the next
  section. Require the exact continuation and no extra text at each end.
* While a block is unfinished, advance only if the model predicts a stop
  at a sentence ending. Continue the same interval and step count in the
  next section. Finish outstanding parts before closing that section.
  The receiver independently checks for that stop. Punctuation alone
  cannot authorize moving an unfinished block.
* Reject a mid-sentence stop, exhausted budget, missing section or data
  left after the eighth answer. Keep the 512-token limit per reply,
  2,048 steps per block and the 120-second workspace deadline per role.
  No alternate profile, extra message or retry is available on failure.

## Failure and review boundaries

A cancelled, late, invalid or incomplete send has no output. A damaged
document, wrong credential, missing resource, invalid frame, extra text
or failed authentication must never return any partial payload. Record
resource failures separately from correctness failures in the harness.
Keep the external expected bytes out of the reader process. The frozen
[regression digests](../context_trace.py) apply only to the older fixture
tests. They cannot authorize or identify an unseen document.

This harness assumes trusted binaries and isolated test devices. Public
data in process memory, pipes and test directories is unsuitable for
secrets. Length buckets, headings and wording can be recognizable.
Visible prose can introduce false claims. Model drift, channel edits,
resource exhaustion and offline password guessing remain risks. Neither
this profile nor successful test receipt establishes product security,
naturalness, device eligibility or compliance with the 120-second
workspace deadline. Independent review and approval remain required.
