#!/usr/bin/env bash
# Build the same harness against the working copy or any local commit.
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ $# != 2 ]]; then echo "usage: $0 WORKTREE|REVISION NEW_BUILD_DIRECTORY" >&2; exit 2; fi
mkdir -p "$2"
output="$(realpath "$2")"
source_dir="$PWD"
if [[ "$1" != WORKTREE ]]; then
    mkdir -p "$output/source"
    git archive "$1" native | tar -x -C "$output/source"
    source_dir="$output/source"
fi
# Keep the harness outside native/ so quoted includes resolve against the
# selected revision. Mixing headers and sources can change C++ object layouts.
cp native/perf_bench.cpp "$output/perf_bench.cpp"
sources=(core.cpp lut_cache.cpp jpeg_io.cpp uyvy.cpp)
for i in "${!sources[@]}"; do sources[i]="$source_dir/native/${sources[i]}"; done
"${CXX:-clang++}" -O3 -std=c++11 -pthread -fno-vectorize -fno-slp-vectorize \
    -I"$source_dir/native" -Ivendor/libjpeg-turbo -I"${JPEG_BUILD:-out/jpeg-host}" \
    "${sources[@]}" "$output/perf_bench.cpp" "${JPEG_BUILD:-out/jpeg-host}/libjpeg.a" -o "$output/perf-bench"
