// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.util.Log

/**
 * Every AI model the app loads. Each stays loaded after its first use, so the next one is quick;
 * together their weights take hundreds of megabytes, which Android counts against the app until
 * it closes it. They are freed when the photo is closed and when Android runs low on memory, and
 * each loads again from its file (a fraction of a second to a second) the next time it is needed.
 */
object AiModels {
    private const val TAG = "AiModels"

    /**
     * Frees every model. Blocking while a model is at work, which can take minutes for AI noise
     * reduction: call from a background thread, never the main one.
     */
    fun free() {
        val models = listOf(
            AiDenoiser::free, AiUpscaler::free, ObjectRemover::free, ObjectSelector::free, SkySelector::free,
            SubjectSegmenter::free, SceneSegmenter::free, DepthEstimator::free, FaceRecognizer::free,
            ContentEmbedder::free, AiStylizer::free,
        )
        for (free in models) runCatching { free() }.onFailure { Log.w(TAG, "Cannot free a model", it) }
    }

    /** [free] on a thread of its own, for callers on the main thread. */
    fun freeInBackground() {
        Thread(::free, "AiModels.free").start()
    }
}
