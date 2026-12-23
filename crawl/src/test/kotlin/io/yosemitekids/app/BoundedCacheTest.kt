package io.yosemitekids.app

import io.yosemitekids.app.data.BoundedCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BoundedCacheTest {
    @Test fun `it keeps the ones used last, and never more than it was given`() {
        val c = BoundedCache<String>(2)
        c["a"] = 1L to "A"
        c["b"] = 2L to "B"
        assertEquals("A", c["a"]?.second)
        c["c"] = 3L to "C"
        assertNull("b was used longest ago", c["b"])
        assertEquals("A", c["a"]?.second)
        assertEquals("C", c["c"]?.second)
    }
}
