// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import io.github.steve_linux.photograin.model.ModelPack
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The assistant's chat: a small vision language model from the assistant pack (see
 * [ModelPack.ASSISTANT] and docs/MODELS.md) looks at the photo and answers questions about
 * it, on the phone's CPU, offline. One conversation at a time; every call blocks, so call
 * from a background thread.
 */
object PhotoAssistant {
    /** Thrown when the assistant pack is not installed. */
    class MissingPack : IOException("The assistant pack is not installed")

    /** Long edge the photo is shown to the model at: one tile of its vision encoder. */
    const val IMAGE_LONG_EDGE = 448

    /** Answers stop here: advice should be short enough to read on a phone. */
    const val MAX_TOKENS = 320

    /** The model needs a 64-bit process and its libraries are built for 64-bit ABIs only. */
    val supported: Boolean get() = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()

    private val loaded by lazy { supported && runCatching { System.loadLibrary("photograin_vlm") }.isSuccess }

    private var handle = 0L

    fun isInstalled(context: Context) = ModelPacks.isInstalled(context, ModelPack.ASSISTANT)

    /** Whether the chat can run here: 64-bit, with its library. */
    val available: Boolean get() = loaded

    @Synchronized
    private fun handle(context: Context): Long {
        if (!isInstalled(context)) {
            free()
            throw MissingPack()
        }
        if (handle != 0L) return handle
        if (!loaded) throw IOException("The assistant is not available on this device")
        val model = ModelPacks.file(context, ModelPack.ASSISTANT, "assistant.gguf") ?: throw MissingPack()
        val mmproj = ModelPacks.file(context, ModelPack.ASSISTANT, "assistant-mmproj.gguf") ?: throw MissingPack()
        val libDir = context.applicationInfo.nativeLibraryDir
        handle = nativeLoad(libDir, model.path, mmproj.path, threads())
        if (handle == 0L) throw IOException("Cannot load the assistant's model")
        return handle
    }

    /** Frees the model and its memory, for instance when the editor closes. */
    @Synchronized
    fun free() {
        if (handle != 0L) nativeFree(handle)
        handle = 0L
    }

    /** Starts a new conversation about [photo] with the [system] instructions. Loads the model if needed. */
    @Synchronized
    fun start(context: Context, system: String, photo: Bitmap) {
        val h = handle(context)
        val scale = IMAGE_LONG_EDGE.toFloat() / max(photo.width, photo.height)
        val small = if (scale < 1f) {
            Bitmap.createScaledBitmap(photo, (photo.width * scale).roundToInt().coerceAtLeast(1), (photo.height * scale).roundToInt().coerceAtLeast(1), true)
        } else {
            photo
        }
        val rgba = if (small.config == Bitmap.Config.ARGB_8888) small else small.copy(Bitmap.Config.ARGB_8888, false)
        try {
            if (!nativeStart(h, system, rgba)) throw IOException("Cannot show the photo to the assistant")
        } finally {
            if (rgba !== small && rgba !== photo) rgba.recycle()
            if (small !== photo) small.recycle()
        }
    }

    /** The answer to the edits' request is short: a few lines of actions. */
    const val MAX_ACTION_TOKENS = 120

    /**
     * Asks [question] in the conversation [start] began. [onPiece] gets the answer as it comes
     * and returns false to stop it. With a [grammar] (GBNF) the answer is held to it. Returns
     * the whole answer.
     */
    @Synchronized
    fun ask(context: Context, question: String, grammar: String? = null, onPiece: (String) -> Boolean): String {
        val h = handle(context)
        val listener = object : PieceListener {
            override fun onPiece(piece: String): Boolean = onPiece(piece)
        }
        val max = if (grammar == null) MAX_TOKENS else MAX_ACTION_TOKENS
        return nativeAsk(h, question, max, grammar ?: "", listener) ?: throw IOException("The assistant could not answer")
    }

    /** The big cores, roughly: generation is limited by memory, and more threads only fight for it. */
    private fun threads(): Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

    interface PieceListener {
        fun onPiece(piece: String): Boolean
    }

    @JvmStatic private external fun nativeLoad(libDir: String, model: String, mmproj: String, threads: Int): Long
    @JvmStatic private external fun nativeFree(handle: Long)
    @JvmStatic private external fun nativeStart(handle: Long, system: String, photo: Bitmap): Boolean
    @JvmStatic private external fun nativeAsk(handle: Long, question: String, maxTokens: Int, grammar: String, listener: PieceListener): String?
}
