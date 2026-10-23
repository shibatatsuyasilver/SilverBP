package com.silverbp.android.core

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrivateImageFilesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun photoReferencesRejectTraversalAbsolutePathsAndControlCharacters() {
        val files = temporary.newFolder("files")
        for (name in listOf("../database.db", "/data/private.jpg", "a/../../private.jpg", "a\\private.jpg",
            "a//b.jpg", "./a.jpg", "a/../b.jpg", "a\u0000.jpg", "")) {
            assertTrue(name, runCatching { PrivateImageFiles.checkedPhotoName(name) }.isFailure)
            assertNull(PrivateImageFiles.photoFile(files, name))
        }
        assertEquals("bp/reading.jpg", PrivateImageFiles.checkedPhotoName("bp/reading.jpg"))
        assertEquals(File(files, "photos/bp/reading.jpg").canonicalFile,
            PrivateImageFiles.photoFile(files, "bp/reading.jpg"))
    }

    @Test fun symlinkedPhotosAndChatImagesCannotEscapeTheirDirectory() {
        val files = temporary.newFolder("files")
        val photos = File(files, "photos").apply { mkdir() }
        val privateFile = temporary.newFile("private.jpg")
        Files.createSymbolicLink(File(photos, "linked.jpg").toPath(), privateFile.toPath())
        assertNull(PrivateImageFiles.photoFile(files, "linked.jpg"))
        val cache = temporary.newFolder("cache")
        val chat = File(cache, "chat-images").apply { mkdir() }
        val linked = File(chat, IMAGE_NAME)
        Files.createSymbolicLink(linked.toPath(), privateFile.toPath())
        assertNull(PrivateImageFiles.chatImage(cache, linked.absolutePath))
    }

    @Test fun chatReferencesAreOnlyGeneratedFilesUnderTheChatCache() {
        val cache = temporary.newFolder("cache")
        val image = File(cache, "chat-images/$IMAGE_NAME")
        assertEquals(image.canonicalFile, PrivateImageFiles.chatImage(cache, image.absolutePath))
        for (path in listOf(temporary.newFile("database.db").absolutePath,
            File(cache, "reports/$IMAGE_NAME").absolutePath,
            File(cache, "chat-images/../$IMAGE_NAME").absolutePath,
            "chat-images/$IMAGE_NAME")) assertNull(PrivateImageFiles.chatImage(cache, path))
    }

    @Test fun aSymlinkForTheAllowedDirectoryIsRejected() {
        val files = temporary.newFolder("files")
        val cache = temporary.newFolder("cache")
        val other = temporary.newFolder("other")
        Files.createSymbolicLink(File(files, "photos").toPath(), other.toPath())
        Files.createSymbolicLink(File(cache, "chat-images").toPath(), other.toPath())
        assertNull(PrivateImageFiles.photoFile(files, "image.jpg"))
        assertNull(PrivateImageFiles.chatImage(cache, File(cache, "chat-images/$IMAGE_NAME").absolutePath))
    }

    companion object { const val IMAGE_NAME = "01234567-89ab-cdef-0123-456789abcdef.jpg" }
}
