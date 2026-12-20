package dev.phonemcp.macro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class MacroStoreNameTest {
    @Test fun namesThatShareAFileDontReplaceEachOther() {
        val dir = kotlin.io.path.createTempDirectory("macros").toFile()
        val store = MacroStore(dir)
        store.save(Macro("a b", 1, 10, 20, emptyList()))
        try { store.save(Macro("a_b", 2, 10, 20, emptyList())); fail("saved over another macro") } catch (_: IllegalArgumentException) {}
        assertEquals("a b", store.load("a b")?.name)
        assertNull(store.load("a_b"))
        dir.deleteRecursively()
    }
}
