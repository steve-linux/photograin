// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.util.Log
import io.github.steve_linux.photograin.model.FaceIndex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * The People view's data (see [FaceIndex]): whether the user turned it on, and the faces and
 * people found. It stays on the phone: the index is in the app's no-backup folder, which Android
 * never copies to a backup or a new phone, and the switch is in its own preferences file, which
 * the backup rules leave out too. [clear] deletes all of it.
 */
class FaceStore private constructor(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val file = File(File(context.noBackupFilesDir, "faces"), "index.bin")

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))

    /** Whether the People view is on. Off until the user turns it on. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    // Read when first needed, so that nothing about faces is touched while the view is off.
    private val _state by lazy { MutableStateFlow(read()) }
    val state: StateFlow<FaceIndex> by lazy { _state.asStateFlow() }

    val value: FaceIndex get() = _state.value

    private var unsaved = false

    fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, on).apply()
        _enabled.value = on
    }

    /**
     * Whether a memory card or drive seen in the last [CARD_DAYS] days is out: its photos are
     * missing from the phone's list, but not deleted.
     */
    fun isCardOut(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        // One folder for each storage volume; null for those not mounted.
        val mounted = context.getExternalFilesDirs(null).filterNotNull().mapTo(HashSet()) { KEY_VOLUME + it.path }
        prefs.edit().apply { mounted.forEach { putLong(it, now) } }.apply()
        return prefs.all.any { (key, seen) ->
            key.startsWith(KEY_VOLUME) && key !in mounted && seen is Long && now - seen < CARD_DAYS * 24 * 60 * 60 * 1000L
        }
    }

    /** Changes the index; [save] writes it now, otherwise [save] must be called later. */
    @Synchronized
    fun update(save: Boolean = true, transform: (FaceIndex) -> FaceIndex) {
        val next = transform(_state.value)
        if (next === _state.value) return
        _state.value = next
        unsaved = true
        if (save) save()
    }

    /** Writes the index if it changed since it was last written. */
    @Synchronized
    fun save() {
        if (!unsaved) return
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            DataOutputStream(tmp.outputStream().buffered()).use { _state.value.write(it) }
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
            unsaved = false
        }.onFailure { Log.w("FaceStore", "Cannot save the faces", it) }
    }

    /** Deletes every face, person and name found or given, on the phone and in memory. */
    @Synchronized
    fun clear() {
        FaceIndexer.cancel()
        file.parentFile?.deleteRecursively()
        _state.value = FaceIndex()
        unsaved = false
    }

    private fun read(): FaceIndex = runCatching {
        if (file.exists()) DataInputStream(file.inputStream().buffered()).use { FaceIndex.read(it) } else FaceIndex()
    }.onFailure { Log.w("FaceStore", "Cannot read the faces", it) }.getOrDefault(FaceIndex())

    companion object {
        /** The preferences file, left out of backups by res/xml/backup_rules.xml and data_extraction_rules.xml. */
        private const val PREFS = "faces"
        private const val KEY_ENABLED = "enabled"

        /** When each storage volume was last there. */
        private const val KEY_VOLUME = "volume "
        private const val CARD_DAYS = 30

        @Volatile private var instance: FaceStore? = null

        fun get(context: Context): FaceStore = instance ?: synchronized(this) {
            instance ?: FaceStore(context.applicationContext).also { instance = it }
        }
    }
}
