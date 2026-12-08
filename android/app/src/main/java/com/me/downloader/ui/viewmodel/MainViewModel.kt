package com.me.downloader.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.me.downloader.AppContainer
import com.me.downloader.BuildConfig
import com.me.downloader.data.extractor.UrlValidator
import com.me.downloader.domain.model.AppSettings
import com.me.downloader.domain.model.DownloadTask
import com.me.downloader.domain.model.StorageLocation
import com.me.downloader.domain.model.StreamOption
import com.me.downloader.domain.model.ThemeMode
import com.me.downloader.domain.model.VideoMetadata
import com.me.downloader.domain.repository.ExtractionResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MainUiState(
    val urlInput: String = "",
    val clipboardCandidateUrl: String? = null,
    val isAnalyzing: Boolean = false,
    val analysisError: String? = null,
    val analyzedMetadata: VideoMetadata? = null,
    val duplicateNotice: String? = null
)

class MainViewModel(private val container: AppContainer) : ViewModel() {

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    val recentDownloads: StateFlow<List<DownloadTask>> = container.downloadRepository
        .observeRecentDownloads(5)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allDownloads: StateFlow<List<DownloadTask>> = container.downloadRepository
        .observeAllDownloads()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val settings: StateFlow<AppSettings> = container.settingsRepository
        .settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    private var lastAnalyzedCanonical: String? = null
    private var lastIgnoredClipboardUrl: String? = null
    private var lastIgnoredClipTimestamp: Long = 0L
    private var lastSeenClipTimestamp: Long = 0L

    fun onUrlInputChanged(value: String) {
        _uiState.update { it.copy(urlInput = value, analysisError = null, duplicateNotice = null) }
    }

    fun onClipboardTextChecked(rawClipboard: String?, clipTimestamp: Long = 0L) {
        val candidate = UrlValidator.extractFirstHttpUrl(rawClipboard) ?: return
        if (!UrlValidator.isValidSupportedUrl(candidate)) return
        val canonical = UrlValidator.canonicalize(candidate)
        lastSeenClipTimestamp = clipTimestamp
        // A dismissed link is offered again if the user copies it again (new clip timestamp).
        val ignoredBefore = canonical == lastIgnoredClipboardUrl && clipTimestamp == lastIgnoredClipTimestamp
        if (ignoredBefore || canonical == UrlValidator.canonicalize(_uiState.value.urlInput)) {
            return
        }
        _uiState.update { it.copy(clipboardCandidateUrl = candidate) }
    }

    fun dismissClipboardBanner() {
        val current = _uiState.value.clipboardCandidateUrl
        if (current != null) {
            lastIgnoredClipboardUrl = UrlValidator.canonicalize(current)
            lastIgnoredClipTimestamp = lastSeenClipTimestamp
        }
        _uiState.update { it.copy(clipboardCandidateUrl = null) }
    }

    fun acceptClipboardUrl() {
        val candidate = _uiState.value.clipboardCandidateUrl ?: return
        _uiState.update { it.copy(urlInput = candidate, clipboardCandidateUrl = null) }
        analyzeUrl(candidate)
    }

    fun analyzeCurrentUrl() {
        analyzeUrl(_uiState.value.urlInput)
    }

    fun analyzeUrl(rawUrl: String, onSuccessNavigate: (() -> Unit)? = null) {
        val clean = UrlValidator.extractFirstHttpUrl(rawUrl) ?: rawUrl.trim()
        if (clean.isBlank()) {
            _uiState.update { it.copy(analysisError = "Please enter a video URL.") }
            return
        }

        val canonical = UrlValidator.canonicalize(clean)
        val existingMeta = _uiState.value.analyzedMetadata
        if (existingMeta != null && existingMeta.canonicalUrl == canonical && lastAnalyzedCanonical == canonical) {
            onSuccessNavigate?.invoke()
            return
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    urlInput = clean,
                    isAnalyzing = true,
                    analysisError = null,
                    duplicateNotice = null
                )
            }

            if (container.downloadRepository.hasActiveOrQueuedUrl(canonical)) {
                _uiState.update {
                    it.copy(duplicateNotice = "This URL is already active in your download queue.")
                }
            }

            when (val result = container.extractorRepository.analyzeUrl(clean)) {
                is ExtractionResult.Success -> {
                    lastAnalyzedCanonical = result.metadata.canonicalUrl
                    _uiState.update {
                        it.copy(
                            isAnalyzing = false,
                            analyzedMetadata = result.metadata,
                            analysisError = null
                        )
                    }
                    onSuccessNavigate?.invoke()
                }
                is ExtractionResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isAnalyzing = false,
                            analysisError = result.reason
                        )
                    }
                }
            }
        }
    }

    fun clearAnalyzedPreview() {
        _uiState.update { it.copy(analyzedMetadata = null) }
    }

    fun enqueueDownload(metadata: VideoMetadata, option: StreamOption, onEnqueued: () -> Unit) {
        if (option.requiresTranscodeToMp3 && !BuildConfig.IS_FULL_EDITION) {
            _uiState.update {
                it.copy(analysisError = "MP3 conversion requires MyDownloader Full Edition (FFmpeg).")
            }
            return
        }
        viewModelScope.launch {
            container.downloadRepository.enqueueDownload(metadata, option)
            onEnqueued()
        }
    }

    fun pauseDownload(taskId: String) = viewModelScope.launch { container.downloadRepository.pauseDownload(taskId) }
    fun resumeDownload(taskId: String) = viewModelScope.launch { container.downloadRepository.resumeDownload(taskId) }
    fun cancelDownload(taskId: String) = viewModelScope.launch { container.downloadRepository.cancelDownload(taskId) }
    fun retryDownload(taskId: String) = viewModelScope.launch { container.downloadRepository.retryDownload(taskId) }
    fun removeDownload(taskId: String) = viewModelScope.launch { container.downloadRepository.removeDownload(taskId) }

    fun setDefaultQuality(q: String) = viewModelScope.launch { container.settingsRepository.setDefaultQuality(q) }
    fun setMaxConcurrent(n: Int) = viewModelScope.launch { container.settingsRepository.setMaxConcurrentDownloads(n) }
    fun setStorageLocation(loc: StorageLocation) = viewModelScope.launch { container.settingsRepository.setStorageLocation(loc) }
    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch { container.settingsRepository.setThemeMode(mode) }
    fun setLanguage(code: String) = viewModelScope.launch { container.settingsRepository.setLanguageCode(code) }
    fun clearCache() = viewModelScope.launch { container.extractorRepository.clearCache() }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = MainViewModel(container) as T
    }
}
