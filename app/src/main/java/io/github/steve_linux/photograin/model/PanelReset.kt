// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

/**
 * The resets Lightroom offers: one editing panel at a time, every adjustment but the crop, or
 * back to how the photo was when it was opened. Panels are grouped as [EditedTools] groups
 * them, so after a panel reset its "edited" dot goes away.
 */
object PanelReset {
    private val effectsSliders = setOf("texture", "clarity", "dehaze")

    /** Panels that a reset button can clear. */
    val resettable = setOf(ToolGroup.LIGHT, ToolGroup.COLOR, ToolGroup.EFFECTS, ToolGroup.DETAIL, ToolGroup.OPTICS, ToolGroup.DECOR, ToolGroup.CROP)

    /** [edit] with everything shown in [panel] back to its default; other panels stay as they are. */
    fun panel(edit: EditState, panel: ToolGroup): EditState {
        val a = edit.adjustments
        val defaults = Adjustments()
        fun sliders(ids: Collection<String>): Adjustments =
            Params.all.filter { it.id in ids }.fold(a) { acc, spec -> spec.set(acc, spec.get(defaults)) }
        fun ids(group: ToolGroup) = Params.forGroup(group).map { it.id }
        return when (panel) {
            ToolGroup.LIGHT -> edit.copy(adjustments = sliders(ids(ToolGroup.LIGHT)).copy(curves = defaults.curves, hdr = defaults.hdr))
            ToolGroup.COLOR -> edit.copy(
                adjustments = sliders(ids(ToolGroup.COLOR)).copy(
                    hsl = defaults.hsl,
                    colorGrade = defaults.colorGrade,
                    monochrome = defaults.monochrome,
                    calibration = defaults.calibration,
                    pointColors = defaults.pointColors,
                    rawWhiteBalance = defaults.rawWhiteBalance,
                ),
            )
            ToolGroup.EFFECTS -> edit.copy(adjustments = sliders(ids(ToolGroup.EFFECTS) + effectsSliders))
            ToolGroup.DECOR -> edit.copy(frame = Frame(), texts = emptyList(), shapes = emptyList())
            ToolGroup.DETAIL -> edit.copy(adjustments = sliders(ids(ToolGroup.DETAIL) - effectsSliders))
            ToolGroup.OPTICS -> edit.copy(
                correctLens = false,
                lensDistortion = 0f,
                lensVignetting = 0f,
                removeChromaticAberration = false,
                defringe = Defringe(),
            )
            ToolGroup.CROP -> edit.copy(geometry = Geometry())
            ToolGroup.LOOK, ToolGroup.LOCAL -> edit
        }
    }

    /** Lightroom's "Reset adjustments": every change goes, except the crop and straightening. */
    fun adjustments(edit: EditState): EditState = EditState(geometry = edit.geometry)
}
