// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import io.github.steve_linux.photograin.model.RawColor
import java.io.File
import java.io.IOException

/** Camera RAW files, developed by LibRaw through the native photograin_raw library. */
object RawImage {
    /** Stored size before orientation, plus the EXIF orientation tag LibRaw found. */
    class Info(
        val width: Int, val height: Int, val exifOrientation: Int,
        val make: String, val model: String, val lens: String, val focal: Double, val aperture: Double,
        /** White balance data, or null for sensors that are not plain RGB. */
        val color: RawColor? = null,
        /** A DNG that corrects its own lens distortion (as phones' do), so no Lensfun profile applies. */
        val correctsLens: Boolean = false,
    )

    private val EXTENSIONS = setOf(
        "3fr", "ari", "arw", "bay", "cr2", "cr3", "crw", "dcr", "dng", "erf", "fff", "gpr", "iiq",
        "k25", "kdc", "mdc", "mef", "mos", "mrw", "nef", "nrw", "orf", "pef", "ptx", "raf", "raw",
        "rw2", "rwl", "sr2", "srf", "srw", "x3f",
    )

    /** MIME types offered to the system picker alongside all images, for providers that report them. */
    val MIME_TYPES = arrayOf(
        "image/x-adobe-dng", "image/x-canon-cr2", "image/x-canon-cr3", "image/x-nikon-nef",
        "image/x-sony-arw", "image/x-fuji-raf", "image/x-olympus-orf", "image/x-panasonic-rw2",
        "image/x-pentax-pef", "image/x-samsung-srw",
    )

    private val loaded by lazy { runCatching { System.loadLibrary("photograin_raw") }.isSuccess }

    fun isRaw(mimeType: String?, displayName: String?): Boolean {
        if (mimeType != null && mimeType in MIME_TYPES) return true
        val ext = displayName?.substringAfterLast('.', "")?.lowercase() ?: return false
        return ext in EXTENSIONS
    }

    fun probe(context: Context, uri: Uri): Info = withPath(context, uri) { path ->
        val color = FloatArray(RawColor.PACKED_SIZE)
        val v = nativeProbe(path, color) ?: throw IOException("Cannot read $uri")
        Info(
            v[0].toInt(), v[1].toInt(), flipToExif(v[2].toInt()), v[3], v[4], v[5],
            v[6].toDoubleOrNull() ?: 0.0, v[7].toDoubleOrNull() ?: 0.0, RawColor.unpack(color)?.withCamera("${v[3]} ${v[4]}"),
            correctsLens = v.getOrNull(8) == "1",
        )
    }

    /**
     * Develops the whole file into a half-float bitmap, so pushing exposure or shadows does not
     * band like 8-bit data would. [halfSize] halves each side and is several times faster.
     * [autoBright] off keeps the exposure the camera recorded, so bracketed shots stay apart.
     * [linear] skips the tone curve and the gamma, keeping values proportional to the light (for HDR DNGs).
     */
    fun develop(
        context: Context, uri: Uri, halfSize: Boolean, autoBright: Boolean = true, linear: Boolean = false,
    ): Bitmap = withPath(context, uri) { path ->
        // Demosaicing and highlight reconstruction as chosen in Settings.
        val settings = SettingsStore.get(context).value
        val handle = nativeDevelop(path, halfSize, autoBright, settings.rawDemosaic.ordinal, settings.rawHighlights, linear)
        try {
            val bitmap = Bitmap.createBitmap(nativeWidth(handle), nativeHeight(handle), Bitmap.Config.RGBA_F16)
            nativeCopyTo(handle, bitmap)
            bitmap
        } finally {
            nativeRelease(handle)
        }
    }

    /** The camera's embedded JPEG preview, or null when the file has none. */
    fun embeddedPreview(context: Context, uri: Uri, maxLongEdge: Int): Bitmap? = runCatching {
        val jpeg = withPath(context, uri) { nativeThumbnail(it) } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxLongEdge) sample *= 2
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    /** LibRaw flip codes to the EXIF orientation tags [io.github.steve_linux.photograin.model.BaseOrientation] reads. */
    private fun flipToExif(flip: Int) = when (flip) {
        3 -> 3
        5 -> 8
        6 -> 6
        else -> 1
    }

    /**
     * LibRaw reads by path. Try reopening a regular descriptor through /proc/self/fd first.
     * Some providers expose descriptors that the app cannot reopen by path, even when they
     * report a regular file. Read those through the provider and give LibRaw a cache file.
     */
    private inline fun <T> withPath(context: Context, uri: Uri, block: (String) -> T): T {
        if (!loaded) throw IOException("RAW support is not available on this device")
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("Cannot open $uri")
        var directError: IOException? = null
        pfd.use {
            if (isRegularFile(it)) {
                try {
                    return block("/proc/self/fd/${it.fd}")
                } catch (e: IOException) {
                    directError = e
                }
            }
        }
        val copy = File.createTempFile("raw", null, context.cacheDir)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                copy.outputStream().use { input.copyTo(it) }
            } ?: throw IOException("Cannot open $uri")
            return block(copy.path)
        } catch (e: IOException) {
            directError?.let(e::addSuppressed)
            throw e
        } finally {
            copy.delete()
        }
    }

    private fun isRegularFile(pfd: ParcelFileDescriptor) =
        runCatching { OsConstants.S_ISREG(Os.fstat(pfd.fileDescriptor).st_mode) }.getOrDefault(false)

    @JvmStatic private external fun nativeProbe(path: String, color: FloatArray): Array<String>?
    @JvmStatic private external fun nativeDevelop(
        path: String, halfSize: Boolean, autoBright: Boolean, demosaic: Int, reconstructHighlights: Boolean,
        linear: Boolean,
    ): Long
    @JvmStatic private external fun nativeWidth(handle: Long): Int
    @JvmStatic private external fun nativeHeight(handle: Long): Int
    @JvmStatic private external fun nativeCopyTo(handle: Long, bitmap: Bitmap)
    @JvmStatic private external fun nativeRelease(handle: Long)
    @JvmStatic private external fun nativeThumbnail(path: String): ByteArray?
}
