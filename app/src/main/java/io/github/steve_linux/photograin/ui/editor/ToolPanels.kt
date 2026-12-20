// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.compositionLocalOf
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apartment
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Colorize
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Rotate90DegreesCw
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.AspectRatio
import io.github.steve_linux.photograin.model.Geometry
import io.github.steve_linux.photograin.model.Hdr
import io.github.steve_linux.photograin.model.ParamSpec
import io.github.steve_linux.photograin.model.Params
import io.github.steve_linux.photograin.model.Quad
import io.github.steve_linux.photograin.model.Guide
import io.github.steve_linux.photograin.model.GuidedUpright
import io.github.steve_linux.photograin.model.GeometryMapper
import io.github.steve_linux.photograin.model.ToolGroup
import io.github.steve_linux.photograin.model.UprightMode
import java.util.Locale
import kotlin.math.abs

@Composable
fun AdjustmentPanel(
    group: ToolGroup,
    adjustments: Adjustments,
    onChange: (ParamSpec, Float) -> Unit,
    onChangeFinished: () -> Unit,
    onReset: (ParamSpec) -> Unit,
    parameterIds: Set<String>? = null,
    /** Shows each slider's explanation under its name instead of only on a long press. */
    describe: Boolean = false,
    /** Controls shown above the sliders, scrolling with them. */
    header: (@Composable () -> Unit)? = null,
) {
    key(group, parameterIds) {
        Column(
            Modifier
                .fillMaxWidth()
                .panelHeight()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            header?.invoke()
            val specs = if (parameterIds == null) Params.forGroup(group) else Params.all.filter { it.id in parameterIds }
            for (spec in specs) {
                if (spec.id in Hdr.SLIDERS && !adjustments.hdr) continue
                if (spec.id in setOf("sharpnessRadius", "sharpnessMasking") && adjustments.sharpness == 0f) continue
                if (spec.id in setOf("grainSize", "grainRoughness") && adjustments.grain == 0f) continue
                if (spec.id in setOf("glowSize", "glowThreshold") && adjustments.glow == 0f) continue
                if (spec.id == "halationSize" && adjustments.halation == 0f) continue
                if (spec.id == "motionAngle" && adjustments.motionBlur == 0f) continue
                if (spec.id in setOf("zoomX", "zoomY") && adjustments.zoomBlur == 0f) continue
                if (spec.id in setOf("lightRaysLength", "lightRaysX", "lightRaysY") && adjustments.lightRays == 0f) continue
                if (spec.id in setOf("fogDistance", "fogWarmth") && adjustments.fog == 0f) continue
                if (spec.id.startsWith("relight") && spec.id != "relight" && adjustments.relight == 0f) continue
                if (spec.id.startsWith("vignette") && spec.id != "vignette" && adjustments.vignette == 0f) continue
                if (spec.id == "vignetteHighlights" && adjustments.vignette > 0f) continue
                key(spec.id) {
                    ParamSlider(
                        label = stringResource(paramLabel(spec.id)),
                        help = helpFor(paramLabel(spec.id)),
                        value = spec.get(adjustments),
                        range = spec.min..spec.max,
                        display = formatValue(spec, spec.get(adjustments)),
                        onChange = { onChange(spec, it) },
                        onChangeFinished = onChangeFinished,
                        onReset = { onReset(spec) },
                        gradient = SliderGradients.forParam(spec.id),
                        describe = describe,
                    )
                }
            }
        }
    }
}

@Composable
fun WhiteBalancePicker(
    picking: Boolean,
    onPicking: (Boolean) -> Unit,
    autoEnabled: Boolean,
    onAuto: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip(
                enabled = autoEnabled,
                onClick = onAuto,
                label = { Text(stringResource(R.string.wb_auto)) },
                leadingIcon = { Icon(Icons.Outlined.AutoFixHigh, contentDescription = null, Modifier.size(18.dp)) },
            )
            FilterChip(
                selected = picking,
                onClick = { onPicking(!picking) },
                label = { Text(stringResource(R.string.wb_pick_label)) },
                leadingIcon = {
                    Icon(Icons.Outlined.Colorize, stringResource(R.string.wb_pick), Modifier.size(18.dp))
                },
            )
        }
        if (picking) {
            Text(
                stringResource(R.string.wb_pick_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ParamSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: String,
    onChange: (Float) -> Unit,
    onChangeFinished: () -> Unit,
    onReset: () -> Unit,
    @StringRes help: Int? = null,
    /** Colors painted along the track, left to right, as Lightroom does for color sliders. */
    gradient: List<Color>? = null,
    /** Shows [help] under the name, always visible. */
    describe: Boolean = false,
) {
    var showHelp by remember { mutableStateOf(false) }
    val resetValue by rememberUpdatedState(onReset)
    val interaction = remember { MutableInteractionSource() }
    val dragging by interaction.collectIsDraggedAsState()
    val colors = MaterialTheme.colorScheme

    // Double tap the label or value to reset. Hold either for the control's help.
    val reset = Modifier.pointerInput(help) {
        detectTapGestures(
            onDoubleTap = { resetValue() },
            onLongPress = { if (help != null) showHelp = true },
        )
    }
    val valueStyle = MaterialTheme.typography.labelLarge.copy(
        fontFeatureSettings = "tnum",
        color = if (dragging) colors.primary else colors.onSurfaceVariant,
        textAlign = TextAlign.End,
    )
    // As in Lightroom, a slider is one compact row: name, track, value. The described form keeps
    // the name and its explanation above the track, where there is room for the text.
    val compact = !(describe && help != null)
    val slider: @Composable (Modifier) -> Unit = { sliderModifier ->
        CompactSlider(
            value = value,
            onValueChange = onChange,
            onValueChangeFinished = onChangeFinished,
            valueRange = range,
            interactionSource = interaction,
            gradient = gradient,
            modifier = sliderModifier.semantics { contentDescription = label },
        )
    }
    if (compact) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = SLIDER_ROW_HEIGHT),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // A long name ("Dimensione pennello") goes on two lines rather than shrinking out of
            // reach or being cut; the row's 40 dp holds two lines at this size.
            BasicText(
                label,
                style = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface, lineHeight = 15.sp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 14.sp),
                modifier = reset.width(SLIDER_LABEL_WIDTH),
            )
            slider(Modifier.weight(1f).padding(horizontal = 8.dp))
            BasicText(
                display,
                style = valueStyle,
                maxLines = 1,
                softWrap = false,
                autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 14.sp),
                modifier = reset.width(SLIDER_VALUE_WIDTH),
            )
        }
    } else {
        Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.bodyMedium, modifier = reset.weight(1f))
                Text(display, style = valueStyle, maxLines = 1, modifier = reset.padding(start = 12.dp))
            }
            Text(
                stringResource(help!!),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
            slider(Modifier.fillMaxWidth())
        }
    }
    if (showHelp && help != null) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text(label) },
            text = { Text(stringResource(help)) },
            confirmButton = {
                TextButton(onClick = { showHelp = false }) { Text(stringResource(android.R.string.ok)) }
            },
        )
    }
}

/**
 * The one slider of the app: a thin track and a small white thumb in a row [SLIDER_ROW_HEIGHT]
 * tall, so every screen (editor, video, camera, export) shows sliders of the same size instead of
 * Material's tall default. Bipolar ranges get a tick at zero and fill from it, as in Lightroom.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompactSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    /** Colors painted along the track, left to right, as Lightroom does for color sliders. */
    gradient: List<Color>? = null,
) {
    val dragging by interactionSource.collectIsDraggedAsState()
    val colors = MaterialTheme.colorScheme
    val direction = LocalLayoutDirection.current
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val bipolar = valueRange.start < 0f && valueRange.endInclusive > 0f
    val position = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val zero = if (bipolar) -valueRange.start / span else 0f
    val alpha = if (enabled) 1f else 0.38f
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides SLIDER_ROW_HEIGHT) {
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            enabled = enabled,
            interactionSource = interactionSource,
            modifier = modifier.clearOfEdgeGestures(),
            thumb = { SliderThumb(held = dragging, alpha = alpha) },
            track = {
                Canvas(Modifier.fillMaxWidth().height(14.dp)) {
                    fun x(fraction: Float): Float = size.width *
                        if (direction == LayoutDirection.Rtl) 1f - fraction else fraction
                    val mid = size.height / 2
                    if (gradient != null && gradient.size >= 2) {
                        val stops = if (direction == LayoutDirection.Rtl) gradient.asReversed() else gradient
                        drawLine(
                            Brush.horizontalGradient(stops), Offset(0f, mid), Offset(size.width, mid),
                            strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round, alpha = alpha,
                        )
                    } else {
                        drawLine(
                            colors.onSurface.copy(alpha = 0.28f * alpha), Offset(0f, mid), Offset(size.width, mid),
                            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round,
                        )
                        if (position != zero) {
                            drawLine(
                                colors.primary.copy(alpha = alpha), Offset(x(zero), mid), Offset(x(position), mid),
                                strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round,
                            )
                        }
                    }
                    if (bipolar) {
                        drawLine(
                            colors.onSurfaceVariant.copy(alpha = alpha), Offset(x(zero), mid - 4.dp.toPx()),
                            Offset(x(zero), mid + 4.dp.toPx()), strokeWidth = 1.dp.toPx(),
                        )
                    }
                }
            },
        )
    }
}

/** A range of the same size and look as [CompactSlider]: two small thumbs on a thin track. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompactRangeSlider(
    value: ClosedFloatingPointRange<Float>,
    onValueChange: (ClosedFloatingPointRange<Float>) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
    /** Colors painted along the track; the part outside the range is dimmed. */
    gradient: List<Color>? = null,
) {
    val startInteraction = remember { MutableInteractionSource() }
    val endInteraction = remember { MutableInteractionSource() }
    val startHeld by startInteraction.collectIsDraggedAsState()
    val endHeld by endInteraction.collectIsDraggedAsState()
    val colors = MaterialTheme.colorScheme
    val direction = LocalLayoutDirection.current
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val from = ((value.start - valueRange.start) / span).coerceIn(0f, 1f)
    val to = ((value.endInclusive - valueRange.start) / span).coerceIn(0f, 1f)
    val alpha = if (enabled) 1f else 0.38f
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides SLIDER_ROW_HEIGHT) {
        RangeSlider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            enabled = enabled,
            startInteractionSource = startInteraction,
            endInteractionSource = endInteraction,
            modifier = modifier.clearOfEdgeGestures(),
            startThumb = { SliderThumb(held = startHeld, alpha = alpha) },
            endThumb = { SliderThumb(held = endHeld, alpha = alpha) },
            track = {
                Canvas(Modifier.fillMaxWidth().height(14.dp)) {
                    fun x(fraction: Float): Float = size.width *
                        if (direction == LayoutDirection.Rtl) 1f - fraction else fraction
                    val mid = size.height / 2
                    if (gradient != null && gradient.size >= 2) {
                        val stops = if (direction == LayoutDirection.Rtl) gradient.asReversed() else gradient
                        val stroke = 4.dp.toPx()
                        drawLine(
                            Brush.horizontalGradient(stops), Offset(0f, mid), Offset(size.width, mid),
                            strokeWidth = stroke, cap = StrokeCap.Round, alpha = 0.3f * alpha,
                        )
                        drawLine(
                            Brush.horizontalGradient(stops, startX = 0f, endX = size.width),
                            Offset(x(from), mid), Offset(x(to), mid),
                            strokeWidth = stroke, cap = StrokeCap.Round, alpha = alpha,
                        )
                    } else {
                        drawLine(
                            colors.onSurface.copy(alpha = 0.28f * alpha), Offset(0f, mid), Offset(size.width, mid),
                            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round,
                        )
                        drawLine(
                            colors.primary.copy(alpha = alpha), Offset(x(from), mid), Offset(x(to), mid),
                            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round,
                        )
                    }
                }
            },
        )
    }
}

/** A solid white disc with a soft shadow, larger while it is held. */
@Composable
private fun SliderThumb(held: Boolean, alpha: Float) {
    val outline = MaterialTheme.colorScheme.outline
    Canvas(Modifier.size(22.dp)) {
        val radius = (if (held) 9.dp else 7.5.dp).toPx()
        drawCircle(Color.Black.copy(alpha = 0.35f * alpha), radius = radius + 1.dp.toPx(), center = center + Offset(0f, 1.dp.toPx()))
        drawCircle(Color.White.copy(alpha = alpha), radius = radius)
        drawCircle(outline.copy(alpha = 0.35f), radius = radius, style = Stroke(0.75.dp.toPx()))
    }
}

/** Height of one slider row: name, track and value share it, as in Lightroom. */
internal val SLIDER_ROW_HEIGHT = 40.dp
/**
 * Height the open tool panel has under the photo (or beside it, sideways). The editor provides
 * it from the space actually left, so every panel scrolls in one area that fills that space,
 * instead of each panel having its own fixed height and a scroll inside another scroll.
 */
internal val LocalPanelMaxHeight = compositionLocalOf { 300.dp }

/** Caps a panel's scrolling area at the space the editor left for it: see [LocalPanelMaxHeight]. */
@Composable
internal fun Modifier.panelHeight(): Modifier = heightIn(max = LocalPanelMaxHeight.current)

/** Gives the panels inside [content] all the height this area has: see [LocalPanelMaxHeight]. */
@Composable
internal fun PanelArea(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    BoxWithConstraints(modifier) {
        CompositionLocalProvider(LocalPanelMaxHeight provides maxHeight, content = content)
    }
}
private val SLIDER_LABEL_WIDTH = 104.dp
private val SLIDER_VALUE_WIDTH = 52.dp

/**
 * Insets a full-width control from the screen edges where gesture navigation reads a swipe as
 * "back", so grabbing a slider at either end of its track does not close the screen.
 */
@Composable
internal fun Modifier.clearOfEdgeGestures(): Modifier {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val gestures = WindowInsets.systemGestures
    val windowWidth = LocalWindowInfo.current.containerSize.width
    var bounds by remember { mutableStateOf<Rect?>(null) }
    val left = bounds?.let { gestures.getLeft(density, direction) - it.left } ?: 0f
    val right = bounds?.let { gestures.getRight(density, direction) - (windowWidth - it.right) } ?: 0f
    return this
        .onGloballyPositioned { bounds = it.boundsInWindow() }
        .absolutePadding(
            left = with(density) { left.coerceAtLeast(0f).toDp() },
            right = with(density) { right.coerceAtLeast(0f).toDp() },
        )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CropPanel(
    geometry: Geometry,
    onAspect: (AspectRatio) -> Unit,
    onStraighten: (Float) -> Unit,
    onStraightenFinished: () -> Unit,
    onPerspective: (vertical: Float, horizontal: Float) -> Unit,
    onRotate: () -> Unit,
    onFlipH: () -> Unit,
    onFlipV: () -> Unit,
    onReset: () -> Unit,
    quadDraft: Quad?,
    onAutoStraighten: () -> Unit,
    onUpright: (UprightMode) -> Unit,
    onStartQuad: () -> Unit,
    onApplyQuad: () -> Unit,
    onCancelQuad: () -> Unit,
    onRemoveQuad: () -> Unit,
    guidesDraft: List<Guide>?,
    onStartGuides: () -> Unit,
    onApplyGuides: () -> Unit,
    onCancelGuides: () -> Unit,
    onRemoveLastGuide: () -> Unit,
    onRemoveGuides: () -> Unit,
    onTransform: (scale: Float, stretch: Float, offsetX: Float, offsetY: Float) -> Unit,
) {
    if (guidesDraft != null) {
        GuidesDraftPanel(guidesDraft.size, onApplyGuides, onCancelGuides, onRemoveLastGuide)
        return
    }
    if (quadDraft != null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                stringResource(R.string.quad_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onCancelQuad) { Text(stringResource(R.string.look_cancel)) }
                Spacer(Modifier.width(8.dp))
                Button(onClick = onApplyQuad) { Text(stringResource(R.string.quad_apply)) }
            }
        }
        return
    }
    Column(
        Modifier
            .fillMaxWidth()
            .panelHeight()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        // Wrapped rather than scrolled, so every ratio is in sight.
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (aspect in AspectRatio.entries) {
                FilterChip(
                    selected = geometry.aspect == aspect,
                    onClick = { onAspect(aspect) },
                    label = { Text(stringResource(aspectLabel(aspect))) },
                )
            }
        }
        ParamSlider(
            label = stringResource(R.string.straighten),
            help = helpFor(R.string.straighten),
            value = geometry.straighten,
            range = -45f..45f,
            // Tiny automatic angles would otherwise read "-0.0°".
            display = String.format(Locale.getDefault(), "%.1f°", if (abs(geometry.straighten) < 0.05f) 0f else geometry.straighten),
            onChange = onStraighten,
            onChangeFinished = onStraightenFinished,
            onReset = {
                onStraighten(0f)
                onStraightenFinished()
            },
        )
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip(
                onClick = onAutoStraighten,
                label = { Text(stringResource(R.string.straighten_auto)) },
                leadingIcon = { Icon(Icons.Outlined.AutoFixHigh, null, Modifier.size(18.dp)) },
            )
            // Upright: straightens leaning buildings from their lines, as editable four points.
            AssistChip(
                onClick = { onUpright(UprightMode.VERTICAL) },
                label = { Text(stringResource(R.string.upright_vertical)) },
                leadingIcon = { Icon(Icons.Outlined.Apartment, null, Modifier.size(18.dp)) },
            )
            AssistChip(
                onClick = { onUpright(UprightMode.FULL) },
                label = { Text(stringResource(R.string.upright_full)) },
                leadingIcon = { Icon(Icons.Outlined.Apartment, null, Modifier.size(18.dp)) },
            )
            AssistChip(
                onClick = onStartQuad,
                label = { Text(stringResource(if (geometry.quad != null) R.string.quad_edit else R.string.quad_start)) },
                leadingIcon = { Icon(Icons.Outlined.CropFree, null, Modifier.size(18.dp)) },
            )
            if (geometry.quad != null) {
                AssistChip(onClick = onRemoveQuad, label = { Text(stringResource(R.string.quad_remove)) })
            }
            AssistChip(
                onClick = onStartGuides,
                label = { Text(stringResource(if (geometry.guides.isNotEmpty()) R.string.guides_edit else R.string.guides_start)) },
                leadingIcon = { Icon(Icons.Outlined.Timeline, null, Modifier.size(18.dp)) },
            )
            if (geometry.guides.isNotEmpty()) {
                AssistChip(onClick = onRemoveGuides, label = { Text(stringResource(R.string.guides_remove)) })
            }
        }
        // The four points and the guided lines replace the two keystone sliders.
        if (geometry.quad == null && geometry.guides.isEmpty()) PerspectiveSliders(geometry, onPerspective, onStraightenFinished)
        TransformSliders(geometry, onTransform, onStraightenFinished)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onRotate) {
                Icon(Icons.Outlined.Rotate90DegreesCw, contentDescription = stringResource(R.string.rotate))
            }
            IconButton(onClick = onFlipH) {
                Icon(Icons.Outlined.Flip, contentDescription = stringResource(R.string.flip_horizontal))
            }
            IconButton(onClick = onFlipV) {
                Icon(
                    Icons.Outlined.Flip,
                    contentDescription = stringResource(R.string.flip_vertical),
                    modifier = Modifier.rotate(90f),
                )
            }
            IconButton(onClick = onReset) {
                Icon(Icons.Outlined.RestartAlt, contentDescription = stringResource(R.string.reset_crop))
            }
        }
    }
}

/** While drawing the Guided Upright lines: what to do, how many are drawn, and the way out. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GuidesDraftPanel(count: Int, onApply: () -> Unit, onCancel: () -> Unit, onRemoveLast: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            stringResource(R.string.guides_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                stringResource(R.string.guides_count, count, GuidedUpright.MAX_GUIDES),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onRemoveLast, enabled = count > 0) { Text(stringResource(R.string.guides_remove_last)) }
            TextButton(onClick = onCancel) { Text(stringResource(R.string.look_cancel)) }
            Button(onClick = onApply) { Text(stringResource(R.string.quad_apply)) }
        }
    }
}

/** Scale, proportions and offset, as in Lightroom's Transform panel. */
@Composable
private fun TransformSliders(
    geometry: Geometry,
    onTransform: (scale: Float, stretch: Float, offsetX: Float, offsetY: Float) -> Unit,
    onFinished: () -> Unit,
) {
    val g = geometry
    Column {
        ParamSlider(
            label = stringResource(R.string.transform_scale),
            help = helpFor(R.string.transform_scale),
            value = g.scale,
            range = GeometryMapper.MIN_SCALE..GeometryMapper.MAX_SCALE,
            display = "${Math.round(g.scale * 100)}%",
            onChange = { onTransform(it, g.stretch, g.offsetX, g.offsetY) },
            onChangeFinished = onFinished,
            onReset = {
                onTransform(1f, g.stretch, g.offsetX, g.offsetY)
                onFinished()
            },
        )
        ParamSlider(
            label = stringResource(R.string.transform_aspect),
            help = helpFor(R.string.transform_aspect),
            value = g.stretch,
            range = -1f..1f,
            display = signedPercent(g.stretch),
            onChange = { onTransform(g.scale, it, g.offsetX, g.offsetY) },
            onChangeFinished = onFinished,
            onReset = {
                onTransform(g.scale, 0f, g.offsetX, g.offsetY)
                onFinished()
            },
        )
        ParamSlider(
            label = stringResource(R.string.transform_offset_x),
            help = helpFor(R.string.transform_offset_x),
            value = g.offsetX,
            range = -1f..1f,
            display = signedPercent(g.offsetX),
            onChange = { onTransform(g.scale, g.stretch, it, g.offsetY) },
            onChangeFinished = onFinished,
            onReset = {
                onTransform(g.scale, g.stretch, 0f, g.offsetY)
                onFinished()
            },
        )
        ParamSlider(
            label = stringResource(R.string.transform_offset_y),
            help = helpFor(R.string.transform_offset_y),
            value = g.offsetY,
            range = -1f..1f,
            display = signedPercent(g.offsetY),
            onChange = { onTransform(g.scale, g.stretch, g.offsetX, it) },
            onChangeFinished = onFinished,
            onReset = {
                onTransform(g.scale, g.stretch, g.offsetX, 0f)
                onFinished()
            },
        )
    }
}

@Composable
private fun PerspectiveSliders(
    geometry: Geometry,
    onPerspective: (vertical: Float, horizontal: Float) -> Unit,
    onStraightenFinished: () -> Unit,
) {
    Column {
        ParamSlider(
            label = stringResource(R.string.perspective_vertical),
            help = helpFor(R.string.perspective_vertical),
            value = geometry.vertical,
            range = -1f..1f,
            display = signedPercent(geometry.vertical),
            onChange = { onPerspective(it, geometry.horizontal) },
            onChangeFinished = onStraightenFinished,
            onReset = {
                onPerspective(0f, geometry.horizontal)
                onStraightenFinished()
            },
        )
        ParamSlider(
            label = stringResource(R.string.perspective_horizontal),
            help = helpFor(R.string.perspective_horizontal),
            value = geometry.horizontal,
            range = -1f..1f,
            display = signedPercent(geometry.horizontal),
            onChange = { onPerspective(geometry.vertical, it) },
            onChangeFinished = onStraightenFinished,
            onReset = {
                onPerspective(geometry.vertical, 0f)
                onStraightenFinished()
            },
        )
    }
}

private fun signedPercent(v: Float): String {
    val n = Math.round(v * 100)
    return if (n > 0) "+$n" else "$n"
}

private fun formatValue(spec: ParamSpec, value: Float): String {
    val shown = value * spec.displayScale
    if (spec.id == "sharpnessRadius") return String.format(Locale.getDefault(), "%.1f px", shown)
    if (spec.id == "hdrHeadroom") return String.format(Locale.getDefault(), "+%.1f EV", shown)
    if (spec.id == "motionAngle") return "${Math.round(shown)}°"
    return if (spec.decimals == 0) {
        val n = Math.round(shown)
        if (n > 0 && spec.min < 0f) "+$n" else "$n"
    } else {
        String.format(Locale.getDefault(), if (shown > 0) "+%.${spec.decimals}f" else "%.${spec.decimals}f", shown)
    }
}

@StringRes
internal fun paramLabel(id: String): Int = when (id) {
    "exposure" -> R.string.param_exposure
    "contrast" -> R.string.param_contrast
    "highlights" -> R.string.param_highlights
    "shadows" -> R.string.param_shadows
    "whites" -> R.string.param_whites
    "hdrHeadroom" -> R.string.param_hdr_headroom
    "hdrHighlights" -> R.string.param_hdr_highlights
    "blacks" -> R.string.param_blacks
    "temperature" -> R.string.param_temperature
    "tint" -> R.string.param_tint
    "vibrance" -> R.string.param_vibrance
    "saturation" -> R.string.param_saturation
    "sharpness" -> R.string.param_sharpness
    "sharpnessRadius" -> R.string.param_sharpness_radius
    "sharpnessMasking" -> R.string.param_sharpness_masking
    "texture" -> R.string.param_texture
    "clarity" -> R.string.param_clarity
    "dehaze" -> R.string.param_dehaze
    "blur" -> R.string.param_lens_blur
    "noise" -> R.string.param_local_noise
    "aiDenoise" -> R.string.param_ai_denoise
    "noiseReduction" -> R.string.param_noise_reduction
    "colorNoiseReduction" -> R.string.param_color_noise_reduction
    "vignette" -> R.string.param_vignette
    "vignetteMidpoint" -> R.string.param_vignette_midpoint
    "vignetteFeather" -> R.string.param_vignette_feather
    "vignetteRoundness" -> R.string.param_vignette_roundness
    "vignetteHighlights" -> R.string.param_vignette_highlights
    "glow" -> R.string.param_glow
    "glowSize" -> R.string.param_glow_size
    "glowThreshold" -> R.string.param_glow_threshold
    "halation" -> R.string.param_halation
    "halationSize" -> R.string.param_halation_size
    "motionBlur" -> R.string.param_motion_blur
    "motionAngle" -> R.string.param_motion_angle
    "zoomBlur" -> R.string.param_zoom_blur
    "zoomX" -> R.string.param_zoom_x
    "zoomY" -> R.string.param_zoom_y
    "lightRays" -> R.string.param_light_rays
    "lightRaysLength" -> R.string.param_light_rays_length
    "lightRaysX" -> R.string.param_light_rays_x
    "lightRaysY" -> R.string.param_light_rays_y
    "fog" -> R.string.param_fog
    "fogDistance" -> R.string.param_fog_distance
    "fogWarmth" -> R.string.param_fog_warmth
    "relight" -> R.string.param_relight
    "relightX" -> R.string.param_relight_x
    "relightY" -> R.string.param_relight_y
    "relightSize" -> R.string.param_relight_size
    "relightWarmth" -> R.string.param_relight_warmth
    "grain" -> R.string.param_grain
    "grainSize" -> R.string.param_grain_size
    "grainRoughness" -> R.string.param_grain_roughness
    "moire" -> R.string.param_moire
    else -> error("No label for $id")
}

@StringRes
private fun aspectLabel(a: AspectRatio): Int = when (a) {
    AspectRatio.FREE -> R.string.aspect_free
    AspectRatio.ORIGINAL -> R.string.aspect_original
    AspectRatio.SQUARE -> R.string.aspect_square
    AspectRatio.R4_3 -> R.string.aspect_4_3
    AspectRatio.R3_2 -> R.string.aspect_3_2
    AspectRatio.R16_9 -> R.string.aspect_16_9
    AspectRatio.R5_4 -> R.string.aspect_5_4
}

@StringRes
fun toolLabel(t: ToolGroup): Int = when (t) {
    ToolGroup.LOOK -> R.string.tool_look
    ToolGroup.LIGHT -> R.string.tool_light
    ToolGroup.COLOR -> R.string.tool_color
    ToolGroup.DETAIL -> R.string.tool_detail
    ToolGroup.EFFECTS -> R.string.tool_effects
    ToolGroup.LOCAL -> R.string.tool_local
    ToolGroup.CROP -> R.string.tool_crop
    ToolGroup.OPTICS -> R.string.optics_title
    ToolGroup.DECOR -> R.string.tool_decor
}

/** The explanation shown on a long press of the slider named [label], if there is one. */
@StringRes
internal fun helpFor(@StringRes label: Int): Int? = when (label) {
    R.string.param_exposure -> R.string.help_param_exposure
    R.string.param_contrast -> R.string.help_param_contrast
    R.string.param_highlights -> R.string.help_param_highlights
    R.string.param_shadows -> R.string.help_param_shadows
    R.string.param_whites -> R.string.help_param_whites
    R.string.param_hdr_headroom -> R.string.help_param_hdr_headroom
    R.string.param_hdr_highlights -> R.string.help_param_hdr_highlights
    R.string.param_blacks -> R.string.help_param_blacks
    R.string.param_temperature -> R.string.help_param_temperature
    R.string.param_tint -> R.string.help_param_tint
    R.string.param_vibrance -> R.string.help_param_vibrance
    R.string.param_saturation -> R.string.help_param_saturation
    R.string.param_sharpness -> R.string.help_param_sharpness
    R.string.param_sharpness_radius -> R.string.help_param_sharpness_radius
    R.string.param_sharpness_masking -> R.string.help_param_sharpness_masking
    R.string.param_texture -> R.string.help_param_texture
    R.string.param_clarity -> R.string.help_param_clarity
    R.string.param_dehaze -> R.string.help_param_dehaze
    R.string.param_lens_blur -> R.string.help_param_lens_blur
    R.string.param_ai_denoise -> R.string.help_param_ai_denoise
    R.string.param_noise_reduction -> R.string.help_param_noise_reduction
    R.string.param_color_noise_reduction -> R.string.help_param_color_noise_reduction
    R.string.param_vignette -> R.string.help_param_vignette
    R.string.param_vignette_midpoint -> R.string.help_param_vignette_midpoint
    R.string.param_vignette_feather -> R.string.help_param_vignette_feather
    R.string.param_vignette_roundness -> R.string.help_param_vignette_roundness
    R.string.param_vignette_highlights -> R.string.help_param_vignette_highlights
    R.string.param_grain -> R.string.help_param_grain
    R.string.param_grain_size -> R.string.help_param_grain_size
    R.string.param_grain_roughness -> R.string.help_param_grain_roughness
    R.string.param_glow -> R.string.help_param_glow
    R.string.param_glow_size -> R.string.help_param_glow_size
    R.string.param_glow_threshold -> R.string.help_param_glow_threshold
    R.string.param_halation -> R.string.help_param_halation
    R.string.param_halation_size -> R.string.help_param_halation_size
    R.string.param_motion_blur -> R.string.help_param_motion_blur
    R.string.param_motion_angle -> R.string.help_param_motion_angle
    R.string.param_zoom_blur -> R.string.help_param_zoom_blur
    R.string.param_zoom_x -> R.string.help_param_zoom_x
    R.string.param_zoom_y -> R.string.help_param_zoom_y
    R.string.param_light_rays -> R.string.help_param_light_rays
    R.string.param_light_rays_length -> R.string.help_param_light_rays_length
    R.string.param_light_rays_x -> R.string.help_param_light_rays_x
    R.string.param_light_rays_y -> R.string.help_param_light_rays_y
    R.string.param_fog -> R.string.help_param_fog
    R.string.param_fog_distance -> R.string.help_param_fog_distance
    R.string.param_fog_warmth -> R.string.help_param_fog_warmth
    R.string.param_relight -> R.string.help_param_relight
    R.string.param_relight_x -> R.string.help_param_relight_x
    R.string.param_relight_y -> R.string.help_param_relight_y
    R.string.param_relight_size -> R.string.help_param_relight_size
    R.string.param_relight_warmth -> R.string.help_param_relight_warmth
    R.string.param_moire -> R.string.help_param_moire
    R.string.frame_width -> R.string.help_frame_width
    R.string.text_size -> R.string.help_text_size
    R.string.text_opacity -> R.string.help_text_opacity
    R.string.text_angle -> R.string.help_text_angle
    R.string.shape_width -> R.string.help_shape_width
    R.string.hsl_hue -> R.string.help_hsl_hue
    R.string.hsl_saturation -> R.string.help_hsl_saturation
    R.string.hsl_luminance -> R.string.help_hsl_luminance
    R.string.brush_size -> R.string.help_brush_size
    R.string.brush_hardness -> R.string.help_brush_hardness
    R.string.local_feather -> R.string.help_local_feather
    R.string.range_low -> R.string.help_range_low
    R.string.range_high -> R.string.help_range_high
    R.string.range_smooth -> R.string.help_range_smooth
    R.string.range_tolerance -> R.string.help_range_tolerance
    R.string.look_amount -> R.string.help_look_amount
    R.string.retouch_opacity -> R.string.help_retouch_opacity
    R.string.distractions_sensitivity -> R.string.help_distractions_sensitivity
    R.string.straighten -> R.string.help_straighten
    R.string.perspective_vertical -> R.string.help_perspective_vertical
    R.string.perspective_horizontal -> R.string.help_perspective_horizontal
    R.string.transform_scale -> R.string.help_transform_scale
    R.string.transform_aspect -> R.string.help_transform_aspect
    R.string.transform_offset_x -> R.string.help_transform_offset_x
    R.string.transform_offset_y -> R.string.help_transform_offset_y
    else -> null
}
