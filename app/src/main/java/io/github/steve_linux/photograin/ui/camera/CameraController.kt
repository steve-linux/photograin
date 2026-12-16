// SPDX-License-Identifier: GPL-3.0-or-later
@file:androidx.annotation.OptIn(markerClass = [androidx.camera.camera2.interop.ExperimentalCamera2Interop::class])

package io.github.steve_linux.photograin.ui.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.MediaActionSound
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.util.Range
import android.view.Display
import android.view.Surface
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.DisplayOrientedMeteringPointFactory
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import io.github.steve_linux.photograin.data.Preferences
import io.github.steve_linux.photograin.data.RecipeStore
import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.CameraFlash
import io.github.steve_linux.photograin.model.CameraWhiteBalance
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.FaceBox
import io.github.steve_linux.photograin.model.ManualCamera
import io.github.steve_linux.photograin.model.ManualSettings
import io.github.steve_linux.photograin.render.LiveRenderer
import io.github.steve_linux.photograin.render.LiveSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/** What the camera can do and what it is doing, for the screen. */
data class CameraUiState(
    val ready: Boolean = false,
    val error: Boolean = false,
    val front: Boolean = false,
    val canSwitch: Boolean = false,
    /** Manual sensor control (Camera2 MANUAL_SENSOR): ISO, time and focus. */
    val proSupported: Boolean = false,
    val rawSupported: Boolean = false,
    val raw: Boolean = false,
    val flash: CameraFlash = CameraFlash.OFF,
    val hasFlash: Boolean = false,
    val manual: ManualSettings = ManualSettings(),
    val isoRange: IntRange? = null,
    val exposureRange: LongRange? = null,
    /** Closest focus in diopters; 0 means a fixed-focus lens. */
    val minFocusDiopters: Float = 0f,
    val evIndex: Int = 0,
    val evRange: IntRange = 0..0,
    val evStep: Float = 0f,
    val zoom: Float = 1f,
    val zoomRange: ClosedFloatingPointRange<Float> = 1f..1f,
    /** What the camera is using now, read from each frame. */
    val liveIso: Int? = null,
    val liveExposureNs: Long? = null,
    val liveFocus: Float? = null,
    /** Faces the camera finds in the frame, for the assistant; empty where it cannot look. */
    val faces: List<FaceBox> = emptyList(),
    val capturing: Boolean = false,
    /** Counts shots as the sensor takes them, so the viewfinder can blink for each one. */
    val shots: Int = 0,
    /** The last photo taken (the DNG when shooting RAW), and a small picture of it. */
    val lastPhoto: Uri? = null,
    val lastThumbnail: Bitmap? = null,
    val saveFailed: Boolean = false,
)

/**
 * Drives the built-in camera with CameraX: a preview into the [LiveRenderer] (so a preset
 * shows live through the photo pipeline), still capture to DCIM/Photograin, JPEG or RAW
 * (DNG) + JPEG, and manual controls through the Camera2 interop where the phone allows them.
 */
internal class CameraController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val renderer: LiveRenderer,
) {
    private val _state = MutableStateFlow(CameraUiState())
    val state: StateFlow<CameraUiState> = _state.asStateFlow()

    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private var provider: ProcessCameraProvider? = null
    private var owner: LifecycleOwner? = null
    private var camera: Camera? = null
    private var preview: Preview? = null
    private var capture: ImageCapture? = null
    private var surfaceTexture: SurfaceTexture? = null
    private val frameCount = AtomicInteger()
    private val sound = MediaActionSound()

    /** Whether this phone must make a shutter sound by law (known from Android 13). */
    private fun mustPlayShutterSound(): Boolean =
        Build.VERSION.SDK_INT >= 33 && MediaActionSound.mustPlayShutterSound()
    private var targetRotation = Surface.ROTATION_0
    /** The camera's own face detection, or OFF where it has none; see [faceMode]. */
    @Volatile private var faceMode = CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF
    @Volatile private var activeArray: Rect? = null

    /** Starts the camera for [lifecycleOwner]; it stops and resumes with it. */
    fun start(lifecycleOwner: LifecycleOwner) {
        owner = lifecycleOwner
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                provider = future.get()
                bind()
            } catch (e: Exception) {
                Log.e(TAG, "Camera unavailable", e)
                _state.update { it.copy(error = true) }
            }
        }, mainExecutor)
    }

    fun stop() {
        provider?.unbindAll()
        camera = null
        preview = null
        capture = null
        owner = null
        sound.release()
    }

    /** The live view's new input: (re)connect the preview to it. */
    fun setSurfaceTexture(texture: SurfaceTexture) {
        surfaceTexture = texture
        preview?.setSurfaceProvider(mainExecutor, ::provideSurface)
    }

    /** The phone's orientation as a Surface.ROTATION_* value, for the saved photos. */
    fun setTargetRotation(rotation: Int) {
        if (rotation == targetRotation) return
        targetRotation = rotation
        capture?.targetRotation = rotation
    }

    private fun bind() {
        val p = provider ?: return
        val lifecycleOwner = owner ?: return
        val s = _state.value
        p.unbindAll()
        val hasBack = runCatching { p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) }.getOrDefault(false)
        val hasFront = runCatching { p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false)
        val front = (s.front && hasFront) || !hasBack
        val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA

        val previewBuilder = Preview.Builder().setTargetRotation(Surface.ROTATION_0)
        Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                // About three readings a second are plenty for the labels.
                if (frameCount.incrementAndGet() % 10 != 0) return
                val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
                val time = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                val focus = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
                val faces = facesOf(result)
                _state.update { it.copy(liveIso = iso, liveExposureNs = time, liveFocus = focus, faces = faces) }
            }
        })
        val newPreview = previewBuilder.build()

        // RAW + JPEG only where this camera offers it.
        val info = runCatching { p.getCameraInfo(selector) }.getOrNull()
        val rawSupported = info != null && runCatching {
            ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats.contains(ImageCapture.OUTPUT_FORMAT_RAW_JPEG)
        }.getOrDefault(false)
        val raw = s.raw && rawSupported
        val newCapture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setTargetRotation(targetRotation)
            .setFlashMode(flashMode(s.flash))
            .apply { if (raw) setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW_JPEG) }
            .build()

        val bound = try {
            p.bindToLifecycle(lifecycleOwner, selector, newPreview, newCapture)
        } catch (e: Exception) {
            Log.e(TAG, "Cannot bind the camera", e)
            _state.update { it.copy(error = true) }
            return
        }
        camera = bound
        preview = newPreview
        capture = newCapture
        newPreview.setSurfaceProvider(mainExecutor, ::provideSurface)

        val c2 = Camera2CameraInfo.from(bound.cameraInfo)
        val capabilities = c2.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val pro = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in capabilities
        val isoRange: Range<Int>? = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val timeRange: Range<Long>? = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val minFocus = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val faceModes = c2.getCameraCharacteristic(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES) ?: IntArray(0)
        faceMode = if (CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE in faceModes) {
            CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE
        } else if (CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL in faceModes) {
            CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL
        } else {
            CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF
        }
        activeArray = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val exposure = bound.cameraInfo.exposureState
        val zoom = bound.cameraInfo.zoomState.value
        _state.update {
            it.copy(
                ready = true,
                error = false,
                front = front,
                canSwitch = hasBack && hasFront,
                proSupported = pro && isoRange != null && timeRange != null,
                rawSupported = rawSupported,
                raw = raw,
                hasFlash = bound.cameraInfo.hasFlashUnit(),
                isoRange = isoRange?.let { r -> r.lower..r.upper },
                exposureRange = timeRange?.let { r -> r.lower..minOf(r.upper, ManualCamera.MAX_EXPOSURE_NS) },
                minFocusDiopters = minFocus,
                evIndex = exposure.exposureCompensationIndex,
                evRange = exposure.exposureCompensationRange.let { r -> r.lower..r.upper },
                evStep = exposure.exposureCompensationStep.toFloat(),
                zoom = zoom?.zoomRatio ?: 1f,
                zoomRange = (zoom?.minZoomRatio ?: 1f)..(zoom?.maxZoomRatio ?: 1f),
            )
        }
        applyManual()
    }

    private fun provideSurface(request: androidx.camera.core.SurfaceRequest) {
        val texture = surfaceTexture
        if (texture == null) {
            request.willNotProvideSurface()
            return
        }
        val resolution = request.resolution
        val front = _state.value.front
        texture.setDefaultBufferSize(resolution.width, resolution.height)
        renderer.source = LiveSource(resolution.width, resolution.height, mirror = front)
        request.setTransformationInfoListener(mainExecutor) { info ->
            // With the camera's transform in the stream, only the display's rotation is left,
            // and the screen is held upright; without it, CameraX says how far to turn.
            val cameraTransform = info.hasCameraTransform()
            renderer.source = LiveSource(
                resolution.width,
                resolution.height,
                rotation = if (cameraTransform) 0 else info.rotationDegrees,
                mirror = front && !cameraTransform,
            )
            renderer.view?.requestRender()
        }
        val surface = Surface(texture)
        request.provideSurface(surface, mainExecutor) { surface.release() }
    }

    // --- Controls ------------------------------------------------------------------------------

    fun switchCamera() {
        // Manual settings belong to one camera: the other one starts automatic.
        _state.update { it.copy(front = !it.front, manual = ManualSettings(), evIndex = 0) }
        bind()
    }

    fun setRaw(raw: Boolean) {
        _state.update { it.copy(raw = raw) }
        bind()
    }

    fun cycleFlash() {
        val next = CameraFlash.entries[(_state.value.flash.ordinal + 1) % CameraFlash.entries.size]
        _state.update { it.copy(flash = next) }
        capture?.flashMode = flashMode(next)
    }

    fun setZoom(ratio: Float) {
        val range = _state.value.zoomRange
        val r = ratio.coerceIn(range.start, range.endInclusive)
        _state.update { it.copy(zoom = r) }
        camera?.cameraControl?.setZoomRatio(r)
    }

    /** Moves the exposure compensation by [stops] (about one stop each), for the assistant's hints. */
    fun stepExposure(stops: Int) {
        val step = _state.value.evStep
        if (step <= 0f) return
        setExposureCompensation(_state.value.evIndex + stops * maxOf(1, (1f / step).roundToInt()))
    }

    /** The faces in [result], as fractions of the sensor's frame. */
    private fun facesOf(result: TotalCaptureResult): List<FaceBox> {
        if (faceMode == CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF) return emptyList()
        val array = activeArray ?: return emptyList()
        if (array.width() <= 0 || array.height() <= 0) return emptyList()
        val faces = runCatching { result.get(CaptureResult.STATISTICS_FACES) }.getOrNull() ?: return emptyList()
        return faces.filter { it.score >= 50 }.map { f ->
            val b = f.bounds
            FaceBox(
                x = (b.exactCenterX() - array.left) / array.width(),
                y = (b.exactCenterY() - array.top) / array.height(),
                size = b.width().toFloat() / array.width(),
            )
        }
    }

    fun setExposureCompensation(index: Int) {
        val i = index.coerceIn(_state.value.evRange)
        _state.update { it.copy(evIndex = i) }
        camera?.cameraControl?.setExposureCompensationIndex(i)
    }

    fun setManual(settings: ManualSettings) {
        _state.update { it.copy(manual = settings) }
        applyManual()
    }

    /** Focuses and meters at ([x], [y]) of a view [width] x [height] showing the whole upright frame. */
    fun focusAt(display: Display, x: Float, y: Float, width: Float, height: Float) {
        val cam = camera ?: return
        if (_state.value.manual.focusDiopters != null) return
        val factory = DisplayOrientedMeteringPointFactory(display, cam.cameraInfo, width, height)
        val action = FocusMeteringAction.Builder(factory.createPoint(x, y)).build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    /** Sends the manual settings to Camera2; with none, everything is automatic again. */
    private fun applyManual() {
        val cam = camera ?: return
        val s = _state.value
        val m = s.manual
        val builder = CaptureRequestOptions.Builder()
        if (s.proSupported && m.manualExposure) {
            val isoRange = s.isoRange
            val timeRange = s.exposureRange
            val iso = m.iso ?: s.liveIso ?: isoRange?.first?.coerceAtLeast(100) ?: 100
            val time = m.exposureNs ?: s.liveExposureNs ?: 16_666_666L
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            builder.setCaptureRequestOption(
                CaptureRequest.SENSOR_SENSITIVITY,
                if (isoRange != null) iso.coerceIn(isoRange) else iso,
            )
            builder.setCaptureRequestOption(
                CaptureRequest.SENSOR_EXPOSURE_TIME,
                if (timeRange != null) time.coerceIn(timeRange) else time,
            )
            builder.setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(time, 33_333_333L))
        }
        if (s.proSupported && m.focusDiopters != null) {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, m.focusDiopters.coerceIn(0f, s.minFocusDiopters))
        }
        if (m.whiteBalance != CameraWhiteBalance.AUTO) {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, awbMode(m.whiteBalance))
        }
        // Faces for the assistant: the camera's own detector costs nothing extra.
        if (faceMode != CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF) {
            builder.setCaptureRequestOption(CaptureRequest.STATISTICS_FACE_DETECT_MODE, faceMode)
        }
        Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(builder.build())
    }

    // --- Capture -------------------------------------------------------------------------------

    /**
     * Takes a photo to DCIM/Photograin. With a preset, its [look] is saved as the photo's
     * recipe: the file stays untouched and opens in the editor with the preset applied.
     */
    fun takePhoto(look: Adjustments?) {
        val c = capture ?: return
        if (_state.value.capturing) return
        _state.update { it.copy(capturing = true, saveFailed = false) }
        val name = "Photograin_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val jpeg = outputOptions(name, "image/jpeg")
        val raw = _state.value.raw
        val saved = mutableListOf<Pair<Uri, Int>>()
        val expected = if (raw) 2 else 1
        val callback = object : ImageCapture.OnImageSavedCallback {
            override fun onCaptureStarted() {
                // Silent like Lightroom: the viewfinder blinks instead. The system click
                // plays only where the law requires it (e.g. Japan and Korea).
                _state.update { it.copy(shots = it.shots + 1) }
                if (mustPlayShutterSound()) runCatching { sound.play(MediaActionSound.SHUTTER_CLICK) }
            }

            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                val uri = outputFileResults.savedUri
                if (uri != null) {
                    val format = if (raw) outputFileResults.imageFormat else ImageFormat.JPEG
                    saved += uri to format
                }
                if (saved.size >= expected || uri == null) finishCapture(saved.toList(), look)
            }

            override fun onError(exception: ImageCaptureException) {
                Log.e(TAG, "Capture failed", exception)
                if (saved.isNotEmpty()) {
                    finishCapture(saved.toList(), look)
                } else {
                    _state.update { it.copy(capturing = false, saveFailed = true) }
                }
            }
        }
        try {
            if (raw) {
                c.takePicture(outputOptions(name, DNG_MIME), jpeg, mainExecutor, callback)
            } else {
                c.takePicture(jpeg, mainExecutor, callback)
            }
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Capture refused", e)
            _state.update { it.copy(capturing = false, saveFailed = true) }
        }
    }

    private fun finishCapture(saved: List<Pair<Uri, Int>>, look: Adjustments?) {
        if (!_state.value.capturing) return
        val jpeg = saved.firstOrNull { it.second != ImageFormat.RAW_SENSOR }?.first
        // The DNG is the one to edit: it holds everything the sensor saw.
        val main = saved.firstOrNull { it.second == ImageFormat.RAW_SENSOR }?.first ?: jpeg
        _state.update { it.copy(capturing = false, lastPhoto = main) }
        if (main == null) return
        scope.launch {
            val thumbnail = withContext(Dispatchers.IO) {
                val prefs = Preferences(context)
                val store = RecipeStore(context)
                for ((uri, _) in saved) {
                    if (look != null && look != Adjustments()) {
                        runCatching { store.save(uri, EditState(adjustments = look)) }
                            .onFailure { Log.w(TAG, "Cannot save the preset for $uri", it) }
                    }
                }
                prefs.addRecent(main)
                jpeg?.let { thumbnailOf(it) }
            }
            _state.update { if (it.lastPhoto == main) it.copy(lastThumbnail = thumbnail) else it }
        }
    }

    private fun thumbnailOf(uri: Uri): Bitmap? = runCatching {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= THUMBNAIL_SIZE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return@runCatching null
        val orientation = resolver.openInputStream(uri)?.use {
            androidx.exifinterface.media.ExifInterface(it).rotationDegrees
        } ?: 0
        if (orientation == 0) {
            bitmap
        } else {
            val matrix = android.graphics.Matrix().apply { postRotate(orientation.toFloat()) }
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }
    }.getOrNull()

    private fun outputOptions(name: String, mime: String): ImageCapture.OutputFileOptions {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name + if (mime == DNG_MIME) ".dng" else ".jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/Photograin")
            }
        }
        return ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values,
        ).build()
    }

    private companion object {
        const val TAG = "CameraController"
        const val DNG_MIME = "image/x-adobe-dng"
        const val THUMBNAIL_SIZE = 160

        fun flashMode(flash: CameraFlash) = when (flash) {
            CameraFlash.OFF -> ImageCapture.FLASH_MODE_OFF
            CameraFlash.AUTO -> ImageCapture.FLASH_MODE_AUTO
            CameraFlash.ON -> ImageCapture.FLASH_MODE_ON
        }

        fun awbMode(wb: CameraWhiteBalance) = when (wb) {
            CameraWhiteBalance.AUTO -> CaptureRequest.CONTROL_AWB_MODE_AUTO
            CameraWhiteBalance.DAYLIGHT -> CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT
            CameraWhiteBalance.CLOUDY -> CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT
            CameraWhiteBalance.SHADE -> CaptureRequest.CONTROL_AWB_MODE_SHADE
            CameraWhiteBalance.TUNGSTEN -> CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT
            CameraWhiteBalance.FLUORESCENT -> CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT
        }
    }
}
