// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** What the camera assistant can say while framing; one at a time, the most useful first. */
enum class ShootingHintKind {
    /** The phone leans: [ShootingHint.value] is the tilt in degrees. */
    TILT,

    /** Bright parts are burnt to white: one tap lowers the exposure. */
    HIGHLIGHTS,

    /** Much of the frame is black while nothing is burnt: one tap raises the exposure. */
    SHADOWS,

    /** A slow shutter and a moving phone: [ShootingHint.value] is the time in seconds. */
    SHAKE,

    /** A high ISO: [ShootingHint.value] is the ISO. One tap turns on RAW where there is one. */
    HIGH_ISO,

    /** A face against a bright background: tap the face to expose for it. */
    BACKLIT_FACE,

    /** A face touching the edge of the frame. */
    FACE_AT_EDGE,

    /** A small subject in the very middle: the rule of thirds would give it more life. */
    CENTERED_SUBJECT,
}

/** What a hint's button does, if it has one. */
enum class ShootingAction { EV_DOWN, EV_UP, RAW }

data class ShootingHint(val kind: ShootingHintKind, val priority: Float, val value: Float = 0f, val action: ShootingAction? = null)

/** A face the camera found, as fractions (0..1) of the sensor's frame: its centre and width. */
data class FaceBox(val x: Float, val y: Float, val size: Float)

/** Tones of the frame read from its RGB histogram, as fractions of the pixels. */
data class FrameTones(val clippedHighlights: Float = 0f, val clippedShadows: Float = 0f, val mean: Float = 0.5f) {
    companion object {
        /** From the 256-bin histograms of the live frame. */
        fun of(red: IntArray, green: IntArray, blue: IntArray): FrameTones {
            val n = green.sum().takeIf { it > 0 } ?: return FrameTones()
            fun top(h: IntArray) = (250..255).sumOf { h[it] }
            fun bottom(h: IntArray) = (0..4).sumOf { h[it] }
            var sum = 0.0
            for (i in 0..255) sum += i * (0.3 * red[i] + 0.59 * green[i] + 0.11 * blue[i])
            return FrameTones(
                clippedHighlights = maxOf(top(red), top(green), top(blue)).toFloat() / n,
                clippedShadows = minOf(bottom(red), bottom(green), bottom(blue)).toFloat() / n,
                mean = (sum / n / 255.0).toFloat(),
            )
        }
    }
}

/** What the camera is seeing and doing at one moment. */
data class ShootingReadings(
    /** How far the phone leans from level, degrees; null when it points up or down. */
    val tilt: Float? = null,
    val tones: FrameTones? = null,
    val exposureNs: Long? = null,
    val iso: Int? = null,
    /** How fast the phone turns, radians per second, smoothed. */
    val motion: Float = 0f,
    val faces: List<FaceBox> = emptyList(),
    val canLowerEv: Boolean = true,
    val canRaiseEv: Boolean = true,
    /** Exposure set by hand: the hints about light would only repeat what the user chose. */
    val manualExposure: Boolean = false,
    val rawAvailable: Boolean = false,
)

/**
 * The camera assistant's rules: plain photographic advice from the sensors, the live
 * histogram and the faces the camera finds, all on the phone. See [ShootingCoach] for when a
 * hint is shown.
 */
object ShootingAdvisor {
    const val MIN_TILT = 1.5f
    const val MAX_TILT = 12f

    /** Slower than this the photo blurs with a small movement of the hand. */
    const val SLOW_SHUTTER_NS = 1_000_000_000L / 30

    /** Turning faster than this (rad/s) is a hand that is not still. */
    const val MOVING = 0.12f

    const val HIGH_ISO = 3200

    fun hints(r: ShootingReadings): List<ShootingHint> {
        val out = mutableListOf<ShootingHint>()
        val tilt = r.tilt
        if (tilt != null && abs(tilt) in MIN_TILT..MAX_TILT) out += ShootingHint(ShootingHintKind.TILT, 0.6f, tilt)

        val tones = r.tones
        if (tones != null && !r.manualExposure) {
            val backlit = r.faces.isNotEmpty() && tones.clippedHighlights >= 0.08f
            if (backlit) {
                out += ShootingHint(ShootingHintKind.BACKLIT_FACE, 0.85f)
            } else if (tones.clippedHighlights >= 0.04f && r.canLowerEv) {
                out += ShootingHint(ShootingHintKind.HIGHLIGHTS, 0.75f + tones.clippedHighlights, action = ShootingAction.EV_DOWN)
            }
            if (tones.clippedShadows >= 0.25f && tones.clippedHighlights < 0.005f && r.canRaiseEv) {
                out += ShootingHint(ShootingHintKind.SHADOWS, 0.5f, action = ShootingAction.EV_UP)
            }
        }

        val time = r.exposureNs
        if (time != null && time > SLOW_SHUTTER_NS && r.motion >= MOVING) {
            out += ShootingHint(ShootingHintKind.SHAKE, 0.9f, time / 1e9f)
        }
        val iso = r.iso
        if (iso != null && iso >= HIGH_ISO) {
            out += ShootingHint(ShootingHintKind.HIGH_ISO, 0.4f, iso.toFloat(), if (r.rawAvailable) ShootingAction.RAW else null)
        }

        if (r.faces.size == 1) {
            val f = r.faces[0]
            val edge = minOf(f.x, f.y, 1f - f.x, 1f - f.y)
            if (edge < f.size / 2f + 0.02f) {
                out += ShootingHint(ShootingHintKind.FACE_AT_EDGE, 0.55f)
            } else if (f.size < 0.2f && abs(f.x - 0.5f) < 0.07f && abs(f.y - 0.5f) < 0.07f) {
                out += ShootingHint(ShootingHintKind.CENTERED_SUBJECT, 0.3f)
            }
        }
        return out.sortedByDescending { it.priority }
    }

    /**
     * The phone's roll from a gravity reading in the device's axes: 0 upright in portrait,
     * positive turned counterclockwise as the user sees it, in -180..180 degrees. Null when the
     * phone points up or down, where it has no meaningful roll.
     */
    fun roll(x: Float, y: Float, z: Float): Float? {
        val g = sqrt(x * x + y * y + z * z)
        if (g < 1e-3f || abs(z) / g > 0.85f) return null
        return Math.toDegrees(atan2(x, y).toDouble()).toFloat()
    }

    /** How far [roll] is from the nearest level position, portrait or landscape. */
    fun tilt(roll: Float): Float = roll - (roll / 90f).roundToInt() * 90f
}

/**
 * When to show the camera's hints: a hint appears once its reason has lasted a moment, so a
 * pan across a bright window does not flash it, then stays a little while so it can be read.
 * A dismissed hint does not come back while the camera is open.
 */
class ShootingCoach(
    private val settleMs: Long = 800,
    private val holdMs: Long = 2500,
) {
    private val firstSeen = HashMap<ShootingHintKind, Long>()
    private val dismissed = HashSet<ShootingHintKind>()
    private var shown: ShootingHint? = null
    private var shownSince = 0L

    /** The hint to show after [readings] at [now] (ms), or null. */
    fun update(readings: ShootingReadings, now: Long): ShootingHint? {
        val hints = ShootingAdvisor.hints(readings).filter { it.kind !in dismissed }
        val kinds = hints.mapTo(HashSet()) { it.kind }
        firstSeen.keys.retainAll(kinds)
        for (k in kinds) firstSeen.getOrPut(k) { now }
        val ready = hints.firstOrNull { now - firstSeen.getValue(it.kind) >= settleMs }
        val current = shown
        val keep = current != null && current.kind !in dismissed && now - shownSince < holdMs
        shown = when {
            // The same hint, with fresh numbers.
            current != null && ready?.kind == current.kind -> ready
            keep -> current
            ready != null -> ready.also { shownSince = now }
            else -> null
        }
        return shown
    }

    fun dismiss(kind: ShootingHintKind) {
        dismissed += kind
        if (shown?.kind == kind) shown = null
    }
}
