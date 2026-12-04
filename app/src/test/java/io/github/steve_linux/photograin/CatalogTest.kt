// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.Catalog
import io.github.steve_linux.photograin.model.ContentAnalysis
import io.github.steve_linux.photograin.model.ContentTag
import io.github.steve_linux.photograin.model.PhotoLibraryQuery
import io.github.steve_linux.photograin.model.SyncPlan
import io.github.steve_linux.photograin.model.SyncPlan.Action
import io.github.steve_linux.photograin.model.SyncedAlbum
import io.github.steve_linux.photograin.model.SyncedPhoto
import io.github.steve_linux.photograin.model.SyncedVersion
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogTest {
    @Test
    fun albumsKeepEachPhotoOnce() {
        val c = Catalog().createAlbum("a", "  Mare   2026 ", listOf("u1", "u1"), now = 1)
            .addToAlbum("a", listOf("u1", "u2"), now = 2)
        val album = c.album("a")!!
        assertEquals("Mare 2026", album.name)
        assertEquals(listOf("u1", "u2"), album.photos)
        assertEquals(2L, album.modified)
        assertEquals(listOf("a"), c.albumsOf("u2").map { it.id })
        val removed = c.removeFromAlbum("a", listOf("u1"), now = 3)
        assertEquals(listOf("u2"), removed.album("a")!!.photos)
        assertNull(removed.deleteAlbum("a").album("a"))
    }

    @Test
    fun keywordsAreCleanedAndShared() {
        assertEquals(listOf("Mare", "estate", "città"), Catalog.cleanKeywords(listOf(" Mare ", "estate, mare", "", "Estate", "città; Citta")))
        var c = Catalog().setKeywords("k1", "u1", listOf("Mare", "Famiglia"), now = 1)
            .setKeywords("k2", "u2", listOf("mare"), now = 1)
        c = c.editKeywords(mapOf("k1" to "u1", "k2" to "u2"), added = listOf("Estate"), removed = listOf("MARE"), now = 2)
        assertEquals(listOf("Famiglia", "Estate"), c.keywords("k1"))
        assertEquals(listOf("Estate"), c.keywords("k2"))
        assertEquals("Estate", c.allKeywords().first())
    }

    @Test
    fun searchFindsKeywordsAlbumsAndContent() {
        val c = Catalog().setKeywords("k", "u", listOf("Vacanze"), now = 1)
            .setContent("k", "u", listOf(ContentTag.SKY, ContentTag.PEOPLE))
            .createAlbum("a", "Sardegna", listOf("u"), now = 1)
        val text = c.searchText("k", "u") { it.name.lowercase() }
        val entry = PhotoLibraryQuery.Entry("x", "IMG_1.jpg", "", 0, true, terms = text)
        for (q in listOf("vacanze", "sardegna", "sky people", "img sky")) {
            assertEquals(q, 1, PhotoLibraryQuery.apply(listOf(entry), q, 0, PhotoLibraryQuery.Status.ALL, PhotoLibraryQuery.Sort.RECENT).size)
        }
        assertEquals(0, PhotoLibraryQuery.apply(listOf(entry), "mare", 0, PhotoLibraryQuery.Status.ALL, PhotoLibraryQuery.Sort.RECENT).size)
    }

    @Test
    fun catalogSurvivesJson() {
        val c = Catalog().createAlbum("a", "A", listOf("u"), now = 5).setContent("k", "u", listOf(ContentTag.SEA))
        val json = Json { ignoreUnknownKeys = true }
        assertEquals(c, json.decodeFromString(Catalog.serializer(), json.encodeToString(Catalog.serializer(), c)))
    }

    /** n x n logits where every pixel's best class is [classOf] of its index. */
    private fun logits(n: Int, classOf: (Int) -> Int): FloatArray {
        val out = FloatArray(n * n * ContentAnalysis.CLASSES)
        for (p in 0 until n * n) out[p * ContentAnalysis.CLASSES + classOf(p)] = 5f
        return out
    }

    @Test
    fun contentFromTheSceneModel() {
        val n = 10
        // Top half sky, a row of people, the rest sea.
        val l = logits(n) { p -> when (p / n) { in 0..4 -> 3; 5 -> 13; else -> 27 } }
        val blueDay = IntArray(n * n) { 0xff6090e0.toInt() }
        assertEquals(listOf(ContentTag.PEOPLE, ContentTag.SKY, ContentTag.SEA), ContentAnalysis.tags(l, n, blueDay))
        val orange = IntArray(n * n) { 0xffe08040.toInt() }
        assertTrue(ContentTag.SUNSET in ContentAnalysis.tags(l, n, orange))
        val dark = IntArray(n * n) { 0xff101010.toInt() }
        assertTrue(ContentTag.LOW_LIGHT in ContentAnalysis.tags(l, n, dark))
        assertEquals(emptyList<ContentTag>(), ContentAnalysis.tags(logits(n) { 0 }, n, blueDay))
    }

    @Test
    fun syncPlanComparesThreeWays() {
        val base = mapOf("same" to "1", "mine" to "1", "theirs" to "1", "both" to "1", "goneHere" to "1", "goneThere" to "1")
        val local = mapOf("same" to "1", "mine" to "2", "theirs" to "1", "both" to "2", "goneThere" to "1", "new" to "1")
        val remote = mapOf("same" to "1", "mine" to "1", "theirs" to "3", "both" to "3", "goneHere" to "1", "fresh" to "1")
        val plan = SyncPlan.plan(base, local, remote)
        assertEquals(Action.NONE, plan["same"])
        assertEquals(Action.UPLOAD, plan["mine"])
        assertEquals(Action.DOWNLOAD, plan["theirs"])
        assertEquals(Action.MERGE, plan["both"])
        assertEquals(Action.DELETE_REMOTE, plan["goneHere"])
        assertEquals(Action.DELETE_LOCAL, plan["goneThere"])
        assertEquals(Action.UPLOAD, plan["new"])
        assertEquals(Action.DOWNLOAD, plan["fresh"])
        // A photo missing here is not deleted anywhere: it may simply not be on this phone.
        val keep = SyncPlan.plan(base, local, remote) { false }
        assertEquals(Action.DOWNLOAD, keep["goneHere"])
        assertEquals(Action.UPLOAD, keep["goneThere"])
    }

    @Test
    fun mergingKeepsEveryEdit() {
        val mine = SyncedPhoto("f", "a.jpg", 1, listOf(SyncedVersion(null, "A")), rating = 0, keywords = listOf("mare"))
        val theirs = SyncedPhoto("f", "a.jpg", 1, listOf(SyncedVersion(null, "A"), SyncedVersion("bn", "B")), rating = 4,
            flag = PhotoLibraryQuery.Flag.PICK, keywords = listOf("Mare", "estate"))
        val merged = mine.mergedWith(theirs)
        assertEquals(listOf("A", "B"), merged.versions.map { it.recipe })
        assertEquals(4, merged.rating)
        assertEquals(PhotoLibraryQuery.Flag.PICK, merged.flag)
        assertEquals(listOf("mare", "estate"), merged.keywords)
        assertEquals(listOf("x", "y", "z"), SyncedAlbum("a", "A", listOf("x", "y")).mergedWith(SyncedAlbum("a", "A", listOf("y", "z"))).photos)
        assertEquals(SyncPlan.fingerprint("IMG.JPG", 10), SyncPlan.fingerprint("img.jpg", 10))
    }
}
