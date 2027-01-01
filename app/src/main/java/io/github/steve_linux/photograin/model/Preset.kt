// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlinx.serialization.Serializable

/**
 * A saved set of adjustments (geometry excluded), applied in one tap.
 * Built-in presets have a [builtIn] key for their translated name; user presets have a [name].
 *
 * An adaptive preset also adds [masks]: local adjustments on what the AI masks find in each
 * photo (the subject, the sky, the background, parts of people or of the landscape), so the
 * same preset fits photos whose subject sits anywhere. With [global] false it only adds them
 * and leaves the photo's own adjustments alone.
 */
@Serializable
data class Preset(
    val id: String,
    val name: String = "",
    val adjustments: Adjustments = Adjustments(),
    val builtIn: String? = null,
    /** Masks added by the preset, each one [adaptable]. */
    val masks: List<LocalAdjustment> = emptyList(),
    /** Whether applying sets the photo's global adjustments; false for presets that only add masks. */
    val global: Boolean = true,
) {
    val adaptive: Boolean get() = masks.isNotEmpty()

    /** What the masks of this preset change, from its first one. */
    val target: PresetTarget? get() = masks.firstOrNull()?.let { PresetTarget.of(it.mask) }

    /**
     * The preset's adjustments, keeping [current]'s noise reduction, moiré removal and sharpening, which depend on
     * the photo, and its HDR settings unless the preset turns HDR on itself.
     */
    fun applyTo(current: Adjustments): Adjustments = if (!global) current else keepHdr(current, adjustments.copy(
        sharpness = current.sharpness,
        sharpnessRadius = current.sharpnessRadius,
        sharpnessMasking = current.sharpnessMasking,
        noiseReduction = current.noiseReduction,
        colorNoiseReduction = current.colorNoiseReduction,
        moire = current.moire,
        aiDenoise = current.aiDenoise,
        // The artistic style is chosen for the photo on its own, not by the presets.
        artStyle = current.artStyle,
        artStyleAmount = current.artStyleAmount,
        artStyleA = current.artStyleA,
        artStyleB = current.artStyleB,
        artStyleCode = current.artStyleCode,
        // A RAW white balance belongs to the light the photo was taken in.
        rawWhiteBalance = current.rawWhiteBalance,
    ))

    private fun keepHdr(current: Adjustments, applied: Adjustments): Adjustments = if (applied.hdr) applied else applied.copy(
        hdr = current.hdr,
        hdrHeadroom = current.hdrHeadroom,
        hdrHighlights = current.hdrHighlights,
    )

    /**
     * [edit] with this preset: its adjustments and, after the photo's own masks, those of the
     * preset that it does not have yet, as many as fit ([LocalAdjustment.MAX]). Masks without
     * a name are called [label]. Only one mask of an edit cuts the photo out, so a preset's
     * cutout yields to one the photo already has.
     */
    fun applyTo(edit: EditState, label: String = name): EditState {
        val cutout = LocalAdjustment.cutoutIndex(edit.masks) >= 0
        val added = masks.filter { m -> edit.masks.none { it.sameAs(m) } }
            .map { if (it.name.isBlank()) it.copy(name = label) else it }
            .map { if (cutout) it.copy(background = Background.KEEP) else it }
            .take((LocalAdjustment.MAX - edit.masks.size).coerceAtLeast(0))
        return edit.copy(adjustments = applyTo(edit.adjustments), masks = edit.masks + added)
    }

    /** How many of this preset's masks [edit] has no room for. */
    fun missingRoom(edit: EditState): Int {
        val wanted = masks.count { m -> edit.masks.none { it.sameAs(m) } }
        return (wanted - (LocalAdjustment.MAX - edit.masks.size).coerceAtLeast(0)).coerceAtLeast(0)
    }

    /** Whether [edit] looks as this preset leaves it: its adjustments, and all of its masks unchanged. */
    fun isApplied(edit: EditState): Boolean =
        applyTo(edit.adjustments) == edit.adjustments && masks.all { m -> edit.masks.any { it.sameAs(m) } }

    /** [edit] without the masks of this preset that are still as it added them. */
    fun removeFrom(edit: EditState): EditState =
        edit.copy(masks = edit.masks.filterNot { e -> masks.any { e.sameAs(it) } })

    companion object {
        val BUILT_IN: List<Preset> = listOf(
            builtIn("natural", Adjustments()),
            builtIn("vivid", Adjustments(contrast = 0.15f, vibrance = 0.4f, clarity = 0.1f)),
            builtIn("bright", Adjustments(exposure = 0.45f, highlights = -0.25f, shadows = 0.35f, vibrance = 0.1f)),
            builtIn("clear", Adjustments(contrast = 0.1f, dehaze = 0.3f, clarity = 0.15f, blacks = -0.1f)),
            builtIn("warm", Adjustments(temperature = 0.3f, tint = 0.05f, vibrance = 0.15f)),
            builtIn("cool", Adjustments(temperature = -0.3f, tint = -0.05f, vibrance = 0.1f)),
            builtIn("soft", Adjustments(contrast = -0.2f, highlights = -0.2f, clarity = -0.3f)),
            builtIn("film", Adjustments(contrast = -0.1f, blacks = 0.3f, saturation = -0.15f, vignette = -0.2f, grain = 0.3f)),
            builtIn("bw", Adjustments(saturation = -1f, contrast = 0.2f)),
            builtIn("bw_contrast", Adjustments(saturation = -1f, contrast = 0.5f, clarity = 0.3f, grain = 0.2f)),
        )

        /**
         * Presets that only add masks found by the AI. Their values are Photograin's own, tuned
         * to be visible but believable; they are a starting point, refined in the Masks tab.
         */
        val ADAPTIVE: List<Preset> = listOf(
            // Subject
            adaptive("subject_pop", subject(), exposure = 0.2f, contrast = 0.1f, clarity = 0.2f, texture = 0.15f, saturation = 0.1f),
            adaptive("subject_light", subject(), exposure = 0.45f, shadows = 0.3f, highlights = -0.1f),
            adaptive("subject_warm", subject(), exposure = 0.1f, temperature = 0.2f, saturation = 0.1f),
            // Sky
            adaptive("sky_blue", Mask(MaskType.SKY), exposure = -0.2f, temperature = -0.15f, saturation = 0.3f, dehaze = 0.15f),
            adaptive("sky_dramatic", Mask(MaskType.SKY), exposure = -0.5f, contrast = 0.3f, highlights = -0.4f, clarity = 0.3f, dehaze = 0.35f, saturation = 0.1f),
            adaptive("sky_sunset", Mask(MaskType.SKY), exposure = -0.2f, temperature = 0.35f, tint = 0.12f, saturation = 0.3f),
            // Background: everything but the subject
            adaptive("background_blur", background(), blur = LocalAdjustment.BACKGROUND_BLUR),
            adaptive("background_dark", background(), exposure = -0.7f, saturation = -0.15f),
            adaptive("background_muted", background(), exposure = -0.2f, saturation = -0.4f, clarity = -0.2f),
            adaptive("background_bw", background(), saturation = -1f),
            // People (masks pack)
            adaptive("skin_smooth", people(SceneRegion.FACE_SKIN, SceneRegion.BODY_SKIN), texture = -0.45f, clarity = -0.2f),
            adaptive("skin_glow", people(SceneRegion.FACE_SKIN, SceneRegion.BODY_SKIN), exposure = 0.15f, temperature = 0.08f, highlights = 0.1f, texture = -0.15f),
            adaptive("eyes_bright", people(SceneRegion.IRISES), exposure = 0.35f, clarity = 0.25f, saturation = 0.2f),
            adaptive("teeth_white", people(SceneRegion.TEETH), exposure = 0.2f, temperature = -0.1f, saturation = -0.6f),
            adaptive("hair_shine", people(SceneRegion.HAIR), highlights = 0.2f, texture = 0.3f, clarity = 0.15f),
            adaptive("lips_color", people(SceneRegion.LIPS), saturation = 0.3f, contrast = 0.1f),
            // Landscape (masks pack)
            adaptive("water_clear", landscape(SceneRegion.WATER), temperature = -0.15f, saturation = 0.2f, clarity = 0.1f, dehaze = 0.25f),
            adaptive("greenery", landscape(SceneRegion.VEGETATION), exposure = 0.1f, tint = -0.05f, saturation = 0.25f, texture = 0.2f),
            adaptive("mountains_detail", landscape(SceneRegion.MOUNTAINS), clarity = 0.25f, texture = 0.2f, dehaze = 0.35f),
            adaptive("architecture_crisp", landscape(SceneRegion.ARCHITECTURE), contrast = 0.15f, clarity = 0.3f, texture = 0.25f),
        )

        /** Every built-in preset, global and adaptive, by id. */
        val ALL_BUILT_IN: Map<String, Preset> by lazy { (BUILT_IN + ADAPTIVE).associateBy { it.id } }

        fun builtInId(key: String) = "builtin:$key"

        /**
         * [local] as a preset can carry it to another photo: only masks the AI finds again on
         * each photo (subject, sky, people, landscape, or the whole photo narrowed to a range)
         * travel, without their brush strokes or tapped objects. Added parts that do not adapt
         * are left out. Null when the mask itself does not adapt (a brush, a gradient...).
         */
        fun adaptable(local: LocalAdjustment): LocalAdjustment? {
            if (!adapts(local.mask)) return null
            val parts = local.mask.parts.filter { adapts(it.mask) }.map { it.copy(mask = clean(it.mask)) }
            return local.copy(
                mask = clean(local.mask).copy(parts = parts),
                enabled = true,
                background = if (local.background == Background.IMAGE) Background.KEEP else local.background,
                backgroundImage = null,
                subjectPlacement = Placement(),
                backgroundPlacement = Placement(),
            )
        }

        private fun adapts(mask: Mask) = when (mask.type) {
            MaskType.SUBJECT -> mask.points.isEmpty()
            MaskType.SKY, MaskType.PEOPLE, MaskType.LANDSCAPE, MaskType.FULL, MaskType.DEPTH -> true
            MaskType.LINEAR, MaskType.RADIAL, MaskType.BRUSH -> false
        }

        private fun clean(mask: Mask) = mask.copy(strokes = emptyList(), points = emptyList())

        private fun subject() = Mask(MaskType.SUBJECT)
        private fun background() = Mask(MaskType.SUBJECT, invert = true)
        private fun people(first: SceneRegion, vararg more: SceneRegion) = Mask(
            MaskType.PEOPLE, region = first,
            parts = more.map { MaskPart(Mask(MaskType.PEOPLE, region = it)) },
        )
        private fun landscape(region: SceneRegion) = Mask(MaskType.LANDSCAPE, region = region)

        private fun builtIn(key: String, adjustments: Adjustments) =
            Preset(id = builtInId(key), adjustments = adjustments, builtIn = key)

        private fun adaptive(
            key: String,
            mask: Mask,
            exposure: Float = 0f,
            contrast: Float = 0f,
            highlights: Float = 0f,
            shadows: Float = 0f,
            temperature: Float = 0f,
            tint: Float = 0f,
            saturation: Float = 0f,
            clarity: Float = 0f,
            texture: Float = 0f,
            dehaze: Float = 0f,
            blur: Float = 0f,
        ) = Preset(
            id = builtInId(key), builtIn = key, global = false,
            masks = listOf(
                LocalAdjustment(
                    mask = mask, exposure = exposure, contrast = contrast, highlights = highlights, shadows = shadows,
                    temperature = temperature, tint = tint, saturation = saturation, clarity = clarity,
                    texture = texture, dehaze = dehaze, blur = blur,
                ),
            ),
        )
    }
}

/** Two masks are the same if only their name or whether they are on differs. */
fun LocalAdjustment.sameAs(other: LocalAdjustment): Boolean =
    copy(name = "", enabled = true) == other.copy(name = "", enabled = true)

/** What the masks of an adaptive preset change, for grouping them. */
enum class PresetTarget {
    SUBJECT, SKY, BACKGROUND, PEOPLE, LANDSCAPE, RANGE;

    /** Whether it needs the AI masks pack. */
    val needsPack: Boolean get() = this == PEOPLE || this == LANDSCAPE

    companion object {
        fun of(mask: Mask): PresetTarget = when (mask.type) {
            MaskType.SUBJECT -> if (mask.invert) BACKGROUND else SUBJECT
            MaskType.SKY -> SKY
            MaskType.PEOPLE -> PEOPLE
            MaskType.LANDSCAPE -> LANDSCAPE
            else -> RANGE
        }
    }
}
