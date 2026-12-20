// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import io.github.steve_linux.photograin.model.EditReplay
import io.github.steve_linux.photograin.model.PxSize
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * Encodes the frames of an [EditReplay] into an H.264 MP4: each frame is drawn with a Canvas
 * straight onto the encoder's input surface, from one rendered picture per stage.
 */
object ReplayVideo {
    private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
    private const val TIMEOUT_US = 10_000L

    /** What a frame's caption says, already in the user's language. */
    class Captions(
        val original: String,
        val result: String,
        val before: String,
        val after: String,
        val steps: Map<EditReplay.Step, String>,
    )

    /**
     * Writes [frames] of [pictures] (one per stage, the same shape as [size] or near it) to
     * [file], at [EditReplay.FPS] frames a second. [onProgress] gets 0..1.
     */
    fun write(
        file: File,
        size: PxSize,
        pictures: List<Bitmap>,
        frames: List<EditReplay.Frame>,
        captions: Captions,
        onProgress: (Float) -> Unit,
    ) {
        val format = MediaFormat.createVideoFormat(MIME, size.width, size.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate(size))
            setInteger(MediaFormat.KEY_FRAME_RATE, EditReplay.FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        val codec = MediaCodec.createEncoderByType(MIME)
        file.parentFile?.mkdirs()
        file.delete()
        val samples = mutableListOf<Sample>()
        var outputFormat: MediaFormat? = null
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            codec.start()
            val info = MediaCodec.BufferInfo()
            fun drain(endOfStream: Boolean) {
                while (true) {
                    val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                    when {
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outputFormat = codec.outputFormat
                        index < 0 -> if (!endOfStream) return
                        else -> {
                            val buffer = codec.getOutputBuffer(index)
                            if (buffer != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                val data = ByteArray(info.size)
                                buffer.position(info.offset)
                                buffer.get(data)
                                samples += Sample(data, info.presentationTimeUs, info.flags)
                            }
                            codec.releaseOutputBuffer(index, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                        }
                    }
                }
            }
            val painter = FramePainter(size, captions)
            try {
                frames.forEachIndexed { n, frame ->
                    val canvas = surface.lockHardwareCanvas()
                    try {
                        painter.draw(canvas, pictures, frame)
                    } finally {
                        surface.unlockCanvasAndPost(canvas)
                    }
                    drain(endOfStream = false)
                    onProgress((n + 1f) / frames.size)
                }
                codec.signalEndOfInputStream()
                drain(endOfStream = true)
            } finally {
                surface.release()
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
        mux(file, checkNotNull(outputFormat) { "The encoder gave no format" }, samples)
    }

    private class Sample(val data: ByteArray, val codecTimeUs: Long, val flags: Int)

    /**
     * Writes [samples] to [file]. A surface stamps each frame with the time it was drawn, which
     * says nothing of the video's pace: the frames keep their order (the n-th earliest time is
     * the n-th frame) and get the times of a steady [EditReplay.FPS].
     */
    private fun mux(file: File, format: MediaFormat, samples: List<Sample>) {
        val rank = IntArray(samples.size)
        samples.indices.sortedBy { samples[it].codecTimeUs }.forEachIndexed { r, i -> rank[i] = r }
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val track = muxer.addTrack(format)
            muxer.start()
            val info = MediaCodec.BufferInfo()
            samples.forEachIndexed { i, sample ->
                val time = rank[i] * 1_000_000L / EditReplay.FPS
                info.set(0, sample.data.size, time, sample.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer.writeSampleData(track, ByteBuffer.wrap(sample.data), info)
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
    }

    /** About 0.17 bits a pixel at 30 frames a second: clean for a still picture that changes slowly. */
    private fun bitRate(size: PxSize): Int = max(4_000_000, min(20_000_000, (size.width.toLong() * size.height * 5).toInt()))

    /** Draws one frame: the pictures, faded or split, and its caption. */
    private class FramePainter(private val size: PxSize, private val captions: Captions) {
        private val picturePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val textSize = size.height.coerceAtMost(size.width) * 0.045f
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = this@FramePainter.textSize
            isFakeBoldText = true
        }
        private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 0, 0, 0) }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeWidth = max(2f, size.width / 400f)
        }

        fun draw(canvas: Canvas, pictures: List<Bitmap>, frame: EditReplay.Frame) {
            canvas.drawColor(Color.BLACK)
            val w = size.width.toFloat()
            if (frame.split >= 0f) {
                picture(canvas, pictures.last(), 255)
                val x = frame.split * w
                canvas.save()
                canvas.clipRect(0f, 0f, x, size.height.toFloat())
                picture(canvas, pictures.first(), 255)
                canvas.restore()
                if (x > 0f && x < w) canvas.drawLine(x, 0f, x, size.height.toFloat(), linePaint)
                if (frame.split <= 0.55f && frame.split >= 0.45f) {
                    caption(canvas, captions.before, x / 2f)
                    caption(canvas, captions.after, x + (w - x) / 2f)
                }
                return
            }
            picture(canvas, pictures[frame.from], 255)
            if (frame.to != frame.from && frame.mix > 0f) picture(canvas, pictures[frame.to], (frame.mix * 255).toInt())
            val text = when (frame.caption) {
                EditReplay.Caption.ORIGINAL -> captions.original
                EditReplay.Caption.RESULT -> captions.result
                else -> frame.step?.let { captions.steps[it] }
            }
            if (text != null) caption(canvas, text, w / 2f)
        }

        /** [bitmap] filling the frame, centered: a shape a little off is cut at the edges. */
        private fun picture(canvas: Canvas, bitmap: Bitmap, alpha: Int) {
            val scale = max(size.width / bitmap.width.toFloat(), size.height / bitmap.height.toFloat())
            val dw = bitmap.width * scale
            val dh = bitmap.height * scale
            val left = (size.width - dw) / 2f
            val top = (size.height - dh) / 2f
            picturePaint.alpha = alpha
            canvas.drawBitmap(bitmap, null, RectF(left, top, left + dw, top + dh), picturePaint)
        }

        /** [text] on a dark rounded label near the bottom, centered on [centerX]. */
        private fun caption(canvas: Canvas, text: String, centerX: Float) {
            val width = textPaint.measureText(text)
            val padX = textSize * 0.7f
            val padY = textSize * 0.4f
            val bottom = size.height - textSize * 1.6f
            val top = bottom - textSize - 2 * padY
            val left = (centerX - width / 2f - padX).coerceIn(0f, max(0f, size.width - width - 2 * padX))
            val rect = RectF(left, top, left + width + 2 * padX, bottom)
            canvas.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, pillPaint)
            val baseline = rect.centerY() - (textPaint.ascent() + textPaint.descent()) / 2f
            canvas.drawText(text, rect.left + padX, baseline, textPaint)
        }
    }
}
