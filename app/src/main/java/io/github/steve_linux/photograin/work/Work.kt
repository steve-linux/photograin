// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.work

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.steve_linux.photograin.R
import java.io.Closeable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The long work under way (exports, merges, videos). While there is any, [WorkService] runs with
 * its notification, so Android neither slows the app down nor closes it when the person looks at
 * another one. The work itself stays where it was: this only says that it is going on.
 */
object Work {
    /** [long] is for work that usually takes minutes: the notification is worth asking for. */
    enum class Kind(val label: Int, val long: Boolean) {
        EXPORT(R.string.work_export, long = false),
        BATCH(R.string.work_batch, long = true),
        VIDEO(R.string.work_video, long = true),
        MERGE(R.string.work_merge, long = true),
    }

    /** One piece of work, from [begin] to [close]. */
    class Task internal constructor(val kind: Kind, val fraction: Float = 0f, private val id: Any = Any()) : Closeable {
        /** Says how far it got, 0 to 1. */
        fun progress(fraction: Float) = _tasks.update { all ->
            all.map { if (it.id === id && it.percent != (fraction * 100).toInt()) Task(kind, fraction, id) else it }
        }

        val percent get() = (fraction * 100).toInt()

        /** The work ended, however it did. */
        override fun close() = _tasks.update { all -> all.filterNot { it.id === id } }
    }

    private val _tasks = MutableStateFlow<List<Task>>(emptyList())

    /** The work under way, the first begun first. */
    val tasks: StateFlow<List<Task>> = _tasks.asStateFlow()

    /** Call from the screen that starts the work, and [Task.close] when it ends. */
    fun begin(context: Context, kind: Kind): Task {
        val task = Task(kind)
        _tasks.update { it + task }
        try {
            ContextCompat.startForegroundService(context, Intent(context, WorkService::class.java))
        } catch (e: Exception) {
            // Not allowed now, as when the app is already in the background: the work goes on without.
            Log.w("Work", "Cannot start the service", e)
        }
        return task
    }
}
