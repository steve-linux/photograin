// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.DevicePhoto
import io.github.steve_linux.photograin.model.Gallery
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class GalleryTest {
    private val rome = ZoneId.of("Europe/Rome")
    private fun at(y: Int, m: Int, d: Int, h: Int) = ZonedDateTime.of(y, m, d, h, 0, 0, 0, rome).toInstant().toEpochMilli()
    private fun photo(name: String, millis: Long, album: String) = DevicePhoto("content://media/$name", millis, album, name)

    private val photos = listOf(
        photo("a", at(2026, 12, 2, 23), "Camera"),
        photo("b", at(2026, 12, 3, 9), "Camera"),
        photo("c", at(2026, 12, 3, 0), "WhatsApp"),
        photo("d", at(2026, 11, 20, 12), "Camera"),
        photo("e", at(2026, 11, 20, 13), ""),
    )

    @Test fun groupsByLocalDayNewestFirst() {
        val days = Gallery.days(photos, null, rome)
        assertEquals(listOf(LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 2), LocalDate.of(2026, 11, 20)), days.map { it.date })
        // Midnight belongs to the new day; within a day the newest comes first.
        assertEquals(listOf("b", "c"), days[0].photos.map { it.name })
        assertEquals(listOf("e", "d"), days[2].photos.map { it.name })
    }

    @Test fun filtersByAlbum() {
        val days = Gallery.days(photos, "Camera", rome)
        assertEquals(listOf("b", "a", "d"), days.flatMap { it.photos }.map { it.name })
    }

    @Test fun albumsFullestFirstWithoutBlank() {
        assertEquals(listOf("Camera", "WhatsApp"), Gallery.albums(photos))
    }

    @Test fun labelsTodayAndYesterday() {
        val today = LocalDate.of(2026, 12, 3)
        assertEquals(Gallery.DayLabel.TODAY, Gallery.label(today, today))
        assertEquals(Gallery.DayLabel.YESTERDAY, Gallery.label(today.minusDays(1), today))
        assertEquals(Gallery.DayLabel.DATE, Gallery.label(today.minusDays(2), today))
    }
}
