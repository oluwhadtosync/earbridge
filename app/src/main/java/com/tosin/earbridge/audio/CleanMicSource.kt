package com.tosin.earbridge.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class CleanMicSource(private val context: Context) {
    private val tag = "CleanMicSource"

    private var audioRecord: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var gainControl: AutomaticGainControl? = null

    private var readDescriptor: ParcelFileDescriptor? = null
    private var writeDescriptor: ParcelFileDescriptor? = null
    private var recordingThread: Thread? = null

    private val isRecording = AtomicBoolean(false)
    private val isMuted = AtomicBoolean(false)

    var onVadClipReady: ((ByteArray) -> Unit)? = null

    fun setMuted(muted: Boolean) {
        isMuted.set(muted)
        Log.d(tag, "CleanMicSource setMuted: $muted")
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val FRAME_SIZE_SAMPLES = 320 // 20 ms at 16 kHz
        private const val VAD_SPEECH_RMS_THRESHOLD = 500.0 // Requires clear, obvious speech
        private const val HANGOVER_FRAMES_COUNT = 15 // 15 * 20 ms = 300 ms hangover
        private const val SILENCE_FRAMES_TO_END_UTTERANCE = 35 // 35 * 20 ms = 700 ms silence
        private const val MAX_UTTERANCE_FRAMES = 750 // 750 * 20 ms = 15 s max
        private const val MIN_UTTERANCE_BYTES = 16000 // 500 ms at 16 kHz 16-bit mono
        private const val MIN_SPEECH_FRAMES_IN_UTTERANCE = 8 // At least 160 ms of verified voice energy
    }

    @SuppressLint("MissingPermission")
    fun start(createPipe: Boolean = true): ParcelFileDescriptor? {
        val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        val bufferSize = minBufferSize.coerceAtLeast(3200)

        try {
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize
            )

            if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(tag, "AudioRecord initialization failed.")
                stop()
                return null
            }

            val audioSessionId = audioRecord!!.audioSessionId

            // Attach hardware audio effects if available
            if (NoiseSuppressor.isAvailable()) {
                try {
                    noiseSuppressor = NoiseSuppressor.create(audioSessionId)?.apply {
                        enabled = true
                        Log.i(tag, "NoiseSuppressor enabled on session $audioSessionId")
                    }
                } catch (e: Exception) {
                    Log.w(tag, "NoiseSuppressor enable error: ${e.message}")
                }
            }

            if (AcousticEchoCanceler.isAvailable()) {
                try {
                    echoCanceler = AcousticEchoCanceler.create(audioSessionId)?.apply {
                        enabled = true
                        Log.i(tag, "AcousticEchoCanceler enabled on session $audioSessionId")
                    }
                } catch (e: Exception) {
                    Log.w(tag, "AcousticEchoCanceler enable error: ${e.message}")
                }
            }

            if (AutomaticGainControl.isAvailable()) {
                try {
                    gainControl = AutomaticGainControl.create(audioSessionId)?.apply {
                        enabled = true
                        Log.i(tag, "AutomaticGainControl enabled on session $audioSessionId")
                    }
                } catch (e: Exception) {
                    Log.w(tag, "AutomaticGainControl enable error: ${e.message}")
                }
            }

            // Set preferred device to TYPE_BUILTIN_MIC on API 23+
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val devices = audioManager?.getDevices(AudioManager.GET_DEVICES_INPUTS)
                val builtInMic = devices?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                if (builtInMic != null) {
                    audioRecord?.setPreferredDevice(builtInMic)
                    Log.i(tag, "Preferred device set to TYPE_BUILTIN_MIC")
                }
            }

            val outputStream = if (createPipe) {
                val pipe = ParcelFileDescriptor.createPipe()
                readDescriptor = pipe[0]
                writeDescriptor = pipe[1]
                FileOutputStream(writeDescriptor!!.fileDescriptor)
            } else {
                null
            }

            audioRecord?.startRecording()
            isRecording.set(true)

            recordingThread = Thread({
                val audioBuffer = ShortArray(FRAME_SIZE_SAMPLES)
                val byteBuffer = ByteBuffer.allocate(FRAME_SIZE_SAMPLES * 2).order(ByteOrder.LITTLE_ENDIAN)
                val silenceBytes = ByteArray(FRAME_SIZE_SAMPLES * 2)
                val attenuatedBytes = ByteArray(FRAME_SIZE_SAMPLES * 2)
                var hangoverFrames = 0
                var consecutiveSpeechFrames = 0

                // VAD utterance tracking
                var isUtteranceRecording = false
                val utteranceBuffer = ByteArrayOutputStream()
                var silenceFramesInUtterance = 0
                var totalFramesInUtterance = 0
                var speechFramesInUtterance = 0

                try {
                    while (isRecording.get()) {
                        val samplesRead = audioRecord?.read(audioBuffer, 0, FRAME_SIZE_SAMPLES) ?: -1
                        if (samplesRead <= 0) break

                        // Calculate RMS energy for VAD
                        var sumSquare = 0.0
                        for (i in 0 until samplesRead) {
                            sumSquare += audioBuffer[i].toDouble() * audioBuffer[i].toDouble()
                        }
                        val rms = sqrt(sumSquare / samplesRead)

                        if (rms >= VAD_SPEECH_RMS_THRESHOLD) {
                            consecutiveSpeechFrames++
                        } else {
                            consecutiveSpeechFrames = 0
                        }

                        // Require at least 2 consecutive speech frames (40 ms) to eliminate click/tap noise
                        val isSpeech = consecutiveSpeechFrames >= 2
                        if (isSpeech) {
                            hangoverFrames = HANGOVER_FRAMES_COUNT
                        } else if (hangoverFrames > 0) {
                            hangoverFrames--
                        }

                        // Write to pipe if active
                        if (outputStream != null) {
                            if (isMuted.get()) {
                                outputStream.write(silenceBytes, 0, samplesRead * 2)
                            } else if (isSpeech || hangoverFrames > 0) {
                                byteBuffer.clear()
                                for (i in 0 until samplesRead) {
                                    byteBuffer.putShort(audioBuffer[i])
                                }
                                outputStream.write(byteBuffer.array(), 0, samplesRead * 2)
                            } else {
                                // Instead of hard zeroing which causes ASR spectral cliff hallucination,
                                // softly attenuate background noise floor by ~18 dB (divide by 8)
                                for (i in 0 until samplesRead) {
                                    val attenuated = (audioBuffer[i] / 8).toShort()
                                    attenuatedBytes[i * 2] = (attenuated.toInt() and 0xFF).toByte()
                                    attenuatedBytes[i * 2 + 1] = ((attenuated.toInt() shr 8) and 0xFF).toByte()
                                }
                                outputStream.write(attenuatedBytes, 0, samplesRead * 2)
                            }
                        }

                        // VAD clip cutting for Conversation Mode
                        if (onVadClipReady != null) {
                            if (isMuted.get()) {
                                isUtteranceRecording = false
                                utteranceBuffer.reset()
                                silenceFramesInUtterance = 0
                                totalFramesInUtterance = 0
                                speechFramesInUtterance = 0
                            } else {
                                if (!isUtteranceRecording) {
                                    if (isSpeech) {
                                        isUtteranceRecording = true
                                        utteranceBuffer.reset()
                                        byteBuffer.clear()
                                        for (i in 0 until samplesRead) {
                                            byteBuffer.putShort(audioBuffer[i])
                                        }
                                        utteranceBuffer.write(byteBuffer.array(), 0, samplesRead * 2)
                                        silenceFramesInUtterance = 0
                                        totalFramesInUtterance = 1
                                        speechFramesInUtterance = 1
                                    }
                                } else {
                                    totalFramesInUtterance++
                                    byteBuffer.clear()
                                    for (i in 0 until samplesRead) {
                                        byteBuffer.putShort(audioBuffer[i])
                                    }
                                    utteranceBuffer.write(byteBuffer.array(), 0, samplesRead * 2)

                                    if (isSpeech) {
                                        silenceFramesInUtterance = 0
                                        speechFramesInUtterance++
                                    } else {
                                        silenceFramesInUtterance++
                                    }

                                    val silenceLimitReached = silenceFramesInUtterance >= SILENCE_FRAMES_TO_END_UTTERANCE
                                    val maxDurationReached = totalFramesInUtterance >= MAX_UTTERANCE_FRAMES

                                    if (silenceLimitReached || maxDurationReached) {
                                        isUtteranceRecording = false
                                        val pcmBytes = utteranceBuffer.toByteArray()
                                        utteranceBuffer.reset()

                                        if (pcmBytes.size >= MIN_UTTERANCE_BYTES && speechFramesInUtterance >= MIN_SPEECH_FRAMES_IN_UTTERANCE) {
                                            val wavBytes = ConversationAudioUtils.buildWavBytes(pcmBytes, sampleRate = SAMPLE_RATE)
                                            Log.i(tag, "VAD completed utterance: ${pcmBytes.size} bytes PCM -> ${wavBytes.size} bytes WAV (speechFrames=$speechFramesInUtterance)")
                                            onVadClipReady?.invoke(wavBytes)
                                        } else {
                                            Log.d(tag, "VAD clip dropped: not enough speech frames ($speechFramesInUtterance) or too short (${pcmBytes.size} bytes)")
                                        }

                                        silenceFramesInUtterance = 0
                                        totalFramesInUtterance = 0
                                        speechFramesInUtterance = 0
                                    }
                                }
                            }
                        }
                    }
                } catch (e: IOException) {
                    Log.d(tag, "Pipe closed or finished: ${e.message}")
                } catch (e: Exception) {
                    Log.w(tag, "Recording stream exception: ${e.message}")
                } finally {
                    try { outputStream?.close() } catch (_: Exception) {}
                    try { writeDescriptor?.close() } catch (_: Exception) {}
                }
            }, "CleanMicSource-Thread")
            recordingThread?.start()

            return readDescriptor
        } catch (e: Exception) {
            Log.e(tag, "Failed to start CleanMicSource: ${e.message}", e)
            stop()
            return null
        }
    }

    fun stop() {
        isRecording.set(false)
        recordingThread?.interrupt()
        recordingThread = null

        try {
            audioRecord?.stop()
        } catch (_: Exception) {}

        try {
            audioRecord?.release()
        } catch (_: Exception) {}
        audioRecord = null

        try { noiseSuppressor?.release() } catch (_: Exception) {}
        noiseSuppressor = null

        try { echoCanceler?.release() } catch (_: Exception) {}
        echoCanceler = null

        try { gainControl?.release() } catch (_: Exception) {}
        gainControl = null

        try { writeDescriptor?.close() } catch (_: Exception) {}
        writeDescriptor = null

        try { readDescriptor?.close() } catch (_: Exception) {}
        readDescriptor = null
    }
}
