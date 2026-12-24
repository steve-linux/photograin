// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.data.LensDatabase
import io.github.steve_linux.photograin.math.Vec2
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.LensProjection
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.sin

class LensCorrectionTest {
    private val database by lazy {
        Json.decodeFromString<LensDatabase>(File("src/main/assets/optics/lensfun.json").readText())
    }

    @Test
    fun matchesRealProfilesAndRefusesAnUnidentifiedInterchangeableLens() {
        val sony = database.find("SONY", "ILCE-6000", "E PZ 16-50mm F3.5-5.6 OSS", 16.0, 3.5, 0.0)
        assertNotNull(sony)
        assertEquals(-0.10642, sony!!.distortion[2], 1e-7)
        assertEquals(0.0002723, sony.red[2], 1e-7)
        assertEquals(-0.6128, sony.vignette[0], 1e-7)
        assertNull(database.find("SONY", "ILCE-6000", "", 16.0, 3.5, 0.0))
        assertNull(database.find("SONY", "Unknown body", sony.name, 16.0, 3.5, 0.0))
        assertNotNull(database.find("SONY", "DSC-RX100", "", 10.4, 1.8, 0.0))
    }

    @Test
    fun interpolatesCalibrationAtTheShootingFocalLength() {
        val result = database.find("Sony", "ILCE-6000", "E PZ 16-50mm f/3.5-5.6 OSS", 16.5, 0.0, 0.0)!!
        assertEquals((-0.10642 - 0.1021) / 2, result.distortion[2], 1e-7)
        assertTrue(result.vignette.all { it == 0.0 })
    }

    @Test
    fun correctedCoordinatesRoundTripAndExportTilesEncloseAllChannels() {
        val profile = database.find("Sony", "ILCE-6000", "E PZ 16-50mm f/3.5-5.6 OSS", 16.0, 3.5, 10.0)!!
        for ((w, h) in listOf(6000 to 4000, 4000 to 6000)) {
            val mapping = profile.mapping(w, h)
            val bounds = mapping.sourceBounds(0.13, 0.61, 0.37, 1.0)
            for (y in 0..20) for (x in 0..20) {
                val corrected = Vec2(0.13 + 0.24 * x / 20, 0.61 + 0.39 * y / 20)
                val original = mapping.toOriginal(corrected)
                val recovered = mapping.fromOriginal(original)
                assertEquals(corrected.x, recovered.x, 1e-6)
                assertEquals(corrected.y, recovered.y, 1e-6)
                val dx = original.x - 0.5
                val dy = original.y - 0.5
                val radius = hypot(dx * mapping.axisX, dy * mapping.axisY)
                for (c in listOf(listOf(1.0, 0.0, 0.0), profile.red, profile.blue)) {
                    val gain = c[0] + c[1] * radius + c[2] * radius * radius
                    assertTrue(0.5 + dx * gain in bounds.left..bounds.right)
                    assertTrue(0.5 + dy * gain in bounds.top..bounds.bottom)
                }
            }
            for (y in 0..50) for (x in 0..50) {
                val p = mapping.toOriginal(Vec2(x / 50.0, y / 50.0))
                assertTrue(p.x in -1e-6..1.000001 && p.y in -1e-6..1.000001)
            }
        }
    }

    @Test
    fun findsLensesLensfunRenamedAndPicksTheNearestCalibration() {
        // The camera writes "... OSS"; Lensfun now calls the lens "... OSS I/II".
        val renamed = database.find("SONY", "ILCE-6000", "E PZ 16-50mm F3.5-5.6 OSS", 16.0, 3.5, 0.0)
        assertNotNull(renamed)
        assertEquals("E PZ 16-50mm f/3.5-5.6 OSS I/II", renamed!!.name)
    }

    @Test
    fun straightensAFisheyeIntoARectilinearPicture() {
        val fish = database.find("OLYMPUS IMAGING CORP.", "E-M10", "Olympus M.Zuiko Digital ED 8mm f/1.8 Fisheye Pro", 8.0, 1.8, 0.0)
        assertNotNull(fish)
        assertEquals(LensProjection.EQUISOLID, fish!!.projection)
        // 8 mm on Micro Four Thirds, in units of half the 4:3 frame's shorter side.
        assertEquals(8.0 * 2.0 * hypot(4.0 / 3.0, 1.0) / 21.6333, fish.focal, 1e-3)
        val mapping = fish.mapping(4000, 3000)
        // Straightened at the center's scale, the fisheye's middle alone would fill the frame: the
        // view widens until the picture reaches the edge of what the lens saw (here top and bottom).
        assertTrue(mapping.scale > 1.2)
        assertTrue(mapping.toOriginal(Vec2(0.5, 0.0)).y < 0.03)
        for (y in 0..20) for (x in 0..20) {
            val corrected = Vec2(x / 20.0, y / 20.0)
            val original = mapping.toOriginal(corrected)
            assertTrue(original.x in -1e-6..1.000001 && original.y in -1e-6..1.000001)
            val recovered = mapping.fromOriginal(original)
            assertEquals(corrected.x, recovered.x, 1e-5)
            assertEquals(corrected.y, recovered.y, 1e-5)
        }
        // A corrected point lies where the rectilinear projection puts it: its source radius is the
        // equisolid radius of the same angle, then distorted.
        val p = Vec2(0.85, 0.7)
        val dx = (p.x - 0.5) * mapping.scale
        val dy = (p.y - 0.5) * mapping.scale
        val r = hypot(dx * mapping.axisX, dy * mapping.axisY)
        val theta = atan(r / fish.focal)
        val rf = 2 * fish.focal * sin(theta / 2)
        val d = fish.distortion
        val expected = rf * (d[0] + d[1] * rf + d[2] * rf * rf + d[3] * rf * rf * rf + d[4] * rf * rf * rf * rf)
        val o = mapping.toOriginal(p)
        assertEquals(expected, hypot((o.x - 0.5) * mapping.axisX, (o.y - 0.5) * mapping.axisY), 1e-9)
    }

    @Test
    fun lensToggleIsSavedAndOlderRecipesDefaultToOff() {
        val old = EditState.fromJson("""{"version":1,"edit":{}}""")
        assertFalse(old!!.correctLens)
        val active = old.copy(correctLens = true)
        assertEquals(active, EditState.fromJson(active.toJson()))
    }
}
