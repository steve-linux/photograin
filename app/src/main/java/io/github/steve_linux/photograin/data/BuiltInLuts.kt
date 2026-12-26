// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import androidx.annotation.StringRes
import io.github.steve_linux.photograin.R

/**
 * Photograin's own creative LUTs. A few ship with the app, in assets/luts as 17³ .cube tables;
 * a larger collection is a zip the user downloads with the browser and imports like any .cube
 * file. Both are made by tools/luts/generate.py, from scratch, under the GPL-3.0-or-later.
 */
object BuiltInLuts {
    /** Prefix of a bundled look's id in [LutEntry.id] and in recipes. */
    private const val PREFIX = "builtin:"

    /** [file] is the table's name in assets/luts and part of its id: never rename one. */
    data class Look(val file: String, @StringRes val name: Int) {
        val id get() = PREFIX + file
    }

    val ALL = listOf(
        Look("teal_orange", R.string.lut_teal_orange),
        Look("golden_hour", R.string.lut_golden_hour),
        Look("nordic", R.string.lut_nordic),
        Look("faded_film", R.string.lut_faded_film),
        Look("bleach_bypass", R.string.lut_bleach_bypass),
        Look("noir", R.string.lut_noir),
        Look("pastel", R.string.lut_pastel),
        Look("cross_process", R.string.lut_cross_process),
        Look("soft_portrait", R.string.lut_soft_portrait),
        Look("moody_green", R.string.lut_moody_green),
    )

    fun isBuiltIn(id: String) = id.startsWith(PREFIX)

    /** The bundled look with [id], or null if there is none (an imported LUT, or an unknown look). */
    fun byId(id: String): Look? = if (isBuiltIn(id)) ALL.firstOrNull { it.id == id } else null

    /** The asset path of [look]'s table. */
    fun assetPath(look: Look) = "luts/${look.file}.cube"

    /** Where the larger collection is published, for the browser to download. */
    const val PACK_URL = "https://github.com/steve-linux/photograin/releases/download/luts-1/photograin-luts.zip"
}
