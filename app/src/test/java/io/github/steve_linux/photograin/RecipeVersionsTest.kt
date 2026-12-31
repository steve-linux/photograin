// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.data.RecipeStore
import io.github.steve_linux.photograin.data.RecipeVersion
import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.EditState
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeVersionsTest {
    private val dir = Files.createTempDirectory("recipes").toFile()
    private val store = RecipeStore(dir)
    private val key = RecipeStore.keyOf("content://photo/1")
    private fun edit(exposure: Float) = EditState(adjustments = Adjustments(exposure = exposure))

    @Test
    fun aPhotoStartsWithOneVersion() {
        assertEquals(listOf(RecipeVersion(1)), store.versions(key))
        assertNull(store.load(key, 1))
    }

    @Test
    fun duplicatesKeepTheirOwnEdit() {
        store.save(key, edit(1f), 1)
        val second = store.create(key, edit(1f))
        store.save(key, edit(-1f), second)
        assertEquals(listOf(1, 2), store.versions(key).map { it.id })
        assertEquals(edit(1f), store.load(key, 1))
        assertEquals(edit(-1f), store.load(key, second))
    }

    @Test
    fun aBlankDuplicateStillExists() {
        val id = store.create(key, EditState())
        store.save(key, EditState(), id)
        assertEquals(listOf(1, 2), store.versions(key).map { it.id })
    }

    @Test
    fun deletingTheFirstVersionPromotesTheNext() {
        store.save(key, edit(1f), 1)
        val second = store.create(key, edit(2f))
        store.rename(key, second, "Bianco e nero")
        val third = store.create(key, edit(3f))
        val left = store.delete(key, 1)
        assertEquals(listOf(RecipeVersion(1, "Bianco e nero"), RecipeVersion(third)), left)
        assertEquals(edit(2f), store.load(key, 1))
        assertEquals(edit(3f), store.load(key, third))
    }

    @Test
    fun namesCanBeClearedAndDeletedVersionsGo() {
        val second = store.create(key, edit(2f))
        store.rename(key, second, "  ")
        assertEquals(RecipeVersion(second), store.versions(key)[1])
        store.delete(key, second)
        val third = store.create(key, edit(3f))
        assertEquals(listOf(1, third), store.versions(key).map { it.id })
    }

    @Test
    fun aRecipeThatCannotBeReadIsSetAsideBeforeItIsReplaced() {
        val file = File(dir, "$key.json")
        file.writeText("{\"version\":99,\"edit\":\"of tomorrow\"}")
        assertNull(store.load(key, 1))
        assertTrue(store.isUnreadable(key, 1))
        store.save(key, edit(1f), 1)
        assertEquals(edit(1f), store.load(key, 1))
        assertFalse(store.isUnreadable(key, 1))
        assertEquals(listOf("{\"version\":99,\"edit\":\"of tomorrow\"}"), aside())
        // A second one does not take the place of the first.
        val other = RecipeStore(Files.createTempDirectory("recipes").toFile())
        assertFalse(other.isUnreadable(key, 1))
    }

    @Test
    fun aRecipeThatCannotBeReadIsSetAsideBeforeItIsDeleted() {
        val id = store.create(key, edit(2f))
        File(dir, "$key.v$id.json").writeText("damaged")
        // Another store, as after a restart, knows nothing of what was written before.
        store.load(key, id)
        store.replaceAll(key, listOf(null to edit(3f)))
        assertEquals(listOf("damaged"), aside())
        assertEquals(edit(3f), store.load(key, 1))
    }

    @Test
    fun readableRecipesAreNotSetAside() {
        store.save(key, edit(1f), 1)
        store.save(key, edit(2f), 1)
        store.save(key, EditState(), 1)
        assertEquals(emptyList<String>(), aside())
        assertFalse(store.isUnreadable(key, 1))
    }

    private fun aside() = dir.listFiles().orEmpty().filter { it.name.endsWith(RecipeStore.UNREADABLE) }.map { it.readText() }

    @Test
    fun joiningTwoAddressesKeepsEveryEdit() {
        val other = RecipeStore.keyOf("content://photo/2")
        store.save(key, edit(1f), 1)
        store.save(other, edit(2f), 1)
        store.rename(other, store.create(other, edit(1f)), "same")
        store.rename(other, store.create(other, edit(3f)), "third")
        assertEquals(mapOf(1 to 2, 2 to 1, 3 to 3), store.join(other, key))
        assertEquals(listOf(edit(1f), edit(2f), edit(3f)), store.versions(key).map { store.load(key, it.id) })
        assertEquals("third", store.versions(key).last().name)
        assertEquals(listOf(RecipeVersion(1)), store.versions(other))
        assertNull(store.load(other, 1))
    }

    @Test
    fun joiningToAnUntouchedPhotoMovesTheEdits() {
        val other = RecipeStore.keyOf("content://photo/2")
        store.save(other, edit(2f), 1)
        store.create(other, edit(3f))
        assertEquals(mapOf(1 to 1, 2 to 2), store.join(other, key))
        assertEquals(listOf(edit(2f), edit(3f)), store.versions(key).map { store.load(key, it.id) })
        // Nothing left to move.
        assertEquals(mapOf(1 to 1), store.join(other, key))
        assertEquals(2, store.versions(key).size)
    }
}
