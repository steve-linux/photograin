// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.BrushStroke
import io.github.steve_linux.photograin.model.PointList
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class PointListTest {
    @Test
    fun growsLikeAnOrdinaryList() {
        var points = listOf(0f, 1f)
        val expected = mutableListOf(0f, 1f)
        for (i in 1..500) {
            points = PointList.plus(points, i.toFloat(), -i.toFloat())
            expected += listOf(i.toFloat(), -i.toFloat())
        }
        assertEquals(expected, points)
        assertEquals(points, expected)
        assertEquals(expected.hashCode(), points.hashCode())
    }

    @Test
    fun earlierListsDoNotChange() {
        val first = PointList.plus(listOf(0f, 0f), 1f, 1f)
        val a = PointList.plus(first, 2f, 2f)
        // As after an undo: a second stroke goes on from the same point.
        val b = PointList.plus(first, 3f, 3f)
        assertEquals(listOf(0f, 0f, 1f, 1f), first)
        assertEquals(listOf(0f, 0f, 1f, 1f, 2f, 2f), a)
        assertEquals(listOf(0f, 0f, 1f, 1f, 3f, 3f), b)
    }

    @Test
    fun isSavedLikeAnOrdinaryList() {
        val plain = BrushStroke(listOf(0f, 0f, 0.5f, 0.25f), 0.1f, 0.5f)
        val grown = plain.copy(points = PointList.plus(listOf(0f, 0f), 0.5f, 0.25f))
        val text = Json.encodeToString(BrushStroke.serializer(), grown)
        assertEquals(Json.encodeToString(BrushStroke.serializer(), plain), text)
        assertEquals(plain, Json.decodeFromString(BrushStroke.serializer(), text))
        assertEquals(plain, grown)
    }
}
