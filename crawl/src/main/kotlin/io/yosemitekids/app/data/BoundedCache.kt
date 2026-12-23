package io.yosemitekids.app.data

/**
 * A small least-recently-used memo of timestamped values.
 *
 * Dropped by count, not age: the age is only looked at when an entry is read,
 * so nothing else would ever let one go.
 */
internal class BoundedCache<T>(private val maxEntries: Int) {
    private val map = object : LinkedHashMap<String, Pair<Long, T>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, T>>?) = size > maxEntries
    }

    @Synchronized operator fun get(key: String): Pair<Long, T>? = map[key]

    @Synchronized operator fun set(key: String, value: Pair<Long, T>) { map[key] = value }
}
