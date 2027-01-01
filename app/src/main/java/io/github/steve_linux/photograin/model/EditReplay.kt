// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A short video of how an edit was built, for sharing: the photo as shot, then each panel's
 * changes fading in one after the other, the result, and a before/after split to finish.
 *
 * The steps are worked out from the finished recipe, not from the session's history, so a
 * video can be made of any photo, also one edited days ago. The crop and frame are kept from
 * the start, so every frame of the video has the same shape.
 */
object EditReplay {
    /** The steps, in the order the video shows them. */
    enum class Step { RETOUCH, OPTICS, PROFILE, LIGHT, COLOR, DETAIL, EFFECTS, MASKS, GRAPHICS }

    /** One state of the photo in the video: as shot ([step] null) or after [step]. */
    class Stage(val step: Step?, val edit: EditState)

    private val effectsSliders = setOf("texture", "clarity", "dehaze")

    /**
     * The states of the video: [final] without any change but its crop and frame, then with each
     * step's changes added in turn, skipping the steps it has none of. The last stage is [final]
     * itself, without the AI noise reduction and the artistic style, which the video leaves out
     * (they need a full export).
     */
    fun stages(final: EditState): List<Stage> {
        val target = final.copy(adjustments = final.adjustments.copy(aiDenoise = 0f, artStyle = ""))
        var edit = EditState(geometry = target.geometry, frame = target.frame)
        val out = mutableListOf(Stage(null, edit))
        for (step in Step.entries) {
            val next = add(edit, target, step)
            if (next != edit) {
                out += Stage(step, next)
                edit = next
            }
        }
        return out
    }

    /** [edit] with what [step] covers taken from [target]. */
    private fun add(edit: EditState, target: EditState, step: Step): EditState {
        val a = edit.adjustments
        val t = target.adjustments
        fun sliders(ids: Collection<String>): Adjustments =
            Params.all.filter { it.id in ids }.fold(a) { acc, spec -> spec.set(acc, spec.get(t)) }
        fun ids(group: ToolGroup) = Params.forGroup(group).map { it.id }
        return when (step) {
            Step.RETOUCH -> edit.copy(retouch = target.retouch)
            Step.OPTICS -> edit.copy(
                correctLens = target.correctLens,
                lensDistortion = target.lensDistortion,
                lensVignetting = target.lensVignetting,
                removeChromaticAberration = target.removeChromaticAberration,
                defringe = target.defringe,
            )
            Step.PROFILE -> edit.copy(adjustments = a.copy(profile = t.profile, look = t.look))
            Step.LIGHT -> edit.copy(
                adjustments = sliders(ids(ToolGroup.LIGHT)).copy(
                    curves = t.curves, hdr = t.hdr, hdrHeadroom = t.hdrHeadroom, hdrHighlights = t.hdrHighlights,
                ),
            )
            Step.COLOR -> edit.copy(
                adjustments = sliders(ids(ToolGroup.COLOR)).copy(
                    hsl = t.hsl,
                    colorGrade = t.colorGrade,
                    monochrome = t.monochrome,
                    calibration = t.calibration,
                    pointColors = t.pointColors,
                    rawWhiteBalance = t.rawWhiteBalance,
                ),
            )
            Step.DETAIL -> edit.copy(adjustments = sliders(ids(ToolGroup.DETAIL) - effectsSliders))
            Step.EFFECTS -> edit.copy(adjustments = sliders(ids(ToolGroup.EFFECTS) + effectsSliders))
            Step.MASKS -> edit.copy(masks = target.masks)
            Step.GRAPHICS -> edit.copy(texts = target.texts, shapes = target.shapes)
        }
    }

    /** What a frame says at the bottom: the photo as shot, a step, the result, or before and after. */
    enum class Caption { ORIGINAL, STEP, RESULT, BEFORE_AFTER }

    /**
     * One frame of the video: stage [from] with stage [to] faded in over it by [mix] (0..1), or,
     * when [split] is 0..1, the first stage (left) and the last (right) split at [split] of the width.
     * [step] is the step being shown, for a [Caption.STEP].
     */
    data class Frame(
        val from: Int,
        val to: Int,
        val mix: Float,
        val caption: Caption,
        val step: Step? = null,
        val split: Float = -1f,
    )

    const val FPS = 30
    private const val HOLD_START = 0.8
    private const val FADE = 0.7
    private const val HOLD_STEP = 0.35
    private const val HOLD_RESULT = 1.0
    private const val SWEEP = 0.9
    private const val SETTLE = 0.5
    private const val HOLD_SPLIT = 1.2

    /** Every frame of the video for [stages], at [fps]. */
    fun frames(stages: List<Stage>, fps: Int = FPS): List<Frame> {
        fun count(seconds: Double) = max(1, (seconds * fps).roundToInt())
        val out = mutableListOf<Frame>()
        val last = stages.lastIndex
        repeat(count(HOLD_START)) { out += Frame(0, 0, 0f, Caption.ORIGINAL) }
        for (i in 1..last) {
            val step = stages[i].step
            val fade = count(FADE)
            for (k in 1..fade) out += Frame(i - 1, i, ease(k / fade.toFloat()), Caption.STEP, step)
            repeat(count(HOLD_STEP)) { out += Frame(i, i, 0f, Caption.STEP, step) }
        }
        repeat(count(HOLD_RESULT)) { out += Frame(last, last, 0f, Caption.RESULT) }
        if (last > 0) {
            // The line sweeps across to show the whole photo as shot, then settles in the middle.
            val sweep = count(SWEEP)
            for (k in 1..sweep) out += Frame(last, last, 0f, Caption.BEFORE_AFTER, split = ease(k / sweep.toFloat()))
            val settle = count(SETTLE)
            for (k in 1..settle) out += Frame(last, last, 0f, Caption.BEFORE_AFTER, split = 1f - 0.5f * ease(k / settle.toFloat()))
            repeat(count(HOLD_SPLIT)) { out += Frame(last, last, 0f, Caption.BEFORE_AFTER, split = 0.5f) }
        }
        return out
    }

    /** Smooth start and end of a movement, for t in 0..1. */
    fun ease(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    /** Long edge of the video, in pixels: Full HD. */
    const val LONG_EDGE = 1920

    /**
     * Size of the video for a photo of [width] x [height]: its shape, with the long edge at
     * [LONG_EDGE], both sides multiples of 16 as video encoders want.
     */
    fun videoSize(width: Int, height: Int): PxSize {
        val scale = LONG_EDGE.toDouble() / max(width, height)
        fun side(v: Int) = max(16, ((v * scale) / 16).roundToInt() * 16)
        return PxSize(side(width), side(height))
    }
}
