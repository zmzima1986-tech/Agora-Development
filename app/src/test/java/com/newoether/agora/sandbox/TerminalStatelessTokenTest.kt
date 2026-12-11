package com.newoether.agora.sandbox

import org.junit.Assert.*
import org.junit.Test

class TerminalStatelessTokenTest {
    @Test fun tokenAcrossEveryChunkBoundaryIsRemoved() {
        val token = "ghs_12345_" + "a".repeat(90) + "." + "b".repeat(100) + "." + "c".repeat(320)
        val text = "before $token after"
        for (split in 0..text.length) {
            val filter = TerminalSecretFilter()
            val out = filter.accept(text.substring(0, split)) + filter.accept(text.substring(split)) + filter.finish()
            assertEquals("before [redacted] after", out)
        }
    }

    @Test fun opaqueTokenAndOrdinaryText() {
        assertEquals("before [redacted] after", redactTerminalSecrets("before ghs_" + "a".repeat(36) + " after"))
        assertEquals("normal git output", redactTerminalSecrets("normal git output"))
    }
}
