// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import io.github.steve_linux.photograin.model.ClipInput
import io.github.steve_linux.photograin.model.ContentVocabulary
import io.github.steve_linux.photograin.model.ModelPack
import java.io.File
import java.io.IOException

/**
 * Finds what a photo shows with the search pack (see [ModelPack.SEARCH] and docs/MODELS.md):
 * CLIP's image model turns the photo into features, which [ContentVocabulary] compares with
 * the features of each concept it knows. On the CPU, offline. The model is large, so it is
 * freed ([free]) as soon as a round of analysis ends.
 */
object ContentEmbedder {
    /** Thrown when the search pack is not installed. */
    class MissingPack : IOException("The search pack is not installed")

    private var handle = 0L
    private var vocabulary: Triple<File, Long, ContentVocabulary>? = null

    fun isInstalled(context: Context) = ModelPacks.isInstalled(context, ModelPack.SEARCH)

    /** The vocabulary of the installed search pack, or null without it. */
    @Synchronized
    fun vocabulary(context: Context): ContentVocabulary? {
        if (!isInstalled(context)) {
            vocabulary = null
            return null
        }
        val file = ModelPacks.file(context, ModelPack.SEARCH, VOCABULARY) ?: return null
        vocabulary?.let { (f, time, v) -> if (f == file && time == file.lastModified()) return v }
        return runCatching { file.inputStream().use { ContentVocabulary.read(it) } }
            .onFailure { Log.w("ContentEmbedder", "Cannot read the vocabulary", it) }
            .getOrNull()
            ?.also { vocabulary = Triple(file, file.lastModified(), it) }
    }

    /** The concepts the upright photo [image] shows, the clearest first. */
    @Synchronized
    fun concepts(context: Context, image: Bitmap): List<String> {
        val words = vocabulary(context) ?: throw MissingPack()
        return words.found(features(context, image))
    }

    @Synchronized
    private fun features(context: Context, image: Bitmap): FloatArray {
        if (handle == 0L) {
            val param = ModelPacks.file(context, ModelPack.SEARCH, "clip.ncnn.param") ?: throw MissingPack()
            val bin = ModelPacks.file(context, ModelPack.SEARCH, "clip.ncnn.bin") ?: throw MissingPack()
            handle = SceneSegmenter.loadModel(param.path, bin.path, ClipInput.SIZE, ClipInput.MEAN, ClipInput.DEVIATION, 1)
        }
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        val square = ClipInput.square(pixels, image.width, image.height)
        val input = Bitmap.createBitmap(ClipInput.SIZE, ClipInput.SIZE, Bitmap.Config.ARGB_8888)
        return try {
            input.setPixels(square, 0, ClipInput.SIZE, 0, 0, ClipInput.SIZE, ClipInput.SIZE)
            SceneSegmenter.runModel(handle, input)[0]
        } finally {
            input.recycle()
        }
    }

    /** Frees the model, after a round of analysis or once the pack was removed. */
    @Synchronized
    fun free() {
        if (handle != 0L) SceneSegmenter.freeModel(handle)
        handle = 0L
    }

    private const val VOCABULARY = "concepts.bin"
}
