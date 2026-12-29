// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

/**
 * The points of a stroke being painted. Each list never changes, like any other the edit holds,
 * but one made by adding a point to another shares its numbers instead of copying them all: a
 * long stroke would otherwise be copied whole, a boxed number at a time, at every move of the finger.
 */
class PointList private constructor(private val storage: Storage, override val size: Int) : AbstractList<Float>(), RandomAccess {
    override fun get(index: Int): Float {
        if (index !in 0 until size) throw IndexOutOfBoundsException("$index of $size")
        return storage.values[index]
    }

    /** Numbers shared by the lists of one stroke: the first [used] are taken and do not change. */
    private class Storage(@Volatile var values: FloatArray, var used: Int)

    companion object {
        /** [points] followed by [x] and [y]. */
        fun plus(points: List<Float>, x: Float, y: Float): List<Float> {
            val n = points.size
            val storage = (points as? PointList)?.storage
            if (storage != null) {
                synchronized(storage) {
                    // Only the longest list can grow in place; from a shorter one another stroke branches off.
                    if (storage.used == n) {
                        if (storage.values.size < n + 2) storage.values = storage.values.copyOf(2 * n + 2)
                        storage.values[n] = x
                        storage.values[n + 1] = y
                        storage.used = n + 2
                        return PointList(storage, n + 2)
                    }
                }
            }
            val values = FloatArray(maxOf(64, 2 * n + 2))
            for (i in 0 until n) values[i] = points[i]
            values[n] = x
            values[n + 1] = y
            return PointList(Storage(values, n + 2), n + 2)
        }
    }
}
