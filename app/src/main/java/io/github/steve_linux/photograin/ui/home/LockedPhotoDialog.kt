// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.home

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.data.DevicePhotos
import io.github.steve_linux.photograin.data.SamePhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shown when an edited photo cannot be opened because the right to read it has ended, as with one
 * that came from another app. Its edit is safe: access to the phone's photos opens it again, and so
 * does picking it with the system picker, whose address is then kept.
 */
@Composable
internal fun LockedPhotoDialog(uri: Uri, onReadable: () -> Unit, onPick: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var denied by rememberSaveable(uri) { mutableStateOf(false) }
    var access by remember { mutableStateOf(DevicePhotos.access(context)) }
    fun check() {
        val now = DevicePhotos.access(context)
        // Only access given meanwhile, here or in the settings, can have changed anything.
        if (now == DevicePhotos.Access.NONE) return
        access = now
        scope.launch {
            if (!withContext(Dispatchers.IO) { SamePhoto.refused(context, uri) }) onReadable()
        }
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // After a first no Android still asks once more; after that only the app's settings can change it.
        denied = DevicePhotos.access(context) == DevicePhotos.Access.NONE &&
            (context as? Activity)?.let { !ActivityCompat.shouldShowRequestPermissionRationale(it, DevicePhotos.permissions.first()) } != false
        check()
    }
    LifecycleResumeEffect(uri) {
        if (denied) check()
        onPauseOrDispose { }
    }
    val canAllow = SamePhoto.isInGallery(uri) && access != DevicePhotos.Access.FULL
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.locked_title)) },
        text = { Text(stringResource(if (canAllow) R.string.locked_body_gallery else R.string.locked_body)) },
        confirmButton = {
            if (canAllow) {
                TextButton(onClick = { if (denied) openAppSettings(context) else request.launch(DevicePhotos.permissions) }) {
                    Text(stringResource(if (denied) R.string.gallery_open_settings else R.string.gallery_allow))
                }
            }
            TextButton(onClick = onPick) { Text(stringResource(R.string.locked_pick)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
