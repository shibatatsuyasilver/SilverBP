package com.silverbp.cli

import java.io.PrintStream

/** SDK and filesystem exceptions may contain image paths or model output. */
internal fun cliExitCode(errorOutput: PrintStream, action: () -> Unit): Int = try {
    action()
    0
} catch (_: Exception) {
    errorOutput.println("CLI operation failed")
    1
}
