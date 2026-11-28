package com.tosin.earbridge.ui.screens.home

import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.tosin.earbridge.data.model.HybridSource
import com.tosin.earbridge.data.model.LanguageCatalog
import com.tosin.earbridge.data.model.MessageDirection
import com.tosin.earbridge.data.model.SupportedLanguage
import com.tosin.earbridge.data.model.TranslationLine
import com.tosin.earbridge.data.model.TranslationSession
import com.tosin.earbridge.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

class HomeViewModel(
    val container: AppContainer
) : ViewModel() {
    private val tag = "HomeViewModel"

    private val _srcLanguage = MutableStateFlow<SupportedLanguage>(LanguageCatalog.findByCode("fr"))
    val srcLanguage: StateFlow<SupportedLanguage> = _srcLanguage.asStateFlow()

    private val _tgtLanguage = MutableStateFlow<SupportedLanguage>(LanguageCatalog.findByCode("en"))
    val tgtLanguage: StateFlow<SupportedLanguage> = _tgtLanguage.asStateFlow()

    private val _isReplyingMode = MutableStateFlow(false)
    val isReplyingMode: StateFlow<Boolean> = _isReplyingMode.asStateFlow()

    val currentSessionLines = mutableStateListOf<TranslationLine>()

    private var currentSessionId = UUID.randomUUID().toString()
    private var isLanguageInitializedFromSettings = false

    private val translationMutex = Mutex()

    init {
        // Initialize languages from settings once (first emission)
        viewModelScope.launch {
            container.userPreferencesRepository.settingsFlow.collect { settings ->
                if (!isLanguageInitializedFromSettings) {
                    isLanguageInitializedFromSettings = true
                    _srcLanguage.value = LanguageCatalog.findByCode(settings.defaultSrcLang)
                    _tgtLanguage.value = LanguageCatalog.findByCode(settings.defaultTgtLang)
                }
            }
        }

        // Collect speechEngine.finalUtterance in viewModelScope
        viewModelScope.launch {
            container.speechEngine.finalUtterance.collect { utterance ->
                if (utterance.isBlank()) return@collect
                processUtterance(utterance)
            }
        }
    }

    private suspend fun processUtterance(utterance: String) {
        translationMutex.withLock {
            try {
                val replying = _isReplyingMode.value
                val src = if (replying) _tgtLanguage.value else _srcLanguage.value
                val tgt = if (replying) _srcLanguage.value else _tgtLanguage.value
                val direction = if (replying) MessageDirection.REPLY else MessageDirection.LISTEN

                val recentContext = currentSessionLines.takeLast(2).map { it.original }
                val settings = container.userPreferencesRepository.settingsFlow.first()

                val result = container.translationRouter.translate(
                    text = utterance,
                    srcLangCode = src.code,
                    srcLangName = src.name,
                    tgtLangCode = tgt.code,
                    tgtLangName = tgt.name,
                    recentContext = recentContext,
                    localPolicyOverride = settings.routingPolicyOverride
                )

                val line = TranslationLine(
                    direction = direction,
                    original = utterance,
                    translated = result.translatedText,
                    srcLang = src.code,
                    tgtLang = tgt.code,
                    inferenceSource = result.source,
                    latencyMs = result.latencyMs,
                    routeReason = result.reason,
                    isOffline = result.isOffline,
                    translationError = result.error
                )
                currentSessionLines.add(line)

                // Persist line to Firestore
                container.historyRepository.addLineToSession(currentSessionId, line)

                // If translation failed, do NOT speak untranslated text with TTS
                if (result.error == null) {
                    if (replying) {
                        container.voiceOut.speakReplyAloud(result.translatedText, tgt.code)
                    } else {
                        container.voiceOut.speakListen(result.translatedText, tgt.code)
                    }
                } else {
                    Log.w(tag, "Translation failed on utterance: ${result.error}")
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                Log.e(tag, "Error processing utterance: ${t.message}", t)
            }
        }
    }

    fun onStartStopClicked(hasPermission: Boolean) {
        val isListening = container.speechEngine.isListening.value
        if (isListening) {
            container.speechEngine.stopListening()

            if (currentSessionLines.isNotEmpty()) {
                viewModelScope.launch {
                    val session = TranslationSession(
                        id = currentSessionId,
                        createdAt = System.currentTimeMillis(),
                        srcLang = _srcLanguage.value.code,
                        tgtLang = _tgtLanguage.value.code,
                        title = "${_srcLanguage.value.name} → ${_tgtLanguage.value.name}",
                        deviceLines = currentSessionLines.count { it.inferenceSource == HybridSource.ON_DEVICE },
                        cloudLines = currentSessionLines.count { it.inferenceSource == HybridSource.IN_CLOUD },
                        lines = currentSessionLines.toList()
                    )
                    container.historyRepository.saveSession(session)

                    // Clear transcript, start new session id, reset isReplyingMode
                    currentSessionLines.clear()
                    currentSessionId = UUID.randomUUID().toString()
                    _isReplyingMode.value = false
                }
            } else {
                currentSessionLines.clear()
                currentSessionId = UUID.randomUUID().toString()
                _isReplyingMode.value = false
            }
        } else {
            if (hasPermission) {
                val langToListen = if (_isReplyingMode.value) _tgtLanguage.value.code else _srcLanguage.value.code
                container.speechEngine.startListening(langToListen)
            }
        }
    }

    fun onSwapLanguages() {
        val oldSrc = _srcLanguage.value
        val oldTgt = _tgtLanguage.value
        _srcLanguage.value = oldTgt
        _tgtLanguage.value = oldSrc

        if (container.speechEngine.isListening.value) {
            // Swap: reply mode -> tgt, listen mode -> the NEW src
            val langToListen = if (_isReplyingMode.value) oldSrc.code else oldTgt.code
            container.speechEngine.startListening(langToListen)
        }
    }

    fun onReplyAloudClicked() {
        val isListening = container.speechEngine.isListening.value
        val newReplying = !_isReplyingMode.value
        _isReplyingMode.value = newReplying

        if (!isListening) {
            // If not currently listening, only toggle mode; do NOT start mic
            return
        }

        // If listening, restart with the right language
        val langToListen = if (newReplying) _tgtLanguage.value.code else _srcLanguage.value.code
        container.speechEngine.startListening(langToListen)
    }

    fun setSrcLanguage(lang: SupportedLanguage) {
        _srcLanguage.value = lang
        if (container.speechEngine.isListening.value && !_isReplyingMode.value) {
            container.speechEngine.startListening(lang.code)
        }
    }

    fun setTgtLanguage(lang: SupportedLanguage) {
        _tgtLanguage.value = lang
        if (container.speechEngine.isListening.value && _isReplyingMode.value) {
            container.speechEngine.startListening(lang.code)
        }
    }

    fun retryListening() {
        val langToListen = if (_isReplyingMode.value) _tgtLanguage.value.code else _srcLanguage.value.code
        container.speechEngine.startListening(langToListen)
    }
}

class HomeViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(HomeViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return HomeViewModel(container) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
