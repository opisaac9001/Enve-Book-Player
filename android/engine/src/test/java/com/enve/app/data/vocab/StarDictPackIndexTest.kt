package com.enve.app.data.vocab

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StarDictPackIndexTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun indexedPackReadsHeadwordsAndSynonymsWithoutLoadingDefinitions() = runBlocking {
        val dir = temp.newFolder()
        dir.resolve("test.ifo").writeText("wordcount=1\nsynwordcount=1\nsametypesequence=h\n")
        dir.resolve("test.idx").writeBytes(StarDictTestArchives.idx("bonjour", 5))
        dir.resolve("test.syn").writeBytes("salut".toByteArray() + ByteArray(5))
        dir.resolve("test.dict.dz").writeBytes(StarDictTestArchives.gzip("hello".toByteArray()))
        StarDictPackIndex.build(dir, 1024)
        val index = StarDictPackIndex(dir)
        assertEquals("hello", index.lookup("BONJOUR")?.definition)
        assertEquals("bonjour", index.lookup("salut")?.headword)
        assertNull(index.lookup("absent"))
    }
}
