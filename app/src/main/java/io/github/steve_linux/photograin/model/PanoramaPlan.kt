// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** How the sphere of directions around the camera is laid flat; the order matches pano_stitch.h. */
enum class PanoProjection {
    /** Every direction at its angle: the widest views, up to a full circle, with curved lines. */
    SPHERICAL,

    /** Vertical lines stay straight; best for one row of shots. */
    CYLINDRICAL,

    /** Every straight line stays straight, like one huge photo; only up to about 150 degrees. */
    PERSPECTIVE,
}

/** Why a set of photos cannot be stitched. */
enum class PanoProblem { TOO_FEW, TOO_MANY, DIFFERENT_SHAPES }

/** One shot as stored, before any pixel is decoded. */
data class PanoFrame(
    /** Size after the EXIF orientation is applied. */
    val width: Int,
    val height: Int,
    val raw: Boolean,
    /** Focal length in 35 mm terms from EXIF, 0 when unknown. */
    val focal35: Double = 0.0,
)

/** Where each shot looks, as found by the native alignment: see pano_jni.cpp. */
class PanoAlignment(
    /** Shared focal length, as a fraction of a shot's width. */
    val focal: Double,
    val reference: Int,
    /** Pairs of shots found to overlap. */
    val pairs: Int,
    /** Which shots made it into the panorama. */
    val used: List<Boolean>,
    /** The serialized form, handed back to native code as is. */
    val packed: DoubleArray,
) {
    val usedCount: Int get() = used.count { it }

    /** Whether there is a panorama at all: two shots or more overlap. */
    val stitchable: Boolean get() = usedCount >= 2

    /** Shots that overlapped nothing and were left out, by index. */
    val leftOut: List<Int> get() = used.indices.filter { !used[it] }

    /**
     * [packed] with the exposure gains carried over to shots developed without a tone curve: the
     * gains were measured on gamma-encoded pixels, about the 2.2th root of linear light.
     */
    fun linearPacked(): DoubleArray {
        val v = packed.copyOf()
        for (i in used.indices) {
            for (c in 0 until 3) {
                val at = HEADER + PER_CAMERA * i + GAIN + c
                v[at] = v[at].pow(GAMMA)
            }
        }
        return v
    }

    companion object {
        private const val HEADER = 5
        private const val PER_CAMERA = 13
        /** Where a camera's three gains start: after used and the 3 x 3 rotation. */
        private const val GAIN = 10
        private const val GAMMA = 2.2

        fun fromNative(v: DoubleArray): PanoAlignment {
            require(v.size >= HEADER) { "Malformed alignment" }
            val n = v[4].toInt()
            require(n >= 0 && v.size == HEADER + PER_CAMERA * n) { "Malformed alignment" }
            return PanoAlignment(
                focal = v[0],
                reference = v[1].toInt(),
                pairs = v[2].toInt(),
                used = List(n) { v[HEADER + PER_CAMERA * it] != 0.0 },
                packed = v,
            )
        }
    }
}

/** Size and placement of the stitched panorama for shots of one size: see pano_jni.cpp. */
data class PanoLayout(
    val projection: PanoProjection,
    val frameWidth: Int,
    val frameHeight: Int,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    /** Perspective cannot show this wide a view. */
    val tooWide: Boolean,
    val cropped: Boolean,
) {
    val pixels: Long get() = width.toLong() * height

    fun toNative(): IntArray = intArrayOf(
        projection.ordinal, frameWidth, frameHeight, x, y, width, height, if (tooWide) 1 else 0, if (cropped) 1 else 0,
    )

    companion object {
        fun fromNative(v: IntArray): PanoLayout {
            require(v.size == 9) { "Malformed layout" }
            return PanoLayout(
                projection = PanoProjection.entries[v[0]],
                frameWidth = v[1], frameHeight = v[2], x = v[3], y = v[4], width = v[5], height = v[6],
                tooWide = v[7] != 0, cropped = v[8] != 0,
            )
        }
    }
}

/** Checks, sizes and names a panorama before and after the native code runs. */
object PanoramaPlan {
    const val MIN_FRAMES = 2

    /** A 360 degree sweep in two rows with a phone's main camera is about 24 shots. */
    const val MAX_FRAMES = 30

    /** Longest side the shots are aligned and previewed at: enough for features, quick to decode. */
    const val ALIGN_EDGE = 1280

    /** Longest side of the shots in the preview: quick to blend, sharp enough on a phone screen. */
    const val PREVIEW_EDGE = 640

    /** Native blender memory per panorama pixel: four float planes over a pyramid, plus labels. */
    const val BLEND_BYTES_PER_PIXEL = 23L

    /** Working memory per pixel of the one shot being warped: its pyramids and fill, padded. */
    const val SHOT_BYTES_PER_PIXEL = 90L

    /** Even with plenty of memory, past this the JPEG gets unwieldy for gallery apps: 100 MP. */
    const val MAX_OUTPUT_PIXELS = 100_000_000L

    /** Within 1% is the same shape. */
    private const val SHAPE_TOLERANCE = 0.01

    /** The diagonal of a 36 x 24 mm frame, which 35 mm equivalent focal lengths refer to. */
    private const val FULL_FRAME_DIAGONAL = 43.2666

    fun problem(frames: List<PanoFrame>): PanoProblem? = when {
        frames.size < MIN_FRAMES -> PanoProblem.TOO_FEW
        frames.size > MAX_FRAMES -> PanoProblem.TOO_MANY
        frames.any { !sameShape(it, frames[0]) } -> PanoProblem.DIFFERENT_SHAPES
        else -> null
    }

    private fun sameShape(a: PanoFrame, b: PanoFrame): Boolean {
        val ra = a.width.toDouble() / a.height
        val rb = b.width.toDouble() / b.height
        return abs(ra - rb) <= SHAPE_TOLERANCE * rb
    }

    /**
     * The focal length as a fraction of the frame's width, from the 35 mm equivalent: that
     * focal length is relative to the frame diagonal, whatever the shape. 0 when unknown.
     */
    fun focalHint(frame: PanoFrame): Double {
        if (frame.focal35 <= 0 || frame.width <= 0 || frame.height <= 0) return 0.0
        val widthMm = FULL_FRAME_DIAGONAL * frame.width / hypot(frame.width.toDouble(), frame.height.toDouble())
        return frame.focal35 / widthMm
    }

    /** The size every shot is decoded at for alignment: [ALIGN_EDGE] on the long side at most. */
    fun alignSize(frame: PanoFrame): Pair<Int, Int> {
        val scale = min(1.0, ALIGN_EDGE.toDouble() / max(frame.width, frame.height))
        return max(1, (frame.width * scale).roundToInt()) to max(1, (frame.height * scale).roundToInt())
    }

    /** The shot size the preview is blended at, from the alignment size. */
    fun previewSize(width: Int, height: Int): Pair<Int, Int> {
        val scale = min(1.0, PREVIEW_EDGE.toDouble() / max(width, height))
        return max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())
    }

    /**
     * The projection to start with, from the uncropped layouts: perspective when it fits without
     * stretching the edges much (twice the spherical area at most), cylindrical for a single row
     * of shots, spherical for everything else (several rows, very wide or tall).
     */
    fun autoProjection(layouts: Map<PanoProjection, PanoLayout>, frameHeight: Int): PanoProjection {
        val spherical = layouts[PanoProjection.SPHERICAL] ?: return PanoProjection.SPHERICAL
        val perspective = layouts[PanoProjection.PERSPECTIVE]
        if (perspective != null && !perspective.tooWide && perspective.pixels <= 2 * spherical.pixels) {
            return PanoProjection.PERSPECTIVE
        }
        val cylindrical = layouts[PanoProjection.CYLINDRICAL]
        if (cylindrical != null && spherical.height <= 1.6 * frameHeight) return PanoProjection.CYLINDRICAL
        return PanoProjection.SPHERICAL
    }

    /** Bytes a stitch needs: the blender over the panorama, the output bitmap and one shot at a time. */
    fun bytesNeeded(panoramaPixels: Long, framePixels: Long, raw: Boolean): Long =
        panoramaPixels * (BLEND_BYTES_PER_PIXEL + 4) + framePixels * (SHOT_BYTES_PER_PIXEL + if (raw) 8 else 4)

    /**
     * The scale of the shots (at most 1) that fits the stitch in [available] bytes and under
     * [MAX_OUTPUT_PIXELS]. Memory grows with the square of the scale. Never below 1/8.
     */
    fun scaleFor(panoramaPixels: Long, framePixels: Long, raw: Boolean, available: Long): Float {
        var scale = 1.0
        if (panoramaPixels > MAX_OUTPUT_PIXELS) scale = sqrt(MAX_OUTPUT_PIXELS.toDouble() / panoramaPixels)
        val needed = bytesNeeded(panoramaPixels, framePixels, raw) * scale * scale
        if (needed > available) scale *= sqrt(available / needed)
        // Rounded down to a hundredth so the estimate stays under the budget.
        return max(0.125f, min(1f, (scale * 100).toInt() / 100f))
    }

    /**
     * The panorama's file name: the first used shot's name with "_Pano", or with dated names
     * "Photograin_Pano_" and the time.
     */
    fun fileName(original: String?, dated: Boolean, now: Date = Date()): String {
        val base = if (dated) {
            "Photograin_Pano_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)
        } else {
            (original?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "photo") + "_Pano"
        }
        return "$base.jpg"
    }

    /** The linear DNG saved beside the panorama named [jpegName]. */
    fun dngName(jpegName: String): String = jpegName.substringBeforeLast('.') + ".dng"
}
