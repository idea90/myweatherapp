package dev.phonemcp.macro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class MacrosTest {
    private val steps = listOf(
        MacroStep.OpenApp("com.example.coffee"),
        MacroStep.WaitText("Order", 10),
        MacroStep.Tap(540, 1800),
        MacroStep.Swipe(540, 1800, 540, 600, 300, "background"),
        MacroStep.LongPress(10, 20, 900),
        MacroStep.Type("ສະບາຍດີ \"hi\"", submit = true),
        MacroStep.Key("back"),
    )

    @Test fun jsonRoundTrip() {
        val m = Macro("coffee order", 1734567890000, 1080, 2424, steps)
        assertEquals(m, MacroJson.decode(MacroJson.encode(m)))
    }

    @Test fun recorderOnlyRecordsBetweenStartAndStop() {
        val r = MacroRecorder(maxSteps = 3)
        assertFalse(r.add(MacroStep.Tap(1, 1)))
        r.start("x", 100, 200)
        assertTrue(r.add(MacroStep.Tap(1, 1)))
        assertTrue(r.add(MacroStep.Tap(2, 2)))
        assertTrue(r.add(MacroStep.Tap(3, 3)))
        assertFalse(r.add(MacroStep.Tap(4, 4))) // full
        val m = r.stop(now = 5)!!
        assertEquals(Macro("x", 5, 100, 200, listOf(MacroStep.Tap(1, 1), MacroStep.Tap(2, 2), MacroStep.Tap(3, 3))), m)
        assertNull(r.stop())
        assertNull(r.recordingName)
    }

    @Test fun namesAreChecked() {
        assertTrue(MacroJson.validName("coffee order-2"))
        assertTrue(MacroJson.validName("ກາເຟ"))
        assertFalse(MacroJson.validName("../evil"))
        assertFalse(MacroJson.validName(""))
        assertFalse(MacroJson.validName("a".repeat(41)))
    }

    @Test fun storeSavesListsAndDeletes() {
        val dir = Files.createTempDirectory("macros").toFile()
        val store = MacroStore(dir)
        store.save(Macro("one", 1, 10, 20, steps.take(2)))
        store.save(Macro("two", 2, 10, 20, steps))
        assertEquals(listOf("two", "one"), store.list().map { it.name })
        assertEquals(steps, store.load("two")!!.steps)
        assertNull(store.load("../two"))
        assertTrue(store.delete("one"))
        assertEquals(listOf("two"), store.list().map { it.name })
        dir.deleteRecursively()
    }
}
