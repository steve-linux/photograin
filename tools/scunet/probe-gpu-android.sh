#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Builds gpu_probe twice for arm64 Android with the NDK and ncnn as the app has it (Vulkan on),
# once with ncnn's per-layer timing, runs both on the phone over adb in /data/local/tmp/pg, which
# is removed afterwards, and sums the GPU time of each layer type.
# Usage, from the repository root: ANDROID_NDK=... tools/scunet/probe-gpu-android.sh scunet.ncnn.bin
set -e
NDK=${ANDROID_NDK:?set ANDROID_NDK}
BIN=${1:?give the scunet.ncnn.bin of the photograin-denoise pack}
OUT=build-probe-gpu
for kind in plain prof; do
    mkdir -p $OUT/$kind
    bench=OFF
    [ $kind = prof ] && bench=ON
    cat > $OUT/$kind/CMakeLists.txt <<CMAKE
cmake_minimum_required(VERSION 3.18)
project(probes CXX C)
set(CMAKE_CXX_STANDARD 17)
foreach(opt BUILD_TOOLS BUILD_EXAMPLES BUILD_BENCHMARK BUILD_TESTS INSTALL_SDK C_API INT8 BF16 PYTHON SHARED_LIB)
    set(NCNN_\${opt} OFF CACHE BOOL "" FORCE)
endforeach()
set(NCNN_VULKAN ON CACHE BOOL "" FORCE)
set(NCNN_BENCHMARK $bench CACHE BOOL "" FORCE)
set(NCNN_SIMPLEOMP ON CACHE BOOL "" FORCE)
add_library(pthread INTERFACE)
add_subdirectory($PWD/app/src/main/cpp/ncnn ncnn EXCLUDE_FROM_ALL)
add_executable(gpu_probe $PWD/tools/scunet/gpu_probe.cpp $PWD/app/src/main/cpp/gemm_conv.cpp)
target_include_directories(gpu_probe PRIVATE $PWD/app/src/main/cpp)
target_link_libraries(gpu_probe ncnn)
CMAKE
    cmake -S $OUT/$kind -B $OUT/$kind/build -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake \
        -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release
    cmake --build $OUT/$kind/build -j --target gpu_probe
done
adb shell mkdir -p /data/local/tmp/pg
adb push $OUT/plain/build/gpu_probe /data/local/tmp/pg/gpu_probe
adb push $OUT/prof/build/gpu_probe /data/local/tmp/pg/gpu_prof
git show origin/main:app/src/main/assets/models/scunet.ncnn.param > $OUT/before.param
adb push app/src/main/assets/models/scunet.ncnn.param "$BIN" $OUT/before.param /data/local/tmp/pg/
adb shell "cd /data/local/tmp/pg && chmod 755 gpu_probe gpu_prof && ./gpu_probe scunet.ncnn.param $(basename "$BIN") before.param"
adb shell "cd /data/local/tmp/pg && ./gpu_prof scunet.ncnn.param $(basename "$BIN") before.param prof 2>&1 >/dev/null" > $OUT/profile.txt
awk '/^=== profile/ { name = $0; on = 1; delete t; delete n; total = 0; next }
     /^=== end/ { print name; for (k in t) printf "  %-14s %4d layers %9.1f ms  %4.1f%%\n", k, n[k], t[k] / 1000, 100 * t[k] / total | "sort -k4 -rn"; close("sort -k4 -rn"); printf "  total %.1f ms\n", total / 1000; on = 0; next }
     on && $3 ~ /us$/ { v = $3; sub(/us/, "", v); t[$1] += v; n[$1]++; total += v }' $OUT/profile.txt
echo "slowest layers with both changes:"
awk '/^=== profile Gemm as convolution, fewer Reshape/ { on = 1; next } /^=== end/ { on = 0 } on && $3 ~ /us$/' $OUT/profile.txt | sort -k3 -rn | head -25
adb shell rm -rf /data/local/tmp/pg
