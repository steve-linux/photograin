// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.camera

import io.github.steve_linux.photograin.ui.editor.CompactSlider
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.OrientationEventListener
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Cameraswitch
import androidx.compose.material.icons.outlined.FlashAuto
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.Grid3x3
import androidx.compose.material.icons.outlined.GridOff
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.data.LookLibrary
import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.CameraFlash
import io.github.steve_linux.photograin.model.CameraWhiteBalance
import io.github.steve_linux.photograin.model.CubeLut
import io.github.steve_linux.photograin.model.ManualCamera
import io.github.steve_linux.photograin.model.Preset
import io.github.steve_linux.photograin.model.PxSize
import io.github.steve_linux.photograin.render.LiveLook
import io.github.steve_linux.photograin.render.LiveRenderer
import io.github.steve_linux.photograin.render.RgbHistogram
import io.github.steve_linux.photograin.ui.components.horizontalScrollWithHint
import io.github.steve_linux.photograin.ui.editor.HistogramGraph
import io.github.steve_linux.photograin.ui.editor.presetLabel
import io.github.steve_linux.photograin.ui.live.LiveView
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import io.github.steve_linux.photograin.model.ShootingReadings
import io.github.steve_linux.photograin.model.ShootingHint
import io.github.steve_linux.photograin.model.ShootingCoach
import io.github.steve_linux.photograin.model.ShootingAdvisor
import io.github.steve_linux.photograin.model.ShootingAction
import io.github.steve_linux.photograin.model.FrameTones
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.material.icons.outlined.Lightbulb
import android.os.SystemClock

/** The controls row under the viewfinder; the manual ones only where the phone allows them. */
private enum class CameraControl { EV, WB, ISO, SHUTTER, FOCUS }

/**
 * The built-in camera: a viewfinder developed live with a chosen preset, grid, histogram,
 * exposure compensation and white balance, and on phones with manual sensor control a pro
 * mode (ISO, shutter time, manual focus) and RAW (DNG) capture.
 */
@Composable
fun CameraScreen(onClose: () -> Unit, onOpenPhoto: (Uri) -> Unit) {
    val context = LocalContext.current
    BackHandler(onBack = onClose)

    val permissions = remember {
        buildList {
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT < 29) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }.toTypedArray()
    }
    fun allGranted() = permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    var granted by remember { mutableStateOf(allGranted()) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked = true
        granted = allGranted()
    }
    LaunchedEffect(Unit) {
        if (!granted && !asked) request.launch(permissions)
    }

    // The viewfinder stays upright; photos still follow how the phone is held.
    DisposableEffect(Unit) {
        val activity = context.findActivity()
        val previous = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        onDispose { if (activity != null && previous != null) activity.requestedOrientation = previous }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted) {
            CameraContent(onClose, onOpenPhoto)
        } else {
            Column(
                Modifier.fillMaxSize().statusBarsPadding().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    stringResource(R.string.camera_permission),
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = {
                    if (asked) {
                        // Refused for good: the system settings are the only way back.
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                        )
                    } else {
                        request.launch(permissions)
                    }
                }) { Text(stringResource(R.string.camera_permission_allow)) }
                Spacer(Modifier.height(8.dp))
                androidx.compose.material3.TextButton(onClick = onClose) {
                    Text(stringResource(R.string.close), color = Color.White)
                }
            }
            // Coming back from the settings.
            androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
                granted = allGranted()
                onPauseOrDispose { }
            }
        }
    }
}

@Composable
private fun CameraContent(onClose: () -> Unit, onOpenPhoto: (Uri) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val holder = remember { arrayOfNulls<CameraController>(1) }
    val renderer = remember { LiveRenderer { texture -> holder[0]?.setSurfaceTexture(texture) } }
    val controller = remember { CameraController(context.applicationContext, scope, renderer).also { holder[0] = it } }
    val state by controller.state.collectAsStateWithLifecycle()

    DisposableEffect(lifecycleOwner) {
        controller.start(lifecycleOwner)
        onDispose { controller.stop() }
    }
    DisposableEffect(Unit) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                controller.setTargetRotation(
                    when (orientation) {
                        in 45 until 135 -> Surface.ROTATION_270
                        in 135 until 225 -> Surface.ROTATION_180
                        in 225 until 315 -> Surface.ROTATION_90
                        else -> Surface.ROTATION_0
                    },
                )
            }
        }
        listener.enable()
        onDispose { listener.disable() }
    }

    var showGrid by rememberSaveable { mutableStateOf(true) }
    var showHistogram by rememberSaveable { mutableStateOf(false) }
    var control by rememberSaveable { mutableStateOf(CameraControl.EV) }
    var presetId by rememberSaveable { mutableStateOf(Preset.BUILT_IN.first().id) }
    var histogram by remember { mutableStateOf<RgbHistogram?>(null) }
    // The assistant: a level and one hint at a time about light, shake and framing.
    var assistant by rememberSaveable { mutableStateOf(true) }
    val motion by rememberPhoneMotion(assistant)
    val coach = remember { ShootingCoach() }
    var hint by remember { mutableStateOf<ShootingHint?>(null) }
    var frameSize by remember { mutableStateOf<PxSize?>(null) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }

    val library = remember { LookLibrary(context.applicationContext) }
    val userPresets by produceState(emptyList<Preset>()) { value = withContext(Dispatchers.IO) { library.userPresets() } }
    val presets = Preset.BUILT_IN + userPresets.filter { it.global }
    val preset = presets.firstOrNull { it.id == presetId } ?: Preset.BUILT_IN.first()
    val look = remember(preset) { preset.applyTo(Adjustments()) }
    val lut by produceState<CubeLut?>(null, look.look.lutId) {
        val id = look.look.lutId
        value = if (id == null) null else withContext(Dispatchers.IO) { library.loadLut(id) }
    }

    SideEffect {
        renderer.onHistogram = if (showHistogram || assistant) ({ histogram = it }) else null
        renderer.onFrameSize = { frameSize = it }
    }
    val readings by rememberUpdatedState(
        ShootingReadings(
            tilt = motion.roll?.let(ShootingAdvisor::tilt),
            tones = histogram?.let { FrameTones.of(it.red, it.green, it.blue) },
            exposureNs = state.liveExposureNs,
            iso = state.liveIso,
            motion = motion.turning,
            faces = state.faces,
            canLowerEv = state.evIndex > state.evRange.first,
            canRaiseEv = state.evIndex < state.evRange.last,
            manualExposure = state.manual.manualExposure,
            rawAvailable = state.rawSupported && !state.raw,
        ),
    )
    LaunchedEffect(assistant) {
        hint = null
        while (assistant) {
            delay(250)
            hint = coach.update(readings, SystemClock.uptimeMillis())
        }
    }
    LaunchedEffect(focusPoint) {
        if (focusPoint != null) {
            delay(1200)
            focusPoint = null
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        // Top bar.
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.close), tint = Color.White)
            }
            Spacer(Modifier.weight(1f))
            if (state.hasFlash) {
                IconButton(onClick = controller::cycleFlash) {
                    Icon(
                        when (state.flash) {
                            CameraFlash.OFF -> Icons.Outlined.FlashOff
                            CameraFlash.AUTO -> Icons.Outlined.FlashAuto
                            CameraFlash.ON -> Icons.Outlined.FlashOn
                        },
                        stringResource(
                            when (state.flash) {
                                CameraFlash.OFF -> R.string.camera_flash_off
                                CameraFlash.AUTO -> R.string.camera_flash_auto
                                CameraFlash.ON -> R.string.camera_flash_on
                            },
                        ),
                        tint = Color.White,
                    )
                }
            }
            IconButton(onClick = { showGrid = !showGrid }) {
                Icon(
                    if (showGrid) Icons.Outlined.Grid3x3 else Icons.Outlined.GridOff,
                    stringResource(R.string.camera_grid),
                    tint = Color.White,
                )
            }
            IconButton(onClick = { assistant = !assistant }) {
                Icon(
                    Icons.Outlined.Lightbulb,
                    stringResource(R.string.camera_assistant),
                    tint = if (assistant) MaterialTheme.colorScheme.primary else Color.White,
                )
            }
            IconButton(onClick = { showHistogram = !showHistogram }) {
                Icon(
                    Icons.Outlined.BarChart,
                    stringResource(R.string.camera_histogram),
                    tint = if (showHistogram) MaterialTheme.colorScheme.primary else Color.White,
                )
            }
            if (state.rawSupported) {
                CameraChip(selected = state.raw, label = "RAW") { controller.setRaw(!state.raw) }
            }
        }

        // Viewfinder.
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val density = LocalDensity.current
            val boxW = constraints.maxWidth.toFloat()
            val boxH = constraints.maxHeight.toFloat()
            val size = frameSize
            // Where the frame is drawn: fitted and centred, as the live view draws it.
            val scale = if (size == null) 0f else min(boxW / size.width, boxH / size.height)
            val frameW = (size?.width ?: 0) * scale
            val frameH = (size?.height ?: 0) * scale
            val left = (boxW - frameW) / 2
            val top = (boxH - frameH) / 2
            val view = LocalView.current
            LiveView(
                renderer = renderer,
                look = LiveLook(look, lut),
                modifier = Modifier.fillMaxSize(),
            )
            // Shutter feedback without a sound: the frame blinks dark and the phone ticks.
            val blink = remember { Animatable(0f) }
            LaunchedEffect(state.shots) {
                if (state.shots == 0) return@LaunchedEffect
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM.takeIf { Build.VERSION.SDK_INT >= 30 } ?: HapticFeedbackConstants.VIRTUAL_KEY)
                blink.snapTo(0.85f)
                blink.animateTo(0f, tween(durationMillis = 220))
            }
            if (blink.value > 0f) {
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = blink.value }.background(Color.Black))
            }
            // Taps focus and meter where they land; pinching zooms.
            Box(
                Modifier.fillMaxSize().pointerInput(frameW, frameH) {
                    detectTapGestures { offset ->
                        val x = offset.x - left
                        val y = offset.y - top
                        val display = view.display
                        if (display != null && x in 0f..frameW && y in 0f..frameH) {
                            controller.focusAt(display, x, y, frameW, frameH)
                            focusPoint = offset
                        }
                    }
                }.pointerInput(Unit) {
                    detectTransformGestures { _, _, zoom, _ ->
                        if (zoom != 1f) controller.setZoom(controller.state.value.zoom * zoom)
                    }
                },
            ) {
                if (showGrid && size != null) {
                    Canvas(Modifier.fillMaxSize()) {
                        val line = Color.White.copy(alpha = 0.45f)
                        for (i in 1..2) {
                            val x = left + frameW * i / 3
                            val y = top + frameH * i / 3
                            drawLine(line, Offset(x, top), Offset(x, top + frameH), strokeWidth = 1.dp.toPx())
                            drawLine(line, Offset(left, y), Offset(left + frameW, y), strokeWidth = 1.dp.toPx())
                        }
                    }
                }
                if (assistant) {
                    motion.roll?.let { roll -> LevelLine(roll, Modifier.fillMaxSize()) }
                    hint?.let { h ->
                        ShootingHintCard(
                            h,
                            onAction = { action ->
                                when (action) {
                                    ShootingAction.EV_DOWN -> controller.stepExposure(-1)
                                    ShootingAction.EV_UP -> controller.stepExposure(1)
                                    ShootingAction.RAW -> controller.setRaw(true)
                                }
                                coach.dismiss(h.kind)
                                hint = null
                            },
                            onDismiss = {
                                coach.dismiss(h.kind)
                                hint = null
                            },
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = 80.dp, start = 12.dp, end = 12.dp),
                        )
                    }
                }
                focusPoint?.let { point ->
                    Canvas(Modifier.fillMaxSize()) {
                        drawCircle(Color.White, radius = 32.dp.toPx(), center = point, style = Stroke(1.5.dp.toPx()))
                    }
                }
                if (showHistogram) {
                    histogram?.let { h ->
                        MiniHistogram(
                            h,
                            Modifier.offset { IntOffset((left + 8 * density.density).roundToInt(), (top + 8 * density.density).roundToInt()) }
                                .size(120.dp, 64.dp),
                        )
                    }
                }
                if (state.zoom > 1.01f) {
                    Text(
                        String.format(java.util.Locale.ROOT, "%.1f×", state.zoom),
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp)
                            .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            if (state.error) {
                Text(
                    stringResource(R.string.camera_unavailable),
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            }
        }

        // What the camera is doing now.
        Readings(state)

        // Controls.
        val controls = buildList {
            add(CameraControl.EV)
            add(CameraControl.WB)
            if (state.proSupported) {
                add(CameraControl.ISO)
                add(CameraControl.SHUTTER)
                if (state.minFocusDiopters > 0f) add(CameraControl.FOCUS)
            }
        }
        val shown = if (control in controls) control else CameraControl.EV
        ControlSlider(shown, state, controller)
        Row(
            Modifier.fillMaxWidth().horizontalScrollWithHint(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (c in controls) {
                val manual = when (c) {
                    CameraControl.EV -> state.evIndex != 0
                    CameraControl.WB -> state.manual.whiteBalance != CameraWhiteBalance.AUTO
                    CameraControl.ISO -> state.manual.iso != null
                    CameraControl.SHUTTER -> state.manual.exposureNs != null
                    CameraControl.FOCUS -> state.manual.focusDiopters != null
                }
                CameraChip(selected = c == shown, label = stringResource(c.label()) + if (manual) " •" else "") { control = c }
            }
        }

        // Presets, shown live in the viewfinder and saved with each photo as its edit.
        Row(
            Modifier.fillMaxWidth().horizontalScrollWithHint(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (p in presets) {
                val label = if (p.builtIn != null) stringResource(presetLabel(p.builtIn)) else p.name
                CameraChip(selected = p.id == preset.id, label = label) { presetId = p.id }
            }
        }

        // Last photo, shutter, switch camera.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                val photo = state.lastPhoto
                val thumbnail = state.lastThumbnail
                Box(
                    Modifier.size(52.dp).background(Color.DarkGray, RoundedCornerShape(8.dp))
                        .then(if (photo != null) Modifier.clickable { onOpenPhoto(photo) } else Modifier),
                ) {
                    if (thumbnail != null) {
                        Image(
                            thumbnail.asImageBitmap(),
                            contentDescription = stringResource(R.string.camera_open_last),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().background(Color.Black, RoundedCornerShape(8.dp)),
                        )
                    }
                }
            }
            // Drawn without an icon, so the screen reader needs its name here.
            val takePhoto = stringResource(R.string.camera_take_photo)
            Box(
                Modifier.size(76.dp).border(4.dp, Color.White, CircleShape).padding(8.dp)
                    .background(if (state.capturing) Color.Gray else Color.White, CircleShape)
                    .clickable(
                        enabled = state.ready && !state.capturing,
                        onClickLabel = stringResource(R.string.camera_take_photo),
                        role = Role.Button,
                    ) { controller.takePhoto(look) }
                    .semantics { contentDescription = takePhoto },
            )
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                if (state.canSwitch) {
                    IconButton(onClick = controller::switchCamera) {
                        Icon(Icons.Outlined.Cameraswitch, stringResource(R.string.camera_switch), tint = Color.White)
                    }
                }
            }
        }
    }

    LaunchedEffect(state.saveFailed) {
        if (state.saveFailed) {
            android.widget.Toast.makeText(context, R.string.camera_save_failed, android.widget.Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
private fun Readings(state: CameraUiState) {
    val parts = buildList {
        (state.manual.iso ?: state.liveIso)?.let { add("ISO $it") }
        (state.manual.exposureNs ?: state.liveExposureNs)?.let { add(ManualCamera.formatExposure(it)) }
        if (state.evStep > 0f && state.evIndex != 0 && !state.manual.manualExposure) {
            add(String.format(java.util.Locale.ROOT, "%+.1f EV", state.evIndex * state.evStep))
        }
        if (state.minFocusDiopters > 0f) (state.manual.focusDiopters ?: state.liveFocus)?.let { add(ManualCamera.formatFocus(it)) }
    }
    Text(
        parts.joinToString("   "),
        color = Color.White.copy(alpha = 0.8f),
        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

@Composable
private fun ControlSlider(control: CameraControl, state: CameraUiState, controller: CameraController) {
    val manual = state.manual
    Row(
        Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (control) {
            CameraControl.EV -> {
                val range = state.evRange
                CompactSlider(
                    value = state.evIndex.toFloat(),
                    onValueChange = { controller.setExposureCompensation(it.roundToInt()) },
                    valueRange = range.first.toFloat()..range.last.toFloat().coerceAtLeast(range.first + 1f),
                    enabled = range.last > range.first && !manual.manualExposure,
                    modifier = Modifier.weight(1f),
                )
                ValueLabel(String.format(java.util.Locale.ROOT, "%+.1f", state.evIndex * state.evStep))
            }
            CameraControl.WB -> Row(
                Modifier.weight(1f).horizontalScrollWithHint(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (wb in CameraWhiteBalance.entries) {
                    CameraChip(selected = manual.whiteBalance == wb, label = stringResource(wb.label())) {
                        controller.setManual(manual.copy(whiteBalance = wb))
                    }
                }
            }
            CameraControl.ISO -> {
                val range = state.isoRange ?: return@Row
                val current = manual.iso ?: state.liveIso ?: range.first
                AutoChip(manual.iso == null) { controller.setManual(manual.copy(iso = null)) }
                CompactSlider(
                    value = ManualCamera.toSlider(current.toDouble(), range.first.toDouble(), range.last.toDouble()),
                    onValueChange = {
                        val iso = ManualCamera.fromSlider(it, range.first.toDouble(), range.last.toDouble())
                        controller.setManual(manual.copy(iso = ManualCamera.roundIso(iso, range.first, range.last)))
                    },
                    modifier = Modifier.weight(1f),
                )
                ValueLabel(current.toString())
            }
            CameraControl.SHUTTER -> {
                val range = state.exposureRange ?: return@Row
                val current = manual.exposureNs ?: state.liveExposureNs ?: 16_666_666L
                AutoChip(manual.exposureNs == null) { controller.setManual(manual.copy(exposureNs = null)) }
                CompactSlider(
                    value = ManualCamera.toSlider(current.toDouble(), range.first.toDouble(), range.last.toDouble()),
                    onValueChange = {
                        val ns = ManualCamera.fromSlider(it, range.first.toDouble(), range.last.toDouble())
                        controller.setManual(manual.copy(exposureNs = ManualCamera.snapExposure(ns, range.first, range.last)))
                    },
                    modifier = Modifier.weight(1f),
                )
                ValueLabel(ManualCamera.formatExposure(current))
            }
            CameraControl.FOCUS -> {
                val closest = state.minFocusDiopters
                val current = manual.focusDiopters ?: state.liveFocus ?: 0f
                AutoChip(manual.focusDiopters == null) { controller.setManual(manual.copy(focusDiopters = null)) }
                // Left is infinity, right is the closest focus, as on a lens barrel read from behind.
                CompactSlider(
                    value = (current / closest).coerceIn(0f, 1f),
                    onValueChange = { controller.setManual(manual.copy(focusDiopters = it * closest)) },
                    modifier = Modifier.weight(1f),
                )
                ValueLabel(ManualCamera.formatFocus(current))
            }
        }
    }
}

@Composable
private fun ValueLabel(text: String) {
    Text(
        text,
        color = Color.White,
        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
        textAlign = TextAlign.End,
        modifier = Modifier.width(64.dp),
    )
}

@Composable
private fun AutoChip(auto: Boolean, onAuto: () -> Unit) {
    CameraChip(selected = auto, label = stringResource(R.string.camera_auto), onClick = onAuto)
    Spacer(Modifier.width(8.dp))
}

@Composable
private fun CameraChip(selected: Boolean, label: String, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(
            labelColor = Color.White,
            selectedContainerColor = Color.White,
            selectedLabelColor = Color.Black,
        ),
    )
}

/** A small RGB histogram, drawn as in the editor. */
@Composable
private fun MiniHistogram(histogram: RgbHistogram, modifier: Modifier) {
    HistogramGraph(histogram, modifier)
}

private fun CameraControl.label(): Int = when (this) {
    CameraControl.EV -> R.string.camera_ev
    CameraControl.WB -> R.string.camera_wb
    CameraControl.ISO -> R.string.camera_iso
    CameraControl.SHUTTER -> R.string.camera_shutter
    CameraControl.FOCUS -> R.string.camera_focus
}

private fun CameraWhiteBalance.label(): Int = when (this) {
    CameraWhiteBalance.AUTO -> R.string.camera_auto
    CameraWhiteBalance.DAYLIGHT -> R.string.camera_wb_daylight
    CameraWhiteBalance.CLOUDY -> R.string.camera_wb_cloudy
    CameraWhiteBalance.SHADE -> R.string.camera_wb_shade
    CameraWhiteBalance.TUNGSTEN -> R.string.camera_wb_tungsten
    CameraWhiteBalance.FLUORESCENT -> R.string.camera_wb_fluorescent
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
