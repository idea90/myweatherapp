package dev.phonemcp.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ExtrasTest {
    @Test fun pathsAreMadeAbsoluteInSharedStorage() {
        assertEquals("/storage/emulated/0/Download", FilePaths.absolute("Download"))
        assertEquals("/storage/emulated/0/DCIM/Camera", FilePaths.absolute("/sdcard/DCIM/Camera/"))
        assertEquals("/storage/emulated/0", FilePaths.absolute("/sdcard"))
        assertEquals("/data/data/x", FilePaths.absolute("/data/data/x"))
    }

    @Test fun onlySharedStorageIsAllowed() {
        assertNull(FilePaths.refusal("/storage/emulated/0"))
        assertNull(FilePaths.refusal("/storage/emulated/0/Download/a.txt"))
        assertNull(FilePaths.refusal("/storage/1A2B-3C4D/Music"))
        assertNull(FilePaths.refusal("/storage/emulated/0/Android/media2"))
        assertNotNull(FilePaths.refusal("/data/data/dev.phonemcp/shared_prefs/phone_mcp.xml"))
        assertNotNull(FilePaths.refusal("/storage/emulated/0/Android/data/com.bank/files"))
        assertNotNull(FilePaths.refusal("/storage/emulated/0/Android/obb"))
        assertNotNull(FilePaths.refusal("/storage/1A2B-3C4D/Android/data/x"))
        assertNotNull(FilePaths.refusal("/storage/emulated/10/x"))
        assertNotNull(FilePaths.refusal("/storage/emulated/0x"))
        assertNotNull(FilePaths.refusal("/system/etc/hosts"))
    }

    @Test fun showsSharedStorageAsSdcard() {
        assertEquals("/sdcard/Download", FilePaths.displayPath("/storage/emulated/0/Download"))
        assertEquals("/sdcard", FilePaths.displayPath("/storage/emulated/0"))
    }

    @Test fun parsesAndFormatsListings() {
        val out = "directory|3452|1734567890|Camera\nregular file|2048|1734560000|notes.txt\nstat: x: No such file\nregular empty file|0|1734567000|empty"
        val e = FileListing.parse(out)
        assertEquals(3, e.size)
        assertTrue(e[0].isDir)
        val text = FileListing.format(e)
        assertTrue(text.lines()[0].startsWith("Camera/"))
        assertTrue(text.contains("notes.txt  2.0 KB"))
        assertEquals("1.50 GB", FileListing.humanSize(1610612736L))
    }

    @Test fun tellsBinaryFromText() {
        assertFalse(TextOut.looksBinary("hello\nworld ສະບາຍດີ".toByteArray()))
        assertTrue(TextOut.looksBinary(byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0, 0, 0x14)))
    }

    @Test fun redactsSecretsAndCaps() {
        assertEquals("url /mcp/[secret] ok", TextOut.redact("url /mcp/abcdefghijklmnop ok", listOf("abcdefghijklmnop")))
        assertEquals("short", TextOut.redact("short", listOf("")))
        assertTrue(TextOut.cap("x".repeat(20), 10).startsWith("xxxxxxxxxx\n[… 10 more"))
    }

    @Test fun parsesSettingChanges() {
        assertEquals(SettingChange.Wifi(false), SettingChange.parse("wifi", "off"))
        assertEquals(SettingChange.Brightness(40), SettingChange.parse("brightness", "40%"))
        assertEquals(SettingChange.Volume("media", 7), SettingChange.parse("volume_media", "7"))
        assertEquals(SettingChange.DoNotDisturb("priority"), SettingChange.parse("do_not_disturb", "on"))
        assertEquals(SettingChange.DoNotDisturb("total_silence"), SettingChange.parse("do_not_disturb", "total_silence"))
        for ((k, v) in listOf("wifi" to "maybe", "brightness" to "120", "volume_ring" to "-1", "airplane" to "on", "do_not_disturb" to "loud")) {
            try { SettingChange.parse(k, v); fail("$k=$v should be refused") } catch (_: IllegalArgumentException) {}
        }
    }
}
