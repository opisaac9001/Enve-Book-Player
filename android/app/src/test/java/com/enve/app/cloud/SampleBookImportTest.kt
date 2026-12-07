package com.enve.app.cloud

import com.enve.app.data.fileimport.ImportFile
import com.enve.app.data.fileimport.ImportItem
import com.enve.app.data.fileimport.ImportPlanner
import com.enve.app.data.fileimport.ImportedFileKind
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SampleBookImportTest {
    @Test
    fun repeatedImportsResolveToTheSameLocalBook() {
        val first = SampleBookImport.item { ByteArrayInputStream(byteArrayOf(1)) }
        val second = SampleBookImport.item { ByteArrayInputStream(byteArrayOf(2, 3)) }

        assertEquals(ImportPlanner.bookId(first), ImportPlanner.bookId(second))
        assertEquals(ImportedFileKind.EBOOK, first.file.kind)
        assertEquals(SampleBookImport.ASSET_NAME, first.file.name)
    }

    @Test
    fun sampleDoesNotShareAnIdWithAPickedFileOfTheSameName() {
        val sample = SampleBookImport.item { ByteArrayInputStream(byteArrayOf(1)) }
        val picked = ImportItem.Document(
            ImportFile(SampleBookImport.ASSET_NAME, 0L, identity = null) { ByteArrayInputStream(byteArrayOf(1)) },
        )

        assertNotEquals(ImportPlanner.bookId(sample), ImportPlanner.bookId(picked))
    }
}
