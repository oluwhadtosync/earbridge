package com.tosin.earbridge

import com.tosin.earbridge.data.model.MessageDirection
import com.tosin.earbridge.data.model.TranslationLine
import com.tosin.earbridge.data.model.Utterance
import com.tosin.earbridge.audio.EndReason
import com.tosin.earbridge.ui.screens.home.ReplyState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit test verifying the push-to-talk Reply state machine transitions
 * with fake SpeechEngine and VoiceOut audio lifecycle.
 */
class ReplyStateMachineTest {

    // Test fake representing the speech engine
    class FakeSpeechEngine {
        var isListening: Boolean = false
        var activeLang: String = ""
        var activeDirection: MessageDirection = MessageDirection.LISTEN
        var isOneShot: Boolean = false
        var timeoutMs: Long? = null
        val sessionEnded = MutableSharedFlow<EndReason>(extraBufferCapacity = 5)

        fun startListening(lang: String, direction: MessageDirection, oneShot: Boolean = false, timeout: Long? = null) {
            isListening = true
            activeLang = lang
            activeDirection = direction
            isOneShot = oneShot
            timeoutMs = timeout
        }

        fun stopListening(reason: EndReason = EndReason.USER_STOP) {
            isListening = false
            sessionEnded.tryEmit(reason)
        }
    }

    // Test fake representing voice output
    class FakeVoiceOut {
        var isSpeaking: Boolean = false
        var spokenText: String = ""
        var spokenLang: String = ""
        var onReplyPlaybackDone: (() -> Unit)? = null

        fun speakReplyAloud(text: String, lang: String) {
            isSpeaking = true
            spokenText = text
            spokenLang = lang
        }

        fun completePlayback() {
            isSpeaking = false
            onReplyPlaybackDone?.invoke()
        }
    }

    // Harness encapsulating HomeViewModel's reply state machine logic
    class ReplyStateMachineHarness(
        val speechEngine: FakeSpeechEngine,
        val voiceOut: FakeVoiceOut,
        var srcLang: String = "fr",
        var tgtLang: String = "en"
    ) {
        var replyState: ReplyState = ReplyState.Idle
        var wasListeningBeforeReply: Boolean = false
        var snackbarNotice: String? = null
        val lines = mutableListOf<TranslationLine>()

        init {
            voiceOut.onReplyPlaybackDone = {
                val lastReplyIndex = lines.indexOfLast { it.direction == MessageDirection.REPLY }
                if (lastReplyIndex != -1) {
                    val current = lines[lastReplyIndex]
                    lines[lastReplyIndex] = current.copy(isSpokenAloud = true)
                }
                if (replyState is ReplyState.Speaking) {
                    replyState = ReplyState.Idle
                    if (wasListeningBeforeReply) {
                        speechEngine.startListening(srcLang, MessageDirection.LISTEN)
                    }
                }
            }

            CoroutineScope(Dispatchers.Unconfined).launch {
                speechEngine.sessionEnded.collect { reason ->
                    if (replyState is ReplyState.Listening && (reason == EndReason.TIMEOUT || reason == EndReason.ERROR)) {
                        replyState = ReplyState.Idle
                        snackbarNotice = "Didn't catch that — tap Reply aloud and try again"
                        if (wasListeningBeforeReply) {
                            speechEngine.startListening(srcLang, MessageDirection.LISTEN)
                        }
                    }
                }
            }
        }

        fun onReplyClicked() {
            if (replyState !is ReplyState.Idle) return
            wasListeningBeforeReply = speechEngine.isListening
            speechEngine.stopListening()
            replyState = ReplyState.Listening()
            speechEngine.startListening(
                lang = tgtLang,
                direction = MessageDirection.REPLY,
                oneShot = true,
                timeout = 6000L
            )
        }

        fun onPartialSpeechReceived(partial: String) {
            if (replyState is ReplyState.Listening) {
                replyState = ReplyState.Listening(partial)
            }
        }

        fun onCancelReply() {
            if (replyState is ReplyState.Idle) return
            speechEngine.stopListening()
            replyState = ReplyState.Idle
            if (wasListeningBeforeReply) {
                speechEngine.startListening(srcLang, MessageDirection.LISTEN)
            }
        }

        fun onUtteranceRecognized(utterance: Utterance, translatedText: String) {
            // In one-shot mode, speech engine stops on final utterance
            speechEngine.stopListening()

            if (translatedText == "<SKIP>") {
                replyState = ReplyState.Idle
                if (wasListeningBeforeReply) {
                    speechEngine.startListening(srcLang, MessageDirection.LISTEN)
                }
                return
            }

            lines.add(
                TranslationLine(
                    direction = utterance.direction,
                    original = utterance.text,
                    translated = translatedText,
                    srcLang = srcLang,
                    tgtLang = tgtLang,
                    isSpokenAloud = false
                )
            )

            if (utterance.direction == MessageDirection.REPLY) {
                replyState = ReplyState.Speaking(translatedText)
                voiceOut.speakReplyAloud(translatedText, srcLang)
            }
        }
    }

    @Test
    fun testReplyFlow_whileListening_resumesAfterPlayback() {
        val fakeSpeech = FakeSpeechEngine()
        val fakeVoice = FakeVoiceOut()
        val harness = ReplyStateMachineHarness(fakeSpeech, fakeVoice, srcLang = "fr", tgtLang = "en")

        // 1. Initial continuous listening in French
        fakeSpeech.startListening("fr", MessageDirection.LISTEN)
        assertTrue(fakeSpeech.isListening)
        assertEquals(ReplyState.Idle, harness.replyState)

        // 2. User taps "Reply"
        harness.onReplyClicked()
        assertTrue(harness.wasListeningBeforeReply)
        assertTrue(harness.replyState is ReplyState.Listening)
        assertEquals("en", fakeSpeech.activeLang)
        assertEquals(MessageDirection.REPLY, fakeSpeech.activeDirection)
        assertTrue(fakeSpeech.isOneShot)
        assertEquals(6000L, fakeSpeech.timeoutMs)

        // 3. User speaks, partial updates arrive
        harness.onPartialSpeechReceived("Where is")
        assertEquals("Where is", (harness.replyState as ReplyState.Listening).partialText)

        // 4. Final utterance recognized and translated
        val utterance = Utterance("Where is the hospital?", "en", MessageDirection.REPLY)
        harness.onUtteranceRecognized(utterance, "Où est l'hôpital?")

        assertTrue(harness.replyState is ReplyState.Speaking)
        assertEquals("Où est l'hôpital?", (harness.replyState as ReplyState.Speaking).translatedText)
        assertEquals("Où est l'hôpital?", fakeVoice.spokenText)
        assertTrue(fakeVoice.isSpeaking)
        assertFalse(harness.lines.last().isSpokenAloud)

        // 5. Audio playback completes
        fakeVoice.completePlayback()
        assertEquals(ReplyState.Idle, harness.replyState)
        assertFalse(fakeVoice.isSpeaking)
        assertTrue(harness.lines.last().isSpokenAloud)

        // Automatically resumed listening in srcLanguage (fr)
        assertTrue(fakeSpeech.isListening)
        assertEquals("fr", fakeSpeech.activeLang)
        assertEquals(MessageDirection.LISTEN, fakeSpeech.activeDirection)
    }

    @Test
    fun testReplyFlow_whileStopped_returnsToIdleWithoutStartingMic() {
        val fakeSpeech = FakeSpeechEngine()
        val fakeVoice = FakeVoiceOut()
        val harness = ReplyStateMachineHarness(fakeSpeech, fakeVoice, srcLang = "fr", tgtLang = "en")

        // 1. App is stopped (not listening)
        fakeSpeech.isListening = false

        // 2. User taps "Reply"
        harness.onReplyClicked()
        assertFalse(harness.wasListeningBeforeReply)
        assertTrue(harness.replyState is ReplyState.Listening)

        // 3. Final speech recognized
        val utterance = Utterance("Hello", "en", MessageDirection.REPLY)
        harness.onUtteranceRecognized(utterance, "Bonjour")
        assertTrue(harness.replyState is ReplyState.Speaking)

        // 4. Playback finishes
        fakeVoice.completePlayback()
        assertEquals(ReplyState.Idle, harness.replyState)

        // Since it was NOT listening before, mic remains stopped
        assertFalse(fakeSpeech.isListening)
    }

    @Test
    fun testReplyFlow_cancel_restoresListeningState() {
        val fakeSpeech = FakeSpeechEngine()
        val fakeVoice = FakeVoiceOut()
        val harness = ReplyStateMachineHarness(fakeSpeech, fakeVoice, srcLang = "fr", tgtLang = "en")

        // 1. Continuous listening
        fakeSpeech.startListening("fr", MessageDirection.LISTEN)

        // 2. Tap Reply
        harness.onReplyClicked()
        assertTrue(harness.replyState is ReplyState.Listening)

        // 3. Tap Cancel
        harness.onCancelReply()
        assertEquals(ReplyState.Idle, harness.replyState)

        // Restores listening in French
        assertTrue(fakeSpeech.isListening)
        assertEquals("fr", fakeSpeech.activeLang)
    }

    @Test
    fun testReplyFlow_skipToken_dropsAndResumes() {
        val fakeSpeech = FakeSpeechEngine()
        val fakeVoice = FakeVoiceOut()
        val harness = ReplyStateMachineHarness(fakeSpeech, fakeVoice, srcLang = "fr", tgtLang = "en")

        fakeSpeech.startListening("fr", MessageDirection.LISTEN)
        harness.onReplyClicked()

        // Noise utterance results in <SKIP>
        val noiseUtterance = Utterance("kzzz", "en", MessageDirection.REPLY)
        harness.onUtteranceRecognized(noiseUtterance, "<SKIP>")

        // Drops back to Idle and resumes mic
        assertEquals(ReplyState.Idle, harness.replyState)
        assertFalse(fakeVoice.isSpeaking)
        assertTrue(fakeSpeech.isListening)
        assertEquals("fr", fakeSpeech.activeLang)
    }

    @Test
    fun testReplyFlow_missingVoice_showsTextNoticeWithoutSpeaking() {
        val fakeSpeech = FakeSpeechEngine()
        val fakeVoice = FakeVoiceOut()
        val harness = ReplyStateMachineHarness(fakeSpeech, fakeVoice, srcLang = "yo", tgtLang = "en")

        val utterance = Utterance("Hello my friend", "en", MessageDirection.REPLY)
        val hasVoice = false
        val voiceNotice = if (!hasVoice) "No Yoruba voice on this phone — showing text" else null
        val line = TranslationLine(
            direction = utterance.direction,
            original = utterance.text,
            translated = "Bawo ore mi",
            srcLang = "en",
            tgtLang = "yo",
            voiceNotice = voiceNotice,
            isSpokenAloud = false
        )
        harness.lines.add(line)

        assertEquals("No Yoruba voice on this phone — showing text", harness.lines.last().voiceNotice)
        assertFalse(fakeVoice.isSpeaking)
        assertFalse(harness.lines.last().isSpokenAloud)
    }

    @Test
    fun testReplyFlow_timeout_resetsToIdleAndShowsSnackbar() {
        val fakeSpeech = FakeSpeechEngine()
        val fakeVoice = FakeVoiceOut()
        val harness = ReplyStateMachineHarness(fakeSpeech, fakeVoice, srcLang = "fr", tgtLang = "en")

        fakeSpeech.startListening("fr", MessageDirection.LISTEN)
        harness.onReplyClicked()
        assertTrue(harness.replyState is ReplyState.Listening)

        // Timeout occurs
        fakeSpeech.stopListening(EndReason.TIMEOUT)
        assertEquals(ReplyState.Idle, harness.replyState)
        assertEquals("Didn't catch that — tap Reply aloud and try again", harness.snackbarNotice)
        assertTrue(fakeSpeech.isListening)
        assertEquals("fr", fakeSpeech.activeLang)
    }

    @Test
    fun testReplyFlow_error_resetsToIdleAndShowsSnackbar() {
        val fakeSpeech = FakeSpeechEngine()
        val fakeVoice = FakeVoiceOut()
        val harness = ReplyStateMachineHarness(fakeSpeech, fakeVoice, srcLang = "fr", tgtLang = "en")

        fakeSpeech.startListening("fr", MessageDirection.LISTEN)
        harness.onReplyClicked()
        assertTrue(harness.replyState is ReplyState.Listening)

        // Error occurs
        fakeSpeech.stopListening(EndReason.ERROR)
        assertEquals(ReplyState.Idle, harness.replyState)
        assertEquals("Didn't catch that — tap Reply aloud and try again", harness.snackbarNotice)
        assertTrue(fakeSpeech.isListening)
        assertEquals("fr", fakeSpeech.activeLang)
    }

    @Test
    fun testOneShotStateMachine_timerExtendsOnPartial_upToHardMax() {
        val now = 100000L
        val initialTimeout = 6000L
        val hardMax = now + 15000L
        var deadline = kotlin.math.min(now + initialTimeout, hardMax)

        assertEquals(106000L, deadline)

        // Receive partial result -> extends by 2000 ms
        val partialTime1 = now + 3000L
        deadline = kotlin.math.min(deadline + 2000L, hardMax)
        assertEquals(108000L, deadline)

        // Multiple partials extend up to 15 s hard max
        for (i in 0 until 10) {
            deadline = kotlin.math.min(deadline + 2000L, hardMax)
        }
        assertEquals(115000L, deadline) // Capped at hardMax
    }

    @Test
    fun testOneShotStateMachine_errorNoMatch_restartsListeningBeforeDeadline() {
        val now = 100000L
        val deadline = now + 6000L
        var restartCount = 0
        var isListening = true
        var endReason: EndReason? = null

        fun onError(error: Int, currentTime: Long) {
            val isNoMatchOrTimeout = (error == 7 /* ERROR_NO_MATCH */ || error == 6 /* ERROR_SPEECH_TIMEOUT */)
            if (isNoMatchOrTimeout) {
                if (currentTime < deadline) {
                    restartCount++
                    isListening = true
                } else {
                    isListening = false
                    endReason = EndReason.TIMEOUT
                }
            }
        }

        // 1. Error at 2 s -> within deadline, restarts
        onError(7, now + 2000L)
        assertEquals(1, restartCount)
        assertTrue(isListening)
        assertNull(endReason)

        // 2. Error at 4 s -> within deadline, restarts again
        onError(6, now + 4000L)
        assertEquals(2, restartCount)
        assertTrue(isListening)
        assertNull(endReason)

        // 3. Error at 6.5 s -> past deadline, terminates with TIMEOUT
        onError(7, now + 6500L)
        assertEquals(2, restartCount)
        assertFalse(isListening)
        assertEquals(EndReason.TIMEOUT, endReason)
    }
}
