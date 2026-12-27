package com.enve.app

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.local.EpubCoverExtractor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class TemporaryStorageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    @get:Rule val folder = TemporaryFolder.builder()
        .parentFolder(File(context.cacheDir, "profiles").apply { mkdirs() })
        .assureDeletion()
        .build()

    @Test fun removesOnlyAbandonedWritesAcrossProfiles() {
        val root = folder.root
        val launch = System.currentTimeMillis() - 60_000
        fun file(path: String) = File(root, path).apply {
            parentFile!!.mkdirs()
            writeText("fixture")
            check(setLastModified(launch - 10_000))
        }
        val abandoned = listOf(
            file("ebooks/enve-book-123.tmp"),
            file("profiles/child/ebooks/${"a".repeat(64)}/enve-book-456.tmp"),
            file("remote-book-details/metadata456.part"),
            file("reading-insights/pending789.tmp"),
            file("android_auto_artwork/cover-123.tmp"),
        )
        val preserved = listOf(
            file("ebooks/enve-book-123.epub"),
            file("ebooks/book.epub.part"),
            file("ebooks/enve-book-456.tmp").apply { check(setLastModified(launch + 10_000)) },
            file("profiles/child/ebooks/book.epub"),
            file("models/model.onnx"),
            file("other/enve-book-123.tmp"),
        )
        TemporaryFiles.clean(root, launch)
        abandoned.forEach { assertFalse(it.name, it.exists()) }
        preserved.forEach { assertTrue(it.name, it.exists()) }
    }

    @Test fun localEpubReadsOnlyCoverAndBoundsItsSize() = verifyCover { Uri.fromFile(it) }

    @Test fun streamedEpubBoundsEntriesWithoutDeclaredSizes() = verifyCover {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it)
    }

    private fun verifyCover(uri: (File) -> Uri) {
        val cover = byteArrayOf(1, 2, 3)
        val epub = folder.newFile("audio.epub")
        fun writeBook(oversized: Boolean) {
            ZipOutputStream(epub.outputStream()).use { zip ->
                fun entry(path: String, value: String) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(value.toByteArray())
                }
                entry("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OPS/book.opf"/></rootfiles></container>""")
                entry("OPS/book.opf", """<package><manifest><item id="front" href="cover.jpg" media-type="image/jpeg" properties="cover-image"/></manifest></package>""")
                zip.putNextEntry(ZipEntry("OPS/audio.m4a"))
                val block = ByteArray(65536)
                repeat(128) { zip.write(block) }
                zip.putNextEntry(ZipEntry("OPS/cover.jpg"))
                if (oversized) repeat(256) { zip.write(block) }
                zip.write(cover)
            }
        }
        writeBook(false)
        val result = EpubCoverExtractor.extractMetadata(context, uri(epub), folder.root)
        val image = File(checkNotNull(Uri.parse(checkNotNull(result?.coverUrl)).path))
        assertArrayEquals(cover, image.readBytes())
        assertTrue(folder.root.walk().filter { it.isFile }.toSet() == setOf(epub, image))
        writeBook(true)
        assertNull(EpubCoverExtractor.extractMetadata(context, uri(epub), folder.root)?.coverUrl)
    }
}
