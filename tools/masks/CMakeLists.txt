# SPDX-License-Identifier: GPL-3.0-or-later
# Host build of the masks pack probe (probe.cpp) with the app's own scene.cpp and the pinned
# ncnn submodule, built with the same layers as the app (read from its CMakeLists.txt), so a
# model that needs a layer the app leaves out fails here too. See docs/AI_MASKS.md.
cmake_minimum_required(VERSION 3.18)
project(masks_probe CXX C)
set(CMAKE_CXX_STANDARD 17)
set(APP_CPP ${CMAKE_CURRENT_SOURCE_DIR}/../../app/src/main/cpp)

file(READ ${APP_CPP}/CMakeLists.txt APP_CMAKE)
string(REGEX MATCH "set\\(NCNN_LAYERS([^)]*)\\)" _ "${APP_CMAKE}")
string(REGEX REPLACE "[ \t\r\n]+" ";" NCNN_LAYERS "${CMAKE_MATCH_1}")
list(FILTER NCNN_LAYERS EXCLUDE REGEX "^$")
file(STRINGS ${APP_CPP}/ncnn/src/CMakeLists.txt NCNN_LAYER_LINES REGEX "^ncnn_add_layer\\(")
foreach(line ${NCNN_LAYER_LINES})
    string(REGEX REPLACE "^ncnn_add_layer\\(([A-Za-z0-9_]+).*" "\\1" layer "${line}")
    string(TOLOWER ${layer} name)
    if(layer IN_LIST NCNN_LAYERS)
        set(WITH_LAYER_${name} ON CACHE BOOL "" FORCE)
    else()
        set(WITH_LAYER_${name} OFF CACHE BOOL "" FORCE)
    endif()
endforeach()
foreach(opt BUILD_TOOLS BUILD_EXAMPLES BUILD_BENCHMARK BUILD_TESTS INSTALL_SDK C_API INT8 BF16
            PIXEL_ROTATE PIXEL_AFFINE PIXEL_DRAWING PYTHON SHARED_LIB VULKAN)
    set(NCNN_${opt} OFF CACHE BOOL "" FORCE)
endforeach()
set(NCNN_SIMPLEOMP ON CACHE BOOL "" FORCE)
add_subdirectory(${APP_CPP}/ncnn ncnn EXCLUDE_FROM_ALL)

add_executable(masks_probe probe.cpp ${APP_CPP}/scene.cpp)
target_include_directories(masks_probe PRIVATE ${APP_CPP})
target_link_libraries(masks_probe PRIVATE ncnn)
