package com.enve.app

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

internal object TemporaryFiles {
    private val publication = Regex("enve-book-[0-9]+[.]tmp")
    private val connection = Regex("[a-f0-9]{64}")
    private val artwork = Regex("cover-[0-9]+[.]tmp")
    private val metadata = Regex("metadata[0-9]+[.]part")
    private val analysis = Regex("pending[0-9]+[.]tmp")

    fun clean(cache: File, before: Long) {
        cleanProfile(cache, before)
        directories(File(cache, "profiles")).forEach { cleanProfile(it, before) }
    }

    private fun cleanProfile(root: File, before: Long) {
        val ebooks = File(root, "ebooks")
        remove(ebooks, publication, before)
        directories(ebooks).filter { connection.matches(it.name) }.forEach { remove(it, publication, before) }
        remove(File(root, "android_auto_artwork"), artwork, before)
        remove(File(root, "remote-book-details"), metadata, before)
        remove(File(root, "reading-insights"), analysis, before)
    }

    private fun directories(root: File): List<File> {
        if (!Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) return emptyList()
        return root.listFiles().orEmpty().filter { Files.isDirectory(it.toPath(), NOFOLLOW_LINKS) }
    }

    private fun remove(directory: File, pattern: Regex, before: Long) {
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) return
        directory.listFiles().orEmpty().forEach { file ->
            if (pattern.matches(file.name) && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) &&
                file.lastModified() in 1L until before
            ) file.delete()
        }
    }
}
