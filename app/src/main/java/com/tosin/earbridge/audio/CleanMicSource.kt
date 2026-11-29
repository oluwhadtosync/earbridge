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

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val FRAME_SIZE_SAMPLES = 320 // 20 ms at 16 kHz
        private const val VAD_RMS_THRESHOLD = 200.0
        private const val HANGOVER_FRAMES_COUNT = 15 // 15 * 20 ms = 300 ms hangover
    }

    @SuppressLint("MissingPermission")
    fun start(): ParcelFileDescriptor? {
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

            // Create pipe for streaming clean audio to recognizer
            val pipe = ParcelFileDescriptor.createPipe()
            readDescriptor = pipe[0]
            writeDescriptor = pipe[1]

            val outputStream = FileOutputStream(writeDescriptor!!.fileDescriptor)

            audioRecord?.startRecording()
            isRecording.set(true)

            recordingThread = Thread({
                val audioBuffer = ShortArray(FRAME_SIZE_SAMPLES)
                val byteBuffer = ByteBuffer.allocate(FRAME_SIZE_SAMPLES * 2).order(ByteOrder.LITTLE_ENDIAN)
                val silenceBytes = ByteArray(FRAME_SIZE_SAMPLES * 2)
                var hangoverFrames = 0

                try {
                    while (isRecording.get()) {
                        val samplesRead = audioRecord?.read(audioBuffer, 0, FRAME_SIZE_SAMPLES) ?: -1
                        if (samplesRead <= 0) break

                        // Calculate RMS energy for simple VAD
                        var sumSquare = 0.0
                        for (i in 0 until samplesRead) {
                            sumSquare += audioBuffer[i].toDouble() * audioBuffer[i].toDouble()
                        }
                        val rms = sqrt(sumSquare / samplesRead)

                        val isSpeech = rms >= VAD_RMS_THRESHOLD
                        if (isSpeech) {
                            hangoverFrames = HANGOVER_FRAMES_COUNT
                        } else if (hangoverFrames > 0) {
                            hangoverFrames--
                        }

                        if (isSpeech || hangoverFrames > 0) {
                            byteBuffer.clear()
                            for (i in 0 until samplesRead) {
                                byteBuffer.putShort(audioBuffer[i])
                            }
                            outputStream.write(byteBuffer.array(), 0, samplesRead * 2)
                        } else {
                            // Energy below threshold and hangover elapsed: write silence frame
                            outputStream.write(silenceBytes, 0, samplesRead * 2)
                        }
                    }
                } catch (e: IOException) {
                    Log.d(tag, "Pipe closed or finished: ${e.message}")
                } catch (e: Exception) {
                    Log.w(tag, "Recording stream exception: ${e.message}")
                } finally {
                    try { outputStream.close() } catch (_: Exception) {}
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
