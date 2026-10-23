package com.silverbp.cli

internal data class CliArgs(
    val modelPath: String,
    val imagePath: String,
    val backend: String,
    val showPhi: Boolean,
)

internal fun parseArgs(args: Array<String>): CliArgs {
    var model: String? = null
    var image: String? = null
    var backend = "cpu"
    var showPhi = false
    val seen = HashSet<String>()
    var i = 0
    while (i < args.size) {
        val option = when (args[i]) {
            "--model", "-m" -> "model"
            "--image", "-i" -> "image"
            "--backend", "-b" -> "backend"
            "--show-phi" -> "show-phi"
            else -> throw IllegalArgumentException("Unknown option")
        }
        require(seen.add(option)) { "Duplicate option" }
        if (option == "show-phi") {
            showPhi = true
        } else {
            require(i + 1 < args.size && !args[i + 1].startsWith("--")) { "Missing option value" }
            val value = args[++i]
            require(value.isNotBlank() && value.none { it.isISOControl() }) { "Invalid option value" }
            when (option) {
                "model" -> model = value
                "image" -> image = value
                "backend" -> backend = value.lowercase().also { require(it in setOf("cpu", "gpu")) { "Invalid backend" } }
            }
        }
        i++
    }
    return CliArgs(requireNotNull(model) { "Missing model" }, requireNotNull(image) { "Missing image" }, backend, showPhi)
}

/** Model text is untrusted terminal input even when explicitly requested. */
internal fun safeTerminalText(value: String): String = value.take(65_536)
    .filter { !it.isISOControl() || it == '\n' || it == '\t' }
