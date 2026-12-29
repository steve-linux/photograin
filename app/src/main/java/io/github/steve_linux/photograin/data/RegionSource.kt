// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.RawColor
import java.io.Closeable
import java.io.FileInputStream
import java.io.IOException

/** Decodes arbitrary rectangles of the full-resolution original, as stored (no EXIF rotation). */
interface RegionSource : Closeable {
    val width: Int
    val height: Int

    /** Color space of the decoded pixels, which the edit is rendered in. */
    val profile: ColorProfile

    /** White balance data when the source is a RAW file, which its presets are worked out from. */
    val rawColor: RawColor? get() = null

    /** Decodes [rect] (source pixels), downsampled by the power of two [sampleSize]. */
    fun decode(rect: Rect, sampleSize: Int): Bitmap

    /**
     * The photo this source is worked out from, without the slow AI steps (noise reduction,
     * enlargement), for a quick small look at the whole of it: the same picture over the same
     * normalized area, maybe of another size.
     */
    val plain: RegionSource get() = this

    companion object {
        /**
         * Opens [uri] with [BitmapRegionDecoder] so huge images never need to fit in memory
         * at once, falling back to a full decode for formats it does not support.
         *
         * [longEdge] is the size of the picture wanted, when it is a small one: a RAW file twice
         * as large or more is then developed at half its size, several times faster.
         */
        fun open(context: Context, uri: Uri, longEdge: Int? = null): RegionSource {
            val resolver = context.contentResolver
            if (RawImage.isRaw(resolver.getType(uri), ImageLoader.queryName(context, uri))) {
                val info = RawImage.probe(context, uri)
                val half = longEdge != null && maxOf(info.width, info.height) / 2 >= longEdge
                return BitmapRegionSource(RawImage.develop(context, uri, halfSize = half), ColorSpaces.RAW_WORKING_SPACE, info.color)
            }
            if (ImageCodecs.isJxl(resolver.getType(uri), ImageLoader.queryName(context, uri))) {
                val (bitmap, profile) = ImageCodecs.decodeJxl(context, uri)
                return BitmapRegionSource(bitmap, profile)
            }
            if (TiffReader.isTiff(resolver.getType(uri), ImageLoader.queryName(context, uri))) return TiffRegionSource.open(context, uri)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            // A TIFF whose name and type do not say so: Android cannot decode it, this reader can.
            if (bounds.outWidth <= 0 && TiffRegionSource.looksLikeTiff(context, uri)) return TiffRegionSource.open(context, uri)
            val profile = ColorSpaces.workingSpaceFor(bounds.outColorSpace)
            val decoder = runCatching {
                resolver.openInputStream(uri)?.use { stream ->
                    if (Build.VERSION.SDK_INT >= 31) {
                        BitmapRegionDecoder.newInstance(stream)
                    } else {
                        @Suppress("DEPRECATION")
                        BitmapRegionDecoder.newInstance(stream, false)
                    }
                }
            }.getOrNull()
            if (decoder != null) return DecoderRegionSource(decoder, profile)

            val bitmap = resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inPreferredColorSpace = ColorSpaces.of(profile)
                })
            } ?: throw IOException("Cannot decode $uri")
            return BitmapRegionSource(bitmap, profile)
        }
    }
}

private class DecoderRegionSource(
    private val decoder: BitmapRegionDecoder,
    override val profile: ColorProfile,
) : RegionSource {
    override val width get() = decoder.width
    override val height get() = decoder.height

    override fun decode(rect: Rect, sampleSize: Int): Bitmap {
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpaces.of(profile)
        }
        return decoder.decodeRegion(rect, options) ?: throw IOException("Region decode failed for $rect")
    }

    override fun close() = decoder.recycle()
}

private class BitmapRegionSource(
    private val bitmap: Bitmap,
    override val profile: ColorProfile,
    override val rawColor: RawColor? = null,
) : RegionSource {
    override val width get() = bitmap.width
    override val height get() = bitmap.height

    override fun decode(rect: Rect, sampleSize: Int): Bitmap {
        val region = Bitmap.createBitmap(bitmap, rect.left, rect.top, rect.width(), rect.height())
        if (sampleSize <= 1) return region
        val w = maxOf(1, (rect.width() + sampleSize - 1) / sampleSize)
        val h = maxOf(1, (rect.height() + sampleSize - 1) / sampleSize)
        return Bitmap.createScaledBitmap(region, w, h, true).also { if (it !== region) region.recycle() }
    }

    override fun close() = bitmap.recycle()
}

/**
 * A TIFF read a region at a time by [TiffReader]: only the strips or tiles a region covers are
 * read, so the whole photo never sits in memory, which a 16-bit TIFF of a large photo would need.
 */
class TiffRegionSource private constructor(
    private val file: ParcelFileDescriptor,
    private val stream: FileInputStream,
    val reader: TiffReader,
) : RegionSource {
    override val width get() = reader.width
    override val height get() = reader.height
    override val profile get() = reader.profile

    override fun decode(rect: Rect, sampleSize: Int): Bitmap {
        val w = maxOf(1, (rect.width() + sampleSize - 1) / sampleSize)
        val h = maxOf(1, (rect.height() + sampleSize - 1) / sampleSize)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, ColorSpaces.of(profile))
        try {
            reader.decode(rect.left, rect.top, rect.right, rect.bottom, sampleSize) { y, row -> bitmap.setPixels(row, 0, w, 0, y, w, 1) }
        } catch (e: Exception) {
            bitmap.recycle()
            throw e
        }
        return bitmap
    }

    override fun close() {
        reader.close()
        stream.close()
        file.close()
    }

    companion object {
        fun open(context: Context, uri: Uri): TiffRegionSource {
            val file = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("Cannot open $uri")
            val stream = FileInputStream(file.fileDescriptor)
            return try {
                TiffRegionSource(file, stream, TiffReader.open(stream.channel, context.cacheDir))
            } catch (e: Exception) {
                stream.close()
                file.close()
                throw e
            }
        }

        /** Whether [uri] starts like a TIFF file, whatever its name. */
        fun looksLikeTiff(context: Context, uri: Uri): Boolean = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val head = ByteArray(4)
                input.read(head) == 4 && (
                    head.contentEquals(byteArrayOf(0x49, 0x49, 42, 0)) || head.contentEquals(byteArrayOf(0x4D, 0x4D, 0, 42))
                    )
            }
        }.getOrNull() == true
    }
}
