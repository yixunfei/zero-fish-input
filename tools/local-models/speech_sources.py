"""Stage only the reviewed offline speech readers. All network I/O belongs to prepare-native."""
import json
from pathlib import Path
import shutil
import tarfile
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
ONNX = "330609dab49be6ee8b30702918ca7abbbad1286a"
EIGEN = "1d8b82b0740839c0de7f1242a3585e3390ff5f33"


def change(file, start, end, replacement):
    text = file.read_text(encoding="utf-8")
    first = text.index(start)
    last = text.index(end, first)
    text = "// Modified by ZeroInput for isolated CPU dictation.\n" + text[:first] + replacement + text[last:]
    file.write_text(text, encoding="utf-8", newline="\n")


def prepare_onnx(root, obtain):
    source = obtain("sherpa-onnx-1.13.3.tar.gz", f"https://codeload.github.com/k2-fsa/sherpa-onnx/tar.gz/{ONNX}",
                    9798677, "83e3671094fc191e501b557739230895c919e51a63196f8dfa30183af52b921d")
    with tarfile.open(source) as data:
        for member in data:
            if member.isfile() and member.name.startswith(f"sherpa-onnx-{ONNX}/sherpa-onnx/csrc/"):
                member.name = member.name.split("/", 1)[1]
                data.extract(member, root, filter="data")
    src = root / "sherpa-onnx/csrc"
    # Do not bring command-line termination, diagnostics, external FST rules,
    # homophone dictionaries or the general model factory into the IME.
    change(src / "macros.h", "#if __ANDROID_API__ >= 8", "// Read an integer",
           '#include <stdexcept>\n#define SHERPA_ONNX_LOGE(...) ((void)0)\n'
           '#define SHERPA_ONNX_EXIT(code) throw std::runtime_error("Model unavailable")\n\n')
    change(src / "file-utils.cc", "    __android_log_print(ANDROID_LOG_FATAL", "    SHERPA_ONNX_EXIT(-1);", "")
    base = src / "offline-recognizer-impl.h"
    change(base, '#include "kaldifst/', '#include "sherpa-onnx/csrc/homophone-replacer.h"', "")
    change(base, "  // for inverse text normalization", "};", "")
    # The chosen model needs 7 complete frames. Never let a short input reach std::copy.
    change(src / "offline-recognizer-sense-voice-impl.h", "    int32_t out_num_frames =",
           "    int32_t out_feat_dim =",
           "    if (in_num_frames < lfr_window_size) SHERPA_ONNX_EXIT(-1);\n"
           "    int32_t out_num_frames = (in_num_frames - lfr_window_size) / lfr_window_shift + 1;\n")
    change(src / "ort-env.h", "  return Ort::Env(ORT_LOGGING_LEVEL_ERROR);", "#endif",
           "  return Ort::Env(ORT_LOGGING_LEVEL_FATAL);\n")
    eigen = obtain("eigen.zip", f"https://codeload.github.com/eigen-mirror/eigen/zip/{EIGEN}",
                   4075744, "6a60d76351f97132669daeeb721d6bf14b008101883ad2d687a3201c5c461eb0")
    with zipfile.ZipFile(eigen) as data:
        for member in data.infolist():
            if not member.is_dir() and member.filename.startswith(f"eigen-{EIGEN}/Eigen/"):
                relative = Path(member.filename.split("/", 1)[1])
                if relative.is_absolute() or ".." in relative.parts:
                    raise ValueError("Unexpected Eigen path")
                target = root / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(data.read(member))


def prepare_runtime(root, verify):
    lock = json.loads((HERE.parent / "onnxruntime/runtime.lock.json").read_text(encoding="utf-8"))
    version = lock["version"]
    aar = (ROOT / "build/onnx-maven/dev/zeroinput/onnxruntime-reduced" / version /
           f"onnxruntime-reduced-{version}.aar")
    if not aar.is_file() or not verify(aar, {"bytes": aar.stat().st_size, "sha256": lock["aar"]}):
        raise ValueError("Prepare the locked reduced ONNX Runtime first")
    with zipfile.ZipFile(aar) as data:
        for name in data.namelist():
            if name.startswith("headers/") or name.endswith("/libonnxruntime.so"):
                data.extract(name, root)


def prepare_vox(root, obtain, specs):
    for abi, (size, digest) in specs.items():
        prefix = f"VoxNexus-sherpa-mnn-v0.1.1-android-{abi}"
        url = f"https://github.com/VoxNexusAI/VoxNexus-sherpa-mnn/releases/download/v0.1.1/{prefix}.tar.gz"
        source = obtain(prefix + ".tar.gz", url, size, digest)
        with tarfile.open(source) as data:
            for name in ("include/sherpa-mnn/c-api/c-api.h", "lib/libMNN.so", "lib/libsherpa-mnn-c-api.so"):
                member = data.getmember(prefix + "/" + name)
                if not member.isfile():
                    raise ValueError("Unexpected SDK entry")
                file = root / "vox" / abi / name
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_bytes(data.extractfile(member).read())


def prepare_speech(destination, obtain, verify, vox):
    specs = json.loads((HERE / "speech-sources.lock.json").read_text(encoding="utf-8"))
    with tempfile.TemporaryDirectory(dir=destination) as directory:
        stage = Path(directory)
        root = stage / "speech"
        root.mkdir()
        prepare_runtime(root, verify)
        prepare_onnx(root, obtain)
        revision = specs["tiny"]["revision"]
        for name, (size, digest) in specs["tiny"]["files"].items():
            url = f"https://raw.githubusercontent.com/dkaraush/tinyasr/{revision}/{name}"
            source = obtain("tiny-" + name.replace("/", "-"), url, size, digest)
            path = root / "tinyasr" / name
            path.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, path)
        if vox:
            prepare_vox(root, obtain, specs["vox"])
        output = destination / "speech"
        if output.exists():
            shutil.rmtree(output)
        shutil.move(root, output)
