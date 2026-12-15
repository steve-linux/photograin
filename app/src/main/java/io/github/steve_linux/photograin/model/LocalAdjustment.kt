// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import io.github.steve_linux.photograin.math.Homography
import io.github.steve_linux.photograin.math.Vec2
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

@Serializable
enum class MaskType { LINEAR, RADIAL, BRUSH, FULL, SUBJECT, SKY, PEOPLE, LANDSCAPE, DEPTH }

@Serializable
enum class MaskOperation { ADD, SUBTRACT, INTERSECT }

/** A selection combined in order with the base; its range is the parent mask's range. */
@Serializable
data class MaskPart(val mask: Mask, val operation: MaskOperation = MaskOperation.ADD)

@Serializable
enum class RangeType { NONE, LUMINANCE, COLOR }

/**
 * Narrows a mask to the pixels of a brightness or color range, judged on the photo before any
 * adjustment, so moving a slider does not change what the mask covers.
 *
 * Luminance: from [low] to [high] (0..1), fading over [smooth] on either side.
 * Color: pixels whose hue is near [hue] (0..1) and, when [saturation] is known (not
 * negative), whose saturation is near it too; [tolerance] (0..1) widens the match. Grays have
 * no hue and are left out.
 */
@Serializable
data class MaskRange(
    val type: RangeType = RangeType.NONE,
    val low: Float = 0.5f,
    val high: Float = 1f,
    val smooth: Float = 0.3f,
    val hue: Float = 0f,
    val tolerance: Float = 0.4f,
    val saturation: Float = -1f,
) {
    /** Strength 0..1 for a pixel of encoded [r], [g], [b] (0..1). Mirrors rangeWeight() in the shader. */
    fun weight(r: Float, g: Float, b: Float): Float = when (type) {
        RangeType.NONE -> 1f
        RangeType.LUMINANCE -> {
            val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val s = max(smooth, 0.001f) * 0.25f
            smoothstep(low - s, low + s, l) * (1f - smoothstep(high - s, high + s, l))
        }
        RangeType.COLOR -> {
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            val sat = if (mx > 0f) (mx - mn) / mx else 0f
            val d = abs(hueOf(r, g, b) - hue)
            val dist = min(d, 1f - d)
            val t = hueTolerance(tolerance)
            val satMatch = if (saturation < 0f) {
                1f
            } else {
                val ts = saturationTolerance(tolerance)
                1f - smoothstep(ts, ts + 0.1f, abs(sat - saturation))
            }
            (1f - smoothstep(t, t + 0.04f, dist)) * smoothstep(0.06f, 0.18f, sat) * satMatch
        }
    }

    companion object {
        /** Half-width of the hue match, as a fraction of the color wheel. */
        fun hueTolerance(tolerance: Float) = 0.01f + 0.15f * tolerance.coerceIn(0f, 1f)

        /** How far the saturation may differ from the picked one. */
        fun saturationTolerance(tolerance: Float) = 0.05f + 0.6f * tolerance.coerceIn(0f, 1f)

        /** Saturation 0..1 of an RGB color, as in HSV. */
        fun saturationOf(r: Float, g: Float, b: Float): Float {
            val mx = max(r, max(g, b))
            return if (mx > 0f) (mx - min(r, min(g, b))) / mx else 0f
        }

        /** Hue 0..1 of an RGB color (0 for grays). */
        fun hueOf(r: Float, g: Float, b: Float): Float {
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            val c = mx - mn
            if (c <= 0f) return 0f
            val h = when (mx) {
                r -> ((g - b) / c).mod(6f)
                g -> (b - r) / c + 2f
                else -> (r - g) / c + 4f
            }
            return h / 6f
        }
    }
}

private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
    if (e1 <= e0) return if (x < e0) 0f else 1f
    val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * One brush stroke of a [MaskType.BRUSH] mask: [points] are x, y pairs in source-normalized
 * coordinates, [radius] is in source long-edge units. [hardness] is the part of the radius
 * painted at full strength; [erase] removes paint instead of adding it. With [fill], drawn
 * with the lasso, the points outline a closed area that is filled whole, with a smooth edge;
 * [radius] and [hardness] do not apply.
 */
@Serializable
data class BrushStroke(
    val points: List<Float>,
    val radius: Float,
    val hardness: Float = 0.5f,
    val erase: Boolean = false,
    val fill: Boolean = false,
) {
    val pointCount get() = points.size / 2
}

/**
 * Where a local adjustment applies. Positions are normalized to the source image as stored in
 * the file (x / width, y / height), so a mask stays on the same content through rotation, flips,
 * straightening and crop. Radii are fractions of the source long edge.
 *
 * Linear: full effect on the (x0, y0) side, fading out towards (x1, y1).
 * Radial: an ellipse centered on (x0, y0), turned by [angle] radians (clockwise on screen).
 * Brush: painted with [strokes], rasterized by [BrushRaster].
 * Full: the whole photo, useful with a [range].
 * Subject: the main subject, found by the segmentation model (see [SubjectMask]), or with
 * [points] the object they tap (see [ObjectSelection]); [strokes] add to it or take from it,
 * as on a brush mask.
 * Sky: a model-based automatic sky selection, also refinable with strokes.
 * People and landscape: a part of the people ([region], such as the hair or the eyes) or of the
 * scene (water, vegetation...), found by the models of the masks pack (see [SceneRegion]),
 * also refinable with strokes.
 * Depth: the part of the scene within [depth], by distance from the camera, from the depth
 * map the depth pack estimates (see [DepthMap]), also refinable with strokes.
 */
@Serializable
data class Mask(
    val type: MaskType = MaskType.RADIAL,
    val x0: Float = 0.5f,
    val y0: Float = 0.5f,
    val x1: Float = 0.5f,
    val y1: Float = 0.5f,
    val radiusX: Float = 0.25f,
    val radiusY: Float = 0.2f,
    val angle: Float = 0f,
    /** Radial only: the outer part of the ellipse that fades, 0..1. */
    val feather: Float = 0.5f,
    val invert: Boolean = false,
    val strokes: List<BrushStroke> = emptyList(),
    val range: MaskRange = MaskRange(),
    /** Subject only: taps on the object to select, as x, y, include (1, or 0 to leave out) triples. */
    val points: List<Float> = emptyList(),
    val parts: List<MaskPart> = emptyList(),
    /** People and landscape only: what they select; see [sceneRegion]. */
    val region: SceneRegion = SceneRegion.FACE_SKIN,
    /** Depth only: the distances it selects. */
    val depth: DepthRange = DepthRange(),
) {
    /** What a people or landscape mask selects: [region] if it fits the type, else the type's first region. */
    val sceneRegion: SceneRegion? get() = SceneRegion.of(type).let { if (region in it) region else it.firstOrNull() }

    val usesRaster: Boolean get() = parts.isNotEmpty() || LocalAdjustment.usesRaster(type)

    /** Base plus flat components, for AI discovery and editing. */
    fun selections(): List<Mask> = listOf(copy(parts = emptyList())) + parts.map { it.mask }

    /** Index zero is the original selection. Inversion and ranges apply to the whole result. */
    fun selection(index: Int): Mask = if (index > 0 && index <= parts.size)
        parts[index - 1].mask.copy(range = range, invert = invert) else copy(parts = emptyList())

    fun withSelection(index: Int, value: Mask): Mask {
        if (index <= 0 || index > parts.size) return value.copy(parts = parts)
        return copy(range = value.range, invert = value.invert, parts = parts.mapIndexed { i, part ->
            if (i == index - 1) part.copy(mask = value.copy(parts = emptyList(), range = MaskRange(), invert = false)) else part
        })
    }

    /** Move only added components; the initial selection stays first. Invalid moves are no-ops. */
    fun movePart(from: Int, to: Int): Mask {
        if (from !in parts.indices || to !in parts.indices || from == to) return this
        val reordered = parts.toMutableList()
        reordered.add(to, reordered.removeAt(from))
        return copy(parts = reordered)
    }

    companion object { const val MAX_PARTS = 15 }

    /**
     * Strength 0..1 at source-normalized ([x], [y]) for a source of width / long edge [aspectX]
     * and height / long edge [aspectY]. Mirrors maskWeight() in the color shader. Brush and
     * subject masks need their raster (see [BrushRaster]) and read as 0 here.
     */
    fun weight(x: Float, y: Float, aspectX: Float, aspectY: Float): Float {
        val qx = x * aspectX
        val qy = y * aspectY
        val w = when (type) {
            MaskType.LINEAR -> {
                val ax = x0 * aspectX
                val ay = y0 * aspectY
                val dx = x1 * aspectX - ax
                val dy = y1 * aspectY - ay
                val t = ((qx - ax) * dx + (qy - ay) * dy) / max(dx * dx + dy * dy, 1e-8f)
                1f - smoothstep(0f, 1f, t)
            }
            MaskType.RADIAL -> {
                val dx = qx - x0 * aspectX
                val dy = qy - y0 * aspectY
                val cs = cos(angle)
                val sn = sin(angle)
                val u = (cs * dx + sn * dy) / max(radiusX, 1e-5f)
                val v = (-sn * dx + cs * dy) / max(radiusY, 1e-5f)
                1f - smoothstep(1f - max(feather, 0.001f), 1f, hypot(u, v))
            }
            MaskType.BRUSH, MaskType.SUBJECT, MaskType.SKY, MaskType.PEOPLE, MaskType.LANDSCAPE, MaskType.DEPTH -> 0f
            MaskType.FULL -> 1f
        }
        return if (invert) 1f - w else w
    }
}

/** What becomes of the photo outside a mask: by default nothing. */
@Serializable
enum class Background { KEEP, TRANSPARENT, COLOR, IMAGE }

/**
 * Adjustments applied through a [Mask], added to the global ones where the mask is strong.
 *
 * With a [background] other than [Background.KEEP], the photo is cut out along the mask:
 * outside it the result is transparent, [backgroundColor] (sRGB) or, for [Background.IMAGE],
 * the picture [backgroundImage] (an id in Backdrops) filling the frame. Only the first such
 * mask of an edit cuts out.
 */
@Serializable
data class LocalAdjustment(
    val mask: Mask = Mask(),
    val exposure: Float = 0f,
    val contrast: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val saturation: Float = 0f,
    val clarity: Float = 0f,
    val background: Background = Background.KEEP,
    val backgroundColor: Int = WHITE,
    val texture: Float = 0f,
    val dehaze: Float = 0f,
    val name: String = "",
    val enabled: Boolean = true,
    /**
     * Lens blur, 0..1: the masked area is defocused with a round, bokeh-like blur whose radius
     * grows with the mask's strength (see ShaderParams.lensBlurRadiusPx). In-focus pixels do not
     * spread onto blurred ones, so a sharp subject leaves no halo on its blurred background.
     */
    val blur: Float = 0f,
    /** The picture behind the subject for [Background.IMAGE]; see Backdrops. */
    val backgroundImage: String? = null,
    /** Where the cut-out subject sits in the frame; only used while this mask cuts out. */
    val subjectPlacement: Placement = Placement(),
    /** Where the picture behind the subject sits, for [Background.IMAGE]. */
    val backgroundPlacement: Placement = Placement(),
    /** White and black points, as the global sliders, -1..1. */
    val whites: Float = 0f,
    val blacks: Float = 0f,
    /** Saturation that spares the colors already saturated, -1..1. */
    val vibrance: Float = 0f,
    /** Above 0 sharpens like the global slider (added to it); below 0 softens, -1..1. */
    val sharpness: Float = 0f,
    /**
     * Above 0 smooths noise (luminance, and color at half strength), added to the global noise
     * reduction; below 0 takes some of the global reduction back, -1..1.
     */
    val noise: Float = 0f,
    /** A tone curve applied only inside the mask, after the global curves. */
    val curves: Curves = Curves(),
    /**
     * Color moiré removal added to the global one in the masked area (-1..1); negative takes
     * the global removal away there, for colored details it should not touch.
     */
    val moire: Float = 0f,
    /**
     * Color grading (shadows, midtones and highlights wheels) applied only inside the mask,
     * over the global grading and as strong as the mask.
     */
    val colorGrade: ColorGrade = ColorGrade(),
) {
    /** A mask that defocuses what lies nearer or farther than the focus, as [depthBlur] makes it. */
    val isDepthBlur: Boolean
        get() = blur > 0f && mask.type == MaskType.DEPTH && mask.invert

    /** A mask that only defocuses what lies outside the subject, as [backgroundBlur] makes it. */
    val isBackgroundBlur: Boolean
        get() = blur > 0f && mask.type == MaskType.SUBJECT && mask.invert

    /** Whether lens blur is the only thing this mask changes, so its panel opens on it. */
    val onlyBlurs: Boolean
        get() = blur > 0f && copy(blur = 0f, name = "", enabled = true).hasNoAdjustment()

    private fun hasNoAdjustment() = this == LocalAdjustment(mask = mask)

    companion object {
        /** Starting strength of the background blur: clearly visible, still believable. */
        const val BACKGROUND_BLUR = 0.5f

        /** Everything but the main subject, defocused: a portrait look in one step. */
        fun backgroundBlur() = LocalAdjustment(mask = Mask(MaskType.SUBJECT, invert = true), blur = BACKGROUND_BLUR)

        /**
         * Lens blur by depth, like a wide-open lens: sharp within a narrow band of distances,
         * focused at [focus] (0 farthest, 1 nearest), and more and more defocused away from it,
         * in front and behind. The blur grows with the difference of inverse depth from the
         * focus, as a real lens's does, until it reaches the full [BACKGROUND_BLUR].
         */
        fun depthBlur(focus: Float = 0.9f) = LocalAdjustment(
            mask = Mask(
                MaskType.DEPTH, invert = true,
                depth = DepthRange(0f, DepthRange.FOCUS_WIDTH, DepthRange.BLUR_FEATHER).focusedOn(focus),
            ),
            blur = BACKGROUND_BLUR,
        )

        const val WHITE = 0xFFFFFFFF.toInt()

        /** Index of the mask that cuts the photo out (see [background]), or -1. */
        fun cutoutIndex(masks: List<LocalAdjustment>): Int =
            masks.take(MAX).indexOfFirst { it.enabled && it.background != Background.KEEP }

        /** Where the cut-out subject of [masks] sits; unmoved when nothing is cut out. */
        fun subjectPlacement(masks: List<LocalAdjustment>): Placement =
            masks.getOrNull(cutoutIndex(masks))?.subjectPlacement ?: Placement()

        /** Whether the mask of [type] is drawn into a raster rather than computed from its shape. */
        fun usesRaster(type: MaskType) = type == MaskType.BRUSH || type == MaskType.SUBJECT || type == MaskType.SKY ||
            type == MaskType.PEOPLE || type == MaskType.LANDSCAPE || type == MaskType.DEPTH

        /** Most masks per photo; the shader has room for this many. */
        const val MAX = 8

        /**
         * A new mask of [type] placed on what is visible: [outputToSource] maps the output
         * (0..1) to the source (0..1), and the source is [sourceWidth] x [sourceHeight].
         * A linear mask darkens from the top of the view, an ellipse sits in the middle;
         * both start with a small exposure drop so the effect is visible at once.
         */
        fun create(type: MaskType, outputToSource: Homography, sourceWidth: Int, sourceHeight: Int): LocalAdjustment {
            val long = max(sourceWidth, sourceHeight).toDouble()
            val ax = sourceWidth / long
            val ay = sourceHeight / long
            fun at(x: Double, y: Double): Vec2 = outputToSource.apply(x, y)
            // Lengths of the output's axes in long-edge units.
            val o = at(0.0, 0.0)
            val ex = at(1.0, 0.0)
            val ey = at(0.0, 1.0)
            val wx = (ex.x - o.x) * ax
            val wy = (ex.y - o.y) * ay
            val viewW = hypot(wx, wy)
            val viewH = hypot((ey.x - o.x) * ax, (ey.y - o.y) * ay)
            if (type == MaskType.BRUSH) return LocalAdjustment(mask = Mask(MaskType.BRUSH), exposure = 0.5f)
            if (type == MaskType.SKY) return LocalAdjustment(mask = Mask(MaskType.SKY), exposure = -0.3f)
            if (type == MaskType.SUBJECT) return LocalAdjustment(mask = Mask(MaskType.SUBJECT), exposure = 0.3f)
            if (type == MaskType.PEOPLE) return LocalAdjustment(mask = Mask(MaskType.PEOPLE, region = SceneRegion.FACE_SKIN), exposure = 0.3f)
            if (type == MaskType.LANDSCAPE) return LocalAdjustment(mask = Mask(MaskType.LANDSCAPE, region = SceneRegion.WATER), exposure = -0.3f)
            // The near half of the scene, slightly brighter: the depth map shows at once.
            if (type == MaskType.DEPTH) return LocalAdjustment(mask = Mask(MaskType.DEPTH), exposure = 0.3f)
            // The whole photo only makes sense narrowed to a range: start with the highlights.
            if (type == MaskType.FULL) {
                return LocalAdjustment(mask = Mask(MaskType.FULL, range = MaskRange(RangeType.LUMINANCE)), exposure = -0.5f)
            }
            val mask = when (type) {
                MaskType.LINEAR -> {
                    val a = at(0.5, 0.15)
                    val b = at(0.5, 0.55)
                    Mask(MaskType.LINEAR, a.x.toFloat(), a.y.toFloat(), b.x.toFloat(), b.y.toFloat())
                }
                else -> {
                    val c = at(0.5, 0.5)
                    val r = 0.3 * min(viewW, viewH)
                    Mask(
                        MaskType.RADIAL, c.x.toFloat(), c.y.toFloat(), c.x.toFloat(), c.y.toFloat(),
                        radiusX = (r * 1.25).toFloat(), radiusY = r.toFloat(),
                        // Lie along the view's horizontal, whatever the rotation.
                        angle = atan2(wy, wx).toFloat(),
                    )
                }
            }
            return LocalAdjustment(mask = mask, exposure = if (type == MaskType.LINEAR) -0.5f else 0.5f)
        }
    }
}

/** One slider of a local adjustment. */
class LocalParamSpec(
    val id: String,
    val min: Float,
    val max: Float,
    val get: (LocalAdjustment) -> Float,
    val set: (LocalAdjustment, Float) -> LocalAdjustment,
    val displayScale: Float = 100f,
    val decimals: Int = 0,
)

object LocalParams {
    val all: List<LocalParamSpec> = listOf(
        LocalParamSpec("exposure", -4f, 4f, { it.exposure }, { a, v -> a.copy(exposure = v) }, displayScale = 1f, decimals = 2),
        LocalParamSpec("contrast", -1f, 1f, { it.contrast }, { a, v -> a.copy(contrast = v) }),
        LocalParamSpec("highlights", -1f, 1f, { it.highlights }, { a, v -> a.copy(highlights = v) }),
        LocalParamSpec("shadows", -1f, 1f, { it.shadows }, { a, v -> a.copy(shadows = v) }),
        LocalParamSpec("temperature", -1f, 1f, { it.temperature }, { a, v -> a.copy(temperature = v) }),
        LocalParamSpec("tint", -1f, 1f, { it.tint }, { a, v -> a.copy(tint = v) }),
        LocalParamSpec("saturation", -1f, 1f, { it.saturation }, { a, v -> a.copy(saturation = v) }),
        LocalParamSpec("whites", -1f, 1f, { it.whites }, { a, v -> a.copy(whites = v) }),
        LocalParamSpec("blacks", -1f, 1f, { it.blacks }, { a, v -> a.copy(blacks = v) }),
        LocalParamSpec("vibrance", -1f, 1f, { it.vibrance }, { a, v -> a.copy(vibrance = v) }),
        LocalParamSpec("sharpness", -1f, 1f, { it.sharpness }, { a, v -> a.copy(sharpness = v) }),
        LocalParamSpec("noise", -1f, 1f, { it.noise }, { a, v -> a.copy(noise = v) }),
        LocalParamSpec("texture", -1f, 1f, { it.texture }, { a, v -> a.copy(texture = v) }),
        LocalParamSpec("clarity", -1f, 1f, { it.clarity }, { a, v -> a.copy(clarity = v) }),
        LocalParamSpec("dehaze", -1f, 1f, { it.dehaze }, { a, v -> a.copy(dehaze = v) }),
        LocalParamSpec("moire", -1f, 1f, { it.moire }, { a, v -> a.copy(moire = v) }),
        LocalParamSpec("blur", 0f, 1f, { it.blur }, { a, v -> a.copy(blur = v) }),
    )
}
