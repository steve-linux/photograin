#!/bin/sh
# Builds LibRaw and Photograin's portable RAW code for the host and runs tools/raw/raw_test.cpp.
# Usage, from the repository root: sh tools/raw/run_test.sh [build directory]
set -e
cpp=app/src/main/cpp
out=${1:-build/raw-test}
mkdir -p "$out/libraw"
jobs=$(nproc 2>/dev/null || echo 2)
# LibRaw once: its objects are reused while they are newer than their sources.
find "$cpp/LibRaw/src" -name '*.cpp' ! -name '*_ph.cpp' | while read -r src; do
    obj="$out/libraw/$(echo "$src" | tr / _).o"
    if [ ! -e "$obj" ] || [ "$src" -nt "$obj" ]; then echo "$src $obj"; fi
done | xargs -r -P "$jobs" -n 2 sh -c 'g++ -O2 -w -std=c++17 -fexceptions -DLIBRAW_NODLL -I'"$cpp"'/LibRaw -c "$0" -o "$1"'
g++ -O2 -Wall -std=c++17 -pthread -I"$cpp" -I"$cpp/LibRaw" tools/raw/raw_test.cpp \
    "$cpp/raw_decoder.cpp" "$cpp/dng_opcodes.cpp" "$cpp/dng_writer.cpp" "$out"/libraw/*.o -o "$out/raw_test"
"$out/raw_test"
