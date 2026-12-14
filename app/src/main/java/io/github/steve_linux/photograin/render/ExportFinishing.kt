// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import io.github.steve_linux.photograin.data.ExportOptions
import io.github.steve_linux.photograin.data.HalfFloats
import io.github.steve_linux.photograin.model.ExportTemplates
import io.github.steve_linux.photograin.model.IptcInfo
import io.github.steve_linux.photograin.model.OutputSharpening
import io.github.steve_linux.photograin.model.PxSize
import io.github.steve_linux.photograin.model.Signature
import io.github.steve_linux.photograin.model.UnsharpMask
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Date

/** The last touches of an export, on the rendered pixels at their final size: output sharpening, then the signature. */
object ExportFinishing {
    private const val BAND = 256

    /**
     * Sharpens [bitmap] and draws the signature of [options] on it, in place when it is mutable,
     * otherwise on a copy, which is returned. [iptc] (tokens already filled) names the creator
     * and title a signature may show.
     */
    fun apply(bitmap: Bitmap, options: ExportOptions, iptc: IptcInfo, now: Date = Date()): Bitmap {
        val signature = options.signature
        val text = signature?.let { ExportTemplates.expandText(it.text, iptc.creator, now, iptc.title) }.orEmpty()
        if (!options.sharpening.enabled && text.isBlank()) return bitmap
        val target = if (bitmap.isMutable) bitmap else bitmap.copy(bitmap.config ?: Bitmap.Config.ARGB_8888, true)
        if (options.sharpening.enabled) sharpen(target, options.sharpening)
        if (signature != null && text.isNotBlank()) drawSignature(target, signature, text)
        return target
    }

    /**
     * Unsharp mask over [bitmap] a band of rows at a time, so a large photo needs no full copy.
     * Pixels are copied raw, without color conversion, so a wide-gamut export keeps its space.
     */
    fun sharpen(bitmap: Bitmap, sharpening: OutputSharpening) {
        val config = bitmap.config
        val deep = config == Bitmap.Config.RGBA_F16
        if (!deep && config != Bitmap.Config.ARGB_8888) return
        val w = bitmap.width
        val h = bitmap.height
        val m = UnsharpMask.margin(sharpening.sigma)
        val bytesPerPixel = if (deep) 8 else 4
        val maxValue = if (deep) 1f else 255f
        val rowBytes = w * bytesPerPixel
        val buffer = ByteBuffer.allocateDirect(rowBytes * (BAND + 2 * m)).order(ByteOrder.nativeOrder())
        val floats = FloatArray(w * (BAND + 2 * m) * 4)
        // The rows just above a band as they were before sharpening: the band's blur must not see sharpened pixels.
        var savedAbove: ByteArray? = null
        val canvas = Canvas(bitmap)
        val replace = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
        var y0 = 0
        while (y0 < h) {
            val y1 = minOf(h, y0 + BAND)
            val top = maxOf(0, y0 - m)
            val bottom = minOf(h, y1 + m)
            val rows = bottom - top
            val part = Bitmap.createBitmap(bitmap, 0, top, w, rows)
            buffer.clear()
            part.copyPixelsToBuffer(buffer)
            if (part !== bitmap) part.recycle()
            val bytes = ByteArray(rows * rowBytes)
            buffer.rewind()
            buffer.get(bytes)
            savedAbove?.let { saved ->
                // The previous band saved exactly the rows from top to y0.
                System.arraycopy(saved, 0, bytes, 0, minOf(saved.size, (y0 - top) * rowBytes))
            }
            // Keep the last rows of this band's own part, unsharpened, for the next band.
            val keep = minOf(m, y1 - y0)
            savedAbove = bytes.copyOfRange((y1 - keep - top) * rowBytes, (y1 - top) * rowBytes)

            decode(bytes, floats, w * rows, deep)
            UnsharpMask.apply(floats, w, rows, sharpening.sigma, sharpening.strength, maxValue, first = y0 - top, last = y1 - top)
            encode(floats, bytes, w * rows, deep)

            val inner = y1 - y0
            val out = Bitmap.createBitmap(w, inner, config, bitmap.hasAlpha(), bitmap.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB))
            out.isPremultiplied = bitmap.isPremultiplied
            val innerBuffer = ByteBuffer.wrap(bytes, (y0 - top) * rowBytes, inner * rowBytes).slice()
            out.copyPixelsFromBuffer(innerBuffer)
            canvas.drawBitmap(out, 0f, y0.toFloat(), replace)
            out.recycle()
            y0 = y1
        }
    }

    private fun decode(bytes: ByteArray, out: FloatArray, pixels: Int, deep: Boolean) {
        if (deep) {
            val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).asShortBuffer()
            for (i in 0 until pixels * 4) out[i] = HalfFloats.toFloat(shorts.get(i))
        } else {
            for (i in 0 until pixels * 4) out[i] = (bytes[i].toInt() and 0xFF).toFloat()
        }
    }

    private fun encode(values: FloatArray, bytes: ByteArray, pixels: Int, deep: Boolean) {
        if (deep) {
            val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).asShortBuffer()
            // Alpha is untouched, so only the colors are written back.
            for (i in 0 until pixels) for (c in 0 until 3) shorts.put(i * 4 + c, HalfFloats.fromFloat(values[i * 4 + c]))
        } else {
            for (i in 0 until pixels) for (c in 0 until 3) {
                bytes[i * 4 + c] = (values[i * 4 + c] + 0.5f).toInt().coerceIn(0, 255).toByte()
            }
        }
    }

    /** Draws [text] as [signature] over the whole of [bitmap]. */
    fun drawSignature(bitmap: Bitmap, signature: Signature, text: String) {
        val total = PxSize(bitmap.width, bitmap.height)
        val probe = signature.toTextItem(text)
        val box = DecorPainter.bounds(probe, total)
        val (x, y) = signature.center(total, box.width(), box.height())
        DecorPainter.drawTexts(Canvas(bitmap), total, listOf(signature.toTextItem(text, x, y)))
    }
}
