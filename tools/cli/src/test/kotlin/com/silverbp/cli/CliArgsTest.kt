package com.silverbp.cli

import org.junit.Assert.*
import org.junit.Test

class CliArgsTest {
    private val required = arrayOf("--model", "/tmp/model", "--image", "/tmp/image")

    @Test fun `health output requires explicit consent`() {
        assertFalse(parseArgs(required).showPhi)
        assertTrue(parseArgs(required + "--show-phi").showPhi)
    }

    @Test fun `missing values duplicate options and unsupported backends fail safely`() {
        for (args in listOf(required + "--backend", required + arrayOf("--backend", "remote"),
            required + arrayOf("--image", "other"), required + arrayOf("--image", "--show-phi"))) {
            assertThrows(IllegalArgumentException::class.java) { parseArgs(args) }
        }
    }

    @Test fun `raw model text cannot emit terminal controls or unlimited output`() {
        assertEquals("[2Jhealth\n", safeTerminalText("\u001b[2Jhealth\r\n\u0000"))
        assertEquals(65_536, safeTerminalText("x".repeat(100_000)).length)
    }
}
