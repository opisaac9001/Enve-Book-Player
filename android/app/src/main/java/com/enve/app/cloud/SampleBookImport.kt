package com.enve.app.cloud

import android.content.Context
import com.enve.app.data.fileimport.ImportFile
import com.enve.app.data.fileimport.ImportItem
import com.enve.app.profiles.ProfileRuntimeComponent
import com.enve.core.data.model.Book
import java.io.InputStream

internal object SampleBookImport {
    const val ASSET_NAME = "EnveSampleBook.epub"
    private const val IDENTITY = "enve-bundled-sample-book"

    fun item(open: () -> InputStream): ImportItem.Document =
        ImportItem.Document(ImportFile(ASSET_NAME, sizeBytes = 0L, identity = IDENTITY, open = open))

    suspend fun import(context: Context, component: ProfileRuntimeComponent): Book {
        val assets = context.applicationContext.assets
        return component.completedFileImporter().import(item { assets.open(ASSET_NAME) })
    }
}
