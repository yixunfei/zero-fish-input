"""Build the local-only VoxNexus test fixture from a pinned public archive and MNN converter."""
import argparse
import hashlib
from pathlib import Path
import re
import subprocess
import sys
import tarfile
import tempfile
import zipfile

ARCHIVE = "2cbd71b640d9c37d3784f29367333a4577b0398b62e9deeed418170b081cba8b"
WHEEL = "2d22d8a3e81063759ef86dea5a4560be6713e7e589268b822e94fa33cfc16adf"
PINS = {
    "encoder": ("4accb938-2b79-4450-8d78-aee6d8e23810", "dbbe86e8f90a94cc4cd2f54f4f6bab27dca70c72894c8d0cb3ca2032441c8184"),
    "decoder": ("69e7afad-8ce9-4191-a335-d05358db2ad9", "930e4b2d7130c2dcc5bec06c408e7883925834bd70501e716c0a60e196660415"),
    "joiner": ("e9b109d7-1f65-4f29-867b-05fbc284d7b8", "39a75e90007f5119bf0f9c5b6fad6896f9547c678f9cd3c09b27603c55927dec"),
}
TOKENS = "8b294db9045d6e5f94647f4c1eec1af4da143a75053c399611444b378ff966ac"


def verify(data, pin):
    if hashlib.sha256(data).hexdigest() != pin:
        raise ValueError("Unexpected public test input or conversion")


def convert(folder, part):
    output = folder / (part + ".mnn")
    # Use the native converter directly without the optional Python logging wrapper.
    subprocess.run([sys.executable, "-I", "-c",
                    "import sys;sys.path.insert(0,'.');import _tools;_tools.mnnconvert(sys.argv)",
                    "-f", "ONNX", "--modelFile", part + ".onnx", "--MNNModel", output.name,
                    "--weightQuantBits=8", "--weightQuantBlock=64"], cwd=folder, check=True)
    data = output.read_bytes()
    # MNN 3.6.2 generates a random UUID in the model header on every export.
    if not re.fullmatch(rb"[0-9a-f-]{36}", data[72:108]):
        raise ValueError("Unexpected MNN metadata layout")
    uuid, pin = PINS[part]
    data = data[:72] + uuid.encode("ascii") + data[108:]
    verify(data, pin)
    output.write_bytes(data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("wheel", type=Path)
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()
    if sys.version_info[:2] != (3, 12) or sys.platform != "win32":
        parser.error("Use 64-bit Windows CPython 3.12 with the pinned native converter")
    verify(args.archive.read_bytes(), ARCHIVE)
    verify(args.wheel.read_bytes(), WHEEL)
    args.destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.destination.parent) as temp:
        folder = Path(temp)
        with zipfile.ZipFile(args.wheel) as wheel:
            wheel.extract("_tools.cp312-win_amd64.pyd", folder)
        prefix = "sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23/"
        with tarfile.open(args.archive) as archive:
            tokens = archive.extractfile(prefix + "tokens.txt").read()
            verify(tokens, TOKENS)
            for part in PINS:
                (folder / (part + ".onnx")).write_bytes(
                    archive.extractfile(prefix + part + "-epoch-99-avg-1.onnx").read())
                convert(folder, part)
        args.destination.mkdir()
        for part in PINS:
            (folder / (part + ".mnn")).rename(args.destination / (part + ".mnn"))
        (args.destination / "tokens.txt").write_bytes(tokens)


if __name__ == "__main__":
    main()
