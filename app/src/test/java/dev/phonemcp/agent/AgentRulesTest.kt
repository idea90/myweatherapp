package dev.phonemcp.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRulesTest {
    private val dump = """
        Display #0 (activities from top to bottom):
          * Task{a1 #41 type=standard A=10123:com.android.chrome U=0 visible=true mode=fullscreen}
          * Task{a2 #12 type=home I=com.android.launcher3/.Launcher U=0 visible=false}
        Display #2 (activities from top to bottom):
          * Task{b1 #57 type=standard A=10124:com.android.chrome.beta U=0 visible=true}
          * Task{b2 #58 type=standard I=com.lazada.android/.LauncherActivity U=0 visible=false}
        Display #21 (activities from top to bottom):
          * Task{c1 #60 type=standard A=10125:com.shopee.th U=0 visible=true}
    """.trimIndent()

    @Test fun findsATaskOnTheRightScreenOnly() {
        assertTrue(AgentRules.hasTask(dump, 0, "com.android.chrome"))
        assertTrue(AgentRules.hasTask(dump, 2, "com.lazada.android"))
        assertFalse(AgentRules.hasTask(dump, 0, "com.lazada.android"))
    }

    @Test fun aPackageMustMatchWhole() {
        // Chrome Beta on screen 2 is not Chrome.
        assertFalse(AgentRules.hasTask(dump, 2, "com.android.chrome"))
        assertTrue(AgentRules.hasTask(dump, 2, "com.android.chrome.beta"))
        assertFalse(AgentRules.hasTask(dump, 2, "com.lazada"))
    }

    @Test fun screen2IsNotScreen21() {
        assertFalse(AgentRules.hasTask(dump, 2, "com.shopee.th"))
        assertTrue(AgentRules.hasTask(dump, 21, "com.shopee.th"))
        assertFalse(AgentRules.hasTask(dump, 1, "com.shopee.th"))
    }

    @Test fun emptyOrOddOutputFindsNothing() {
        assertFalse(AgentRules.hasTask("", 2, "com.android.chrome"))
        assertFalse(AgentRules.hasTask("A=10123:com.android.chrome", 0, "com.android.chrome"))
    }

    @Test fun idleAgentsAreThoseUnusedAndNotBusy() {
        val now = 100 * 60_000L
        val used = mapOf("shopper" to now - 16 * 60_000L, "tester" to now - 60_000L, "reader" to now - 20 * 60_000L)
        val busy = mapOf("reader" to 1)
        assertEquals(listOf("shopper"), AgentRules.idle(now, used, busy))
        assertEquals(emptyList<String>(), AgentRules.idle(now, emptyMap(), emptyMap()))
        assertEquals(listOf("reader", "shopper", "tester"), AgentRules.idle(now, used, emptyMap(), limit = 0))
    }
}

class TopTaskTest {
    private val dump = """
        Display #0 (activities from top to bottom):
          * Task{a1 #41 type=standard A=10123:com.android.chrome U=0 visible=true}
        Display #3 (activities from top to bottom):
          * Task{b1 #57 type=standard I=com.bank.app/.Main U=0 visible=true}
          * Task{b2 #58 type=standard A=10124:com.lazada.android U=0 visible=false}
        Display #4 (activities from top to bottom):
    """.trimIndent()

    @Test fun readsTheTopAppOfAScreen() {
        assertEquals("com.android.chrome", AgentRules.topTask(dump, 0))
        assertEquals("com.bank.app", AgentRules.topTask(dump, 3))
        assertEquals(null, AgentRules.topTask(dump, 4))
        assertEquals(null, AgentRules.topTask(dump, 9))
    }
}
