// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import android.Manifest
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.steve_linux.photograin.data.AiModels
import io.github.steve_linux.photograin.data.Backdrops
import io.github.steve_linux.photograin.data.Preferences
import io.github.steve_linux.photograin.data.Sync
import androidx.lifecycle.lifecycleScope
import io.github.steve_linux.photograin.work.Work
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.steve_linux.photograin.data.RawImage
import io.github.steve_linux.photograin.data.SettingsStore
import io.github.steve_linux.photograin.ui.batch.BatchScreen
import io.github.steve_linux.photograin.ui.batch.BatchViewModel
import io.github.steve_linux.photograin.ui.editor.EditorScreen
import io.github.steve_linux.photograin.ui.editor.EditorViewModel
import io.github.steve_linux.photograin.ui.editor.QuickAction
import io.github.steve_linux.photograin.ui.editor.messageText
import io.github.steve_linux.photograin.ui.guide.GuideScreen
import io.github.steve_linux.photograin.ui.focus.FocusScreen
import io.github.steve_linux.photograin.ui.focus.FocusViewModel
import io.github.steve_linux.photograin.ui.hdr.HdrScreen
import io.github.steve_linux.photograin.ui.hdr.HdrViewModel
import io.github.steve_linux.photograin.ui.home.HomeScreen
import io.github.steve_linux.photograin.ui.home.LockedPhotoDialog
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
        if (savedInstanceState == null) handleIntent(intent) else reopen(savedInstanceState)
        // With a sync folder chosen, each start brings the edits made on other phones.
        if (savedInstanceState == null && Sync.folder(applicationContext) != null) {
            lifecycleScope.launch(Dispatchers.IO) { Sync.run(applicationContext) }
        }
        if (savedInstanceState == null) lifecycleScope.launch(Dispatchers.IO) { Backdrops.clean(applicationContext) }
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
                LaunchedEffect(Unit) {
                    withContext(Dispatchers.IO) { prefs.renewRecents() }
                    recents = prefs.recents()
                }
                var minimumRating by rememberSaveable { mutableStateOf(0) }
                var showTip by remember { mutableStateOf(!prefs.presetTipDismissed) }
                var showSettings by rememberSaveable { mutableStateOf(false) }
                // The settings opened from the editor to import a model pack start at the AI models.
                var settingsAtModels by rememberSaveable { mutableStateOf(false) }
                var showGuide by rememberSaveable { mutableStateOf(false) }
                var guideFocus by rememberSaveable { mutableStateOf<Int?>(null) }
                // A quick action picked on the home screen waits here for its photo.
                var pickedAction by rememberSaveable { mutableStateOf<QuickAction?>(null) }
                // And the version to open, when a photo is picked again.
                var pickedVersion by rememberSaveable { mutableIntStateOf(1) }
                // Something opened from another app: the screens over the editor make way for it.
                LaunchedEffect(opened) {
                    if (opened == 0) return@LaunchedEffect
                    showGuide = false
                    showSettings = false
                    showCamera = false
                }
                // Asked once, the first time a long job starts: without it the job goes on all the
                // same, but nothing shows how far it got.
                val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
                val tasks by Work.tasks.collectAsStateWithLifecycle()
                val longWork = tasks.any { it.kind.long }
                LaunchedEffect(longWork) {
                    if (longWork && Build.VERSION.SDK_INT >= 33 && !prefs.notificationsAsked) {
                        prefs.notificationsAsked = true
                        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    uri?.let { editor.open(it, pickedVersion, pickedAction) }
                    pickedAction = null
                    pickedVersion = 1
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
                // The same for a photo: the editor is gone before it could tell.
                LaunchedEffect(state.message, state.image, state.loading) {
                    val message = state.message
                    if (message != null && state.image == null && !state.loading) {
                        editor.messageShown()
                        Toast.makeText(this@MainActivity, messageText(message), Toast.LENGTH_LONG).show()
                    }
                }
                if (showGuide) {
                    GuideScreen(onClose = { showGuide = false }, focus = guideFocus)
                } else if (showSettings) {
                    SettingsScreen(
                        onClose = {
                            showSettings = false
                            settingsAtModels = false
                        },
                        atModels = settingsAtModels,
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
                        onSettings = {
                            settingsAtModels = true
                            showSettings = true
                        },
                    )
                } else {
                    state.locked?.let { locked ->
                        LockedPhotoDialog(
                            locked.uri,
                            onReadable = { editor.open(locked.uri, locked.version, locked.action) },
                            onPick = {
                                pickedAction = locked.action
                                pickedVersion = locked.version
                                editor.forgetLocked()
                                picker.launch(OPEN_TYPES)
                            },
                            onDismiss = editor::forgetLocked,
                        )
                    }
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
                        onSettings = {
                            settingsAtModels = true
                            showSettings = true
                        },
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
        if (type?.startsWith("video/") == true) {
            // Another video would take the place of the one being exported.
            if (video.state.value.exportProgress != null) {
                Toast.makeText(this, R.string.video_while_busy, Toast.LENGTH_LONG).show()
                return
            }
            video.open(uri)
        } else {
            // The screens shown before the editor's close, unless they are at work: the photo then
            // waits under them.
            if (video.state.value.exportProgress == null) video.close()
            if (!hdr.state.value.running) hdr.clear()
            if (!focus.state.value.running) focus.clear()
            if (!panorama.state.value.running) panorama.clear()
            if (!batch.state.value.running) batch.clear()
            if (video.state.value.uri != null || hdr.state.value.running || focus.state.value.running ||
                panorama.state.value.running || batch.state.value.running
            ) {
                Toast.makeText(this, R.string.opened_while_busy, Toast.LENGTH_LONG).show()
            }
            editor.open(uri)
        }
        opened++
    }

    /** Counts what other apps opened here, for the screens to notice. */
    private var opened by mutableIntStateOf(0)

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        editor.state.value.image?.let {
            outState.putString(KEY_PHOTO, it.uri.toString())
            outState.putInt(KEY_VERSION, editor.state.value.version)
        }
        video.state.value.uri?.let { outState.putString(KEY_VIDEO, it.toString()) }
    }

    /** Back after Android closed the app in the background: opens again what was open. Turned around, it still is. */
    private fun reopen(saved: Bundle) {
        val photo = saved.getString(KEY_PHOTO)
        val editing = editor.state.value
        if (photo != null && editing.image == null && !editing.loading) editor.open(Uri.parse(photo), saved.getInt(KEY_VERSION, 1))
        val clip = saved.getString(KEY_VIDEO)
        if (clip != null && video.state.value.uri == null) video.open(Uri.parse(clip))
    }

    private companion object {
        const val KEY_PHOTO = "photo"
        const val KEY_VERSION = "version"
        const val KEY_VIDEO = "video"
    }
}

/** Everything the system picker should offer: all images, plus RAW and JPEG XL types it may not count as images. */
private val OPEN_TYPES = arrayOf("image/*", "image/jxl") + RawImage.MIME_TYPES
