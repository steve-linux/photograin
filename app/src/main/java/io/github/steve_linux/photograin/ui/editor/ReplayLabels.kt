// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.annotation.StringRes
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.model.EditReplay

/** The caption of a step in the video of the edit. */
@StringRes
internal fun replayStepLabel(step: EditReplay.Step): Int = when (step) {
    EditReplay.Step.RETOUCH -> R.string.replay_step_retouch
    EditReplay.Step.OPTICS -> R.string.replay_step_optics
    EditReplay.Step.PROFILE -> R.string.replay_step_profile
    EditReplay.Step.LIGHT -> R.string.replay_step_light
    EditReplay.Step.COLOR -> R.string.replay_step_color
    EditReplay.Step.DETAIL -> R.string.replay_step_detail
    EditReplay.Step.EFFECTS -> R.string.replay_step_effects
    EditReplay.Step.MASKS -> R.string.replay_step_masks
    EditReplay.Step.GRAPHICS -> R.string.replay_step_graphics
}
