package com.silverbp.cli

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.silverbp.android.recognition.BpExtractionError
import com.silverbp.android.recognition.BpPrompt
import com.silverbp.android.recognition.BpResponseParser
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.system.exitProcess
import kotlin.system.measureTimeMillis

/**
 * Mac/Linux/Windows CLI to test the SilverBP Gemma 4 OCR pipeline without a phone.
 *
 * Usage:
 *   ./gradlew :cli:run --args="--model /path/to/gemma-4-E4B-it.litertlm --image /path/to/bp.jpg"
 *
 * Reuses BpPrompt + BpResponseParser from the Android app (via srcDirs) so the
 * exact same prompt and parsing logic exercised on-device is what runs here.
 */
fun main(args: Array<String>) {
    val code = cliExitCode(System.err) { runCli(args) }
    if (code != 0) exitProcess(code)
}

private fun runCli(args: Array<String>): Unit = runBlocking {
    if (args.any { it == "--help" || it == "-h" }) { printUsage(); return@runBlocking }
    val parsed = try { parseArgs(args) } catch (e: IllegalArgumentException) {
        System.err.println(e.message)
        printUsage()
        exitProcess(1)
    }
    val modelFile = File(parsed.modelPath)
    val imageFile = File(parsed.imagePath)

    require(modelFile.isFile && modelFile.canRead()) { "Model must be a readable regular file" }
    require(imageFile.isFile && imageFile.canRead() && imageFile.length() in 1..MAX_IMAGE_BYTES) {
        "Image must be a readable regular file of at most 32 MiB"
    }

    println("== SilverBP CLI ==")
    println("Model size: ${modelFile.length() / 1024 / 1024} MB")
    println("Backend:  ${parsed.backend}")
    println()

    val backend = when (parsed.backend.lowercase()) {
        "gpu" -> Backend.GPU()
        else -> Backend.CPU()
    }

    val cfg = EngineConfig(
        modelPath = modelFile.absolutePath,
        backend = backend,
        visionBackend = backend,
    )

    print("Initialising engine… ")
    val initMs = measureTimeMillis {
        Engine(cfg).also { it.initialize() }.use { engine ->
            println("done.")

            print("Running inference… ")
            var raw = ""
            val inferMs = measureTimeMillis {
                engine.createConversation().use { conversation ->
                    val response = conversation.sendMessage(
                        Contents.of(
                            Content.ImageFile(imageFile.absolutePath),
                            Content.Text(BpPrompt.systemAndExtract()),
                        )
                    )
                    raw = response.toString()
                }
            }
            println("done in ${inferMs} ms.")
            println()
            if (parsed.showPhi) {
                println("--- Raw model output (sensitive) ---")
                println(safeTerminalText(raw))
                println("------------------------------------")
            }

            try {
                val reading = BpResponseParser.parse(raw)
                if (parsed.showPhi) {
                    println("Parsed reading:")
                    println("  Systolic:           ${reading.systolic}")
                    println("  Diastolic:          ${reading.diastolic}")
                    println("  Pulse:              ${reading.pulse ?: "(null)"}")
                    println("  Irregular HB:       ${reading.irregularHeartbeat ?: "(null)"}")
                    println("  Confidence:         ${reading.confidence ?: "(null)"}")
                    reading.confidence?.let { confidence ->
                        val pct = (confidence * 100).toInt()
                        println("  Confidence pct:     $pct%")
                    }
                } else {
                    println("Reading parsed successfully. Use --show-phi to print sensitive results.")
                }
            } catch (e: BpExtractionError) {
                System.err.println("Unable to extract a valid reading")
                exitProcess(2)
            }
        }
    }
    println()
    println("Total wall time: ${initMs} ms.")
}

private const val MAX_IMAGE_BYTES = 32L * 1024 * 1024

private fun printUsage() {
    System.err.println(
        """
        SilverBP CLI — test Gemma 4 BP-monitor OCR on the desktop.

        Usage:
          --model, -m   <path>   Path to gemma-4-E4B-it.litertlm
          --image, -i   <path>   Path to a JPEG/PNG photo of a BP monitor
          --backend, -b <cpu|gpu>  Default: cpu
          --show-phi             Print health data and raw model output to stdout
          --help, -h             Show this message
        """.trimIndent()
    )
}
