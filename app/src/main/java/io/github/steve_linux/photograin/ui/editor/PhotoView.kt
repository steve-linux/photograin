// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.RectF
import android.widget.ImageView
import android.opengl.GLSurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.steve_linux.photograin.model.lensCorrection
import io.github.steve_linux.photograin.model.CropRect
import io.github.steve_linux.photograin.model.Frame
import io.github.steve_linux.photograin.model.HslBand
import io.github.steve_linux.photograin.model.HslControl
import io.github.steve_linux.photograin.model.LocalAdjustment
import io.github.steve_linux.photograin.model.MaskType
import io.github.steve_linux.photograin.model.Background
import io.github.steve_linux.photograin.model.Placement
import io.github.steve_linux.photograin.model.RetouchType
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import io.github.steve_linux.photograin.model.ToolGroup
import io.github.steve_linux.photograin.render.HdrCapture
import io.github.steve_linux.photograin.render.PreviewFrame
import io.github.steve_linux.photograin.render.PreviewRenderer
import io.github.steve_linux.photograin.render.RgbHistogram
import io.github.steve_linux.photograin.render.UltraHdr
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The photo with live GPU rendering, zoom/pan, press-to-compare and the crop overlay. */
@Composable
internal fun PhotoView(
    state: EditorUiState,
    viewModel: EditorViewModel,
    background: Color,
    modifier: Modifier = Modifier,
    onHistogram: ((RgbHistogram) -> Unit)? = null,
    showClipping: Boolean = false,
    hslControl: HslControl = HslControl.SATURATION,
    /** Shows an HDR edit in HDR on screens that can, once the photo stops changing. */
    hdrPreview: Boolean = false,
    /** A short tap on the photo, where the tool gives taps no other meaning: shows or hides the controls. */
    onTap: (() -> Unit)? = null,
    /** Where the photo shows inside the view, frame included and cut to the view, in pixels: things laid over it stay there. */
    onPhotoBounds: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null,
) {
    val currentOnPhotoBounds by rememberUpdatedState(onPhotoBounds)
    val currentOnTap by rememberUpdatedState(onTap)
    val image = state.image ?: return
    val cropMode = state.tool == ToolGroup.CROP
    val localMode = state.tool == ToolGroup.LOCAL
    val retouchMode = localMode && state.retouchMode
    // Moving the cut-out subject or the picture behind it: gestures move that instead.
    val cutout = state.edit.masks.getOrNull(LocalAdjustment.cutoutIndex(state.edit.masks))
    val placeTarget = state.placing?.takeIf {
        localMode && !state.retouchMode && cutout != null &&
            (it == PlaceTarget.SUBJECT || cutout.background == Background.IMAGE)
    }
    val maskMode = localMode && !state.retouchMode && placeTarget == null
    // An eyedropper is on: a tap picks a color instead of its usual meaning.
    val picking = state.picker != Picker.NONE && !cropMode
    val geometry = state.edit.geometry
    // Placing the four points: the photo as shot, so they go on its real edges.
    val quadDraft = state.quadDraft.takeIf { cropMode }
    // Drawing the Guided Upright lines: likewise, so they go along the real edges.
    val guidesDraft = state.guidesDraft.takeIf { cropMode }
    val displayGeometry = when {
        quadDraft != null || guidesDraft != null -> geometry.copy(
            crop = CropRect.FULL, straighten = 0f, vertical = 0f, horizontal = 0f, quad = null, guides = emptyList(),
            scale = 1f, stretch = 0f, offsetX = 0f, offsetY = 0f,
        )
        cropMode -> geometry.copy(crop = CropRect.FULL)
        else -> geometry
    }
    val placement = if (cropMode) Placement() else LocalAdjustment.subjectPlacement(state.edit.masks)
    val mapper = viewModel.mapper(displayGeometry, placement) ?: return
    val content = mapper.outputSize
    // The frame is left out while cropping, so the crop handles sit on the photo's edges.
    val decorFrame = if (cropMode) Frame() else state.edit.frame
    val layout = decorFrame.layout(content)
    val textMode = state.tool == ToolGroup.DECOR && state.effectsMode == 2
    val shapeMode = state.tool == ToolGroup.DECOR && state.effectsMode == 3

    val lens = remember(image, state.edit.correctLens, state.edit.lensDistortion, state.edit.lensVignetting) {
        state.edit.lensCorrection(image.lens)?.mapping(image.preview.width, image.preview.height)
    }
    val renderer = remember { PreviewRenderer() }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    // Reset zoom whenever what is displayed changes shape.
    LaunchedEffect(image, cropMode, quadDraft != null, guidesDraft != null, layout.size) {
        zoom = 1f
        pan = Offset.Zero
    }

    val density = LocalDensity.current
    // Clipped: a zoomed photo, its divider and overlays must not spill over the panels below.
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
        val viewW = constraints.maxWidth.toFloat()
        val viewH = constraints.maxHeight.toFloat()
        val padding = with(density) { (if (cropMode) 28.dp else 8.dp).toPx() }
        val total = layout.size
        val fit = min((viewW - 2 * padding) / total.width, (viewH - 2 * padding) / total.height)
        val scale = fit * zoom
        // Panning stops at the photo's edges: it cannot be dragged out of the view.
        val clampPan by rememberUpdatedState { p: Offset, z: Float ->
            val maxX = max(0f, (total.width * fit * z - viewW) / 2)
            val maxY = max(0f, (total.height * fit * z - viewH) / 2)
            Offset(p.x.coerceIn(-maxX, maxX), p.y.coerceIn(-maxY, maxY))
        }
        val frameLeft = (viewW - total.width * scale) / 2 + pan.x
        val frameTop = (viewH - total.height * scale) / 2 + pan.y
        val frameRect = RectF(frameLeft, frameTop, frameLeft + total.width * scale, frameTop + total.height * scale)
        val left = frameLeft + layout.imageLeft * scale
        val top = frameTop + layout.imageTop * scale
        val rect = RectF(left, top, left + content.width * scale, top + content.height * scale)
        val photoShown = androidx.compose.ui.geometry.Rect(
            max(0f, frameRect.left), max(0f, frameRect.top), min(viewW, frameRect.right), min(viewH, frameRect.bottom),
        )
        LaunchedEffect(photoShown) { currentOnPhotoBounds?.invoke(photoShown) }

        val compare = when {
            cropMode -> -1f
            state.showOriginal -> 2f
            state.split != null -> state.split
            else -> -1f
        }
        val frame = PreviewFrame(
            // Holding the photo shows it untouched, spots included.
            bitmap = if (state.showOriginal) image.preview else state.retouchedPreview ?: state.basePreview ?: image.preview,
            // The left side of a comparison likewise: as shot, before removals and a moved subject.
            original = image.preview,
            base = image.base,
            geometry = displayGeometry,
            adjustments = state.edit.adjustments,
            lut = state.lut,
            profileLut = state.profileLut,
            rawColor = image.rawColor,
            imageRect = rect,
            compareSplit = compare,
            background = floatArrayOf(background.red, background.green, background.blue),
            profile = image.profile,
            masks = state.edit.masks,
            subjects = state.subjects,
            onHistogram = onHistogram.takeUnless { state.showOriginal },
            showClipping = showClipping,
            lens = lens,
            showMask = if (maskMode && (state.showMask || state.maskDragging)) state.activeMask ?: -1 else -1,
            removeFringes = state.edit.removeChromaticAberration,
            defringe = state.edit.defringe,
            backdrop = state.backdrop,
            // The original stays where it was shot, even when the subject was moved.
            placement = if (state.showOriginal) Placement() else placement,
            showPointColor = if (state.tool == ToolGroup.COLOR && state.showPointRange && !state.showOriginal) {
                state.activePointColor ?: -1
            } else {
                -1
            },
        )

        // HDR preview: the live picture is SDR; once it holds still for a moment the same frame is
        // read back with its gain map and laid over it, which the window shows in HDR.
        val hostView = LocalView.current
        val hdrScreen = remember(hostView) { UltraHdr.screenSupportsHdr(hostView) }
        val hdrOn = hdrPreview && hdrScreen && state.edit.adjustments.hdr
        // Each change of the picture starts a new generation; a capture of an older one is dropped.
        var hdrGeneration by remember { mutableIntStateOf(0) }
        var hdrSettled by remember { mutableStateOf(false) }
        var hdrPicture by remember { mutableStateOf<Pair<Int, Bitmap>?>(null) }
        // Everything that changes the picture; the callbacks are new on every recomposition.
        val shown = frame.copy(onHistogram = null, background = FloatArray(0))
        LaunchedEffect(shown, background, hdrOn, viewW, viewH) {
            hdrPicture = null
            hdrSettled = false
            hdrGeneration++
            if (hdrOn) {
                delay(HDR_SETTLE_MS)
                hdrSettled = true
            }
        }
        val hdrFrame = if (hdrOn && hdrSettled) {
            frame.copy(hdrCapture = HdrCapture(hdrGeneration) { id, picture -> hdrPicture = id to picture })
        } else {
            frame
        }
        DisposableEffect(hdrOn) {
            val activity = hostView.context.findActivity()
            activity?.let { UltraHdr.setWindowHdr(it, hdrOn) }
            onDispose { activity?.let { UltraHdr.setWindowHdr(it, false) } }
        }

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

        AndroidView(
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(3)
                    preserveEGLContextOnPause = true
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                    surface = this
                }
            },
            update = { view ->
                renderer.submit(hdrFrame)
                view.requestRender()
            },
            modifier = Modifier.fillMaxSize(),
        )
        hdrPicture?.takeIf { hdrOn && it.first == hdrGeneration }?.let { (_, picture) ->
            // Pixel for pixel over the surface; an ImageView draws the gain map in HDR.
            AndroidView(
                factory = { ctx -> ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_XY } },
                update = { it.setImageBitmap(picture) },
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (!cropMode) {
            DecorOverlay(
                decorFrame, frameRect, rect, total,
                state.edit.texts, if (textMode) state.activeText else null,
                state.edit.shapes, if (shapeMode) state.activeShape else null,
            )
        }

        if (guidesDraft != null) {
            val center = Offset(viewW / 2, viewH / 2)
            GuidesOverlay(
                guides = guidesDraft,
                imageRect = rect,
                space = MaskSpace(rect, mapper.normalizedOutputToSource(), image.preview.width, image.preview.height, lens),
                bitmap = state.retouchedPreview ?: state.basePreview ?: image.preview,
                zoomed = zoom > 1f,
                onChange = viewModel::setGuidesDraft,
                onTransform = { centroid, panChange, zoomChange ->
                    val newZoom = (zoom * zoomChange).coerceIn(1f, 12f)
                    val factor = newZoom / zoom
                    pan = clampPan((pan - (centroid - center)) * factor + (centroid - center) + panChange, newZoom)
                    zoom = newZoom
                    if (zoom == 1f) pan = Offset.Zero
                },
                onDoubleTap = { tap ->
                    if (zoom > 1f) {
                        zoom = 1f; pan = Offset.Zero
                    } else {
                        zoom = 3f
                        pan = clampPan((center - tap) * 2f, 3f)
                    }
                },
            )
        } else if (quadDraft != null) {
            val center = Offset(viewW / 2, viewH / 2)
            QuadOverlay(
                quad = quadDraft,
                imageRect = rect,
                space = MaskSpace(rect, mapper.normalizedOutputToSource(), image.preview.width, image.preview.height, lens),
                bitmap = state.retouchedPreview ?: state.basePreview ?: image.preview,
                zoomed = zoom > 1f,
                onChange = viewModel::setQuadDraft,
                onTransform = { centroid, panChange, zoomChange ->
                    val newZoom = (zoom * zoomChange).coerceIn(1f, 12f)
                    val factor = newZoom / zoom
                    pan = clampPan((pan - (centroid - center)) * factor + (centroid - center) + panChange, newZoom)
                    zoom = newZoom
                    if (zoom == 1f) pan = Offset.Zero
                },
                onDoubleTap = { tap ->
                    if (zoom > 1f) {
                        zoom = 1f; pan = Offset.Zero
                    } else {
                        zoom = 3f
                        pan = clampPan((center - tap) * 2f, 3f)
                    }
                },
            )
        } else if (cropMode) {
            CropOverlay(
                crop = geometry.crop,
                imageRect = rect,
                aspect = viewModel.aspectRatioValue(geometry.aspect),
                frameWidth = mapper.frameWidth.toFloat(),
                frameHeight = mapper.frameHeight.toFloat(),
                onCropChange = viewModel::setCrop,
                onCropEnd = viewModel::commit,
            )
        } else {
            val currentRect by rememberUpdatedState(rect)
            val currentHsl by rememberUpdatedState(state.edit.adjustments.hsl)
            val currentTargeting by rememberUpdatedState(state.picker == Picker.HSL)
            val space = if (localMode || picking) {
                MaskSpace(rect, mapper.normalizedOutputToSource(), image.preview.width, image.preview.height, lens)
            } else {
                null
            }
            val currentSpace by rememberUpdatedState(space)
            val currentMasks by rememberUpdatedState(state.editingMasks)
            val currentSelected by rememberUpdatedState(state.activeMask)
            // A finger on a mask handle: holding still must not reveal the original.
            var handleHeld by remember { mutableStateOf(false) }
            val currentBrush by rememberUpdatedState(state.brush)
            var brushCursor by remember { mutableStateOf<Offset?>(null) }
            val currentShapes by rememberUpdatedState(state.edit.shapes)
            val currentShape by rememberUpdatedState(state.activeShape)
            val currentTexts by rememberUpdatedState(state.edit.texts)
            val currentText by rememberUpdatedState(state.activeText)
            val currentFrameRect by rememberUpdatedState(frameRect)
            val currentTotal by rememberUpdatedState(total)
            val currentSpots by rememberUpdatedState(state.edit.retouch)
            val currentSpot by rememberUpdatedState(state.activeSpot)
            val currentSpotSize by rememberUpdatedState(state.spotSize)
            // A removal is painted rather than placed: so is the next one while one is selected.
            val currentRemoving by rememberUpdatedState(
                (state.activeSpot?.let { state.edit.retouch[it].type } ?: state.spotType) == RetouchType.REMOVE,
            )
            val spotView = state.spotView
            if (space != null && retouchMode && state.showSpots && spotView != null) SpotViewOverlay(spotView, space)
            if (space != null && retouchMode) RetouchOverlay(state.edit.retouch, state.activeSpot, space, state.removeDraft)
            if (space != null && maskMode) {
                MaskOverlay(
                    state.editingMasks, state.activeMask, space, state.maskDragging,
                    brushCursor, brushRadiusPx(state.brush.size, density), state.lassoDraft,
                )
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(viewW, viewH) {
                        detectTransformGestures { centroid, panChange, zoomChange, _ ->
                            val newZoom = (zoom * zoomChange).coerceIn(1f, 8f)
                            val factor = newZoom / zoom
                            // Zoom around the fingers: keep the point under the centroid fixed.
                            val center = Offset(viewW / 2, viewH / 2)
                            pan = clampPan((pan - (centroid - center)) * factor + (centroid - center) + panChange, newZoom)
                            zoom = newZoom
                            if (zoom == 1f) pan = Offset.Zero
                        }
                    }
                    .pointerInput(viewW, viewH) {
                        detectTapGestures(
                            onDoubleTap = { tap ->
                                if (zoom > 1f) {
                                    zoom = 1f; pan = Offset.Zero
                                } else {
                                    val center = Offset(viewW / 2, viewH / 2)
                                    zoom = 2.5f
                                    pan = clampPan((center - tap) * 1.5f, 2.5f)
                                }
                            },
                            onTap = { currentOnTap?.invoke() },
                            onPress = {
                                // Holding the photo shows the original; a short tap goes to onTap.
                                coroutineScope {
                                    val reveal = launch {
                                        delay(180)
                                        if (!handleHeld && !currentTargeting) viewModel.setShowOriginal(true)
                                    }
                                    tryAwaitRelease()
                                    reveal.cancel()
                                    viewModel.setShowOriginal(false)
                                }
                            },
                        )
                    }
                    // Last in the chain, so it sees each touch before the gestures above and can
                    // claim the ones that start on a mask handle.
                    .pointerInput(placeTarget) {
                        val target = placeTarget ?: return@pointerInput
                        // One finger moves, two fingers also scale and turn.
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false).consume()
                            handleHeld = true
                            var moved = false
                            try {
                                do {
                                    val event = awaitPointerEvent()
                                    val pan = event.calculatePan()
                                    val zoomChange = event.calculateZoom()
                                    val turn = event.calculateRotation()
                                    if (pan != Offset.Zero || zoomChange != 1f || turn != 0f) {
                                        moved = true
                                        val r = currentRect
                                        viewModel.movePlacement(target, pan.x / r.width(), pan.y / r.height(), zoomChange, turn)
                                    }
                                    event.changes.forEach { it.consume() }
                                } while (event.changes.any { it.pressed })
                            } finally {
                                handleHeld = false
                                if (moved) viewModel.commit()
                            }
                        }
                    }
                    .pointerInput(textMode) {
                        if (!textMode) return@pointerInput
                        val reach = 12.dp.toPx()
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val texts = currentTexts
                            val index = hitText(texts, currentTotal, currentFrameRect, down.position, reach)
                                ?: return@awaitEachGesture
                            down.consume()
                            handleHeld = true
                            if (index != currentText) viewModel.selectText(index)
                            val start = texts[index]
                            val box = currentFrameRect
                            var moved = false
                            try {
                                drag(down.id) { change ->
                                    moved = true
                                    val d = change.position - down.position
                                    viewModel.setText(
                                        start.copy(
                                            x = (start.x + d.x / box.width()).coerceIn(0f, 1f),
                                            y = (start.y + d.y / box.height()).coerceIn(0f, 1f),
                                        ),
                                    )
                                    change.consume()
                                }
                            } finally {
                                handleHeld = false
                                if (moved) viewModel.commit()
                            }
                        }
                    }
                    .pointerInput(shapeMode) {
                        if (!shapeMode) return@pointerInput
                        val reach = 16.dp.toPx()
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val shapes = currentShapes
                            val box = currentFrameRect
                            val (index, part) = hitShape(shapes, currentShape, box, down.position, reach)
                                ?: return@awaitEachGesture
                            down.consume()
                            handleHeld = true
                            if (index != currentShape) viewModel.selectShape(index)
                            val start = shapes[index]
                            var moved = false
                            try {
                                drag(down.id) { change ->
                                    moved = true
                                    viewModel.setShape(dragShape(start, part, box, down.position, change.position))
                                    change.consume()
                                }
                            } finally {
                                handleHeld = false
                                if (moved) viewModel.commit()
                            }
                        }
                    }
                    .pointerInput(retouchMode) {
                        if (!retouchMode) return@pointerInput
                        val reach = 24.dp.toPx()
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val sp = currentSpace ?: return@awaitEachGesture
                            val spots = currentSpots
                            if (currentRemoving) {
                                // One finger paints what to remove, a tap picks a removal or removes a dot;
                                // a second finger before it moves means zoom or pan.
                                handleHeld = true
                                var painting = false
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        if (event.changes.count { it.pressed } > 1) return@awaitEachGesture
                                        val c = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                                        if (!c.pressed) {
                                            val (x, y) = sp.toSource(down.position)
                                            val hit = hitSpot(sp, spots, currentSpot, down.position, reach)
                                            when {
                                                hit != null -> viewModel.selectSpot(hit.first)
                                                x in 0.0..1.0 && y in 0.0..1.0 -> {
                                                    val radiusPx = brushRadiusPx(currentSpotSize, this)
                                                    viewModel.addSpot(x.toFloat(), y.toFloat(), sp.unitsFor(down.position, radiusPx).toFloat())
                                                }
                                            }
                                            return@awaitEachGesture
                                        }
                                        if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                            c.consume()
                                            break
                                        }
                                    }
                                    val radiusPx = brushRadiusPx(currentSpotSize, this)
                                    val (x, y) = sp.toSource(down.position)
                                    viewModel.beginRemoval(x.toFloat(), y.toFloat(), sp.unitsFor(down.position, radiusPx).toFloat())
                                    painting = true
                                    drag(down.id) { change ->
                                        val (cx, cy) = sp.toSource(change.position)
                                        viewModel.extendRemoval(cx.toFloat(), cy.toFloat())
                                        change.consume()
                                    }
                                } finally {
                                    handleHeld = false
                                    if (painting) viewModel.endRemoval()
                                }
                                return@awaitEachGesture
                            }
                            val hit = hitSpot(sp, spots, currentSpot, down.position, reach)
                            if (hit != null) {
                                val (index, part) = hit
                                down.consume()
                                handleHeld = true
                                if (index != currentSpot) viewModel.selectSpot(index)
                                val start = spots[index]
                                var moved = false
                                try {
                                    drag(down.id) { change ->
                                        moved = true
                                        viewModel.setSpot(dragSpot(sp, start, part, down.position, change.position))
                                        change.consume()
                                    }
                                } finally {
                                    handleHeld = false
                                    if (moved) viewModel.commit()
                                }
                                return@awaitEachGesture
                            }
                            // A tap on the photo fixes the spot under it; anything else is zoom or pan.
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.changes.count { it.pressed } > 1) return@awaitEachGesture
                                val c = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                                if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
                                if (!c.pressed) {
                                    if (c.uptimeMillis - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis) {
                                        return@awaitEachGesture
                                    }
                                    val (x, y) = sp.toSource(down.position)
                                    if (x !in 0.0..1.0 || y !in 0.0..1.0) return@awaitEachGesture
                                    val radiusPx = brushRadiusPx(currentSpotSize, this)
                                    viewModel.addSpot(x.toFloat(), y.toFloat(), sp.unitsFor(down.position, radiusPx).toFloat())
                                    return@awaitEachGesture
                                }
                            }
                        }
                    }
                    .pointerInput(maskMode, picking) {
                        if (!maskMode || picking) return@pointerInput
                        val reach = 28.dp.toPx()
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val sp = currentSpace ?: return@awaitEachGesture
                            val masks = currentMasks
                            val selected = currentSelected
                            if (selected != null && LocalAdjustment.usesRaster(masks[selected].mask.type)) {
                                // One finger paints; a second one before it moves means zoom or pan.
                                // On a subject mask a tap selects the object under it, on a depth mask it focuses.
                                handleHeld = true
                                var painting = false
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        if (event.changes.count { it.pressed } > 1) return@awaitEachGesture
                                        val c = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                                        if (!c.pressed) {
                                            val (x, y) = sp.toSource(down.position)
                                            if (masks[selected].mask.type == MaskType.SUBJECT && x in 0.0..1.0 && y in 0.0..1.0) {
                                                viewModel.tapObject(x.toFloat(), y.toFloat())
                                            }
                                            // On a depth mask a tap focuses: the range moves to the depth there.
                                            if (masks[selected].mask.type == MaskType.DEPTH && x in 0.0..1.0 && y in 0.0..1.0) {
                                                viewModel.focusAt(x.toFloat(), y.toFloat())
                                            }
                                            return@awaitEachGesture
                                        }
                                        if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                            c.consume()
                                            break
                                        }
                                    }
                                    val lasso = currentBrush.lasso
                                    val (x, y) = sp.toSource(down.position)
                                    if (lasso) {
                                        viewModel.beginLasso(x.toFloat(), y.toFloat())
                                    } else {
                                        val radiusPx = brushRadiusPx(currentBrush.size, this)
                                        viewModel.beginStroke(x.toFloat(), y.toFloat(), sp.unitsFor(down.position, radiusPx).toFloat())
                                        brushCursor = down.position
                                    }
                                    painting = true
                                    drag(down.id) { change ->
                                        val (cx, cy) = sp.toSource(change.position)
                                        if (lasso) {
                                            viewModel.extendLasso(cx.toFloat(), cy.toFloat())
                                        } else {
                                            viewModel.extendStroke(cx.toFloat(), cy.toFloat())
                                            brushCursor = change.position
                                        }
                                        change.consume()
                                    }
                                } finally {
                                    handleHeld = false
                                    brushCursor = null
                                    if (painting) {
                                        if (currentBrush.lasso) viewModel.endLasso() else viewModel.endStroke()
                                    }
                                }
                                return@awaitEachGesture
                            }
                            val (index, handle) = hitMask(sp, masks, currentSelected, down.position, reach)
                                ?: return@awaitEachGesture
                            down.consume()
                            handleHeld = true
                            if (index != currentSelected) viewModel.selectMask(index)
                            val start = masks[index].mask
                            viewModel.setMaskDragging(true)
                            try {
                                drag(down.id) { change ->
                                    viewModel.setMaskShape(sp.drag(start, handle, down.position, change.position))
                                    change.consume()
                                }
                            } finally {
                                handleHeld = false
                                viewModel.setMaskDragging(false)
                            }
                        }
                    }
                    .pointerInput(state.picker, hslControl, image, state.version) {
                        if (!picking) return@pointerInput
                        if (state.picker == Picker.HSL) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val sp = currentSpace ?: return@awaitEachGesture
                                if (!sp.rect.contains(down.position.x, down.position.y)) return@awaitEachGesture
                                val (x, y) = sp.toSource(down.position)
                                if (x !in 0.0..1.0 || y !in 0.0..1.0) return@awaitEachGesture
                                var band: HslBand? = null
                                var initial = 0f
                                val travel = 160.dp.toPx()
                                var edited = false
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        if (event.changes.count { it.pressed } > 1) return@awaitEachGesture
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                                        if (change.isConsumed) return@awaitEachGesture
                                        val delta = change.position - down.position
                                        if (!change.pressed) {
                                            if (band == null && delta.getDistance() <= viewConfiguration.touchSlop) {
                                                viewModel.pickHslBand(x.toFloat(), y.toFloat())
                                            }
                                            change.consume()
                                            return@awaitEachGesture
                                        }
                                        if (band == null) {
                                            if (delta.getDistance() <= viewConfiguration.touchSlop) continue
                                            if (abs(delta.x) < abs(delta.y)) return@awaitEachGesture
                                            band = viewModel.pickHslBand(x.toFloat(), y.toFloat()) ?: return@awaitEachGesture
                                            initial = hslControl.value(currentHsl, band)
                                        }
                                        val next = hslControl.update(currentHsl, band, initial + delta.x / travel)
                                        viewModel.setHsl(next)
                                        edited = true
                                        change.consume()
                                    }
                                } finally {
                                    if (edited) viewModel.finishHslDrag(image, state.version)
                                }
                            }
                            return@pointerInput
                        }
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val sp = currentSpace ?: return@awaitEachGesture
                            // A tap picks the color under it; anything else is zoom or pan.
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.changes.count { it.pressed } > 1) return@awaitEachGesture
                                val c = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                                if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
                                if (!c.pressed) {
                                    // The tap ends here: the pick turns the eyedropper off, and the tap
                                    // would then count as one that hides the controls.
                                    c.consume()
                                    val (x, y) = sp.toSource(down.position)
                                    if (x in 0.0..1.0 && y in 0.0..1.0) viewModel.pickAt(x.toFloat(), y.toFloat())
                                    return@awaitEachGesture
                                }
                            }
                        }
                    },
            )
            state.split?.let { split ->
                SplitDivider(split, currentRect, viewModel::setSplit)
            }
        }
    }
}

@Composable
private fun SplitDivider(split: Float, rect: RectF, onSplit: (Float) -> Unit) {
    val density = LocalDensity.current
    val color = MaterialTheme.colorScheme.primary
    val x = rect.left + split * rect.width()
    val currentRect by rememberUpdatedState(rect)
    val currentSplit by rememberUpdatedState(split)
    Canvas(Modifier.fillMaxSize()) {
        // Only the visible part of the photo: zoomed in, it reaches past the view.
        val top = max(rect.top, 0f)
        val bottom = min(rect.bottom, size.height)
        if (bottom <= top) return@Canvas
        drawLine(Color.White, Offset(x, top), Offset(x, bottom), strokeWidth = 2.dp.toPx())
        drawCircle(color, radius = 12.dp.toPx(), center = Offset(x, (top + bottom) / 2))
    }
    val handle = 48.dp
    val handlePx = with(density) { handle.toPx() }
    Box(
        Modifier
            .offset { IntOffset((x - handlePx / 2).roundToInt(), rect.top.roundToInt()) }
            .size(handle, with(density) { rect.height().toDp() })
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, dragAmount ->
                    change.consume()
                    onSplit(currentSplit + dragAmount / currentRect.width())
                }
            },
    )
}

/** Brush radius on screen for a brush [size] of 0..1. */
private fun brushRadiusPx(size: Float, density: Density): Float = with(density) { (6 + 74 * size).dp.toPx() }

/** How long the photo must stay unchanged before the HDR preview is drawn. */
private const val HDR_SETTLE_MS = 250L

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
