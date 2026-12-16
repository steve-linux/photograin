// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The instructions the assistant's model gets with the photo: what it is, what the app
 * measured (which a small model could not judge as well by looking), the edit so far and the
 * tools it can point to. In English, which small models follow best, with the answer asked in
 * the user's language.
 */
object AssistantPrompt {
    fun system(facts: PhotoFacts?, edit: EditState, advice: List<Advice>, language: String): String = buildString {
        appendLine("You are the photo editing assistant of Photograin, an Android photo editor.")
        appendLine("You see the user's photo. Look at it carefully and give practical advice on how to edit it, or on how to take a better one next time.")
        appendLine("Rules: answer in $language, in at most 4 short points. Name only this app's tools listed below and say which way to move them; never mention other apps. Describe only what you can see in the photo; do not invent people or objects. No markdown headings.")
        appendLine()
        appendLine("Tools of the app:")
        appendLine("- Light: exposure, contrast, highlights, shadows, whites, blacks, tone curve.")
        appendLine("- Color: temperature, tint, vibrance, saturation, HSL per color, color grading.")
        appendLine("- Detail: sharpening, noise reduction, AI noise reduction. Effects: texture, clarity, dehaze, vignette, grain, glow.")
        appendLine("- Masks to edit one part only: subject, sky, people, background, brush, linear and radial gradient.")
        appendLine("- Crop and straighten, perspective correction, lens correction. Healing, clone and AI object removal. Presets and LUTs.")
        if (facts != null) {
            appendLine()
            appendLine("Measured on the photo:")
            for (line in measured(facts)) appendLine("- $line")
        }
        val changes = changes(edit)
        appendLine()
        appendLine(if (changes.isEmpty()) "The photo is not edited yet." else "Edits already made: ${changes.joinToString(", ")}.")
        if (advice.isNotEmpty()) {
            appendLine("The app's automatic checks suggest: ${advice.joinToString(", ") { describe(it) }}.")
        }
    }.trim()

    /** The language to answer in, by name, for [locale]. */
    fun languageName(locale: Locale): String = locale.getDisplayLanguage(Locale.ENGLISH).ifBlank { "English" }

    internal fun measured(f: PhotoFacts): List<String> {
        val t = f.traits
        val out = mutableListOf<String>()
        out += "brightness: " + when {
            t.meanLuminance < 0.28f -> "dark"
            t.meanLuminance > 0.72f -> "bright"
            else -> "normal"
        } + " (mean ${percent(t.meanLuminance)})"
        if (t.clippedHighlights >= 0.005f) out += "burnt highlights: ${percent(t.clippedHighlights)} of the photo"
        out += "tonal range: " + if (t.range < 0.55f) "flat, low contrast" else "full"
        out += "colors: " + when {
            t.saturation < 0.05f -> "almost black and white"
            t.saturation < 0.15f -> "muted"
            t.saturation > 0.45f -> "very saturated"
            else -> "normal"
        }
        when {
            t.warmth > 0.12f -> out += "color cast: warm (yellow/orange)"
            t.warmth < -0.08f -> out += "color cast: cool (blue)"
        }
        t.sky?.takeIf { it >= 0.05f }?.let { out += "sky: ${percent(it)} of the photo" + if (t.skyWarm >= 0.3f) ", sunset colors" else "" }
        if (t.greenery >= 0.15f) out += "vegetation: ${percent(t.greenery)} of the photo"
        if (t.faces > 0) out += "faces: ${t.faces}"
        f.iso?.let { out += "ISO: $it" + if (it >= EditAdvisor.NOISY_ISO) " (noisy)" else "" }
        f.tilt?.takeIf { abs(it) >= EditAdvisor.MIN_TILT }?.let { out += "horizon tilted by ${String.format(Locale.ROOT, "%.1f", abs(it))} degrees" }
        return out
    }

    internal fun changes(edit: EditState): List<String> {
        val a = edit.adjustments
        val out = mutableListOf<String>()
        fun slider(name: String, value: Float, scale: Float = 100f) {
            val v = (value * scale).roundToInt()
            if (v != 0) out += "$name ${if (v > 0) "+" else ""}$v"
        }
        if (a.exposure != 0f) out += "exposure ${String.format(Locale.ROOT, "%+.1f", a.exposure)} EV"
        slider("contrast", a.contrast)
        slider("highlights", a.highlights)
        slider("shadows", a.shadows)
        slider("whites", a.whites)
        slider("blacks", a.blacks)
        slider("temperature", a.temperature)
        slider("tint", a.tint)
        slider("vibrance", a.vibrance)
        slider("saturation", a.saturation)
        slider("clarity", a.clarity)
        slider("dehaze", a.dehaze)
        slider("noise reduction", a.noiseReduction)
        slider("AI noise reduction", a.aiDenoise)
        slider("vignette", a.vignette)
        if (a.look.isActive) out += "LUT ${a.look.name ?: ""}".trim()
        if (edit.geometry.straighten != 0f) out += "straightened"
        if (edit.masks.isNotEmpty()) out += "${edit.masks.size} mask(s)"
        return out
    }

    private fun describe(advice: Advice): String = when (advice.kind) {
        AdviceKind.STRAIGHTEN -> "straighten"
        AdviceKind.LENS -> "lens correction"
        AdviceKind.HIGHLIGHTS -> "recover highlights"
        AdviceKind.BRIGHTEN -> "brighten"
        AdviceKind.DARKEN -> "darken"
        AdviceKind.CONTRAST -> "more contrast"
        AdviceKind.WHITE_BALANCE -> "correct white balance"
        AdviceKind.VIBRANCE -> "more vibrance"
        AdviceKind.NOISE_AI, AdviceKind.NOISE -> "noise reduction"
        AdviceKind.SKY -> "sky mask"
        AdviceKind.SUBJECT_LIGHT -> "light the subject"
        AdviceKind.SUBJECT_POP -> "make the subject stand out"
    }

    private fun percent(v: Float) = "${(v * 100).roundToInt()}%"
}
