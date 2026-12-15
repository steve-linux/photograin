#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Builds thread_probe (sky model under different CPU settings) and speed_probe (SCUNet tile
# times) for arm64 Android with the NDK and ncnn configured as the app has it, then runs them on
# the phone over adb in /data/local/tmp/pg, which is removed afterwards.
# Usage, from the repository root: ANDROID_NDK=... tools/sky/probe-android.sh in.rgba scunet.ncnn.param scunet.ncnn.bin
set -e
NDK=${ANDROID_NDK:?set ANDROID_NDK}
OUT=build-probe
mkdir -p $OUT
cat > $OUT/CMakeLists.txt <<CMAKE
cmake_minimum_required(VERSION 3.18)
project(probes CXX C)
set(CMAKE_CXX_STANDARD 17)
foreach(opt BUILD_TOOLS BUILD_EXAMPLES BUILD_BENCHMARK BUILD_TESTS INSTALL_SDK C_API INT8 BF16 PYTHON SHARED_LIB VULKAN)
    set(NCNN_\${opt} OFF CACHE BOOL "" FORCE)
endforeach()
set(NCNN_SIMPLEOMP ON CACHE BOOL "" FORCE)
# ncnn links "pthread", which Android has inside libc, as the app does.
add_library(pthread INTERFACE)
add_subdirectory($PWD/app/src/main/cpp/ncnn ncnn EXCLUDE_FROM_ALL)
add_executable(thread_probe $PWD/tools/sky/thread_probe.cpp)
target_link_libraries(thread_probe ncnn)
add_executable(speed_probe $PWD/tools/scunet/speed_probe.cpp)
target_link_libraries(speed_probe ncnn)
CMAKE
cmake -S $OUT -B $OUT/build -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release
cmake --build $OUT/build -j --target thread_probe speed_probe
adb shell mkdir -p /data/local/tmp/pg
adb push $OUT/build/thread_probe $OUT/build/speed_probe "$1" "$2" "$3" \
    app/src/main/assets/models/skyseg.ncnn.param app/src/main/assets/models/skyseg.ncnn.bin /data/local/tmp/pg/
adb shell "cd /data/local/tmp/pg && chmod 755 thread_probe speed_probe && ./thread_probe skyseg.ncnn.param skyseg.ncnn.bin $(basename "$1") && ./speed_probe $(basename "$2") $(basename "$3")"
adb shell rm -rf /data/local/tmp/pg
