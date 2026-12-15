// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.render

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Gainmap
import android.os.Build
import android.view.View
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import io.github.steve_linux.photograin.model.Hdr

/**
 * Ultra HDR through the platform: from Android 14 a [Bitmap] can carry a [Gainmap], which the
 * screen shows in HDR (in a window in HDR color mode) and which Bitmap.compress writes as an
 * Ultra HDR JPEG (ISO 21496-1 / Adobe gain map metadata). Elsewhere photos stay SDR.
 */
object UltraHdr {
    /** Whether this Android can attach a gain map to a bitmap and save it as Ultra HDR. */
    @get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    /** Whether the screen showing [view] can show HDR, which the HDR preview needs. */
    fun screenSupportsHdr(view: View): Boolean =
        supported && view.display?.isHdrSdrRatioAvailable == true

    /**
     * Puts [activity]'s window in HDR color mode, so bitmaps with a gain map show in HDR, or back
     * to the default; outside HDR previews the default saves power and keeps SDR white as bright as usual.
     */
    fun setWindowHdr(activity: Activity, hdr: Boolean) {
        if (!supported) return
        activity.window.colorMode = if (hdr) ActivityInfo.COLOR_MODE_HDR else ActivityInfo.COLOR_MODE_DEFAULT
    }

    /**
     * Attaches [gain] (written by the color shader with gainMap = true) to [base] as its gain map
     * for an edit whose HDR range is [headroom] stops. The gain values are stops / headroom with
     * gamma 1, so the ratio runs from 1 (no gain) to 2^headroom; a screen with less headroom than
     * that gets a proportionally weaker boost, one with none shows [base] as it is.
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun attach(base: Bitmap, gain: Bitmap, headroom: Float) {
        val boost = Hdr.maxBoost(headroom)
        base.gainmap = Gainmap(gain).apply {
            setRatioMin(1f, 1f, 1f)
            setRatioMax(boost, boost, boost)
            setGamma(1f, 1f, 1f)
            setEpsilonSdr(0f, 0f, 0f)
            setEpsilonHdr(0f, 0f, 0f)
            minDisplayRatioForHdrTransition = 1f
            displayRatioForFullHdr = boost
        }
    }
}
