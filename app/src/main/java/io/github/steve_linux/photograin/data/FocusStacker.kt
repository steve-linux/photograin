// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.FocusPlan
import io.github.steve_linux.photograin.model.HdrFrame
import io.github.steve_linux.photograin.model.Similarity
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlin.math.max
import kotlin.math.roundToInt

class FocusOutput(
    val bitmap: Bitmap,
    val profile: ColorProfile,
    /** The first frame: its metadata goes with the merge. */
    val reference: Uri,
    /** Below 1 when the phone had too little free memory for full size. */
    val scale: Float,
    /** Share of each side cut away so that every frame covers the merge. */
    val cropped: Float,
)

/**
 * Merges photos of one scene focused at different distances (a focus stack) into one photo
 * sharp from front to back, through the native photograin_hdr library. Frames are decoded and
 * merged one at a time, so a long stack needs no more memory than two frames.
 */
object FocusStacker {
    private val loaded by lazy { runCatching { System.loadLibrary("photograin_hdr") }.isSuccess }

    val available: Boolean get() = loaded

    /** The scale at which [input] fits in the memory free right now. */
    fun scaleFor(context: Context, frames: List<HdrFrame>): Float {
        val am = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val budget = ((info.availMem - info.threshold) * 0.7).toLong() - (64L shl 20)
        return FocusPlan.scaleFor(frames, max(budget, 0L))
    }

    /**
     * Lines up and merges [input], whose frames are already in stack order. [onProgress] gets
     * the progress (0..1) and returns false to cancel, which throws [CancellationException].
     */
    fun stack(context: Context, input: HdrInput, align: Boolean, onProgress: (Float) -> Boolean): FocusOutput {
        if (!loaded) throw IOException("Focus stacking is not available on this device")
        val scale = scaleFor(context, input.frames)
        val width = max(1, (input.frames[0].width * scale).roundToInt())
        val height = max(1, (input.frames[0].height * scale).roundToInt())
        val factor = max(width, height).toFloat() / FocusPlan.ALIGN_LONG_EDGE
        val smallW = max(1, (width / factor).roundToInt().coerceAtMost(width))
        val smallH = max(1, (height / factor).roundToInt().coerceAtMost(height))
        val n = input.uris.size
        val transforms = ArrayList<Similarity>(n)
        var previous: Bitmap? = null
        val handle = nativeCreate(width, height)
        try {
            for ((i, uri) in input.uris.withIndex()) {
                if (!onProgress(i.toFloat() / (n + 1))) throw CancellationException()
                val frame = HdrMerger.decode(context, uri, input.frames[i], input.profile, width, height)
                try {
                    // A copy of its own even at the same size: the frame is recycled below, the copy kept for the next.
                    val small = when {
                        !align -> null
                        frame.width == smallW && frame.height == smallH -> frame.copy(frame.config ?: Bitmap.Config.ARGB_8888, false)
                        else -> Bitmap.createScaledBitmap(frame, smallW, smallH, true)
                    }
                    val step = previous?.let { prev ->
                        small?.let { nativeSimilarity(prev, it) }
                            ?.let { Similarity(it[0], it[1], it[2], it[3]).scaled(width.toFloat() / smallW) }
                    } ?: Similarity.IDENTITY
                    val toFrame = transforms.lastOrNull()?.then(step) ?: Similarity.IDENTITY
                    transforms += toFrame
                    nativeAdd(handle, frame, toFrame.a, toFrame.b, toFrame.tx, toFrame.ty, 0, 0)
                    if (small != null) {
                        previous?.recycle()
                        previous = small
                    }
                } finally {
                    frame.recycle()
                }
            }
            val area = FocusPlan.commonArea(transforms, width, height)
                ?: throw IOException("The photos do not overlap enough to be one stack")
            val full = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, ColorSpaces.of(input.profile))
            try {
                nativeFinish(handle, full)
            } catch (e: Throwable) {
                full.recycle()
                throw e
            }
            onProgress(1f)
            val whole = area[0] == 0 && area[1] == 0 && area[2] == width && area[3] == height
            val bitmap = if (whole) full else Bitmap.createBitmap(full, area[0], area[1], area[2], area[3]).also { full.recycle() }
            return FocusOutput(bitmap, input.profile, input.uris[0], scale, area[0].toFloat() / width)
        } finally {
            previous?.recycle()
            nativeRelease(handle)
        }
    }

    @JvmStatic private external fun nativeSimilarity(fixed: Bitmap, moving: Bitmap): FloatArray?
    @JvmStatic private external fun nativeCreate(width: Int, height: Int): Long
    @JvmStatic private external fun nativeAdd(
        handle: Long, frame: Bitmap, a: Float, b: Float, tx: Float, ty: Float, cropX: Int, cropY: Int,
    )
    @JvmStatic private external fun nativeFinish(handle: Long, output: Bitmap)
    @JvmStatic private external fun nativeRelease(handle: Long)
}
