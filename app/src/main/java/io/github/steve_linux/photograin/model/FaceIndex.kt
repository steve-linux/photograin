// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import kotlin.math.sqrt

/**
 * A face found in a photo of the library, with what SFace makes of it ([features], 128 numbers
 * of length 1: two faces of the same person point the same way) and the person it belongs to.
 */
class FaceEntry(
    val id: Long,
    /** The photo's key, as for its recipes ([io.github.steve_linux.photograin.data.RecipeStore.keyOf]). */
    val photo: String,
    val uri: String,
    /** Left, top, right, bottom, as fractions of the upright photo. */
    val box: FloatArray,
    val features: FloatArray,
    val person: Long,
    /** The people the user said this face is not: it never goes back to them. */
    val refused: Set<Long> = emptySet(),
    /**
     * How clearly SFace saw the face: the length of its 128 numbers before they were scaled to
     * 1 (see [FaceIndex.CLEAR_FACE]). NaN when unknown, for faces found by older versions.
     */
    val quality: Float = Float.NaN,
) {
    fun copy(person: Long = this.person, refused: Set<Long> = this.refused) =
        FaceEntry(id, photo, uri, box, features, person, refused, quality)

    /** Whether the face is clear enough to tell who it is (unknown counts as clear). */
    val isClear: Boolean get() = quality.isNaN() || quality >= FaceIndex.CLEAR_FACE

    /** How much the face counts in its person's average face: blurred or tiny ones count less. */
    val weight: Float get() = if (quality.isNaN()) 4f else (quality - 8f).coerceAtLeast(0.5f)
}

/** A group of faces of one person; [name] is null until the user names them. */
data class Person(val id: Long, val name: String? = null)

/** A person as the People view lists them. */
data class PersonSummary(
    val person: Person,
    /** The face shown for them: the one most like their average face. */
    val cover: FaceEntry,
    /** Their photos, newest found last, each once. */
    val photos: List<String>,
)

/**
 * The People view's faces and people, kept on the phone only: who appears in which photo,
 * grouped by how alike their faces are (see [SAME_PERSON]), with the names and corrections the
 * user gives. Immutable: every change returns a new index.
 */
class FaceIndex(
    val faces: List<FaceEntry> = emptyList(),
    val people: Map<Long, Person> = emptyMap(),
    /** The photos already analyzed, faces or not, by key. */
    val scanned: Set<String> = emptySet(),
    val nextId: Long = 1,
) {
    /**
     * A face found by the models, before it joins the index, with SFace's [features] as the
     * model gives them (their length says how clearly it saw the face).
     */
    class Found(val box: FloatArray, val features: FloatArray)

    /** Each person's average face, the clearer faces counting more. */
    private val centroids: Map<Long, FloatArray> by lazy {
        faces.groupBy { it.person }.mapValues { (_, list) -> weightedMean(list) }
    }

    fun isScanned(photo: String) = photo in scanned

    fun facesOf(person: Long): List<FaceEntry> = faces.filter { it.person == person }

    /**
     * Adds the faces [found] in the photo [photo] at [uri], replacing those found there before,
     * each with the person whose faces are most alike, from [SAME_PERSON] up, or else with a new
     * person. Two faces of one photo never go to the same person.
     */
    fun withPhoto(photo: String, uri: String, found: List<Found>): FaceIndex {
        val kept = faces.filter { it.photo != photo }
        val base = FaceIndex(kept, people, scanned + photo, nextId).dropEmptyPeople()
        if (found.isEmpty()) return base
        val features = found.map { normalized(it.features) }
        val candidates = mutableListOf<Triple<Int, Long, Float>>()
        for ((i, f) in features.withIndex()) {
            for ((person, centroid) in base.centroids) {
                val s = dot(f, centroid)
                if (s >= SAME_PERSON) candidates += Triple(i, person, s)
            }
        }
        val assigned = arrayOfNulls<Long>(found.size)
        val taken = mutableSetOf<Long>()
        for ((i, person, _) in candidates.sortedByDescending { it.third }) {
            if (assigned[i] != null || person in taken) continue
            assigned[i] = person
            taken += person
        }
        var next = base.nextId
        val newPeople = base.people.toMutableMap()
        val added = found.indices.map { i ->
            val person = assigned[i] ?: next++.also { newPeople[it] = Person(it) }
            FaceEntry(next++, photo, uri, found[i].box.copyOf(), features[i], person, quality = length(found[i].features))
        }
        return FaceIndex(kept + added, newPeople, base.scanned, next)
    }

    /** Gives [person] the name [name] (blank takes the name away). */
    fun rename(person: Long, name: String): FaceIndex {
        val p = people[person] ?: return this
        return FaceIndex(faces, people + (person to p.copy(name = name.trim().ifEmpty { null })), scanned, nextId)
    }

    /**
     * Puts the faces of [others] with those of [into]: they are one person. [into] keeps its
     * name, or takes the first name among [others].
     */
    fun merge(into: Long, others: Collection<Long>): FaceIndex {
        val target = people[into] ?: return this
        val gone = others.toSet() - into
        if (gone.isEmpty()) return this
        val name = target.name ?: gone.firstNotNullOfOrNull { people[it]?.name }
        val moved = faces.map { face ->
            when {
                face.person in gone -> face.copy(person = into, refused = face.refused - into)
                else -> face.copy(refused = face.refused.map { if (it in gone) into else it }.toSet())
            }
        }
        return FaceIndex(moved, people - gone + (into to target.copy(name = name)), scanned, nextId)
    }

    /** Takes [face] away from its person, for good, and makes it a person of its own. */
    fun notThisPerson(face: Long): FaceIndex {
        val entry = faces.firstOrNull { it.id == face } ?: return this
        val person = nextId
        val moved = faces.map { if (it.id == face) it.copy(person = person, refused = it.refused + entry.person) else it }
        return FaceIndex(moved, people + (person to Person(person)), scanned, nextId + 1).dropEmptyPeople()
    }

    /** Forgets [person] and their faces; their photos stay analyzed, so they do not come back. */
    fun forget(person: Long): FaceIndex =
        FaceIndex(faces.filter { it.person != person }, people - person, scanned, nextId)

    /** Forgets the photos [photos] (deleted, for instance): they are analyzed again if they come back. */
    fun forgetPhotos(photos: Set<String>): FaceIndex {
        if (photos.none { it in scanned }) return this
        return FaceIndex(faces.filter { it.photo !in photos }, people, scanned - photos, nextId).dropEmptyPeople()
    }

    /**
     * Joins the unnamed people whose faces, on average, are as alike as [MERGE_PEOPLE] or more
     * to those of another person: adding photos one at a time can split one person in two
     * before there are enough faces to see they match. Named people are never joined to each
     * other, nor two people seen together in one photo, nor a person to one a face refused.
     */
    fun consolidate(): FaceIndex {
        val c = centroids
        val ids = c.keys.toList()
        val pairs = mutableListOf<Triple<Long, Long, Float>>()
        for ((n, a) in ids.withIndex()) {
            val ca = c.getValue(a)
            for (b in ids.subList(n + 1, ids.size)) {
                val s = dot(ca, c.getValue(b))
                if (s >= MERGE_PEOPLE) pairs += Triple(a, b, s)
            }
        }
        if (pairs.isEmpty()) return this
        // Each group of people being joined, by the person it is joined into.
        val root = ids.associateWithTo(HashMap()) { it }
        fun find(id: Long): Long {
            var r = id
            while (root.getValue(r) != r) r = root.getValue(r)
            return r
        }
        val members = ids.associateWithTo(HashMap()) { mutableSetOf(it) }
        val photos = faces.groupByTo(HashMap(), { it.person }, { it.photo }).mapValuesTo(HashMap()) { it.value.toMutableSet() }
        val refused = faces.groupByTo(HashMap(), { it.person }, { it.refused }).mapValuesTo(HashMap()) { it.value.flatten().toMutableSet() }
        val named = ids.filterTo(HashSet()) { people[it]?.name != null }
        for ((a, b, _) in pairs.sortedByDescending { it.third }) {
            val ra = find(a)
            val rb = find(b)
            if (ra == rb || (ra in named && rb in named)) continue
            if (photos.getValue(ra).any { it in photos.getValue(rb) }) continue
            if (refused.getValue(ra).any { it in members.getValue(rb) } || refused.getValue(rb).any { it in members.getValue(ra) }) continue
            // Into the named one, or else the one with more photos.
            val (into, other) = when {
                rb in named -> rb to ra
                ra in named -> ra to rb
                photos.getValue(rb).size > photos.getValue(ra).size -> rb to ra
                else -> ra to rb
            }
            root[other] = into
            members.getValue(into) += members.getValue(other)
            photos.getValue(into) += photos.getValue(other)
            refused.getValue(into) += refused.getValue(other)
        }
        var index = this
        for ((into, group) in ids.groupBy { find(it) }) {
            if (group.size > 1) index = index.merge(into, group)
        }
        return index
    }

    /**
     * The people to list, named ones first by name, then the others by how many photos they are
     * in; those seen in fewer than [minPhotos] photos are left out unless named, and so are
     * those with no clear face ([FaceEntry.isClear]): a blurred, dark or tiny face does not look
     * like its owner to SFace and would show them a second time as someone else.
     */
    fun summaries(minPhotos: Int = 1): List<PersonSummary> {
        val byPerson = faces.groupBy { it.person }
        return byPerson.mapNotNull { (id, list) ->
            val person = people[id] ?: return@mapNotNull null
            val photos = list.map { it.uri }.distinct()
            if (person.name == null && (photos.size < minPhotos || list.none { it.isClear })) return@mapNotNull null
            val centroid = centroids.getValue(id)
            val cover = list.filter { it.isClear }.ifEmpty { list }.maxBy { dot(it.features, centroid) }
            PersonSummary(person, cover, photos)
        }.sortedWith(
            compareBy<PersonSummary> { it.person.name == null }
                .thenBy { it.person.name?.lowercase() }
                .thenByDescending { it.photos.size }
                .thenBy { it.person.id },
        )
    }

    /**
     * The names of the people the user named, by the key of each photo they appear in, separated
     * by spaces: what the Gallery's search box looks at to find a person by name.
     */
    val namesByPhoto: Map<String, String> by lazy {
        val out = HashMap<String, MutableSet<String>>()
        for (face in faces) {
            val name = people[face.person]?.name ?: continue
            out.getOrPut(face.photo) { LinkedHashSet() }.add(name)
        }
        out.mapValues { (_, names) -> names.joinToString(" ") }
    }

    /**
     * For an index of version 1, which did not keep how clear each face is: forgets the photos
     * where only unnamed people appear, so they are analyzed again and their blurred faces no
     * longer show someone twice. The photos of named people stay as they are.
     */
    private fun reanalyzeUnnamed(): FaceIndex {
        val keep = faces.filter { people[it.person]?.name != null }.mapTo(HashSet()) { it.photo }
        val again = faces.mapTo(HashSet()) { it.photo } - keep
        return forgetPhotos(again)
    }

    /** Drops the people no face belongs to any more. */
    private fun dropEmptyPeople(): FaceIndex {
        val used = faces.mapTo(HashSet()) { it.person }
        if (people.keys.all { it in used }) return this
        return FaceIndex(faces, people.filterKeys { it in used }, scanned, nextId)
    }

    /** Writes the index, for [read]. */
    fun write(out: DataOutputStream) {
        out.writeInt(MAGIC)
        out.writeInt(VERSION)
        out.writeLong(nextId)
        out.writeInt(people.size)
        for (p in people.values) {
            out.writeLong(p.id)
            out.writeBoolean(p.name != null)
            p.name?.let(out::writeUTF)
        }
        out.writeInt(scanned.size)
        for (s in scanned) out.writeUTF(s)
        out.writeInt(faces.size)
        for (f in faces) {
            out.writeLong(f.id)
            out.writeUTF(f.photo)
            out.writeUTF(f.uri)
            for (v in f.box) out.writeFloat(v)
            out.writeLong(f.person)
            out.writeInt(f.refused.size)
            for (r in f.refused) out.writeLong(r)
            out.writeInt(f.features.size)
            for (v in f.features) out.writeFloat(v)
            out.writeFloat(f.quality)
        }
    }

    companion object {
        /**
         * Two faces whose features have a cosine from this up are taken for the same person:
         * OpenCV's threshold for SFace (0.363), which keeps people apart on the LFW pairs.
         */
        const val SAME_PERSON = 0.363f

        /** The cosine between two people's average faces from which [consolidate] joins them. */
        const val MERGE_PEOPLE = 0.45f

        /**
         * The length of SFace's numbers, before scaling, from which a face counts as clear. It
         * grows with how well the model sees the face: on Labeled Faces in the Wild, made small,
         * blurred, dark and compressed as phone photos are, it is about 12 for most faces, and
         * every face that looked like no other photo of its owner was below 10.1.
         */
        const val CLEAR_FACE = 10.5f

        private const val MAGIC = 0x50474643 // "PGFC"
        private const val VERSION = 2

        /** Reads an index written by [write]; throws [IOException] if it is not one. */
        fun read(input: DataInputStream): FaceIndex {
            if (input.readInt() != MAGIC) throw IOException("Not a faces index")
            val version = input.readInt()
            if (version != 1 && version != VERSION) throw IOException("Unknown faces index version")
            val nextId = input.readLong()
            val people = (0 until input.readInt()).associate {
                val id = input.readLong()
                val name = if (input.readBoolean()) input.readUTF() else null
                id to Person(id, name)
            }
            val scanned = (0 until input.readInt()).mapTo(HashSet()) { input.readUTF() }
            val faces = (0 until input.readInt()).map {
                val id = input.readLong()
                val photo = input.readUTF()
                val uri = input.readUTF()
                val box = FloatArray(4) { input.readFloat() }
                val person = input.readLong()
                val refused = (0 until input.readInt()).mapTo(HashSet()) { input.readLong() }
                val n = input.readInt()
                if (n !in 1..4096) throw IOException("Bad faces index")
                val features = FloatArray(n) { input.readFloat() }
                val quality = if (version >= 2) input.readFloat() else Float.NaN
                FaceEntry(id, photo, uri, box, features, person, refused, quality)
            }
            val index = FaceIndex(faces, people, scanned, nextId)
            return if (version == 1) index.reanalyzeUnnamed() else index
        }

        /** [v] scaled to length 1 (unchanged if it is all zeros). */
        fun normalized(v: FloatArray): FloatArray {
            var sum = 0.0
            for (x in v) sum += x * x
            if (sum <= 0.0) return v.copyOf()
            val k = (1.0 / sqrt(sum)).toFloat()
            return FloatArray(v.size) { v[it] * k }
        }

        fun dot(a: FloatArray, b: FloatArray): Float {
            var s = 0f
            for (i in a.indices) s += a[i] * b[i]
            return s
        }

        /** The length of [v]. */
        fun length(v: FloatArray): Float = sqrt(dot(v, v))

        /** The direction of the average of [faces]' features, each counting as its [FaceEntry.weight]. */
        fun weightedMean(faces: List<FaceEntry>): FloatArray {
            val sum = FloatArray(faces.first().features.size)
            for (f in faces) {
                val w = f.weight
                for (i in sum.indices) sum[i] += w * f.features[i]
            }
            return normalized(sum)
        }
    }
}
