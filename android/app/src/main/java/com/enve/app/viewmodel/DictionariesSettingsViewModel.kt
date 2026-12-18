package com.enve.app.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.app.data.vocab.InstalledDictionariesStore
import com.enve.app.data.vocab.StarDictPack
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DictionariesSettingsViewModel @Inject constructor(
    private val store: InstalledDictionariesStore,
) : ViewModel() {

    sealed interface PackStatus {
        data class Downloading(val progress: Float) : PackStatus
        data class Failed(val message: String) : PackStatus
    }

    val dictionaries: StateFlow<List<InstalledDictionariesStore.InstalledDictionary>> = store.dictionaries

    private val _packStatus = MutableStateFlow<Map<StarDictPack, PackStatus>>(emptyMap())
    val packStatus: StateFlow<Map<StarDictPack, PackStatus>> = _packStatus.asStateFlow()

    private val packJobs = mutableMapOf<StarDictPack, Job>()

    fun installFromFolder(folderUri: Uri): InstalledDictionariesStore.InstalledDictionary =
        store.installFromFolder(folderUri)

    fun delete(slug: String) = store.delete(slug)

    fun downloadPack(pack: StarDictPack) {
        if (pack in packJobs) return
        setStatus(pack, PackStatus.Downloading(0f))
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                store.installPack(pack) { progress -> setStatus(pack, PackStatus.Downloading(progress)) }
                setStatus(pack, null)
            } catch (e: CancellationException) {
                setStatus(pack, null)
                throw e
            } catch (e: InstalledDictionariesStore.InstallException) {
                setStatus(pack, PackStatus.Failed(e.message ?: DOWNLOAD_FAILED))
            } catch (e: Exception) {
                setStatus(pack, PackStatus.Failed(DOWNLOAD_FAILED))
            } finally {
                packJobs.remove(pack)
            }
        }
        packJobs[pack] = job
        job.start()
    }

    fun cancelPack(pack: StarDictPack) {
        packJobs[pack]?.cancel()
    }

    private fun setStatus(pack: StarDictPack, status: PackStatus?) {
        _packStatus.update { current -> if (status == null) current - pack else current + (pack to status) }
    }

    private companion object {
        const val DOWNLOAD_FAILED = "Couldn't download the dictionary. Check your connection and try again."
    }
}
