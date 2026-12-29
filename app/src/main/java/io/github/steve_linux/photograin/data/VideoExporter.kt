// SPDX-License-Identifier: GPL-3.0-or-later
@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package io.github.steve_linux.photograin.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import io.github.steve_linux.photograin.model.CubeLut
import io.github.steve_linux.photograin.model.VideoAdjustments
import io.github.steve_linux.photograin.model.VideoEdit
import io.github.steve_linux.photograin.render.PipelineEffect
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exports an edited video with Media3 Transformer: the kept part, every frame developed by
 * Photograin's pipeline, the sound kept or removed, HDR tone-mapped to SDR. Everything runs
 * on the phone. Use from the main thread.
 */
class VideoExporter(private val context: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private var transformer: Transformer? = null
    private var poll: Runnable? = null

    val running: Boolean get() = transformer != null

    /**
     * Writes [source] edited by [edit] (with [lut] for its look) to [output], an MP4 file.
     * [onProgress] gets 0..1 now and then; [onDone] gets null on success or the error.
     */
    fun start(
        source: Uri,
        edit: VideoEdit,
        durationMs: Long,
        lut: CubeLut?,
        output: File,
        onProgress: (Float) -> Unit,
        onDone: (Throwable?) -> Unit,
    ) {
        check(transformer == null) { "An export is running" }
        val range = edit.range(durationMs)
        val clipping = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(range.first)
            .apply { if (range.last < durationMs) setEndPositionMs(range.last) }
            .build()
        val item = MediaItem.Builder().setUri(source).setClippingConfiguration(clipping).build()
        val effects = if (edit.isColorNeutral) {
            emptyList()
        } else {
            listOf(PipelineEffect(VideoAdjustments.sanitize(edit.adjustments), lut))
        }
        val edited = EditedMediaItem.Builder(item)
            .setRemoveAudio(edit.removeAudio)
            .setEffects(Effects(emptyList(), effects))
            .build()
        val composition = Composition.Builder(EditedMediaItemSequence.Builder(edited).build())
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()

        output.parentFile?.mkdirs()
        output.delete()
        val t = Transformer.Builder(context)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    finish()
                    onDone(null)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    finish()
                    output.delete()
                    onDone(exportException)
                }
            })
            .build()
        transformer = t
        val holder = ProgressHolder()
        val tick = object : Runnable {
            override fun run() {
                val current = transformer ?: return
                if (current.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress(holder.progress / 100f)
                }
                handler.postDelayed(this, PROGRESS_INTERVAL_MS)
            }
        }
        poll = tick
        t.start(composition, output.absolutePath)
        handler.postDelayed(tick, PROGRESS_INTERVAL_MS)
    }

    fun cancel() {
        transformer?.cancel()
        finish()
    }

    private fun finish() {
        poll?.let(handler::removeCallbacks)
        poll = null
        transformer = null
    }

    companion object {
        private const val PROGRESS_INTERVAL_MS = 250L
        const val FOLDER = "Photograin"

        fun fileName(now: Date = Date()): String =
            "Photograin_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now) + ".mp4"

        /** Where exports are written before they are copied to their place. */
        fun workFile(context: Context): File = File(context.cacheDir, "video/export.mp4")

        /**
         * A new video in Movies/Photograin through MediaStore (no permission needed from
         * Android 10 on), or null before Android 10, where the user picks the place instead.
         */
        fun createInMovies(context: Context, name: String): Uri? {
            if (Build.VERSION.SDK_INT < 29) return null
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/" + FOLDER)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            return context.contentResolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        }

        /** Copies the finished [file] into [target] and makes it visible to galleries. */
        fun publish(context: Context, file: File, target: Uri) {
            val resolver = context.contentResolver
            try {
                (resolver.openOutputStream(target, "w") ?: throw IOException("Cannot write $target")).use { out ->
                    file.inputStream().use { it.copyTo(out, 256 * 1024) }
                }
            } catch (e: IOException) {
                discard(context, target)
                throw e
            } finally {
                file.delete()
            }
            if (target.authority == MediaStore.AUTHORITY && Build.VERSION.SDK_INT >= 29) {
                resolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
        }

        /** Removes [target] after a failure; one the user picked, only if it is empty or was [written] here. */
        fun discard(context: Context, target: Uri, written: Boolean = false) {
            if (target.authority == MediaStore.AUTHORITY) {
                runCatching { context.contentResolver.delete(target, null, null) }
            } else if (written) {
                ExportDestination.discard(context, target)
            } else {
                ExportDestination.discardPicked(context, target)
            }
        }
    }
}
