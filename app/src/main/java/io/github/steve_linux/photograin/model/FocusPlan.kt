// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Where a pixel of one frame is found in another, around the frame's center c:
 * q - c = [a -b; b a] (p - c) + (tx, ty). Focus breathing changes the scale, a handheld camera
 * adds a shift and a slight turn. The same convention as focus_stack.h.
 */
data class Similarity(val a: Float = 1f, val b: Float = 0f, val tx: Float = 0f, val ty: Float = 0f) {
    /** Where (x, y) lands, for a frame centered at ([cx], [cy]). */
    fun map(x: Float, y: Float, cx: Float, cy: Float): Pair<Float, Float> {
        val dx = x - cx
        val dy = y - cy
        return (cx + a * dx - b * dy + tx) to (cy + b * dx + a * dy + ty)
    }

    /** This one, then [next]: as complex numbers z = a + ib, z' = z_next z and t' = z_next t + t_next. */
    fun then(next: Similarity): Similarity = Similarity(
        a = next.a * a - next.b * b,
        b = next.a * b + next.b * a,
        tx = next.a * tx - next.b * ty + next.tx,
        ty = next.b * tx + next.a * ty + next.ty,
    )

    /** The same move measured on frames [factor] times larger. */
    fun scaled(factor: Float): Similarity = copy(tx = tx * factor, ty = ty * factor)

    companion object {
        val IDENTITY = Similarity()
    }
}

/** Checks, orders and sizes a focus stack before any pixel is decoded. */
object FocusPlan {
    const val MIN_FRAMES = 2

    /** Stacks of macro shots can be long; each frame adds a few seconds. */
    const val MAX_FRAMES = 40

    /** Long edge of the copies the frames are lined up on. */
    const val ALIGN_LONG_EDGE = 1024

    /** Native working memory per merged pixel (pyramids of the merge and of one frame), from focus_stack.cpp. */
    const val WORK_BYTES_PER_PIXEL = 48L

    /** Frames cropped to less than this share of each side are not worth merging. */
    private const val MAX_INSET = 0.3f

    private const val SHAPE_TOLERANCE = 0.01

    fun problem(frames: List<HdrFrame>): HdrProblem? = when {
        frames.size < MIN_FRAMES -> HdrProblem.TOO_FEW
        frames.size > MAX_FRAMES -> HdrProblem.TOO_MANY
        frames.any { !sameSize(it, frames[0]) } -> HdrProblem.DIFFERENT_SHAPES
        else -> null
    }

    /** Frames of a stack come from one camera at one setting: the same shape, within 1%. */
    private fun sameSize(a: HdrFrame, b: HdrFrame): Boolean {
        val ra = a.width.toDouble() / a.height
        val rb = b.width.toDouble() / b.height
        return abs(ra - rb) <= SHAPE_TOLERANCE * rb
    }

    /**
     * The order to merge in: by file name, numbers compared as numbers ("IMG_9" before
     * "IMG_10"), which for a camera's shots is the order they were taken, near to far or back.
     * Neighbours in focus look most alike, so each frame is lined up with the one before.
     */
    fun order(names: List<String?>): List<Int> {
        val key = names.map { naturalKey(it ?: "") }
        return names.indices.sortedWith { i, j -> compareKeys(key[i], key[j]) }
    }

    private fun naturalKey(name: String): List<Any> =
        Regex("\\d+|\\D+").findAll(name.lowercase(Locale.ROOT)).map { m ->
            m.value.toBigIntegerOrNull() ?: m.value
        }.toList()

    private fun compareKeys(a: List<Any>, b: List<Any>): Int {
        for (i in 0 until min(a.size, b.size)) {
            val x = a[i]
            val y = b[i]
            val c = when {
                x is java.math.BigInteger && y is java.math.BigInteger -> x.compareTo(y)
                x is java.math.BigInteger -> -1
                y is java.math.BigInteger -> 1
                else -> (x as String).compareTo(y as String)
            }
            if (c != 0) return c
        }
        return a.size - b.size
    }

    /**
     * Where each frame's content sits relative to the first: [steps] k maps frame k to frame
     * k + 1, the result k maps the first frame to frame k.
     */
    fun chain(steps: List<Similarity>): List<Similarity> {
        val out = ArrayList<Similarity>(steps.size + 1)
        out += Similarity.IDENTITY
        for (s in steps) out += out.last().then(s)
        return out
    }

    /**
     * The part of the first frame ([width] x [height]) that every frame covers, with the same
     * shape as the photo: left, top, width, height. Null when it would lose more than
     * [MAX_INSET] of each side, a sign the frames are not one stack.
     */
    fun commonArea(transforms: List<Similarity>, width: Int, height: Int): IntArray? {
        val cx = (width - 1) / 2f
        val cy = (height - 1) / 2f
        fun fits(inset: Float): Boolean {
            val l = inset * width
            val t = inset * height
            val r = width - 1 - l
            val b = height - 1 - t
            // A similarity maps the rectangle to a parallelogram: inside if its corners are.
            return transforms.all { s ->
                listOf(l to t, r to t, l to b, r to b).all { (x, y) ->
                    val (qx, qy) = s.map(x, y, cx, cy)
                    qx >= 0f && qy >= 0f && qx <= width - 1f && qy <= height - 1f
                }
            }
        }
        if (!fits(MAX_INSET)) return null
        var lo = 0f
        var hi = MAX_INSET
        if (!fits(0f)) {
            repeat(24) {
                val mid = (lo + hi) / 2
                if (fits(mid)) hi = mid else lo = mid
            }
        } else {
            hi = 0f
        }
        val x = kotlin.math.ceil(hi * width).toInt()
        val y = kotlin.math.ceil(hi * height).toInt()
        return intArrayOf(x, y, max(1, width - 2 * x), max(1, height - 2 * y))
    }

    /** Bytes the merge needs at [scale] of the first frame's size. */
    fun bytesNeeded(frames: List<HdrFrame>, scale: Float = 1f): Long {
        val first = frames[0]
        val pixels = (first.width * scale).roundToInt().toLong() * (first.height * scale).roundToInt()
        // One decoded frame at a time, the merged output, and its cropped copy.
        val frameBytes = if (frames.any { it.raw }) 8L else 4L
        return pixels * (WORK_BYTES_PER_PIXEL + frameBytes + 4 + 4)
    }

    /** The scale (at most 1, never below 1/4) that fits the merge in [available] bytes. */
    fun scaleFor(frames: List<HdrFrame>, available: Long): Float {
        val full = bytesNeeded(frames)
        if (full <= available) return 1f
        val scale = sqrt(available.toDouble() / full).toFloat()
        return max(0.25f, min(1f, (scale * 100).toInt() / 100f))
    }

    fun megapixels(frames: List<HdrFrame>, scale: Float): Float {
        val first = frames[0]
        return first.width * scale * first.height * scale / 1_000_000f
    }

    /** The merged photo's file name: the first frame's name with "_stack", or a dated one. */
    fun fileName(original: String?, dated: Boolean, now: Date = Date()): String {
        val base = if (dated) {
            "Photograin_stack_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)
        } else {
            (original?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "photo") + "_stack"
        }
        return "$base.jpg"
    }
}
