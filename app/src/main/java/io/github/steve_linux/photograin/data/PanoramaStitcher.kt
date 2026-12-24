// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.Keep
import androidx.exifinterface.media.ExifInterface
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.HdrFrame
import io.github.steve_linux.photograin.model.LensCorrection
import io.github.steve_linux.photograin.model.LensProjection
import io.github.steve_linux.photograin.model.PanoAlignment
import io.github.steve_linux.photograin.model.PanoFrame
import io.github.steve_linux.photograin.model.PanoLayout
import io.github.steve_linux.photograin.model.PanoProjection
import io.github.steve_linux.photograin.model.PanoramaPlan
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlin.math.max
import kotlin.math.roundToInt

/** Called from native code as the work goes on; false cancels. */
@Keep
fun interface PanoProgress {
    fun onProgress(fraction: Float): Boolean
}

/** A probed set of shots, ready to align. */
class PanoInput(
    val uris: List<Uri>,
    val frames: List<PanoFrame>,
    /** Every shot is decoded into this space; RAW shots come in Display P3. */
    val profile: ColorProfile,
    /** Each RAW shot's lens profile, applied before aligning: stitching assumes straight lines stay straight. */
    val lenses: List<LensCorrection?> = emptyList(),
) {
    /** Only RAW shots can be stitched again into a linear DNG. */
    val allRaw: Boolean get() = frames.all { it.raw }
}

/** The shots at alignment size, aligned: enough for quick previews of every projection. */
class PanoAligned(
    val input: PanoInput,
    val alignment: PanoAlignment,
    /** The shots at [PanoramaPlan.ALIGN_EDGE], kept for previews; recycle with [release]. */
    val small: List<Bitmap>,
) {
    fun release() = small.forEach(Bitmap::recycle)
}

class PanoOutput(
    val bitmap: Bitmap,
    val profile: ColorProfile,
    /** The middle shot: its metadata goes with the panorama. */
    val reference: Uri,
    /** Below 1 when the phone had too little free memory for full size. */
    val scale: Float,
)

/**
 * Stitches overlapping shots taken by turning the camera into one panorama, through the native
 * photograin_pano library: finds how the shots overlap, projects them onto a sphere, cylinder or
 * plane, evens out their exposure and blends the seams. Everything stays on the phone.
 */
object PanoramaStitcher {
    private val loaded by lazy { runCatching { System.loadLibrary("photograin_pano") }.isSuccess }

    val available: Boolean get() = loaded

    enum class Stage { DECODE, ALIGN, BLEND, DNG }

    /** Reads sizes, orientation, kinds and focal lengths without decoding pixels. */
    fun probe(context: Context, uris: List<Uri>): PanoInput {
        val hdr = HdrMerger.probe(context, uris)
        val frames = hdr.frames.mapIndexed { i, f ->
            PanoFrame(f.width, f.height, f.raw, focal35(context, uris[i]))
        }
        // JPEGs come out of the camera already corrected; RAW shots need the profile, and phones'
        // DNGs straighten themselves (LensProfiles leaves them out). Fisheyes would change the
        // focal length the alignment starts from, so only rectilinear lenses are corrected.
        val lenses = frames.mapIndexed { i, f ->
            if (!f.raw) null
            else runCatching { LensProfiles.read(context, uris[i]) }.getOrNull()
                ?.takeIf { it.projection == LensProjection.RECTILINEAR }
        }
        return PanoInput(uris, frames, hdr.profile, lenses)
    }

    private fun focal35(context: Context, uri: Uri): Double = runCatching {
        context.contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0).toDouble()
        } ?: 0.0
    }.getOrDefault(0.0)

    /** Decodes every shot small and aligns them. [onProgress] returns false to cancel. */
    fun align(context: Context, input: PanoInput, onProgress: (Stage, Float) -> Boolean): PanoAligned {
        if (!loaded) throw IOException("Panorama stitching is not available on this device")
        val (w, h) = PanoramaPlan.alignSize(input.frames[0])
        val small = ArrayList<Bitmap>(input.uris.size)
        try {
            for ((i, uri) in input.uris.withIndex()) {
                if (!onProgress(Stage.DECODE, i.toFloat() / input.uris.size)) throw CancellationException()
                small += decodeShot(context, input, i, w, h)
            }
            val hints = DoubleArray(input.frames.size) { PanoramaPlan.focalHint(input.frames[it]) }
            val packed = nativeAlign(small.toTypedArray(), hints) { onProgress(Stage.ALIGN, it) }
                ?: throw CancellationException()
            return PanoAligned(input, PanoAlignment.fromNative(packed), small)
        } catch (e: Throwable) {
            small.forEach(Bitmap::recycle)
            throw e
        }
    }

    /** Sizes the panorama for shots of [frameWidth] x [frameHeight]; null if nothing to stitch. */
    fun layout(aligned: PanoAligned, frameWidth: Int, frameHeight: Int, projection: PanoProjection, crop: Boolean): PanoLayout? =
        nativeLayout(aligned.alignment.packed, frameWidth, frameHeight, projection.ordinal, crop)?.let(PanoLayout::fromNative)

    /** A quick panorama from the small shots, to choose the projection on. */
    fun preview(aligned: PanoAligned, projection: PanoProjection, crop: Boolean, onProgress: (Float) -> Boolean): Bitmap? {
        val first = aligned.small.first()
        val (w, h) = PanoramaPlan.previewSize(first.width, first.height)
        val layout = layout(aligned, w, h, projection, crop) ?: return null
        if (layout.tooWide) return null
        val shot = { i: Int ->
            val small = aligned.small[i]
            if (small.width == w && small.height == h) small else Bitmap.createScaledBitmap(small, w, h, true)
        }
        return blend(aligned, layout, aligned.input.profile, shot, recycle = { it !in aligned.small }) { _, f -> onProgress(f) }
    }

    /** The full-size layouts of every projection, uncropped, to pick one automatically. */
    fun layouts(aligned: PanoAligned): Map<PanoProjection, PanoLayout> {
        val frame = aligned.input.frames[0]
        return PanoProjection.entries.mapNotNull { p -> layout(aligned, frame.width, frame.height, p, crop = false)?.let { p to it } }
            .toMap()
    }

    /** The full panorama's layout and the scale that fits it in memory now. */
    fun plan(context: Context, aligned: PanoAligned, projection: PanoProjection, crop: Boolean): Pair<PanoLayout, Float>? {
        val frame = aligned.input.frames[0]
        val full = layout(aligned, frame.width, frame.height, projection, crop) ?: return null
        if (full.tooWide) return full to 1f
        val am = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        // Leave room for the app itself and for the system not to start killing apps.
        val budget = max(0L, ((info.availMem - info.threshold) * 0.7).toLong() - (64L shl 20))
        val scale = PanoramaPlan.scaleFor(
            full.pixels, frame.width.toLong() * frame.height, aligned.input.frames.any { it.raw }, budget,
        )
        return full to scale
    }

    /** Decodes each used shot at [scale] in turn and blends it into the full panorama. */
    fun stitch(
        context: Context,
        aligned: PanoAligned,
        projection: PanoProjection,
        crop: Boolean,
        scale: Float,
        onProgress: (Stage, Float) -> Boolean,
    ): PanoOutput {
        val input = aligned.input
        val w = max(1, (input.frames[0].width * scale).roundToInt())
        val h = max(1, (input.frames[0].height * scale).roundToInt())
        val layout = layout(aligned, w, h, projection, crop)?.takeIf { !it.tooWide }
            ?: throw IOException("Nothing to stitch")
        val bitmap = blend(aligned, layout, input.profile, { i ->
            decodeShot(context, input, i, w, h)
        }, recycle = { true }, onProgress)
        val reference = input.uris[aligned.alignment.reference.coerceIn(0, input.uris.size - 1)]
        return PanoOutput(bitmap, input.profile, reference, scale)
    }

    /**
     * Stitches RAW shots once more, the same way as [stitch] but developed without a tone curve,
     * into a 16-bit linear DNG at [target] that can be developed like a single RAW file.
     * [onProgress] gets 0..1 and returns false to cancel, which throws [CancellationException].
     */
    fun stitchDng(
        context: Context,
        aligned: PanoAligned,
        projection: PanoProjection,
        crop: Boolean,
        scale: Float,
        target: Uri,
        onProgress: (Float) -> Boolean,
    ) {
        val input = aligned.input
        require(input.allRaw) { "A panorama DNG needs RAW shots" }
        val w = max(1, (input.frames[0].width * scale).roundToInt())
        val h = max(1, (input.frames[0].height * scale).roundToInt())
        val layout = layout(aligned, w, h, projection, crop)?.takeIf { !it.tooWide }
            ?: throw IOException("Nothing to stitch")
        val used = aligned.alignment.used.indices.filter { aligned.alignment.used[it] }
        val handle = nativeBlenderCreate(aligned.alignment.linearPacked(), layout.toNative())
        if (handle == 0L) throw IOException("Cannot start the panorama")
        try {
            val steps = used.size + 1f
            for ((k, i) in used.withIndex()) {
                if (!onProgress(k / steps)) throw CancellationException()
                val bitmap = decodeShot(context, input, i, w, h, linear = true)
                try {
                    if (!nativeBlenderAdd(handle, i, bitmap) { f -> onProgress((k + f) / steps) }) throw CancellationException()
                } finally {
                    bitmap.recycle()
                }
            }
            val reference = input.uris[aligned.alignment.reference.coerceIn(0, input.uris.size - 1)]
            val info = RawImage.probe(context, reference)
            val done = context.contentResolver.openFileDescriptor(target, "w")?.use { pfd ->
                nativeBlenderFinishDng(handle, pfd.fd, info.make, info.model) { f -> onProgress((used.size + f) / steps) }
            } ?: throw IOException("Cannot write $target")
            if (!done) {
                if (!onProgress(1f)) throw CancellationException()
                throw IOException("Cannot write the panorama DNG")
            }
        } finally {
            nativeBlenderRelease(handle)
        }
    }

    private fun blend(
        aligned: PanoAligned,
        layout: PanoLayout,
        profile: ColorProfile,
        shot: (Int) -> Bitmap,
        recycle: (Bitmap) -> Boolean,
        onProgress: (Stage, Float) -> Boolean,
    ): Bitmap {
        val used = aligned.alignment.used.indices.filter { aligned.alignment.used[it] }
        val handle = nativeBlenderCreate(aligned.alignment.packed, layout.toNative())
        if (handle == 0L) throw IOException("Cannot start the panorama")
        try {
            for ((k, i) in used.withIndex()) {
                if (!onProgress(Stage.DECODE, k.toFloat() / used.size)) throw CancellationException()
                val bitmap = shot(i)
                try {
                    val done = nativeBlenderAdd(handle, i, bitmap) { f -> onProgress(Stage.BLEND, (k + f) / (used.size + 1)) }
                    if (!done) throw CancellationException()
                } finally {
                    if (recycle(bitmap)) bitmap.recycle()
                }
            }
            val output = Bitmap.createBitmap(layout.width, layout.height, Bitmap.Config.ARGB_8888, false, ColorSpaces.of(profile))
            val done = try {
                nativeBlenderFinish(handle, output) { f -> onProgress(Stage.BLEND, (used.size + f) / (used.size + 1)) }
            } catch (e: Throwable) {
                output.recycle()
                throw e
            }
            if (!done) {
                output.recycle()
                throw CancellationException()
            }
            return output
        } finally {
            nativeBlenderRelease(handle)
        }
    }

    private fun hdrFrame(f: PanoFrame) = HdrFrame(f.width, f.height, f.raw)

    /** Decodes shot [i] at [w] x [h], with its lens corrected when it has a profile. */
    private fun decodeShot(context: Context, input: PanoInput, i: Int, w: Int, h: Int, linear: Boolean = false): Bitmap {
        val bitmap = HdrMerger.decode(context, input.uris[i], hdrFrame(input.frames[i]), input.profile, w, h, linear)
        val lens = input.lenses.getOrNull(i) ?: return bitmap
        // The profile is radial about the center, so the shot's orientation does not matter.
        val mapping = lens.mapping(bitmap.width, bitmap.height)
        val params = DoubleArray(21)
        params[0] = mapping.axisX
        params[1] = mapping.axisY
        params[2] = mapping.scale
        for (k in 0 until 5) params[3 + k] = lens.distortion.getOrElse(k) { 0.0 }
        params[8] = lens.projection.ordinal.toDouble()
        params[9] = lens.focal
        for (k in 0 until 3) {
            params[10 + k] = lens.red.getOrElse(k) { if (k == 0) 1.0 else 0.0 }
            params[13 + k] = lens.blue.getOrElse(k) { if (k == 0) 1.0 else 0.0 }
            params[16 + k] = lens.vignette.getOrElse(k) { 0.0 }
        }
        params[19] = lens.vignetteScale / lens.calibrationScale
        params[20] = if (linear) 1.0 else 0.0
        if (!nativeUndistort(bitmap, params)) {
            bitmap.recycle()
            throw IOException("Not enough memory to correct the lens")
        }
        return bitmap
    }

    @JvmStatic private external fun nativeAlign(frames: Array<Bitmap>, focalHints: DoubleArray, progress: PanoProgress): DoubleArray?
    @JvmStatic private external fun nativeLayout(
        alignment: DoubleArray, frameWidth: Int, frameHeight: Int, projection: Int, crop: Boolean,
    ): IntArray?
    @JvmStatic private external fun nativeBlenderCreate(alignment: DoubleArray, layout: IntArray): Long
    @JvmStatic private external fun nativeBlenderAdd(handle: Long, index: Int, frame: Bitmap, progress: PanoProgress): Boolean
    @JvmStatic private external fun nativeBlenderFinish(handle: Long, output: Bitmap, progress: PanoProgress): Boolean
    @JvmStatic private external fun nativeBlenderFinishDng(
        handle: Long, fd: Int, make: String, model: String, progress: PanoProgress,
    ): Boolean
    @JvmStatic private external fun nativeBlenderRelease(handle: Long)
    @JvmStatic private external fun nativeUndistort(frame: Bitmap, params: DoubleArray): Boolean
}
