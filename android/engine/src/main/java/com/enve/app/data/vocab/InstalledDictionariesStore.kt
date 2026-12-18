package com.enve.app.data.vocab

import android.content.Context
import com.enve.core.data.local.DEFAULT_ADULT_PROFILE_ID
import com.enve.core.data.local.ProfileStorageLocations
import android.net.Uri
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class InstalledDictionariesStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val locations: ProfileStorageLocations = ProfileStorageLocations.forProfile(context, DEFAULT_ADULT_PROFILE_ID),
) {

    data class InstalledDictionary(
        val slug: String,
        val displayName: String,
        val wordCount: Int,
        val folder: File,
    )

    private val rootDir: File = File(locations.filesDirectory, "StarDict").apply { mkdirs() }
    private val cache = java.util.concurrent.ConcurrentHashMap<String, StarDictDictionary>()
    private val packs = java.util.concurrent.ConcurrentHashMap<String, StarDictPackIndex>()
    private val stagingRoot: File = File(locations.filesDirectory, "StarDictStaging")
    private val packDownloader by lazy {
        StarDictPackDownloader(
            OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
        )
    }

    private val _dictionaries = MutableStateFlow<List<InstalledDictionary>>(emptyList())
    val dictionaries: StateFlow<List<InstalledDictionary>> = _dictionaries.asStateFlow()

    init { refresh() }

    fun refresh() {
        _dictionaries.value = scan()
    }

    private fun index(entry: InstalledDictionary): StarDictPackIndex? {
        packs[entry.slug]?.let { return it }
        if (!entry.folder.resolve("lookup").isFile) return null
        return try {
            packs.computeIfAbsent(entry.slug) { StarDictPackIndex(entry.folder) }
        } catch (_: java.io.IOException) {
            null
        }
    }

    fun contains(word: String): Boolean = _dictionaries.value.any { entry ->
        val pack = index(entry)
        if (pack != null) pack.find(word) != null else load(entry.slug)?.lookupFuzzy(word)?.isNotEmpty() == true
    }

    fun lookup(word: String): StarDictDictionary.Definition? {
        for (entry in _dictionaries.value) {
            val pack = index(entry)
            if (pack != null) {
                pack.lookup(word)?.let { return it }
                continue
            }
            val dict = load(entry.slug) ?: continue
            val hits = dict.lookupFuzzy(word)
            hits.firstOrNull()?.let { return it }
        }
        return null
    }

    fun delete(slug: String) {
        val target = File(rootDir, slug)
        if (target.exists()) target.deleteRecursively()
        packs.remove(slug)
        cache.remove(slug)
        refresh()
    }

    fun installFromFolder(folderUri: Uri): InstalledDictionary {
        val tree = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, folderUri)
            ?: throw InstallException("Could not open selected folder")
        val files = tree.listFiles().filter { it.isFile }
        val ifo = files.firstOrNull { (it.name ?: "").lowercase().endsWith(".ifo") }
            ?: throw InstallException("No .ifo file found in the selected folder.")

        val slug = freshSlug(preferred = (ifo.name ?: "dictionary").substringBeforeLast('.'))
        val dest = File(rootDir, slug).apply { mkdirs() }

        try {
            for (entry in files) {
                val name = entry.name ?: continue
                val lower = name.lowercase()
                val isRelevant = lower.endsWith(".ifo") || lower.endsWith(".idx") ||
                    lower.endsWith(".dict") || lower.endsWith(".dict.dz") ||
                    lower.endsWith(".dz") || lower.endsWith(".syn")
                if (!isRelevant) continue
                val outFile = File(dest, name)
                context.contentResolver.openInputStream(entry.uri)?.use { input ->
                    outFile.outputStream().use { output -> input.copyTo(output) }
                } ?: throw InstallException("Could not read \"$name\".")
            }
        } catch (e: Exception) {
            dest.deleteRecursively()
            throw e
        }

        Log.i(TAG, "Installed StarDict dictionary: $slug")
        refresh()
        return _dictionaries.value.firstOrNull { it.slug == slug }
            ?: throw InstallException("Files were copied but the dictionary metadata could not be read.")
    }

    suspend fun installPack(pack: StarDictPack, onProgress: (Float) -> Unit): InstalledDictionary =
        withContext(Dispatchers.IO) {
            if (File(rootDir, pack.slug).exists()) throw InstallException("This dictionary is already installed.")
            val staging = File(stagingRoot, java.util.UUID.randomUUID().toString())
            val unpacked = File(staging, "unpacked").apply { mkdirs() }
            try {
                val archive = File(staging, "pack.tar.gz")
                packDownloader.download(
                    url = pack.url,
                    expectedSha256 = pack.sha256,
                    maxBytes = pack.maxDownloadBytes,
                    approximateBytes = pack.approximateBytes,
                    destination = archive,
                    onProgress = onProgress,
                )
                StarDictArchiveExtractor.extractTarGz(archive, unpacked, pack.maxUnpackedBytes)
                StarDictPackIndex.build(unpacked, pack.maxUnpackedBytes)
                ensureActive()
                val target = File(rootDir, pack.slug)
                if (!unpacked.renameTo(target)) {
                    throw InstallException("Couldn't save the dictionary.")
                }
                refresh()
                Log.i(TAG, "Installed StarDict pack: ${pack.slug}")
                _dictionaries.value.firstOrNull { it.slug == pack.slug }
                    ?: throw InstallException("The dictionary was saved but couldn't be read.")
            } finally {
                staging.deleteRecursively()
            }
        }

    class InstallException(message: String) : Exception(message)

    private fun load(slug: String): StarDictDictionary? {
        cache[slug]?.let { return it }
        val folder = File(rootDir, slug)
        val ifo = folder.listFiles()?.firstOrNull { it.name.lowercase().endsWith(".ifo") } ?: return null
        val dict = StarDictDictionary(ifo)
        try {
            dict.load()
        } catch (e: Exception) {
            Log.w(TAG, "StarDict load failed for $slug: ${e.message}")
            return null
        }
        cache[slug] = dict
        return dict
    }

    private fun scan(): List<InstalledDictionary> {
        val subdirs = rootDir.listFiles()?.filter { it.isDirectory } ?: emptyList()
        return subdirs.mapNotNull { folder ->
            val ifo = folder.listFiles()?.firstOrNull { it.name.lowercase().endsWith(".ifo") }
                ?: return@mapNotNull null
            val info = try {
                ifo.useLines { lines -> lines.take(100).associate { it.substringBefore('=') to it.substringAfter('=').trim() } }
            } catch (_: java.io.IOException) { return@mapNotNull null }
            InstalledDictionary(
                slug = folder.name,
                displayName = info["bookname"] ?: ifo.nameWithoutExtension,
                wordCount = info["wordcount"]?.toIntOrNull() ?: 0,
                folder = folder,
            )
        }.sortedBy { it.displayName.lowercase() }
    }

    private fun freshSlug(preferred: String): String {
        val sanitized = preferred.lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.isNotEmpty() }
            .joinToString("-")
        val base = sanitized.ifEmpty { "dictionary" }
        var candidate = base
        var n = 1
        while (File(rootDir, candidate).exists()) {
            n++
            candidate = "$base-$n"
        }
        return candidate
    }

    companion object { private const val TAG = "InstalledDictionaries" }
}
