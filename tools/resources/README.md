# Optional public resources

Two APK contents are supported with the same application ID and runtime:

- `-PresourceBundle=full` (default): all Wanxiang core tables and Mini INT8.
- `-PresourceBundle=lite`: all Wanxiang core tables; Mini, LTS and handwriting download on explicit user request.

LTS grammar and handwriting download only after explicit user request. Reviewed Emoji
WebP artwork remains bundled for offline display. The reduced ONNX runtime remains
bundled in both; only reviewed public data is optional.
No native library, script or executable is downloaded. All installed features run offline.

## Compare the two Debug APKs

Run `./tools/package-resource-variants.ps1 -Abi x86_64` from the repository
root for an x86_64 emulator. For an ARM device, choose `arm64-v8a` or
`armeabi-v7a` to match its architecture. The script prints both APK paths
under `build/delivery/full/` and `build/delivery/lite/`. Each has a matching
`.sha256` file.

The script checks the resources, native architecture, Debug package identity
and signature of both copies before replacing either delivery. If a build or
check fails, the previous pair stays in place. Both APKs use the same package
name, so installing one replaces the other. Use `-ApkPath` with the
[device test script](../test-input-experience.ps1) to test each copy.

## Prepare and publish

From the repository root:

```powershell
python tools/resources/prepare-mini.py
python tools/resources/prepare.py
python tools/resources/publish.py
```

Preparation verifies source files and writes deterministic ZIP files under ignored
`build/public-resources/`. Review and commit `tools/resources/catalog.json` before
publishing. The publisher uses explicitly supplied `GH_TOKEN` or `GITHUB_TOKEN`
without displaying credentials. It uploads immutable content-versioned
Releases, verifies the server digest and never overwrites existing assets.
It does not commit, merge, push code or publish an APK.

For first publication, `prepare-mini.py` downloads only the pinned UER source inputs,
exports/quantizes with the reviewed host tools, and checks the resulting graph and
vocabulary against the already-reviewed catalog. It does not read a resource Release.
Use Python 3.11+ with CPU PyTorch 2.12.0, ONNX 1.19.0, ONNX Runtime 1.26.0,
ml_dtypes 0.5.3 and NumPy 2.2.6. The publication workflow uses CPython 3.11 on
Linux x86_64 in a fresh virtual environment, with every direct/transitive wheel
pinned in `tools/resources/requirements-linux-cpu.txt` and `pip --require-hashes
--only-binary=:all:`. Source distributions and unpinned dependencies are rejected.
Prepare dictionary and handwriting inputs with their existing scripts first.
An altered export or ZIP must fail comparison; review the model and catalog together
before dispatching publication. `fetch-mini.py` is only a convenience for restoring
an already-published resource into a developer checkout, never a publication prerequisite.

The application checks the catalog from this repository's `main` branch only when
requested. Every supported resource has a fixed data contract, version, license,
archive byte length/hash and per-file length/hash. Unsupported file sets fail closed.
Keep older releases available for previously installed versions.

Manual publication accepts a full reviewed commit SHA already reachable from
`main`; moving branches/tags and unrelated commits are rejected. A read-only job
rebuilds and verifies data using the pinned host environment, then uploads data
artifacts. A separate fresh job with repository write permission checks the
commit ancestry again and publishes those hash-verified assets using only the
standard-library publisher. Neither checkout persists Git credentials. Merge a
reviewed catalog before dispatching publication; until assets are available,
download failure leaves the currently installed offline resources unchanged.

## Source attribution and redistribution

- Wanxiang LTS: amzxyz/RIME-LMDG, CC-BY-4.0.
  Source: https://github.com/amzxyz/RIME-LMDG/releases/tag/LTS
  Exact upstream hash and size are in `tools/dictionaries/sources.lock.json`.
- Handwriting image recognition: PaddlePaddle PP-OCRv5 mobile, Apache-2.0,
  model repository revision `ed152b8b495f84de93cda5709d768548a9127622`.
  Source: https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_rec_onnx
  The exported graph and character-table preparation is documented in
  `tools/prepare-handwriting-model.py`.
- Handwriting stroke data: Tegaki 0.3 simplified-light and traditional, LGPL-2.1.
  Source: https://github.com/tegaki/tegaki/releases/tag/v0.3
  Companion source assets include original archives (training XML, models,
  COPYING and build files), transformation scripts and Zinnia algorithm notice.
  Converted feature tables retain the original labels and weights; users can
  rebuild/replace the public data. No private handwriting samples are included.

Resource updates require review of data compatibility, source license, attribution,
hashes and regression results. Weekly dictionary PRs never automatically merge.

Dictionary refresh preserves all sixteen output categories. Fourteen tables track
the pinned `amzxyz/rime-wanxiang-data` commit; lianxiang and renming keep their
reviewed source in the lock's `retainedSources`. New LTS pins use an immutable
asset-ID URL with size and SHA-256 verification. Source resolution is read-only;
failed preparation preserves existing lock/generated data. The weekly job also
regenerates and verifies matching default Rime artifacts before proposing the
update. Run `python -m unittest discover -s tools/dictionaries -p 'test_*.py' -v`
for failure/provenance and disposable-local-remote branch ownership regressions.
See [ADR 0028](../../docs/adr/0028-dictionary-source-split.md).

- Mini INT8 and vocabulary: UER roberta-mini-wwm-chinese-cluecorpussmall,
  revision `5e567169018f5cf84cf1d85a2b391c8d51211eda`, Apache-2.0 under the
  existing reviewed UER licensing basis. Companion sources include attribution,
  export scripts and numerical/quality documentation. Restore reviewed host
  build inputs with `python tools/resources/fetch-mini.py`.
