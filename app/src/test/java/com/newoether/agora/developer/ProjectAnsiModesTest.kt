package com.newoether.agora.developer

import org.junit.Assert.*
import org.junit.Test

class ProjectAnsiModesTest {
    @Test fun splitSequencesAndDecGraphics() {
        val s = ProjectAnsiScreen(4, 20)
        s.feed("\u001b(")
        s.feed("0lqk\u001b(Bx")
        assertEquals("┌─┐x", s.snapshot().lines[0].take(4).joinToString("") { it.text })
        s.feed("\u001b[?1h\u001b[?2004h")
        assertEquals("\u001bOA", s.snapshot().inputModes.arrow('A'))
        assertEquals("\u001b[200~abc\u001b[201~", s.snapshot().inputModes.paste("abc"))
        s.feed("\u001bc")
        assertEquals("\u001b[A", s.snapshot().inputModes.arrow('A'))
        assertEquals("abc", s.snapshot().inputModes.paste("abc"))
    }

    @Test fun programmableTabs() {
        val s = ProjectAnsiScreen(4, 20)
        s.feed("\u001b[3g\u001b[6G\u001bH\r\tX")
        assertEquals("X", s.snapshot().lines[0][5].text)
    }
}
