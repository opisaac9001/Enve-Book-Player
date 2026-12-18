package com.enve.app.data.vocab

import com.enve.app.data.vocab.StarDictTestArchives.TarEntry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StarDictArchiveExtractorTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun extract(bytes: ByteArray, maxUnpackedBytes: Long = 1024 * 1024): File {
        val archive = temp.newFile("pack.tar.gz").apply { writeBytes(bytes) }
        val destination = temp.newFolder("unpacked")
        runBlocking { StarDictArchiveExtractor.extractTarGz(archive, destination, maxUnpackedBytes) }
        return destination
    }

    private fun assertInstallFails(bytes: ByteArray, maxUnpackedBytes: Long = 1024 * 1024) {
        try {
            extract(bytes, maxUnpackedBytes)
            fail("Expected InstallException")
        } catch (expected: InstalledDictionariesStore.InstallException) {
        }
    }

    @Test
    fun extractsNestedStarDictFilesIntoFlatFolderAndLoads() {
        val destination = extract(StarDictTestArchives.tarGz(StarDictTestArchives.dictionaryEntries()))

        assertEquals(setOf("dict.ifo", "dict.idx", "dict.dict.dz"), destination.list()!!.toSet())
        val dictionary = StarDictDictionary(File(destination, "dict.ifo")).apply { load() }
        assertEquals("French-English Wiktionary", dictionary.displayName)
        assertEquals("a greeting", dictionary.lookup("bonjour").single().definition)
    }

    @Test
    fun skipsAppleDoubleUnrelatedAndLinkEntries() {
        val entries = StarDictTestArchives.dictionaryEntries() + listOf(
            TarEntry("French-English/._dict.ifo", "junk".toByteArray()),
            TarEntry("French-English/README.md", "readme".toByteArray()),
            TarEntry("French-English/link.syn", ByteArray(0), type = '2'),
        )
        val destination = extract(StarDictTestArchives.tarGz(entries))

        assertEquals(setOf("dict.ifo", "dict.idx", "dict.dict.dz"), destination.list()!!.toSet())
    }

    @Test
    fun traversalPathsAreFlattenedInsideDestination() {
        val definition = "a greeting".toByteArray()
        val idx = StarDictTestArchives.idx("bonjour", definition.size)
        val entries = listOf(
            TarEntry("../../escape/dict.ifo", StarDictTestArchives.ifo("Escape", idx.size)),
            TarEntry("/abs/dict.idx", idx),
            TarEntry("../dict.dict", definition),
        )
        val destination = extract(StarDictTestArchives.tarGz(entries))

        assertEquals(setOf("dict.ifo", "dict.idx", "dict.dict"), destination.list()!!.toSet())
        assertFalse(File(temp.root, "escape").exists())
        assertFalse(File(temp.root.parentFile, "dict.ifo").exists())
    }

    @Test
    fun decompressesGzippedIndexAndSynonyms() {
        val definition = "a greeting".toByteArray()
        val idx = StarDictTestArchives.idx("bonjour", definition.size)
        val syn = "salut".toByteArray() + byteArrayOf(0, 0, 0, 0, 0)
        val entries = listOf(
            TarEntry("dict.ifo", StarDictTestArchives.ifo("Gz", idx.size)),
            TarEntry("dict.idx.gz", StarDictTestArchives.gzip(idx)),
            TarEntry("dict.syn.dz", StarDictTestArchives.gzip(syn)),
            TarEntry("dict.dict", definition),
        )
        val destination = extract(StarDictTestArchives.tarGz(entries))

        assertEquals(setOf("dict.ifo", "dict.idx", "dict.syn", "dict.dict"), destination.list()!!.toSet())
        val dictionary = StarDictDictionary(File(destination, "dict.ifo")).apply { load() }
        assertEquals("bonjour", dictionary.lookup("salut").single().headword)
    }

    @Test
    fun honoursPaxAndGnuLongNames() {
        val longDir = "d".repeat(120)
        val paxRecord = "path=$longDir/dict.ifo\n"
        val paxLine = "${paxRecord.length + 4} $paxRecord"
        val definition = "a greeting".toByteArray()
        val idx = StarDictTestArchives.idx("bonjour", definition.size)
        val entries = listOf(
            TarEntry("PaxHeader", paxLine.toByteArray(), type = 'x'),
            TarEntry("truncated", StarDictTestArchives.ifo("Pax", idx.size)),
            TarEntry("././@LongLink", "$longDir/dict.idx\u0000".toByteArray(), type = 'L'),
            TarEntry("truncated2", idx),
            TarEntry("dict.dict", definition),
        )
        val destination = extract(StarDictTestArchives.tarGz(entries))

        assertEquals(setOf("dict.ifo", "dict.idx", "dict.dict"), destination.list()!!.toSet())
    }

    @Test
    fun rejectsArchiveOverUnpackedLimit() {
        val entries = StarDictTestArchives.dictionaryEntries() +
            TarEntry("French-English/padding.bin", ByteArray(64 * 1024))
        assertInstallFails(StarDictTestArchives.tarGz(entries), maxUnpackedBytes = 16 * 1024)
    }

    @Test
    fun rejectsBadChecksum() {
        val tar = StarDictTestArchives.tar(StarDictTestArchives.dictionaryEntries())
        tar[0] = 'X'.code.toByte()
        assertInstallFails(StarDictTestArchives.gzip(tar))
    }

    @Test
    fun rejectsTruncatedArchive() {
        val tar = StarDictTestArchives.tar(StarDictTestArchives.dictionaryEntries())
        assertInstallFails(StarDictTestArchives.gzip(tar.copyOf(700)))
    }

    @Test
    fun rejectsNonGzipData() {
        assertInstallFails("not an archive".toByteArray())
    }

    @Test
    fun rejectsArchiveWithoutDictionary() {
        assertInstallFails(StarDictTestArchives.tarGz(listOf(TarEntry("README.md", "hi".toByteArray()))))
    }

    @Test
    fun rejectsDuplicateFileNames() {
        val entries = StarDictTestArchives.dictionaryEntries() +
            TarEntry("other/dict.idx", ByteArray(4))
        assertInstallFails(StarDictTestArchives.tarGz(entries))
    }

    @Test
    fun rejectsArchiveMissingDefinitions() {
        val entries = StarDictTestArchives.dictionaryEntries().filterNot { it.name.endsWith(".dz") }
        assertInstallFails(StarDictTestArchives.tarGz(entries))
    }

    @Test
    fun extractedFilesStayInDestination() {
        val destination = extract(StarDictTestArchives.tarGz(StarDictTestArchives.dictionaryEntries()))
        assertTrue(destination.listFiles()!!.all { it.parentFile == destination && it.isFile })
    }
}
