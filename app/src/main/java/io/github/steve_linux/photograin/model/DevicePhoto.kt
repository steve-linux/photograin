// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A photo on the phone, as the Gallery tab lists it. [uri] is a content URI as text. */
data class DevicePhoto(
    val uri: String,
    val takenMillis: Long,
    val album: String,
    val name: String,
)

/** One day of the Gallery, newest first, like a photo app's timeline. */
data class GalleryDay(val date: LocalDate, val photos: List<DevicePhoto>)

object Gallery {
    /** The albums that hold [photos], the fullest first, then by name. */
    fun albums(photos: List<DevicePhoto>): List<String> =
        photos.filter { it.album.isNotBlank() }.groupingBy { it.album }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase() })
            .map { it.key }

    /** [photos] in [album] (all of them when null), grouped by the day they were taken in [zone]. */
    fun days(photos: List<DevicePhoto>, album: String?, zone: ZoneId): List<GalleryDay> =
        photos.asSequence()
            .filter { album == null || it.album == album }
            .sortedByDescending { it.takenMillis }
            .groupBy { Instant.ofEpochMilli(it.takenMillis).atZone(zone).toLocalDate() }
            .map { (date, list) -> GalleryDay(date, list) }

    /** How a day heading reads: today, yesterday, or the date. */
    enum class DayLabel { TODAY, YESTERDAY, DATE }

    fun label(date: LocalDate, today: LocalDate): DayLabel = when (date) {
        today -> DayLabel.TODAY
        today.minusDays(1) -> DayLabel.YESTERDAY
        else -> DayLabel.DATE
    }
}
