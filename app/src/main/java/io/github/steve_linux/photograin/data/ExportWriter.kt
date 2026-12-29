// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import io.github.steve_linux.photograin.model.BaseOrientation
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.CubeLut
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.IptcInfo
import io.github.steve_linux.photograin.model.LensCorrection
import io.github.steve_linux.photograin.model.OutputSharpening
import io.github.steve_linux.photograin.model.PxSize
import io.github.steve_linux.photograin.model.Signature
import io.github.steve_linux.photograin.model.Subjects
import io.github.steve_linux.photograin.render.ExportFinishing
import io.github.steve_linux.photograin.render.Exporter
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Date
import java.util.zip.Inflater

enum class ExportFormat(
    val mimeType: String,
    val extension: String,
    val label: String,
    val lossy: Boolean,
    /** Rendered and stored with 16 bits per channel instead of 8. */
    val deep: Boolean = false,
    /** Keeps transparency, such as a background removed with a cutout; the others turn it white. */
    val alpha: Boolean = false,
) {
    JPEG("image/jpeg", "jpg", "JPEG", lossy = true),
    PNG("image/png", "png", "PNG", lossy = false, alpha = true),
    WEBP("image/webp", "webp", "WebP", lossy = true, alpha = true),
    AVIF("image/avif", "avif", "AVIF", lossy = true),
    /** At quality 100 JPEG XL is mathematically lossless. */
    JXL("image/jxl", "jxl", "JPEG XL", lossy = true),
    /** 16 bits per channel, for further editing or printing: large files, no rounding to 8 bits. */
    TIFF("image/tiff", "tif", "TIFF 16 bit", lossy = false, deep = true),
}

@Serializable
data class ExportOptions(
    val format: ExportFormat = ExportFormat.JPEG,
    val quality: Int = 92,
    /** Null exports at full resolution. */
    val maxLongEdge: Int? = null,
    /** 2 or 4 enlarges the photo that many times (then [maxLongEdge] is ignored); 1 keeps its size. */
    val upscale: Int = 1,
    /** Enlarge with Real-ESRGAN instead of bicubic interpolation: slower, but it restores detail. */
    val aiUpscale: Boolean = false,
    /**
     * How much noise the AI enlargement removes, 0 to 1 (see AiUpscaler.DENOISE_LEVELS): low keeps
     * the texture and grain of a good photo, high cleans an old or heavily compressed one.
     */
    val aiUpscaleDenoise: Float = 0.5f,
    /** Location is dropped by default so shared photos do not reveal where they were taken. */
    val keepLocation: Boolean = false,
    /** sRGB suits the web and most viewers; wider spaces keep more color for printing or wide-gamut screens. */
    val colorProfile: ColorProfile = ColorProfile.SRGB,
    /** Camera, lens, exposure and date tags; off strips everything but what viewers need to show the pixels. */
    val keepMetadata: Boolean = true,
    /** Kinds of metadata left out even when [keepMetadata] is on; location follows [keepLocation]. */
    val dropped: Set<MetadataGroup> = emptySet(),
    /**
     * A photo edited in HDR is saved as Ultra HDR: a JPEG that looks the same as before on SDR
     * screens and carries a gain map for HDR ones. Needs Android 14; elsewhere it is the SDR JPEG.
     */
    val ultraHdr: Boolean = true,
    /** Title, caption, author, copyright and keywords written as IPTC, XMP and EXIF. */
    val iptc: IptcInfo = IptcInfo(),
    /** Sharpening for the screen or for paper, applied at the final size. */
    val sharpening: OutputSharpening = OutputSharpening(),
    /** A signature or watermark drawn on the photo; null draws none. */
    val signature: Signature? = null,
    /** File name template such as "{name}_web" (see ExportTemplates); blank follows the settings. */
    val nameTemplate: String = "",
) {
    /**
     * Whether an HDR edit gets its gain map: JPEG only, and not in Adobe RGB, which Ultra HDR
     * cannot use as the base image's color space.
     */
    val writesUltraHdr: Boolean
        get() = ultraHdr && format == ExportFormat.JPEG && colorProfile != ColorProfile.ADOBE_RGB


    /** The kinds of metadata this export carries. */
    val keptGroups: List<MetadataGroup>
        get() = if (!keepMetadata) {
            emptyList()
        } else {
            MetadataGroup.entries.filter { it !in dropped && (it != MetadataGroup.LOCATION || keepLocation) }
        }
}

/** Encodes a rendered bitmap, carries over useful metadata and writes it to a user-chosen document. */
object ExportWriter {
    /**
     * [aiSource] is the IPTC digital source type when generative AI substantially changed the
     * photo (see AiDisclosure): it is written as XMP whatever the metadata settings, as the EU
     * AI Act asks.
     */
    fun write(
        context: Context,
        bitmap: Bitmap,
        original: Uri,
        destination: Uri,
        options: ExportOptions,
        now: Date = Date(),
        aiSource: String? = null,
    ) {
        val iptc = options.iptc.expanded(now)
        // Sharpening and the signature are drawn into the bitmap itself (into a copy if it is immutable).
        val finished = ExportFinishing.apply(bitmap, options, iptc, now)
        try {
            encode(context, finished, original, destination, options, iptc, aiSource)
        } finally {
            if (finished !== bitmap) finished.recycle()
        }
    }

    private fun encode(
        context: Context,
        bitmap: Bitmap,
        original: Uri,
        destination: Uri,
        options: ExportOptions,
        iptc: IptcInfo,
        aiSource: String?,
    ) {
        if (options.format == ExportFormat.TIFF) {
            writeTiff(context, bitmap.width, bitmap.height, bitmap.colorSpace, original, destination, options, iptc, aiSource) { add ->
                BitmapRows(bitmap).read(bitmap.height, add)
            }
            return
        }
        if (options.format == ExportFormat.AVIF || options.format == ExportFormat.JXL) {
            val exif = runCatching { exifPayload(context, original, options, iptc) }.getOrNull()
            // AVIF names sRGB and Display P3 with CICP codes; Adobe RGB needs its ICC profile.
            val icc = if (options.format == ExportFormat.AVIF && options.colorProfile == ColorProfile.ADOBE_RGB) {
                iccProfile(ColorSpaces.of(options.colorProfile))
            } else {
                null
            }
            val marks = runCatching { ratingMarks(context, original, options) }.getOrNull()
            val xmp = IptcWriter.xmp(iptc, marks, aiSource)?.toByteArray(Charsets.UTF_8)
            val data = ImageCodecs.encode(options.format, bitmap, options.quality, options.colorProfile, exif, icc, xmp)
            val out = context.contentResolver.openOutputStream(destination, "wt")
                ?: throw IOException("Cannot write $destination")
            out.use { it.write(data) }
            return
        }
        val tmp = File.createTempFile("export", ".${options.format.extension}", context.cacheDir)
        try {
            tmp.outputStream().use { out ->
                check(bitmap.compress(compressFormat(options.format), options.quality, out)) { "Encoding failed" }
            }
            runCatching { copyMetadata(context, original, tmp, options, iptc) }
            val marks = runCatching { ratingMarks(context, original, options) }.getOrNull()
            // XMP and IPTC-IIM go in after ExifInterface, which would not keep them.
            val tagged = if (iptc.isEmpty && marks == null && aiSource == null) null else runCatching {
                val bytes = tmp.readBytes()
                when (options.format) {
                    ExportFormat.JPEG -> IptcWriter.intoJpeg(bytes, iptc, marks, aiSource)
                    ExportFormat.PNG -> IptcWriter.intoPng(bytes, iptc, marks, aiSource)
                    ExportFormat.WEBP -> IptcWriter.intoWebp(bytes, iptc, marks, aiSource)
                    else -> bytes
                }
            }.getOrNull()
            val out = context.contentResolver.openOutputStream(destination, "wt")
                ?: throw IOException("Cannot write $destination")
            out.use { stream ->
                if (tagged != null) stream.write(tagged) else tmp.inputStream().use { it.copyTo(stream) }
            }
        } finally {
            tmp.delete()
        }
    }

    /** The photo's rating, reject flag and color label for XMP, if the export keeps them and it has any. */
    private fun ratingMarks(context: Context, original: Uri, options: ExportOptions): XmpRating? {
        if (MetadataGroup.RATING !in options.keptGroups) return null
        val preferences = Preferences(context)
        return XmpRating.of(preferences.rating(original), preferences.flag(original), preferences.label(original))
    }

    private fun copyMetadata(context: Context, original: Uri, file: File, options: ExportOptions, iptc: IptcInfo) {
        val keepsLocation = MetadataGroup.LOCATION in options.keptGroups
        // The position is only in the original, which the system gives with the media location permission.
        val source = if (keepsLocation) {
            PhotoLocations.openExif(context, original)
        } else {
            runCatching { context.contentResolver.openInputStream(original)?.use { ExifInterface(it) } }.getOrNull()
        }
        val target = ExifInterface(file)
        if (source != null) {
            // Without a real position (no fix, or hidden by the system as zeros) no GPS block is written.
            val groups = options.keptGroups.filter { it != MetadataGroup.LOCATION || PhotoLocations.position(source) != null }
            for (tag in groups.flatMap { it.tags }) source.getAttribute(tag)?.let { target.setAttribute(tag, it) }
        }
        // What the user typed for this export wins over the camera's own author fields.
        if (iptc.creator.isNotBlank()) target.setAttribute(ExifInterface.TAG_ARTIST, iptc.creator)
        if (iptc.copyright.isNotBlank()) target.setAttribute(ExifInterface.TAG_COPYRIGHT, iptc.copyright)
        (iptc.caption.ifBlank { iptc.title }).takeIf { it.isNotBlank() }?.let {
            target.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, it)
        }
        target.setAttribute(ExifInterface.TAG_SOFTWARE, "Photograin")
        // EXIF can only name sRGB; anything else is "uncalibrated" and described by the embedded ICC profile.
        target.setAttribute(
            ExifInterface.TAG_COLOR_SPACE,
            if (options.colorProfile == ColorProfile.SRGB) ExifInterface.COLOR_SPACE_S_RGB.toString()
            else ExifInterface.COLOR_SPACE_UNCALIBRATED.toString(),
        )
        // Pixels are already rotated, so viewers must not rotate them again.
        target.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
        target.saveAttributes()
    }

    /**
     * Renders [edit] of [source] as [render] says (see Exporter.prepare) and writes it as
     * [options] do. A 16-bit TIFF, eight bytes a pixel in memory, goes to the file band by band
     * when nothing has to be drawn on the whole photo; anything else is rendered first.
     * [onProgress] may throw to stop.
     */
    fun renderAndWrite(
        context: Context,
        source: RegionSource,
        base: BaseOrientation,
        edit: EditState,
        lut: CubeLut?,
        profileLut: CubeLut?,
        subjects: Subjects?,
        lens: LensCorrection?,
        render: ExportOptions,
        options: ExportOptions,
        original: Uri,
        destination: Uri,
        aiSource: String?,
        onProgress: (Float) -> Unit,
    ) {
        val backdrop = Backdrops.forEdit(context, edit)
        fun draw(onBand: Exporter.Band?) = Exporter.render(
            source, base, edit, lut, render.maxLongEdge, render.colorProfile, render.upscale, render.format.deep,
            subjects = subjects, opaque = !render.format.alpha, inpaint = ObjectRemover.with(context),
            lensCorrection = lens, backdrop = backdrop, profileLut = profileLut, gainMap = render.writesUltraHdr,
            onBand = onBand, onProgress = onProgress,
        )
        try {
            if (options.format == ExportFormat.TIFF && !options.sharpening.enabled && options.signature == null && Exporter.canBand(edit)) {
                val size = Exporter.outputSize(PxSize(source.width, source.height), base, edit, render.maxLongEdge, render.upscale)
                writeTiff(
                    context, size.width, size.height, ColorSpaces.of(render.colorProfile), original, destination, options,
                    options.iptc.expanded(Date()), aiSource,
                ) { add ->
                    var rows: BitmapRows? = null
                    draw { band, _, count -> (rows ?: BitmapRows(band).also { rows = it }).read(count, add) }.recycle()
                }
            } else {
                val bitmap = draw(null)
                try {
                    // Cancelled while the last part was drawn: nothing is written.
                    onProgress(1f)
                    write(context, bitmap, original, destination, options, aiSource = aiSource)
                } finally {
                    bitmap.recycle()
                }
            }
        } finally {
            backdrop?.recycle()
        }
    }

    /**
     * Reads the rows of [bitmap] as 16-bit RGB samples. A half-float bitmap keeps the precision
     * of the render; an 8-bit one (no half-float rendering on this GPU) is widened.
     */
    private class BitmapRows(private val bitmap: Bitmap) {
        private val w = bitmap.width
        private val deep = bitmap.config == Bitmap.Config.RGBA_F16

        // Rows are copied out some at a time: a full copy of a large half-float photo would double its memory.
        private val step = maxOf(1, (4 shl 20) / (w * 8))
        private val buffer = ByteBuffer.allocateDirect(w * step * (if (deep) 8 else 4)).order(ByteOrder.nativeOrder())
        private val samples = ShortArray(w * 3)

        /** Gives [add] the first [count] rows, in an array it may change. */
        fun read(count: Int, add: (ShortArray) -> Unit) {
            for (top in 0 until count step step) {
                val rows = minOf(step, count - top)
                val part = Bitmap.createBitmap(bitmap, 0, top, w, rows)
                buffer.clear()
                part.copyPixelsToBuffer(buffer)
                if (part !== bitmap) part.recycle()
                // The copy leaves the position at the end, and a view starts at the position.
                buffer.rewind()
                val halves = buffer.asShortBuffer()
                for (r in 0 until rows) {
                    for (x in 0 until w) for (c in 0 until 3) {
                        val at = (r * w + x) * 4 + c
                        samples[x * 3 + c] = if (deep) {
                            (HalfFloats.toFloat(halves.get(at)).coerceIn(0f, 1f) * 65535f + 0.5f).toInt().toShort()
                        } else {
                            ((buffer.get(at).toInt() and 0xFF) * 257).toShort()
                        }
                    }
                    add(samples)
                }
            }
        }
    }

    /** Writes a [width] x [height] 16-bit TIFF in [space] of the rows that [rows] adds, from the top. */
    private fun writeTiff(
        context: Context,
        width: Int,
        height: Int,
        space: ColorSpace?,
        original: Uri,
        destination: Uri,
        options: ExportOptions,
        iptc: IptcInfo,
        aiSource: String?,
        rows: (add: (ShortArray) -> Unit) -> Unit,
    ) {
        val exif = runCatching { exifPayload(context, original, options, iptc) }.getOrNull()
        val marks = runCatching { ratingMarks(context, original, options) }.getOrNull()
        val xmp = IptcWriter.xmp(iptc, marks, aiSource)?.toByteArray(Charsets.UTF_8)
        val iim = IptcWriter.iim(iptc)
        val icc = space?.let(::iccProfile)
        val tmp = File.createTempFile("export", ".tif", context.cacheDir)
        try {
            TiffWriter.write(tmp, width, height, icc, exif, "Photograin", xmp, iim, rows)
            val out = context.contentResolver.openOutputStream(destination, "wt")
                ?: throw IOException("Cannot write $destination")
            out.use { stream -> tmp.inputStream().use { it.copyTo(stream) } }
        } finally {
            tmp.delete()
        }
    }

    /**
     * The EXIF block (TIFF form) the export would carry. ExifInterface cannot write AVIF or JPEG XL,
     * so the tags are written into a 1x1 JPEG and its APP1 segment is lifted out.
     */
    private fun exifPayload(context: Context, original: Uri, options: ExportOptions, iptc: IptcInfo): ByteArray? {
        val tmp = File.createTempFile("exif", ".jpg", context.cacheDir)
        try {
            val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            tmp.outputStream().use { pixel.compress(Bitmap.CompressFormat.JPEG, 50, it) }
            pixel.recycle()
            copyMetadata(context, original, tmp, options, iptc)
            return jpegExif(tmp.readBytes())
        } finally {
            tmp.delete()
        }
    }

    /** The TIFF data of the first "Exif" APP1 segment of a JPEG file. */
    internal fun jpegExif(jpeg: ByteArray): ByteArray? {
        var i = 2
        while (i + 4 <= jpeg.size && jpeg[i] == 0xFF.toByte()) {
            val marker = jpeg[i + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break  // image data follows: no more metadata
            val length = ((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF)
            val start = i + 4
            val end = i + 2 + length
            if (end > jpeg.size) break
            if (marker == 0xE1 && end - start > 6 && String(jpeg, start, 6, Charsets.ISO_8859_1) == "Exif\u0000\u0000") {
                return jpeg.copyOfRange(start + 6, end)
            }
            i = end
        }
        return null
    }

    /**
     * ICC profile bytes for [space], as Android embeds them: taken from a 1x1 PNG's iCCP chunk, or
     * for sRGB, which PNG names with a chunk of its own instead, from a 1x1 JPEG.
     */
    private fun iccProfile(space: ColorSpace): ByteArray? = pngIcc(space) ?: runCatching {
        val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888, false, space)
        val jpeg = ByteArrayOutputStream().also { pixel.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        pixel.recycle()
        jpegIcc(jpeg)
    }.getOrNull()

    /** The ICC profile in a JPEG's "ICC_PROFILE" APP2 segments, joined in order. */
    internal fun jpegIcc(jpeg: ByteArray): ByteArray? {
        val chunks = sortedMapOf<Int, ByteArray>()
        var i = 2
        while (i + 4 <= jpeg.size && jpeg[i] == 0xFF.toByte()) {
            val marker = jpeg[i + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break
            val length = ((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF)
            val start = i + 4
            val end = i + 2 + length
            if (end > jpeg.size) break
            // "ICC_PROFILE\0", then the chunk's number and the chunk count.
            if (marker == 0xE2 && end - start > 14 && String(jpeg, start, 12, Charsets.ISO_8859_1) == "ICC_PROFILE\u0000") {
                chunks[jpeg[start + 12].toInt() and 0xFF] = jpeg.copyOfRange(start + 14, end)
            }
            i = end
        }
        if (chunks.isEmpty()) return null
        return chunks.values.reduce { acc, b -> acc + b }
    }

    private fun pngIcc(space: ColorSpace): ByteArray? = runCatching {
        val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888, false, space)
        val png = ByteArrayOutputStream().also { pixel.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        pixel.recycle()
        var i = 8
        while (i + 8 <= png.size) {
            val length = ((png[i].toInt() and 0xFF) shl 24) or ((png[i + 1].toInt() and 0xFF) shl 16) or
                ((png[i + 2].toInt() and 0xFF) shl 8) or (png[i + 3].toInt() and 0xFF)
            if (String(png, i + 4, 4, Charsets.ISO_8859_1) == "iCCP") {
                // Profile name, a zero byte, the compression method (zlib), then the profile.
                var p = i + 8
                while (png[p] != 0.toByte()) p++
                val inflater = Inflater()
                inflater.setInput(png, p + 2, i + 8 + length - (p + 2))
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (!inflater.finished()) {
                    val n = inflater.inflate(buffer)
                    if (n == 0 && inflater.needsInput()) break
                    out.write(buffer, 0, n)
                }
                inflater.end()
                return@runCatching out.toByteArray()
            }
            i += 12 + length
        }
        null
    }.getOrNull()

    private fun compressFormat(format: ExportFormat): Bitmap.CompressFormat = when (format) {
        ExportFormat.JPEG -> Bitmap.CompressFormat.JPEG
        ExportFormat.PNG -> Bitmap.CompressFormat.PNG
        ExportFormat.WEBP -> if (Build.VERSION.SDK_INT >= 30) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        ExportFormat.AVIF, ExportFormat.JXL, ExportFormat.TIFF -> throw IllegalArgumentException("$format is encoded natively")
    }
}
