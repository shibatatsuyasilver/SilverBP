package com.silverbp.cli

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PrintStream

class CliExecutionTest {
    @Test fun `runtime failure does not print sensitive message cause or stack trace`() {
        val output = ByteArrayOutputStream()
        val status = cliExitCode(PrintStream(output)) {
            throw IOException("/photos/patient-name.jpg: 180/110", IllegalStateException("secret model output"))
        }
        assertEquals(1, status)
        assertEquals("CLI operation failed${System.lineSeparator()}", output.toString())
    }

    @Test fun `successful execution leaves error output empty`() {
        val output = ByteArrayOutputStream()
        assertEquals(0, cliExitCode(PrintStream(output)) {})
        assertEquals("", output.toString())
    }
}
