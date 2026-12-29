// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <jni.h>

#include <new>
#include <stdexcept>
#include <utility>

namespace photograin {

/**
 * Runs [work] and returns true, or false if it ran out of memory. A C++ exception must not
 * leave a JNI function: it closes the app. The caller unlocks its bitmaps, then calls
 * throwOutOfMemory(), which the app handles as it does for its own allocations.
 */
template <typename Work>
bool fitsInMemory(Work&& work) {
    try {
        std::forward<Work>(work)();
        return true;
    } catch (const std::bad_alloc&) {
        return false;
    } catch (const std::length_error&) {
        return false;
    }
}

inline void throwOutOfMemory(JNIEnv* env) {
    if (env->ExceptionCheck()) return;
    jclass cls = env->FindClass("java/lang/OutOfMemoryError");
    if (cls != nullptr) env->ThrowNew(cls, "Not enough memory in native code");
}

}  // namespace photograin
