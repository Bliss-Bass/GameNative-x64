package com.winlator.xserver

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XServerExtensionPolicyTest {
    @Test
    fun `Bionic advertises XGE together with XI2`() {
        assertTrue(XServer.supportsXInput2(false))
        assertTrue(XServer.shouldAdvertiseGenericEvents(false))
    }

    @Test
    fun `glibc keeps XI2 and XGE off`() {
        assertFalse(XServer.supportsXInput2(true))
        assertFalse(XServer.shouldAdvertiseGenericEvents(true))
    }
}
