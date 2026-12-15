// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlin.math.abs

/** What the editing assistant can recommend; each comes with its reason and a one-tap fix. */
enum class AdviceKind {
    /** The horizon or the lines of the photo lean: [Advice.value] is the tilt in degrees. */
    STRAIGHTEN,

    /** The lens has a correction profile that is off. */
    LENS,

    /** Parts of the photo are burnt to white. */
    HIGHLIGHTS,

    /** The photo is dark overall. */
    BRIGHTEN,

    /** The photo is too bright overall. */
    DARKEN,

    /** The tones are flat, as through haze or a veil. */
    CONTRAST,

    /** The photo has a warm or cool cast; [Advice.value] is above 0 when warm. */
    WHITE_BALANCE,

    /** Colors are dull. */
    VIBRANCE,

    /** High ISO and the AI noise reduction is installed: [Advice.value] is the ISO. */
    NOISE_AI,

    /** High ISO, without the AI pack: the classic noise reduction. [Advice.value] is the ISO. */
    NOISE,

    /** A large sky that a sky mask would bring out. */
    SKY,

    /** People in a dark photo: light the subject alone. */
    SUBJECT_LIGHT,

    /** People: make the subject stand out from the background. */
    SUBJECT_POP,
}

/** One recommendation, most useful first; see [EditAdvisor]. */
data class Advice(val kind: AdviceKind, val priority: Float, val value: Float = 0f)

/**
 * What the assistant knows about the photo besides the edit: measured once per photo, on the
 * device. [tilt] is the lean found in its lines (degrees, as stored, null if none was found);
 * [iso] comes from its EXIF data.
 */
data class PhotoFacts(
    val traits: PhotoTraits = PhotoTraits(),
    val tilt: Float? = null,
    val iso: Int? = null,
    val lensProfile: Boolean = false,
    val denoiseAvailable: Boolean = false,
    val subjectAvailable: Boolean = true,
    /**
     * What the automatic white balance would do to the photo as it came: its temperature
     * correction (below 0 cools a warm photo), or null when it finds nothing to correct by,
     * as in a photo with no neutral grays. The advice follows it, so that it never promises a
     * correction the tool then cannot make.
     */
    val whiteBalanceFix: Float? = null,
)

/**
 * The editing assistant: reads the photo's [PhotoFacts] and the edit, and says what to do
 * next, as a photo editor would. Simple, readable rules rather than a learned model, so each
 * piece of advice has a reason the user can check and nothing leaves the device.
 *
 * Advice is about the photo as it came, and it goes away once the matching tool has been
 * touched: the user has either followed it or chosen otherwise.
 */
object EditAdvisor {
    const val MAX = 6

    /** Below this the lean is not worth a correction; beyond the other end it is surely intended. */
    const val MIN_TILT = 0.5f
    const val MAX_TILT = 12f

    /** From this ISO up, phone and camera photos show noise worth removing. */
    const val NOISY_ISO = 1600

    /** A white balance correction smaller than this is not worth advice. */
    const val MIN_WHITE_BALANCE_FIX = 0.08f

    fun advise(facts: PhotoFacts, edit: EditState, dismissed: Set<AdviceKind> = emptySet()): List<Advice> {
        val t = facts.traits
        val a = edit.adjustments
        val g = edit.geometry
        val out = mutableListOf<Advice>()
        fun add(kind: AdviceKind, priority: Float, value: Float = 0f) {
            if (kind !in dismissed) out += Advice(kind, priority, value)
        }
        fun hasMask(type: MaskType) = edit.masks.any { local -> local.mask.selections().any { it.type == type } }
        val lightTouched = a.exposure != 0f || a.shadows != 0f || a.highlights != 0f ||
            a.whites != 0f || a.blacks != 0f || !a.curves.isIdentity

        val tilt = facts.tilt
        if (tilt != null && abs(tilt) in MIN_TILT..MAX_TILT && g.straighten == 0f && g.quad == null) {
            add(AdviceKind.STRAIGHTEN, 0.95f, tilt)
        }
        if (facts.lensProfile && !edit.correctLens) add(AdviceKind.LENS, 0.5f)

        if (t.clippedHighlights >= 0.02f && a.highlights >= 0f && a.whites >= 0f && a.exposure <= 0f) {
            add(AdviceKind.HIGHLIGHTS, 0.8f + t.clippedHighlights)
        }
        if (!lightTouched) {
            if (t.meanLuminance < 0.28f) {
                add(AdviceKind.BRIGHTEN, 0.9f - t.meanLuminance)
            } else if (t.meanLuminance > 0.75f && t.clippedHighlights < 0.02f) {
                add(AdviceKind.DARKEN, 0.6f)
            }
        }
        if (t.range < 0.55f && t.lowLuminance > 0.08f && a.contrast == 0f && a.dehaze == 0f && a.blacks == 0f) {
            add(AdviceKind.CONTRAST, 0.75f - t.range / 4f)
        }

        val sky = t.sky ?: 0f
        val sunset = sky >= 0.08f && t.skyWarm >= 0.3f
        val wbTouched = a.temperature != 0f || a.tint != 0f || a.rawWhiteBalance != RawWhiteBalance()
        val fix = facts.whiteBalanceFix
        if (!wbTouched && !sunset && fix != null) {
            // Shown as a cast: a warm photo needs cooling.
            add(AdviceKind.WHITE_BALANCE, 0.55f + minOf(0.2f, abs(fix)), -fix)
        }
        if (t.saturation in 0.05f..0.15f && a.vibrance == 0f && a.saturation == 0f) add(AdviceKind.VIBRANCE, 0.55f)

        val iso = facts.iso
        if (iso != null && iso >= NOISY_ISO && a.aiDenoise == 0f && a.noiseReduction == 0f) {
            val p = 0.7f + minOf(0.2f, (iso - NOISY_ISO) / 32000f)
            add(if (facts.denoiseAvailable) AdviceKind.NOISE_AI else AdviceKind.NOISE, p, iso.toFloat())
        }

        if (sky >= 0.2f && !sunset && !hasMask(MaskType.SKY)) add(AdviceKind.SKY, 0.5f + sky / 2f)
        if (t.faces > 0 && facts.subjectAvailable && !hasMask(MaskType.SUBJECT)) {
            if (t.meanLuminance < 0.35f) {
                add(AdviceKind.SUBJECT_LIGHT, 0.85f)
            } else {
                add(AdviceKind.SUBJECT_POP, 0.6f)
            }
        }

        return out.sortedByDescending { it.priority }.distinctBy { it.kind }.take(MAX)
    }

    /**
     * The edit with [advice] followed, for the advice that is a plain change of the sliders;
     * null for the rest, which need the photo (auto light, white balance, straightening) or a
     * preset with a mask.
     */
    fun apply(advice: Advice, edit: EditState): EditState? {
        val a = edit.adjustments
        val changed = when (advice.kind) {
            AdviceKind.HIGHLIGHTS -> a.copy(highlights = -0.6f, whites = -0.25f)
            AdviceKind.CONTRAST -> a.copy(contrast = 0.2f, blacks = -0.15f, whites = maxOf(a.whites, 0.1f), dehaze = 0.1f)
            AdviceKind.VIBRANCE -> a.copy(vibrance = 0.3f)
            AdviceKind.NOISE_AI -> a.copy(aiDenoise = noiseStrength(advice.value))
            AdviceKind.NOISE -> a.copy(noiseReduction = noiseStrength(advice.value), colorNoiseReduction = maxOf(a.colorNoiseReduction, 0.4f))
            else -> return null
        }
        return edit.copy(adjustments = changed)
    }

    /** Noise reduction strength for a photo taken at [iso]: stronger as the ISO climbs. */
    fun noiseStrength(iso: Float): Float = (0.35f + (iso - NOISY_ISO) / 12800f * 0.4f).coerceIn(0.35f, 0.75f)

    /** The built-in preset that follows [kind], if it is one. */
    fun presetKey(kind: AdviceKind): String? = when (kind) {
        // The gentle one: a strong change shows every edge the sky mask misses.
        AdviceKind.SKY -> "sky_blue"
        AdviceKind.SUBJECT_LIGHT -> "subject_light"
        AdviceKind.SUBJECT_POP -> "subject_pop"
        else -> null
    }
}
