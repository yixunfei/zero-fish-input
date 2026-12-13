"""Check both JVM parsers and missing-model handling without starting any native code."""
import os
from pathlib import Path
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from reference.art.fresh import dependencies, execute, request
from reference.art.trials import trial


def verify(build):
    cp = dependencies()
    with tempfile.TemporaryDirectory(dir=build) as tmp:
        def check(role, data, status=2):
            command = ['java', '-cp', str(build / role) + os.pathsep + cp, 'Fresh' + role.title()]
            execute(command, data, tmp, status)

        for index in range(12):
            key, payload, source = trial(index, 25)
            # Valid grammar reaches the missing model. These processes have no model or probe.
            check('sender', request(key, source, payload), 1)
        sections = source.split(b'\n\n')
        visible = b'\n\n'.join(s + '\n\n答。'.encode() for s in sections)
        check('reader', request(key, visible), 1)
        for raw in (b'', key, key + b'\0\0', key + b'\x40\x01', request(key, visible)[:-1],
                    request(key, visible) + b'x', request(key, visible.replace(b'## ', b'x', 1)),
                    request(key, visible.replace(b'\n', b'\r\n')), request(key, visible + b'\0'),
                    request(key, visible + b'\xff'), request(key, visible + b'a' * 8192),
                    request(key, visible.replace(sections[1], sections[0])),
                    request(key, visible.replace(sections[1], sections[1] + b'<|')),
                    request(key, visible.replace(sections[1], sections[1] + b'\n'))):
            check('reader', raw)
        for size in (0, 157):
            check('sender', key + bytes([0, size]) + bytes(size) + request(key, source)[16:])
    print('Public request grammar and missing-model checks passed')


if __name__ == '__main__':
    verify(Path(sys.argv[1]).resolve())
