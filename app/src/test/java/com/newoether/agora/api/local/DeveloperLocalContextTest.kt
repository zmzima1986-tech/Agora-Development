package com.newoether.agora.api.local

import org.junit.Assert.assertEquals
import org.junit.Test

class DeveloperLocalContextTest {
    @Test fun developerNeverAllocatesUnboundedContext() {
        assertEquals(8192, effectiveLocalContext(262144, 262144, true))
        assertEquals(4096, effectiveLocalContext(4096, 262144, true))
        assertEquals(2048, effectiveLocalContext(8192, 2048, true))
    }
    @Test fun originalAppHonorsModelAndRequestLimits() {
        assertEquals(32768, effectiveLocalContext(65536, 32768, false))
        assertEquals(2048, effectiveLocalContext(2048, 262144, false))
    }
}
