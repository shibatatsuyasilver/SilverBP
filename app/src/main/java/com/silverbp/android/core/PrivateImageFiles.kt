package com.silverbp.android.core

import java.io.File
import java.nio.file.Files

/** Database and backup strings are data, never authority to access arbitrary private files. */
object PrivateImageFiles {
    private val segment = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
    private val chatName = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\.jpg")

    fun checkedPhotoName(value: String?): String? {
        require(value == null || validPhotoName(value)) { "Invalid photo reference" }
        return value
    }

    private fun validPhotoName(value: String): Boolean =
        value.length in 1..512 && value.split('/').all { segment.matches(it) }

    fun photoFile(filesDir: File, name: String): File? = runCatching {
        if (!validPhotoName(name)) return@runCatching null
        val root = File(filesDir.canonicalFile, "photos")
        if (Files.isSymbolicLink(root.toPath()) || root.canonicalFile != root) return@runCatching null
        var component = root
        for (part in name.split('/')) {
            component = File(component, part)
            if (Files.isSymbolicLink(component.toPath())) return@runCatching null
        }
        val candidate = File(root, name)
        // Comparing with the unresolved path also rejects symlinks within the allowed directory.
        candidate.takeIf { it.canonicalFile == it && it.toPath().startsWith(root.toPath()) }
    }.getOrNull()

    fun chatImage(cacheDir: File, path: String): File? = runCatching {
        val supplied = File(path)
        if (!supplied.isAbsolute || !chatName.matches(supplied.name)) return@runCatching null
        val root = File(cacheDir.canonicalFile, "chat-images")
        if (supplied.parentFile != File(cacheDir, "chat-images").absoluteFile && supplied.parentFile != root)
            return@runCatching null
        if (Files.isSymbolicLink(root.toPath()) || root.canonicalFile != root) return@runCatching null
        val candidate = File(root, supplied.name)
        candidate.takeIf { !Files.isSymbolicLink(it.toPath()) && it.canonicalFile == it }
    }.getOrNull()
}
