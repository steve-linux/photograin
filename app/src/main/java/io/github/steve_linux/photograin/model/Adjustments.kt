// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlinx.serialization.Serializable

/**
 * Global tonal and color adjustments. Exposure is in EV; every other value is
 * normalized to -1..1 (bipolar) or 0..1 (unipolar), with 0 meaning "no change".
 */
@Serializable
data class Adjustments(
    // Light
    val exposure: Float = 0f,
    val contrast: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val whites: Float = 0f,
    val blacks: Float = 0f,
    // Color
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val vibrance: Float = 0f,
    val saturation: Float = 0f,
    // Detail
    val sharpness: Float = 0f,
    val clarity: Float = 0f,
    val dehaze: Float = 0f,
    val noiseReduction: Float = 0f,
    val colorNoiseReduction: Float = 0f,
    /**
     * Strength of the AI noise reduction (0..1), applied to the photo before every other edit;
     * 0 leaves the model off. It needs the model pack: without it the value is kept but unused.
     */
    val aiDenoise: Float = 0f,
    /**
     * The artistic style of the whole photo ([ArtStyle.id]), or "" for none: applied after the AI
     * noise reduction and before every other edit. The AI styles need their model pack: without
     * it the style is kept but unused.
     */
    val artStyle: String = "",
    /** How much of [artStyle] (0..1): below 1 the photo shows through. */
    val artStyleAmount: Float = 1f,
    /**
     * The first slider of a filter style (0..1; ArtStyle.defaultA when it is chosen): the contours
     * of the comic and of pop art, the pixels' size, the brush of watercolour and oil painting.
     */
    val artStyleA: Float = 0.6f,
    /**
     * The second slider of a filter style (0..1): the colours of the comic, pop art and pixel art,
     * the paper of watercolour, the relief of oil painting.
     */
    val artStyleB: Float = 0.4f,
    /**
     * The style code of the picture chosen for ArtStyle.FROM_IMAGE (ArtStyle.encodeCode): the
     * picture itself is not kept, so the edit works anywhere, as the other styles do.
     */
    val artStyleCode: String = "",
    // Effects
    val vignette: Float = 0f,
    val grain: Float = 0f,
    val grainSize: Float = 0.35f,
    /**
     * How irregular the grain is (0..1): low is even and soft, high is clumped and harsh like
     * a pushed film. 0.5 is the grain of the versions before this slider.
     */
    val grainRoughness: Float = 0.5f,
    // Advanced tone and color
    val curves: Curves = Curves(),
    val hsl: Hsl = Hsl(),
    // Creative look
    val look: Look = Look(),
    val colorGrade: ColorGrade = ColorGrade(),
    val monochrome: MonochromeMix = MonochromeMix(),
    /** Shadow tint and red, green and blue primaries, as Lightroom's Calibration panel. */
    val calibration: Calibration = Calibration(),
    val sharpnessRadius: Float = 1f,
    val sharpnessMasking: Float = 0f,
    val texture: Float = 0f,
    val vignetteMidpoint: Float = 0.5f,
    val vignetteFeather: Float = 0.5f,
    val vignetteRoundness: Float = 1f,
    val vignetteHighlights: Float = 0f,
    /** Colors picked on the photo and shifted on their own ("Point Color"), at most [PointColor.MAX]. */
    val pointColors: List<PointColor> = emptyList(),
    /** White balance presets and temperature in kelvin of a RAW file; see [RawWhiteBalance]. */
    val rawWhiteBalance: RawWhiteBalance = RawWhiteBalance(),
    /** The rendering the other adjustments start from: a built-in profile or an imported table. */
    val profile: Profile = Profile(),
    /**
     * HDR editing: light above SDR white is kept up to [hdrHeadroom] stops instead of clipping,
     * shown on HDR screens and saved as an Ultra HDR gain map. See [Hdr].
     */
    val hdr: Boolean = false,
    /** How far above SDR white the HDR rendition may reach, in stops (1..4). */
    val hdrHeadroom: Float = Hdr.DEFAULT_HEADROOM,
    /** How much the brightest SDR areas are lifted into the HDR range (0..1), for photos with no light above white. */
    val hdrHighlights: Float = Hdr.DEFAULT_HIGHLIGHTS,
    /**
     * Strength of the color moiré removal (0..1): the false-color stripes that fine patterns,
     * such as fabrics or screens, leave on the sensor lose their color, luminance kept.
     */
    val moire: Float = 0f,
    /** Strength of the glow (0..1): a soft halo of light spreading from the bright parts. */
    val glow: Float = 0f,
    /** How far the glow spreads (0..1), from a tight halo to a wide, dreamy bloom. */
    val glowSize: Float = 0.5f,
    /** From which brightness the photo glows (0..1): 0 every tone, 1 only the near-white ones. */
    val glowThreshold: Float = 0.6f,
    /**
     * Strength of the halation (0..1): the red-orange halo that film leaves around strong lights,
     * as light passes the emulsion, bounces off the film base and exposes the red layer again.
     */
    val halation: Float = 0f,
    /** How far the halation spreads (0..1), from a thin rim to a wide halo. */
    val halationSize: Float = 0.4f,
    /** Strength of the motion blur (0..1): the whole photo streaked along [motionAngle]. */
    val motionBlur: Float = 0f,
    /** Direction of the motion blur in degrees, 0 horizontal to 180, counterclockwise. */
    val motionAngle: Float = 0f,
    /**
     * Strength of the zoom blur (0..1): streaks out from ([zoomX], [zoomY]), as when zooming the
     * lens during the exposure. The center stays sharp and the blur grows towards the edges.
     */
    val zoomBlur: Float = 0f,
    /** Center of the zoom blur across the photo as shown (0 left .. 1 right). */
    val zoomX: Float = 0.5f,
    /** Center of the zoom blur down the photo as shown (0 top .. 1 bottom). */
    val zoomY: Float = 0.5f,
    /**
     * Strength of the light rays (0..1): beams of light from ([lightRaysX], [lightRaysY]) through
     * the bright parts of the photo, broken by what is darker, as sunbeams through trees or mist.
     */
    val lightRays: Float = 0f,
    /** How far the rays reach from where the light is (0..1). */
    val lightRaysLength: Float = 0.5f,
    /** Where the light comes from, across the photo as shown (0 left .. 1 right). */
    val lightRaysX: Float = 0.5f,
    /** Where the light comes from, down the photo as shown (0 top .. 1 bottom). */
    val lightRaysY: Float = 0.2f,
    /**
     * Strength of the fog (0..1): a veil that thickens with the distance from the camera, from
     * the depth of the photo (see [DepthMap]); without the depth pack it does nothing.
     */
    val fog: Float = 0f,
    /** From how far the fog starts (0..1): 0 veils even what is near, 1 only the farthest things. */
    val fogDistance: Float = 0.4f,
    /** Color of the fog (-1..1): cool and bluish below 0, neutral at 0, warm above. */
    val fogWarmth: Float = 0f,
    /**
     * Strength of the added light (0..1): a lamp put into the scene at ([relightX], [relightY]),
     * at the depth of what is there, lighting most what is near it in space, from the depth of
     * the photo; without the depth pack it does nothing.
     */
    val relight: Float = 0f,
    /** Where the added light is, across the photo as shown (0 left .. 1 right). */
    val relightX: Float = 0.5f,
    /** Where the added light is, down the photo as shown (0 top .. 1 bottom). */
    val relightY: Float = 0.5f,
    /** How far the added light reaches (0..1), from a spot to a wide area. */
    val relightSize: Float = 0.4f,
    /** Color of the added light (-1..1): cool below 0, neutral at 0, warm like a lamp above. */
    val relightWarmth: Float = 0.3f,
)

/** An imported .cube LUT applied after the other color adjustments, blended by [amount]. */
@Serializable
data class Look(
    /** Id of the LUT in the app's LUT library, or null for none. */
    val lutId: String? = null,
    /** Name shown in the panel, kept so a recipe stays readable if the LUT is deleted. */
    val name: String? = null,
    val amount: Float = 1f,
) {
    val isActive get() = lutId != null && amount > 0f
}

enum class ToolGroup { LOOK, LIGHT, COLOR, DETAIL, EFFECTS, LOCAL, CROP, OPTICS, DECOR }

/** Describes one slider: its range, default and how it reads/writes [Adjustments]. */
class ParamSpec(
    val id: String,
    val group: ToolGroup,
    val min: Float,
    val max: Float,
    val get: (Adjustments) -> Float,
    val set: (Adjustments, Float) -> Adjustments,
    /** Multiplier for the number shown next to the slider. */
    val displayScale: Float = 100f,
    val decimals: Int = 0,
) {
    val default: Float get() = get(Adjustments())
}

object Params {
    val all: List<ParamSpec> = listOf(
        // Shown only while HDR is on, right under its switch.
        ParamSpec("hdrHeadroom", ToolGroup.LIGHT, Hdr.MIN_HEADROOM, Hdr.MAX_HEADROOM,
            { it.hdrHeadroom }, { a, v -> a.copy(hdrHeadroom = v) }, displayScale = 1f, decimals = 1),
        ParamSpec("hdrHighlights", ToolGroup.LIGHT, 0f, 1f, { it.hdrHighlights }, { a, v -> a.copy(hdrHighlights = v) }),
        ParamSpec("exposure", ToolGroup.LIGHT, -4f, 4f, { it.exposure }, { a, v -> a.copy(exposure = v) }, displayScale = 1f, decimals = 2),
        ParamSpec("contrast", ToolGroup.LIGHT, -1f, 1f, { it.contrast }, { a, v -> a.copy(contrast = v) }),
        ParamSpec("highlights", ToolGroup.LIGHT, -1f, 1f, { it.highlights }, { a, v -> a.copy(highlights = v) }),
        ParamSpec("shadows", ToolGroup.LIGHT, -1f, 1f, { it.shadows }, { a, v -> a.copy(shadows = v) }),
        ParamSpec("whites", ToolGroup.LIGHT, -1f, 1f, { it.whites }, { a, v -> a.copy(whites = v) }),
        ParamSpec("blacks", ToolGroup.LIGHT, -1f, 1f, { it.blacks }, { a, v -> a.copy(blacks = v) }),
        ParamSpec("temperature", ToolGroup.COLOR, -1f, 1f, { it.temperature }, { a, v -> a.copy(temperature = v) }),
        ParamSpec("tint", ToolGroup.COLOR, -1f, 1f, { it.tint }, { a, v -> a.copy(tint = v) }),
        ParamSpec("vibrance", ToolGroup.COLOR, -1f, 1f, { it.vibrance }, { a, v -> a.copy(vibrance = v) }),
        ParamSpec("saturation", ToolGroup.COLOR, -1f, 1f, { it.saturation }, { a, v -> a.copy(saturation = v) }),
        ParamSpec("sharpness", ToolGroup.DETAIL, 0f, 1f, { it.sharpness }, { a, v -> a.copy(sharpness = v) }),
        ParamSpec("sharpnessRadius", ToolGroup.DETAIL, 0.5f, 3f,
            { it.sharpnessRadius }, { a, v -> a.copy(sharpnessRadius = v) }, displayScale = 1f, decimals = 1),
        ParamSpec("sharpnessMasking", ToolGroup.DETAIL, 0f, 1f,
            { it.sharpnessMasking }, { a, v -> a.copy(sharpnessMasking = v) }),
        ParamSpec("texture", ToolGroup.DETAIL, -1f, 1f, { it.texture }, { a, v -> a.copy(texture = v) }),
        ParamSpec("clarity", ToolGroup.DETAIL, -1f, 1f, { it.clarity }, { a, v -> a.copy(clarity = v) }),
        ParamSpec("dehaze", ToolGroup.DETAIL, -1f, 1f, { it.dehaze }, { a, v -> a.copy(dehaze = v) }),
        ParamSpec("aiDenoise", ToolGroup.DETAIL, 0f, 1f, { it.aiDenoise }, { a, v -> a.copy(aiDenoise = v) }),
        ParamSpec("noiseReduction", ToolGroup.DETAIL, 0f, 1f, { it.noiseReduction }, { a, v -> a.copy(noiseReduction = v) }),
        ParamSpec("colorNoiseReduction", ToolGroup.DETAIL, 0f, 1f, { it.colorNoiseReduction }, { a, v -> a.copy(colorNoiseReduction = v) }),
        ParamSpec("moire", ToolGroup.DETAIL, 0f, 1f, { it.moire }, { a, v -> a.copy(moire = v) }),
        ParamSpec("vignette", ToolGroup.EFFECTS, -1f, 1f, { it.vignette }, { a, v -> a.copy(vignette = v) }),
        ParamSpec("vignetteMidpoint", ToolGroup.EFFECTS, 0f, 1f,
            { it.vignetteMidpoint }, { a, v -> a.copy(vignetteMidpoint = v) }),
        ParamSpec("vignetteFeather", ToolGroup.EFFECTS, 0f, 1f,
            { it.vignetteFeather }, { a, v -> a.copy(vignetteFeather = v) }),
        ParamSpec("vignetteRoundness", ToolGroup.EFFECTS, 0f, 1f,
            { it.vignetteRoundness }, { a, v -> a.copy(vignetteRoundness = v) }),
        ParamSpec("vignetteHighlights", ToolGroup.EFFECTS, 0f, 1f,
            { it.vignetteHighlights }, { a, v -> a.copy(vignetteHighlights = v) }),
        ParamSpec("glow", ToolGroup.EFFECTS, 0f, 1f, { it.glow }, { a, v -> a.copy(glow = v) }),
        ParamSpec("glowSize", ToolGroup.EFFECTS, 0f, 1f, { it.glowSize }, { a, v -> a.copy(glowSize = v) }),
        ParamSpec("glowThreshold", ToolGroup.EFFECTS, 0f, 1f,
            { it.glowThreshold }, { a, v -> a.copy(glowThreshold = v) }),
        ParamSpec("halation", ToolGroup.EFFECTS, 0f, 1f, { it.halation }, { a, v -> a.copy(halation = v) }),
        ParamSpec("halationSize", ToolGroup.EFFECTS, 0f, 1f,
            { it.halationSize }, { a, v -> a.copy(halationSize = v) }),
        ParamSpec("motionBlur", ToolGroup.EFFECTS, 0f, 1f, { it.motionBlur }, { a, v -> a.copy(motionBlur = v) }),
        ParamSpec("motionAngle", ToolGroup.EFFECTS, 0f, 180f,
            { it.motionAngle }, { a, v -> a.copy(motionAngle = v) }, displayScale = 1f),
        ParamSpec("zoomBlur", ToolGroup.EFFECTS, 0f, 1f, { it.zoomBlur }, { a, v -> a.copy(zoomBlur = v) }),
        ParamSpec("zoomX", ToolGroup.EFFECTS, 0f, 1f, { it.zoomX }, { a, v -> a.copy(zoomX = v) }),
        ParamSpec("zoomY", ToolGroup.EFFECTS, 0f, 1f, { it.zoomY }, { a, v -> a.copy(zoomY = v) }),
        ParamSpec("lightRays", ToolGroup.EFFECTS, 0f, 1f, { it.lightRays }, { a, v -> a.copy(lightRays = v) }),
        ParamSpec("lightRaysLength", ToolGroup.EFFECTS, 0f, 1f,
            { it.lightRaysLength }, { a, v -> a.copy(lightRaysLength = v) }),
        ParamSpec("lightRaysX", ToolGroup.EFFECTS, 0f, 1f, { it.lightRaysX }, { a, v -> a.copy(lightRaysX = v) }),
        ParamSpec("lightRaysY", ToolGroup.EFFECTS, 0f, 1f, { it.lightRaysY }, { a, v -> a.copy(lightRaysY = v) }),
        ParamSpec("fog", ToolGroup.EFFECTS, 0f, 1f, { it.fog }, { a, v -> a.copy(fog = v) }),
        ParamSpec("fogDistance", ToolGroup.EFFECTS, 0f, 1f, { it.fogDistance }, { a, v -> a.copy(fogDistance = v) }),
        ParamSpec("fogWarmth", ToolGroup.EFFECTS, -1f, 1f, { it.fogWarmth }, { a, v -> a.copy(fogWarmth = v) }),
        ParamSpec("relight", ToolGroup.EFFECTS, 0f, 1f, { it.relight }, { a, v -> a.copy(relight = v) }),
        ParamSpec("relightX", ToolGroup.EFFECTS, 0f, 1f, { it.relightX }, { a, v -> a.copy(relightX = v) }),
        ParamSpec("relightY", ToolGroup.EFFECTS, 0f, 1f, { it.relightY }, { a, v -> a.copy(relightY = v) }),
        ParamSpec("relightSize", ToolGroup.EFFECTS, 0f, 1f, { it.relightSize }, { a, v -> a.copy(relightSize = v) }),
        ParamSpec("relightWarmth", ToolGroup.EFFECTS, -1f, 1f,
            { it.relightWarmth }, { a, v -> a.copy(relightWarmth = v) }),
        ParamSpec("grain", ToolGroup.EFFECTS, 0f, 1f, { it.grain }, { a, v -> a.copy(grain = v) }),
        ParamSpec("grainSize", ToolGroup.EFFECTS, 0f, 1f, { it.grainSize }, { a, v -> a.copy(grainSize = v) }),
        ParamSpec("grainRoughness", ToolGroup.EFFECTS, 0f, 1f,
            { it.grainRoughness }, { a, v -> a.copy(grainRoughness = v) }),
    )

    fun forGroup(group: ToolGroup) = all.filter { it.group == group }
}
