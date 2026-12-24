// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.DetectedFace
import io.github.steve_linux.photograin.model.FaceAlignment
import io.github.steve_linux.photograin.model.FaceDetection
import io.github.steve_linux.photograin.model.FaceIndex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Random
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

class FaceIndexTest {
    private val random = Random(7)

    /** A person's "true" face: a random direction in 128 dimensions. */
    private fun identity(): FloatArray = FaceIndex.normalized(FloatArray(128) { random.nextGaussian().toFloat() })

    /** A photo of [who]: their direction plus some noise, as SFace gives for different shots. */
    private fun shot(who: FloatArray, noise: Float = 0.06f): FloatArray =
        FaceIndex.normalized(FloatArray(128) { who[it] + noise * random.nextGaussian().toFloat() })

    /** A face as SFace gives it: its numbers [length] long, about 12 for a clear face. */
    private fun found(features: FloatArray, length: Float = 12f) =
        FaceIndex.Found(floatArrayOf(0.1f, 0.1f, 0.3f, 0.4f), FloatArray(features.size) { features[it] * length })

    @Test
    fun facesOfOnePersonGoTogether() {
        val anna = identity()
        val bruno = identity()
        var index = FaceIndex()
        for (i in 0 until 5) index = index.withPhoto("a$i", "content://a$i", listOf(found(shot(anna))))
        for (i in 0 until 3) index = index.withPhoto("b$i", "content://b$i", listOf(found(shot(bruno))))
        val people = index.summaries()
        assertEquals(2, people.size)
        assertEquals(listOf(5, 3), people.map { it.photos.size })
        assertEquals(8, index.scanned.size)
    }

    @Test
    fun twoFacesOfOnePhotoAreTwoPeople() {
        val anna = identity()
        var index = FaceIndex().withPhoto("a", "content://a", listOf(found(shot(anna))))
        // Two faces very like Anna in one photo: only the closer joins her.
        index = index.withPhoto("b", "content://b", listOf(found(shot(anna)), found(shot(anna))))
        assertEquals(2, index.people.size)
        assertEquals(setOf(1, 2), index.faces.groupBy { it.person }.values.map { it.size }.toSet())
    }

    @Test
    fun analyzingAgainReplacesThePhotosFaces() {
        val anna = identity()
        var index = FaceIndex().withPhoto("a", "content://a", listOf(found(shot(anna))))
        index = index.withPhoto("a", "content://a", listOf(found(shot(anna))))
        assertEquals(1, index.faces.size)
        index = index.withPhoto("a", "content://a", emptyList())
        assertEquals(0, index.faces.size)
        assertEquals(0, index.people.size)
        assertTrue(index.isScanned("a"))
    }

    @Test
    fun namesMergesAndCorrections() {
        val anna = identity()
        val bruno = identity()
        var index = FaceIndex()
            .withPhoto("a1", "u1", listOf(found(shot(anna))))
            .withPhoto("b1", "u2", listOf(found(shot(bruno))))
        val (pa, pb) = index.summaries().map { it.person.id }.let { ids ->
            val a = index.faces.first { it.photo == "a1" }.person
            a to ids.first { it != a }
        }
        index = index.rename(pa, "  Anna ")
        assertEquals("Anna", index.people.getValue(pa).name)
        assertEquals("Anna", index.summaries().first().person.name)
        // Merging keeps the target's name.
        val merged = index.merge(pb, listOf(pa))
        assertEquals(1, merged.people.size)
        assertEquals("Anna", merged.people.getValue(pb).name)
        // "Not this person" moves the face out and never back.
        val face = merged.faces.first { it.photo == "a1" }
        val split = merged.notThisPerson(face.id)
        assertEquals(2, split.people.size)
        val moved = split.faces.first { it.id == face.id }
        assertNotEquals(pb, moved.person)
        assertTrue(pb in moved.refused)
        assertNotEquals(pb, split.consolidate().faces.first { it.id == face.id }.person)
        // Forgetting a person keeps the photos analyzed.
        val forgotten = split.forget(moved.person)
        assertEquals(1, forgotten.people.size)
        assertTrue(forgotten.isScanned("a1"))
        val reset = forgotten.forgetPhotos(setOf("a1"))
        assertTrue(!reset.isScanned("a1"))
    }

    @Test
    fun consolidateNeverJoinsTwoNamedPeople() {
        val anna = identity()
        val a = FaceIndex().withPhoto("x", "u", listOf(found(shot(anna, 0.03f))))
        // A second face of Anna kept apart by hand, then both groups named.
        val b = a.notThisPerson(a.faces.single().id).withPhoto("y", "v", listOf(found(shot(anna, 0.03f))))
        var named = b
        for (p in b.people.keys) named = named.rename(p, "N$p")
        assertEquals(named.people.size, named.consolidate().people.size)
    }

    @Test
    fun consolidateMergesAlikeUnnamedPeople() {
        val anna = identity()
        val bruno = identity()
        // Built directly: two unnamed groups of Anna, one of Bruno.
        var index = FaceIndex()
        index = index.withPhoto("a1", "u1", listOf(found(shot(anna, 0.03f))))
        val annaFirst = index.faces.single().person
        // A second Anna group, made by refusing nothing but starting a new person by hand.
        val second = FaceIndex(
            index.faces + io.github.steve_linux.photograin.model.FaceEntry(
                100, "a2", "u2", floatArrayOf(0f, 0f, 0.2f, 0.2f), shot(anna, 0.03f), 200,
            ),
            index.people + (200L to io.github.steve_linux.photograin.model.Person(200)),
            index.scanned + "a2",
            300,
        ).withPhoto("b1", "u3", listOf(found(shot(bruno, 0.03f))))
        assertEquals(3, second.people.size)
        val joined = second.consolidate()
        assertEquals(2, joined.people.size)
        assertEquals(joined.faces.first { it.photo == "a1" }.person, joined.faces.first { it.photo == "a2" }.person)
        assertTrue(annaFirst in joined.people || 200L in joined.people)
    }

    @Test
    fun summariesHideLoneUnnamedFacesOnRequest() {
        val index = FaceIndex()
            .withPhoto("a", "u1", listOf(found(identity())))
            .withPhoto("b", "u2", listOf(found(identity())))
        assertEquals(2, index.summaries().size)
        assertEquals(0, index.summaries(minPhotos = 2).size)
        val named = index.rename(index.people.keys.first(), "Zoe")
        assertEquals(1, named.summaries(minPhotos = 2).size)
    }

    @Test
    fun writesAndReadsBack() {
        val anna = identity()
        var index = FaceIndex()
            .withPhoto("a", "content://a", listOf(found(shot(anna)), found(identity())))
            .withPhoto("b", "content://b", emptyList())
        index = index.rename(index.faces.first().person, "Anna è qui")
        index = index.notThisPerson(index.faces.last().id)
        val bytes = ByteArrayOutputStream().also { index.write(DataOutputStream(it)) }.toByteArray()
        val back = FaceIndex.read(DataInputStream(ByteArrayInputStream(bytes)))
        assertEquals(index.people, back.people)
        assertEquals(index.scanned, back.scanned)
        assertEquals(index.nextId, back.nextId)
        assertEquals(index.faces.size, back.faces.size)
        for ((x, y) in index.faces.zip(back.faces)) {
            assertEquals(x.id, y.id)
            assertEquals(x.photo, y.photo)
            assertEquals(x.uri, y.uri)
            assertEquals(x.person, y.person)
            assertEquals(x.refused, y.refused)
            assertArrayEquals(x.box, y.box, 0f)
            assertArrayEquals(x.features, y.features, 0f)
            assertEquals(x.quality, y.quality, 0f)
        }
        assertEquals(12f, back.faces.first().quality, 1e-4f)
    }

    @Test
    fun blurredFacesDoNotShowSomeoneTwice() {
        val anna = identity()
        var index = FaceIndex()
        for (i in 0 until 4) index = index.withPhoto("a$i", "u$i", listOf(found(shot(anna))))
        // A blurred, tiny shot of Anna that SFace barely recognizes: a person of its own, not listed.
        val blurred = FaceIndex.normalized(FloatArray(128) { 0.25f * anna[it] + random.nextGaussian().toFloat() / 11f })
        index = index.withPhoto("x", "ux", listOf(found(blurred, 9f)))
        assertEquals(2, index.people.size)
        assertEquals(1, index.summaries().size)
        assertEquals(4, index.summaries().single().photos.size)
        // Named, it is listed all the same.
        val alone = index.faces.single { it.photo == "x" }.person
        assertEquals(2, index.rename(alone, "Anna?").summaries().size)
        // A clear face of a new person is listed even alone.
        assertEquals(2, index.withPhoto("y", "uy", listOf(found(identity()))).summaries().size)
    }

    @Test
    fun blurredFacesCountLessInTheAverageFace() {
        val anna = identity()
        val bruno = identity()
        var index = FaceIndex()
        for (i in 0 until 3) index = index.withPhoto("a$i", "u$i", listOf(found(shot(anna, 0.03f))))
        // Put by hand with Anna: a blurred face that is in fact Bruno's.
        val annaId = index.faces.first().person
        index = FaceIndex(
            index.faces + io.github.steve_linux.photograin.model.FaceEntry(
                99, "b", "ub", floatArrayOf(0f, 0f, 0.1f, 0.1f), shot(bruno, 0.03f), annaId, quality = 9f,
            ),
            index.people, index.scanned + "b", 100,
        )
        val cover = index.summaries().single().cover
        assertTrue(cover.photo != "b")
        assertTrue(FaceIndex.dot(FaceIndex.weightedMean(index.faces), anna) > 0.9f)
    }

    @Test
    fun anOldIndexHasItsUnnamedPhotosAnalyzedAgain() {
        val anna = identity()
        val bruno = identity()
        var index = FaceIndex()
            .withPhoto("a", "ua", listOf(found(shot(anna))))
            .withPhoto("ab", "uab", listOf(found(shot(anna)), found(shot(bruno))))
            .withPhoto("b", "ub", listOf(found(shot(bruno))))
            .withPhoto("none", "un", emptyList())
        index = index.rename(index.faces.first { it.photo == "a" }.person, "Anna")
        // Written as version 1 did: no quality after the features.
        val bytes = ByteArrayOutputStream().also { buffer ->
            val out = DataOutputStream(buffer)
            out.writeInt(0x50474643)
            out.writeInt(1)
            out.writeLong(index.nextId)
            out.writeInt(index.people.size)
            for (p in index.people.values) {
                out.writeLong(p.id)
                out.writeBoolean(p.name != null)
                p.name?.let(out::writeUTF)
            }
            out.writeInt(index.scanned.size)
            for (s in index.scanned) out.writeUTF(s)
            out.writeInt(index.faces.size)
            for (f in index.faces) {
                out.writeLong(f.id)
                out.writeUTF(f.photo)
                out.writeUTF(f.uri)
                for (v in f.box) out.writeFloat(v)
                out.writeLong(f.person)
                out.writeInt(0)
                out.writeInt(f.features.size)
                for (v in f.features) out.writeFloat(v)
            }
        }.toByteArray()
        val back = FaceIndex.read(DataInputStream(ByteArrayInputStream(bytes)))
        // Anna's photos stay; the one with only Bruno is to be analyzed again.
        assertEquals(setOf("a", "ab", "none"), back.scanned)
        assertEquals(setOf("a", "ab"), back.faces.map { it.photo }.toSet())
        assertTrue(back.faces.all { it.quality.isNaN() && it.isClear })
        assertEquals("Anna", back.summaries().first().person.name)
    }

    @Test
    fun decodesYuNetOutputs() {
        val outputs = FaceDetection.STRIDES.flatMap { stride ->
            val cells = (FaceDetection.SIZE / stride) * (FaceDetection.SIZE / stride)
            listOf(stride to FloatArray(cells), stride to FloatArray(cells), stride to FloatArray(cells * 4), stride to FloatArray(cells * 10))
        }
        // Reordered as YuNet gives them: cls 8/16/32, obj 8/16/32, bbox..., kps...
        val byKind = Array(12) { k -> outputs[(k % 3) * 4 + k / 3].second }
        // One face centered in cell (row 3, column 5) of the 16 grid, 64 x 80 pixels.
        val cols = FaceDetection.SIZE / 16
        val i = 3 * cols + 5
        byKind[1][i] = 0.95f
        byKind[4][i] = 0.99f
        byKind[7][i * 4] = 0.5f
        byKind[7][i * 4 + 1] = 0.25f
        byKind[7][i * 4 + 2] = ln(4f)
        byKind[7][i * 4 + 3] = ln(5f)
        for (n in 0 until 10) byKind[10][i * 10 + n] = 0.1f * n
        // The same face seen a little worse by the 8 grid: suppressed as an overlap.
        val cols8 = FaceDetection.SIZE / 8
        val j = 7 * cols8 + 11
        byKind[0][j] = 0.92f
        byKind[3][j] = 0.92f
        byKind[6][j * 4 + 2] = ln(8f)
        byKind[6][j * 4 + 3] = ln(10f)
        // A weak one, below the threshold.
        byKind[2][0] = 0.5f
        byKind[5][0] = 0.5f
        val faces = FaceDetection.decode(byKind)
        assertEquals(1, faces.size)
        val face = faces.single()
        assertEquals(kotlin.math.sqrt(0.95f * 0.99f), face.score, 1e-5f)
        assertEquals((5.5f * 16) - 32f, face.left, 1e-3f)
        assertEquals((3.25f * 16) - 40f, face.top, 1e-3f)
        assertEquals(64f, face.width, 1e-3f)
        assertEquals(80f, face.height, 1e-3f)
        assertEquals((5 + 0f) * 16, face.landmarks[0], 1e-4f)
        assertEquals((3 + 0.1f) * 16, face.landmarks[1], 1e-4f)
        assertTrue(FaceDetection.recognizable(face))
        assertTrue(!FaceDetection.recognizable(face.scaled(0.1f)))
    }

    @Test
    fun overlapAndSuppression() {
        fun face(score: Float, left: Float) = DetectedFace(score, left, 0f, 10f, 10f, FloatArray(10))
        assertEquals(1f, FaceDetection.overlap(face(1f, 0f), face(1f, 0f)), 1e-6f)
        assertEquals(0f, FaceDetection.overlap(face(1f, 0f), face(1f, 20f)), 1e-6f)
        assertEquals(1f / 3f, FaceDetection.overlap(face(1f, 0f), face(1f, 5f)), 1e-6f)
        val kept = FaceDetection.suppress(listOf(face(0.91f, 0f), face(0.95f, 2f), face(0.93f, 30f)))
        assertEquals(listOf(0.95f, 0.93f), kept.map { it.score })
    }

    @Test
    fun detectorInputIsBgrAtTheTopLeft() {
        val red = 0xFFFF0000.toInt()
        val input = FaceDetection.input(intArrayOf(red, red), 2, 1)
        assertEquals(0xFF0000FF.toInt(), input[0])
        assertEquals(0xFF0000FF.toInt(), input[1])
        assertEquals(0xFF000000.toInt(), input[2])
        assertEquals(0xFF000000.toInt(), input[FaceDetection.SIZE])
        assertEquals(FaceDetection.SIZE * FaceDetection.SIZE, input.size)
        assertEquals(0.16f, FaceDetection.letterboxScale(4000, 3000), 1e-6f)
    }

    @Test
    fun alignmentFindsTheSimilarity() {
        // The template turned by 30 degrees, doubled and moved: the transform must undo exactly that.
        val angle = Math.toRadians(30.0)
        val c = cos(angle).toFloat()
        val s = sin(angle).toFloat()
        val t = FaceAlignment.TEMPLATE
        val points = FloatArray(10) { k ->
            val i = k / 2
            val x = t[2 * i]
            val y = t[2 * i + 1]
            if (k % 2 == 0) 2 * (c * x - s * y) + 300 else 2 * (s * x + c * y) + 40
        }
        val m = FaceAlignment.transform(points)!!
        for (i in 0 until 5) {
            val (x, y) = FaceAlignment.apply(m, points[2 * i], points[2 * i + 1])
            assertEquals(t[2 * i], x, 1e-3f)
            assertEquals(t[2 * i + 1], y, 1e-3f)
        }
        assertEquals(0.5f * c, m[0], 1e-5f)
        assertNull(FaceAlignment.transform(FloatArray(10) { 3f }))
    }

    @Test
    fun namesByPhotoListsOnlyNamedPeople() {
        val anna = identity()
        val bruno = identity()
        var index = FaceIndex()
        index = index.withPhoto("p1", "content://p1", listOf(found(shot(anna)), found(shot(bruno))))
        index = index.withPhoto("p2", "content://p2", listOf(found(shot(anna))))
        index = index.withPhoto("p3", "content://p3", listOf(found(shot(bruno))))
        assertTrue(index.namesByPhoto.isEmpty())
        val annaId = index.faces.first { it.photo == "p2" }.person
        index = index.rename(annaId, "Anna Rossi")
        assertEquals(mapOf("p1" to "Anna Rossi", "p2" to "Anna Rossi"), index.namesByPhoto)
        val brunoId = index.faces.first { it.photo == "p3" }.person
        index = index.rename(brunoId, "Bruno")
        val both = index.namesByPhoto.getValue("p1")
        assertTrue("Anna Rossi" in both && "Bruno" in both)
        assertEquals("Bruno", index.namesByPhoto["p3"])
    }
}
