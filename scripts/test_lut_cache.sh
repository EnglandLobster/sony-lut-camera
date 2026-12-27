#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p out/lut-cache-tests
python3 - <<'PY'
from pathlib import Path
import sys
sys.path.insert(0, 'scripts')
from create_lut_size_fixtures import write_lut
write_lut(Path('out/lut-cache-tests/COLOR33.CUB'), 33)
p=Path('out/lut-cache-tests/GRID65.CUB')
with p.open('w') as f:
    f.write('LUT_3D_SIZE 65\nDOMAIN_MIN -0.2 0.1 0\nDOMAIN_MAX 1.2 0.9 1\n')
    for b in range(65):
        for g in range(65):
            for r in range(65): f.write(f'{r/64-.1:.8f} {g/64:.8f} {b/64+.1:.8f}\n')
PY
flags=(-std=c++11 -O2 -pthread)
compiler="${CXX:-clang++}"
if [[ "${SANITIZE:-0}" == 1 ]]; then
  flags+=(-fsanitize=address,undefined -fno-omit-frame-pointer)
  if [[ "$(uname -s)" == Darwin ]]; then
    # Match build_host.sh: Apple clang's ASan cannot initialize on macOS.
    compiler="${SANITIZER_CXX:-/opt/homebrew/opt/llvm/bin/clang++}"
    flags+=(-isysroot "$(xcrun --show-sdk-path)")
  else
    compiler="${SANITIZER_CXX:-clang++}"
  fi
fi
"$compiler" "${flags[@]}" native/core.cpp native/lut_cache.cpp native/lut_cache_tests.cpp -o out/lut-cache-tests/run
out/lut-cache-tests/run out/lut-cache-tests out/tests/ID33.CUB out/tests/DOMAIN.CUB out/tests/COLOR17.CUB out/lut-cache-tests/GRID65.CUB out/lut-cache-tests/COLOR33.CUB
"$compiler" "${flags[@]}" native/core.cpp native/lut_cache.cpp -Inative native/preview_fit.cpp native/cube_parse_tests.cpp -o out/lut-cache-tests/parse
out/lut-cache-tests/parse out/lut-cache-tests
# ＋RAW's Lightroom table is read from the compiled LUT in Java: check it
# against the text of the cube the native code just compiled.
java_home="${JAVA_HOME:-$(/usr/libexec/java_home -v 17)}"
mkdir -p out/lut-cache-tests/classes
"$java_home/bin/javac" -encoding UTF-8 -d out/lut-cache-tests/classes android/storage/LightroomLook.java android/storage/LightroomPending.java android/storage/StorageFault.java android/storage/LutLibrary.java android/storage/LibraryChangedException.java android/ui/I18n.java android-tests/LightroomLookTest.java
"$java_home/bin/java" -cp out/lut-cache-tests/classes io.github.englandlobster.lutcamera.LightroomLookTest --native out/lut-cache-tests/LAST.BIN out/lut-cache-tests/COLOR33.CUB
