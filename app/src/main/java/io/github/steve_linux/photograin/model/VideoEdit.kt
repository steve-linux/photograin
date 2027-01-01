// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale

/**
 * The recipe of a video: the global adjustments (with presets and LUTs) applied to every
 * frame, which part to keep and whether to keep the sound. The original is never modified.
 */
@Serializable
data class VideoEdit(
    val adjustments: Adjustments = Adjustments(),
    /** First kept moment, in milliseconds from the start. */
    val startMs: Long = 0,
    /** End of the kept part in milliseconds, or null for the end of the video. */
    val endMs: Long? = null,
    val removeAudio: Boolean = false,
) {
    /** The kept part of a video lasting [durationMs], always at least [MIN_LENGTH_MS] long when the video is. */
    fun range(durationMs: Long): LongRange = VideoTrim.clamp(startMs, endMs ?: durationMs, durationMs)

    /** Whether exporting would just copy the kept part, with no color change. */
    val isColorNeutral: Boolean get() = VideoAdjustments.neutral(adjustments)

    fun toJson(): String = json.encodeToString(this)

    companion object {
        const val MIN_LENGTH_MS = 500L
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        fun fromJson(text: String): VideoEdit = json.decodeFromString(serializer(), text)
    }
}

object VideoTrim {
    /**
     * [start]..[end] kept within 0..[durationMs] and at least [VideoEdit.MIN_LENGTH_MS] apart
     * (the whole video when it is shorter); the start moves to make room, then the end.
     */
    fun clamp(start: Long, end: Long, durationMs: Long): LongRange {
        if (durationMs <= 0) return 0L..0L
        val min = minOf(VideoEdit.MIN_LENGTH_MS, durationMs)
        val e = end.coerceIn(min, durationMs)
        val s = start.coerceIn(0, e - min)
        return s..e
    }

    /** "m:ss.d" for [ms], or "h:mm:ss" past an hour. */
    fun format(ms: Long): String {
        val total = ms.coerceAtLeast(0)
        val hours = total / 3_600_000
        val minutes = total / 60_000 % 60
        val seconds = total / 1000 % 60
        val tenths = total / 100 % 10
        return if (hours > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%d:%02d.%d", minutes, seconds, tenths)
        }
    }
}

/** Which adjustments a video takes: the global ones that work frame by frame. */
object VideoAdjustments {
    /** The fog and added light, which need the depth of a photo. */
    private val DEPTH_SLIDERS = Params.all.map { it.id }.filter { it.startsWith("fog") || it.startsWith("relight") }.toSet()

    /**
     * Sliders shown in the video editor; the AI noise reduction, HDR, and the fog and added light
     * (which need the depth of a photo) work on single photos only.
     */
    val parameterIds: Set<String> = Params.all.map { it.id }.toSet() - "aiDenoise" - Hdr.SLIDERS - DEPTH_SLIDERS

    /** [adjustments] without what a video cannot use. */
    fun sanitize(adjustments: Adjustments): Adjustments = adjustments.copy(aiDenoise = 0f, artStyle = "", hdr = false, fog = 0f, relight = 0f)

    fun neutral(adjustments: Adjustments): Boolean = sanitize(adjustments).copy(look = Look()) == Adjustments() &&
        !adjustments.look.isActive
}
