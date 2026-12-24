package dev.valcode.ide

import dev.valcode.ide.ui.uniqueKeys
import org.junit.Assert.assertEquals
import org.junit.Test

class UniqueKeysTest {
    @Test
    fun `no two rows share a key, and the first keeps its own`() {
        val keys = uniqueKeys(listOf("comment", "find", "comment", "comment")) { it }
        assertEquals(4, keys.toSet().size)
        assertEquals(listOf("comment", "find"), keys.take(2))
    }
}
