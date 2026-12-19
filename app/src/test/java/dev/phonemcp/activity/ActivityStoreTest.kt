package dev.phonemcp.activity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ActivityStoreTest {
    @Test fun keepsNewestAndTrimsOldAndThumbnails() {
        val dir = Files.createTempDirectory("activity").toFile()
        var now = 1_000_000L
        val store = ActivityStore(dir, maxEntries = 10, maxAgeMs = 60_000, clock = { now })
        val ids = (1..14).map { store.add("tap", true, 5, now, "Tapped $it") }
        ids.forEach { store.attachThumbnail(it, byteArrayOf(1, 2, 3)) }
        store.trim()
        val list = store.list()
        assertEquals(10, list.size)
        assertEquals("Tapped 14", list.first().summary)
        assertNull(store.thumbnail(ids.first()))
        assertNotNull(store.thumbnail(ids.last()))
        // Entries older than the age limit disappear.
        now += 120_000
        store.add("screenshot", false, 3, now, "new")
        assertEquals(listOf("new"), store.list().map { it.summary })
        dir.deleteRecursively()
    }

    @Test fun idsKeepGrowingAcrossInstances() {
        val dir = Files.createTempDirectory("activity").toFile()
        val a = ActivityStore(dir)
        val first = a.add("tap", true, 1, System.currentTimeMillis(), "a")
        val second = ActivityStore(dir).add("tap", true, 1, System.currentTimeMillis(), "b")
        assertTrue(second > first)
        ActivityStore(dir).clear()
        assertTrue(ActivityStore(dir).list().isEmpty())
        dir.deleteRecursively()
    }
}
