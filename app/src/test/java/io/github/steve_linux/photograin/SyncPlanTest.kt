// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.SyncPlan
import io.github.steve_linux.photograin.model.SyncPlan.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPlanTest {
    private val album = SyncPlan.ALBUM + "1"
    private val photo = SyncPlan.PHOTO + "1"

    private fun plan(base: Map<String, String>, local: Map<String, String>, remote: Map<String, String>, lost: Boolean = false) =
        SyncPlan.plan(base, local, remote, lost) { it.startsWith(SyncPlan.ALBUM) }

    @Test
    fun anAlbumDeletedOnAnotherPhoneIsDeletedHere() {
        assertEquals(mapOf(album to Action.DELETE_LOCAL), plan(mapOf(album to "a"), mapOf(album to "a"), emptyMap()))
    }

    @Test
    fun aLostListDeletesNothingAndIsMadeAgain() {
        val all = mapOf(album to "a", photo to "p")
        assertEquals(mapOf(album to Action.UPLOAD, photo to Action.UPLOAD), plan(all, all, emptyMap(), lost = true))
    }

    @Test
    fun withALostListAnAlbumDeletedHereStaysDeleted() {
        assertEquals(mapOf(album to Action.DELETE_REMOTE), plan(mapOf(album to "a"), emptyMap(), mapOf(album to "a"), lost = true))
    }

    @Test
    fun aPhotoMissingHereIsNeverDeletedThere() {
        assertEquals(mapOf(photo to Action.DOWNLOAD), plan(mapOf(photo to "p"), emptyMap(), mapOf(photo to "p")))
    }

    @Test
    fun aListIsLostWhenMissingOrMadeAgain() {
        assertTrue(SyncPlan.isLost("a", null))
        assertTrue(SyncPlan.isLost("a", "b"))
        assertFalse(SyncPlan.isLost("a", "a"))
        // Never seen, or written by a release that gave it no id.
        assertFalse(SyncPlan.isLost(null, "a"))
        assertFalse(SyncPlan.isLost("a", ""))
    }
}
