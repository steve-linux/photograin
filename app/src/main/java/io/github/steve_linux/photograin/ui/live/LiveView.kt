// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.live

import android.opengl.GLSurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.steve_linux.photograin.render.LiveLook
import io.github.steve_linux.photograin.render.LiveRenderer

/**
 * A GLES 3 view that draws [renderer]'s live frames developed with [look] (or untouched
 * while [showOriginal]); it pauses with the screen.
 */
@Composable
internal fun LiveView(
    renderer: LiveRenderer,
    look: LiveLook,
    modifier: Modifier = Modifier,
    showOriginal: Boolean = false,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var surface by remember { mutableStateOf<GLSurfaceView?>(null) }
    DisposableEffect(lifecycle, surface) {
        val view = surface
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> view?.onResume()
                Lifecycle.Event.ON_PAUSE -> view?.onPause()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    DisposableEffect(renderer) {
        onDispose {
            val view = surface
            renderer.view = null
            view?.queueEvent { renderer.release() }
        }
    }
    AndroidView(
        factory = { ctx ->
            GLSurfaceView(ctx).apply {
                setEGLContextClientVersion(3)
                preserveEGLContextOnPause = true
                setRenderer(renderer)
                renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                renderer.view = this
                surface = this
            }
        },
        update = { view ->
            renderer.look = look
            renderer.showOriginal = showOriginal
            // A paused video or a still camera has no new frame: redraw the last one.
            view.requestRender()
        },
        modifier = modifier,
    )
}
