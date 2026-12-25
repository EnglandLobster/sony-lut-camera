#!/usr/bin/env bash
# Host tests of the UYVY grading code. Needs the cubes scripts/test_offline.py writes.
# SANITIZE=address,undefined or SANITIZE=thread builds with that sanitizer.
set -euo pipefail
cd "$(dirname "$0")/.."
name="plain"; flags=(-std=c++11 -O2 -pthread -Inative)
if [[ -n "${SANITIZE:-}" ]]; then
  name="${SANITIZE//,/-}"; flags=(-std=c++11 -O1 -g -pthread "-fsanitize=$SANITIZE" -fno-sanitize-recover=all -Inative)
fi
out="out/uyvy-tests/$name"; mkdir -p "$out"
for t in uyvy_tests uyvy_cache_tests uyvy_model_tests; do
  "${CXX:-clang++}" "${flags[@]}" native/core.cpp native/uyvy.cpp "native/$t.cpp" -o "$out/$t"
done
"$out/uyvy_tests"
"$out/uyvy_cache_tests" out/tests/ID33.CUB out/tests/COLOR17.CUB
"$out/uyvy_model_tests" out/tests/COLOR17.CUB 1024 512 4 4
