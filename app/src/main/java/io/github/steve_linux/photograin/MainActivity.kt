// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.steve_linux.photograin.data.AiModels
import io.github.steve_linux.photograin.data.Preferences
import io.github.steve_linux.photograin.data.Sync
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import io.github.steve_linux.photograin.data.RawImage
import io.github.steve_linux.photograin.data.SettingsStore
import io.github.steve_linux.photograin.ui.batch.BatchScreen
import io.github.steve_linux.photograin.ui.batch.BatchViewModel
import io.github.steve_linux.photograin.ui.editor.EditorScreen
import io.github.steve_linux.photograin.ui.editor.EditorViewModel
import io.github.steve_linux.photograin.ui.editor.QuickAction
import io.github.steve_linux.photograin.ui.guide.GuideScreen
import io.github.steve_linux.photograin.ui.focus.FocusScreen
import io.github.steve_linux.photograin.ui.focus.FocusViewModel
import io.github.steve_linux.photograin.ui.hdr.HdrScreen
import io.github.steve_linux.photograin.ui.hdr.HdrViewModel
import io.github.steve_linux.photograin.ui.home.HomeScreen
import io.github.steve_linux.photograin.ui.panorama.PanoramaScreen
import io.github.steve_linux.photograin.ui.panorama.PanoramaViewModel
import io.github.steve_linux.photograin.ui.settings.SettingsScreen
import io.github.steve_linux.photograin.ui.theme.PhotograinTheme
import io.github.steve_linux.photograin.ui.camera.CameraScreen
import io.github.steve_linux.photograin.ui.video.VideoMessage
import io.github.steve_linux.photograin.ui.video.VideoScreen
import io.github.steve_linux.photograin.ui.video.VideoViewModel
import android.widget.Toast
import androidx.compose.runtime.LaunchedEffect

class MainActivity : ComponentActivity() {
    private val editor: EditorViewModel by viewModels()
    private val batch: BatchViewModel by viewModels()
    private val hdr: HdrViewModel by viewModels()
    private val focus: FocusViewModel by viewModels()
    private val panorama: PanoramaViewModel by viewModels()
    private val video: VideoViewModel by viewModels()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Low on memory, or in the background where Android closes the largest apps first.
        @Suppress("DEPRECATION")
        if (level >= TRIM_MEMORY_RUNNING_LOW) AiModels.freeInBackground()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleIntent(intent)
        // With a sync folder chosen, each start brings the edits made on other phones.
        if (savedInstanceState == null && Sync.folder(applicationContext) != null) {
            lifecycleScope.launch(Dispatchers.IO) { Sync.run(applicationContext) }
        }
        val prefs = Preferences(applicationContext)

        val settings = SettingsStore.get(applicationContext)

        setContent {
            val appSettings by settings.state.collectAsStateWithLifecycle()
            PhotograinTheme(appSettings.theme) {
                val state by editor.state.collectAsStateWithLifecycle()
                val batchState by batch.state.collectAsStateWithLifecycle()
                val hdrState by hdr.state.collectAsStateWithLifecycle()
                val focusState by focus.state.collectAsStateWithLifecycle()
                val panoState by panorama.state.collectAsStateWithLifecycle()
                val videoState by video.state.collectAsStateWithLifecycle()
                var showCamera by rememberSaveable { mutableStateOf(false) }
                var recents by remember { mutableStateOf(prefs.recents()) }
                var minimumRating by rememberSaveable { mutableStateOf(0) }
                var showTip by remember { mutableStateOf(!prefs.presetTipDismissed) }
                var showSettings by rememberSaveable { mutableStateOf(false) }
                var showGuide by rememberSaveable { mutableStateOf(false) }
                var guideFocus by rememberSaveable { mutableStateOf<Int?>(null) }
                // A quick action picked on the home screen waits here for its photo.
                var pickedAction by rememberSaveable { mutableStateOf<QuickAction?>(null) }
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    uri?.let { editor.open(it, action = pickedAction) }
                    pickedAction = null
                }
                val multiPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                    if (uris.isNotEmpty()) batch.start(uris)
                }
                val hdrPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                    if (uris.isNotEmpty()) hdr.start(uris)
                }
                val focusPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                    if (uris.isNotEmpty()) focus.start(uris)
                }
                val panoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                    if (uris.isNotEmpty()) panorama.start(uris)
                }
                val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    uri?.let(video::open)
                }
                // A video that cannot be opened closes its editor at once: say so here.
                LaunchedEffect(videoState.message, videoState.uri) {
                    if (videoState.uri == null && videoState.message == VideoMessage.OPEN_FAILED) {
                        video.consumeMessage()
                        Toast.makeText(this@MainActivity, R.string.video_open_failed, Toast.LENGTH_LONG).show()
                    }
                }
                if (showGuide) {
                    GuideScreen(onClose = { showGuide = false }, focus = guideFocus)
                } else if (showSettings) {
                    SettingsScreen(
                        onClose = { showSettings = false },
                        onShowTips = {
                            prefs.presetTipDismissed = false
                            showTip = true
                        },
                    )
                } else if (showCamera) {
                    CameraScreen(
                        onClose = {
                            showCamera = false
                            recents = prefs.recents()
                        },
                        onOpenPhoto = { uri ->
                            showCamera = false
                            recents = prefs.recents()
                            editor.open(uri)
                        },
                    )
                } else if (videoState.uri != null) {
                    VideoScreen(video, onClose = video::close)
                } else if (hdrState.uris.isNotEmpty()) {
                    HdrScreen(
                        hdr,
                        onClose = {
                            hdr.clear()
                            recents = prefs.recents()
                        },
                        onMerged = { uri ->
                            hdr.clear()
                            recents = prefs.recents()
                            editor.open(uri)
                        },
                    )
                } else if (focusState.uris.isNotEmpty()) {
                    FocusScreen(
                        focus,
                        onClose = {
                            focus.clear()
                            recents = prefs.recents()
                        },
                        onMerged = { uri ->
                            focus.clear()
                            recents = prefs.recents()
                            editor.open(uri)
                        },
                    )
                } else if (panoState.uris.isNotEmpty()) {
                    PanoramaScreen(
                        panorama,
                        onClose = {
                            panorama.clear()
                            recents = prefs.recents()
                        },
                        onStitched = { uri ->
                            panorama.clear()
                            recents = prefs.recents()
                            editor.open(uri)
                        },
                    )
                } else if (batchState.items.isNotEmpty()) {
                    BatchScreen(batch, onClose = {
                        batch.clear()
                        recents = prefs.recents()
                    })
                } else if (state.image != null || state.loading) {
                    EditorScreen(
                        editor,
                        onClose = {
                            editor.close()
                            recents = prefs.recents()
                        },
                        onGuide = { topic ->
                            guideFocus = topic
                            showGuide = true
                        },
                    )
                } else {
                    HomeScreen(
                        recents = recents,
                        minimumRating = minimumRating,
                        onMinimumRating = { minimumRating = it },
                        onOpenPicker = { picker.launch(OPEN_TYPES) },
                        onOpen = { uri, version -> editor.open(uri, version) },
                        onQuickAction = { action ->
                            pickedAction = action
                            picker.launch(OPEN_TYPES)
                        },
                        onBatch = { multiPicker.launch(OPEN_TYPES) },
                        onHdr = { hdrPicker.launch(OPEN_TYPES) },
                        onFocus = { focusPicker.launch(OPEN_TYPES) },
                        onPanorama = { panoPicker.launch(OPEN_TYPES) },
                        onCamera = { showCamera = true },
                        onVideo = { videoPicker.launch(arrayOf("video/*")) },
                        onBatchPhotos = { uris -> batch.start(uris) },
                        showTip = showTip,
                        onDismissTip = {
                            prefs.presetTipDismissed = true
                            showTip = false
                        },
                        onSettings = { showSettings = true },
                        onGuide = { topic ->
                            guideFocus = topic
                            showGuide = true
                        },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Opens photos shared to or opened with Photograin from other apps. */
    private fun handleIntent(intent: Intent?) {
        val uri: Uri? = when (intent?.action) {
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> intent.data
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            else -> null
        }
        if (uri == null) return
        val type = intent?.type ?: runCatching { contentResolver.getType(uri) }.getOrNull()
        if (type?.startsWith("video/") == true) video.open(uri) else editor.open(uri)
    }
}

/** Everything the system picker should offer: all images, plus RAW and JPEG XL types it may not count as images. */
private val OPEN_TYPES = arrayOf("image/*", "image/jxl") + RawImage.MIME_TYPES
