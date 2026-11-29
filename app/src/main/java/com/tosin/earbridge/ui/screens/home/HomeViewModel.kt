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
import com.tosin.earbridge.data.model.Utterance
import com.tosin.earbridge.di.AppContainer
import com.tosin.earbridge.di.SessionController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

sealed interface ReplyState {
    object Idle : ReplyState
    data class Listening(val partialText: String = "") : ReplyState
    data class Speaking(val translatedText: String = "") : ReplyState
}

class HomeViewModel(
    val container: AppContainer
) : ViewModel() {
    private val tag = "HomeViewModel"

    private val _srcLanguage = MutableStateFlow<SupportedLanguage>(LanguageCatalog.findByCode("fr"))
    val srcLanguage: StateFlow<SupportedLanguage> = _srcLanguage.asStateFlow()

    private val _tgtLanguage = MutableStateFlow<SupportedLanguage>(LanguageCatalog.findByCode("en"))
    val tgtLanguage: StateFlow<SupportedLanguage> = _tgtLanguage.asStateFlow()

    private val _replyState = MutableStateFlow<ReplyState>(ReplyState.Idle)
    val replyState: StateFlow<ReplyState> = _replyState.asStateFlow()

    private val _isPrivateMode = MutableStateFlow(false)
    val isPrivateMode: StateFlow<Boolean> = _isPrivateMode.asStateFlow()

    val privacyGuardEnabled: StateFlow<Boolean> = container.userPreferencesRepository.settingsFlow
        .map { it.privacyGuardEnabled }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    fun togglePrivacyGuard(enabled: Boolean) {
        viewModelScope.launch {
            container.userPreferencesRepository.updatePrivacyGuard(enabled)
        }
    }

    val currentSessionLines = mutableStateListOf<TranslationLine>()

    private var currentSessionId = UUID.randomUUID().toString()
    private var isLanguageInitializedFromSettings = false
    private var wasListeningBeforeReply = false

    private val translationMutex = Mutex()

    init {
        container.sessionController = object : SessionController {
            override fun stopAndSaveSession() {
                this@HomeViewModel.stopAndSaveSession()
            }
        }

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

        // Collect speechEngine.finalUtterance stamped with its mode
        viewModelScope.launch {
            container.speechEngine.finalUtterance.collect { utterance ->
                if (utterance.text.isBlank()) return@collect
                processUtterance(utterance)
            }
        }

        // Update reply state partial text when in listening mode
        viewModelScope.launch {
            container.speechEngine.partialText.collect { partial ->
                if (_replyState.value is ReplyState.Listening) {
                    _replyState.value = ReplyState.Listening(partial)
                }
            }
        }

        // Hook into VoiceOut reply playback completion
        container.voiceOut.onReplyPlaybackDone = {
            viewModelScope.launch {
                val lastReplyIndex = currentSessionLines.indexOfLast { it.direction == MessageDirection.REPLY }
                if (lastReplyIndex != -1) {
                    val current = currentSessionLines[lastReplyIndex]
                    currentSessionLines[lastReplyIndex] = current.copy(isSpokenAloud = true)
                }
                if (_replyState.value is ReplyState.Speaking) {
                    _replyState.value = ReplyState.Idle
                    if (wasListeningBeforeReply) {
                        val srcLang = _srcLanguage.value.code
                        container.speechEngine.startListening(srcLang, MessageDirection.LISTEN)
                    }
                }
            }
        }
    }

    private suspend fun processUtterance(utterance: Utterance) {
        translationMutex.withLock {
            try {
                val isReply = (utterance.direction == MessageDirection.REPLY)
                val src = if (isReply) _tgtLanguage.value else _srcLanguage.value
                val tgt = if (isReply) _srcLanguage.value else _tgtLanguage.value
                val direction = utterance.direction

                val recentContext = currentSessionLines.takeLast(2).map { it.original }
                val settings = container.userPreferencesRepository.settingsFlow.first()

                // Private mode (on-device only override)
                val effectiveOverride = if (_isPrivateMode.value) {
                    "private_mode_on_device"
                } else {
                    settings.routingPolicyOverride
                }

                val result = container.translationRouter.translate(
                    text = utterance.text,
                    srcLangCode = src.code,
                    srcLangName = src.name,
                    tgtLangCode = tgt.code,
                    tgtLangName = tgt.name,
                    recentContext = recentContext,
                    localPolicyOverride = effectiveOverride,
                    privacyGuardEnabled = settings.privacyGuardEnabled
                )

                // If input was noise / not a real utterance, Gemini output is <SKIP>. Drop it without adding line or speaking.
                if (result.translatedText.trim() == "<SKIP>") {
                    Log.i(tag, "Received <SKIP> token from translator. Dropping line.")
                    if (isReply) {
                        _replyState.value = ReplyState.Idle
                        if (wasListeningBeforeReply) {
                            container.speechEngine.startListening(_srcLanguage.value.code, MessageDirection.LISTEN)
                        }
                    }
                    return@withLock
                }

                val hasVoice = container.voiceOut.hasVoice(tgt.code)
                val voiceNoticeText = if (!hasVoice) {
                    "No ${tgt.name} voice on this phone — showing text"
                } else null

                val line = TranslationLine(
                    direction = direction,
                    original = utterance.text,
                    translated = result.translatedText,
                    srcLang = src.code,
                    tgtLang = tgt.code,
                    inferenceSource = result.source,
                    latencyMs = result.latencyMs,
                    routeReason = result.reason,
                    isOffline = result.isOffline,
                    translationError = result.error,
                    voiceNotice = voiceNoticeText,
                    isSpokenAloud = false
                )
                currentSessionLines.add(line)

                // Speak immediately before any remote persistence
                if (result.error == null) {
                    if (isReply) {
                        if (!hasVoice) {
                            _replyState.value = ReplyState.Idle
                            if (wasListeningBeforeReply) {
                                container.speechEngine.startListening(_srcLanguage.value.code, MessageDirection.LISTEN)
                            }
                        } else {
                            _replyState.value = ReplyState.Speaking(result.translatedText)
                            container.voiceOut.speakReplyAloud(result.translatedText, tgt.code)
                        }
                    } else {
                        container.voiceOut.speakListen(result.translatedText, tgt.code)
                    }
                } else {
                    Log.w(tag, "Translation failed on utterance: ${result.error}")
                    if (isReply) {
                        _replyState.value = ReplyState.Idle
                        if (wasListeningBeforeReply) {
                            container.speechEngine.startListening(_srcLanguage.value.code, MessageDirection.LISTEN)
                        }
                    }
                }

                // Persist line to Firestore in background outside the mutex
                val sid = currentSessionId
                viewModelScope.launch {
                    container.historyRepository.addLineToSession(sid, line)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                Log.e(tag, "Error processing utterance: ${t.message}", t)
                if (utterance.direction == MessageDirection.REPLY) {
                    _replyState.value = ReplyState.Idle
                    if (wasListeningBeforeReply) {
                        container.speechEngine.startListening(_srcLanguage.value.code, MessageDirection.LISTEN)
                    }
                }
            }
        }
    }

    fun stopAndSaveSession() {
        container.speechEngine.stopListening()
        // Reset reply state immediately
        _replyState.value = ReplyState.Idle
        wasListeningBeforeReply = false

        // Save session in separate launch with snapshot of lines
        if (currentSessionLines.isNotEmpty()) {
            val linesSnapshot = currentSessionLines.toList()
            val sid = currentSessionId
            val src = _srcLanguage.value
            val tgt = _tgtLanguage.value
            viewModelScope.launch {
                val session = TranslationSession(
                    id = sid,
                    createdAt = System.currentTimeMillis(),
                    srcLang = src.code,
                    tgtLang = tgt.code,
                    title = "${src.name} → ${tgt.name}",
                    deviceLines = linesSnapshot.count { it.inferenceSource == HybridSource.ON_DEVICE },
                    cloudLines = linesSnapshot.count { it.inferenceSource == HybridSource.IN_CLOUD },
                    lines = linesSnapshot
                )
                container.historyRepository.saveSession(session)
            }
        }
        currentSessionLines.clear()
        currentSessionId = UUID.randomUUID().toString()
    }

    fun onStartStopClicked(hasPermission: Boolean) {
        val isListening = container.speechEngine.isListening.value
        if (isListening || _replyState.value !is ReplyState.Idle) {
            stopAndSaveSession()
        } else {
            if (hasPermission) {
                container.speechEngine.startListening(_srcLanguage.value.code, MessageDirection.LISTEN)
            }
        }
    }

    fun onReplyClicked(hasPermission: Boolean) {
        if (!hasPermission) return
        if (_replyState.value !is ReplyState.Idle) return

        wasListeningBeforeReply = container.speechEngine.isListening.value
        // Cancel listen session
        container.speechEngine.stopListening()
        _replyState.value = ReplyState.Listening()

        // Start single-shot recognition in tgtLanguage with a 6 s max
        val myLang = _tgtLanguage.value.code
        container.speechEngine.startListening(
            languageCode = myLang,
            direction = MessageDirection.REPLY,
            isOneShot = true,
            timeoutMs = 6000L
        )
    }

    fun onCancelReply() {
        if (_replyState.value is ReplyState.Idle) return
        container.speechEngine.stopListening()
        _replyState.value = ReplyState.Idle
        if (wasListeningBeforeReply) {
            container.speechEngine.startListening(_srcLanguage.value.code, MessageDirection.LISTEN)
        }
    }

    fun onSwapLanguages() {
        val oldSrc = _srcLanguage.value
        val oldTgt = _tgtLanguage.value
        _srcLanguage.value = oldTgt
        _tgtLanguage.value = oldSrc

        if (container.speechEngine.isListening.value && _replyState.value is ReplyState.Idle) {
            // Swap: listen mode uses the new src
            container.speechEngine.startListening(oldTgt.code, MessageDirection.LISTEN)
        }
    }

    fun setSrcLanguage(lang: SupportedLanguage) {
        _srcLanguage.value = lang
        if (container.speechEngine.isListening.value && _replyState.value is ReplyState.Idle) {
            container.speechEngine.startListening(lang.code, MessageDirection.LISTEN)
        }
    }

    fun setTgtLanguage(lang: SupportedLanguage) {
        _tgtLanguage.value = lang
    }

    fun togglePrivateMode() {
        _isPrivateMode.value = !_isPrivateMode.value
    }

    fun retryListening() {
        if (_replyState.value is ReplyState.Listening) {
            container.speechEngine.startListening(_tgtLanguage.value.code, MessageDirection.REPLY, isOneShot = true, timeoutMs = 6000L)
        } else {
            container.speechEngine.startListening(_srcLanguage.value.code, MessageDirection.LISTEN)
        }
    }

    override fun onCleared() {
        super.onCleared()
        if (container.sessionController != null) {
            container.sessionController = null
        }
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
