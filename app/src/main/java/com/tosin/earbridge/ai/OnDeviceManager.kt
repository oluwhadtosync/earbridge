@file:OptIn(com.google.firebase.ai.type.PublicPreviewAPI::class)

package com.tosin.earbridge.ai

import android.content.Context
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.DownloadStatus
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.InferenceMode
import com.google.firebase.ai.OnDeviceConfig
import com.google.firebase.ai.OnDeviceModelOption
import com.google.firebase.ai.OnDeviceModelStatus
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class NanoDownloadProgress(
    val isDownloading: Boolean = false,
    val bytesDownloaded: Long = 0L,
    val isCompleted: Boolean = false,
    val error: String? = null
)

class OnDeviceManager(
    private val context: Context,
    private val cloudModelNameProvider: () -> String = { AiModels.DEFAULT_CLOUD_MODEL }
) {
    private val tag = "OnDeviceManager"

    private val _status = MutableStateFlow("CHECKING")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _downloadProgress = MutableStateFlow(NanoDownloadProgress())
    val downloadProgress: StateFlow<NanoDownloadProgress> = _downloadProgress.asStateFlow()

    private var hasTriggeredAutoDownload = false

    val bytesDownloaded: Long
        get() = _downloadProgress.value.bytesDownloaded

    fun triggerDownloadIfNeeded(scope: CoroutineScope) {
        if (hasTriggeredAutoDownload) return
        if (_status.value == "DOWNLOADABLE" && !_downloadProgress.value.isDownloading) {
            hasTriggeredAutoDownload = true
            scope.launch {
                downloadModel()
            }
        }
    }

    fun setStatusDirectly(status: String) {
        _status.value = status
    }

    // Reference model used for on-device extension queries and downloading
    private var extensionModel: GenerativeModel? = null

    private fun getOrCreateExtensionModel(): GenerativeModel? {
        if (extensionModel != null) return extensionModel
        return try {
            val firebaseAi = Firebase.ai(
                backend = GenerativeBackend.googleAI(),
                useLimitedUseAppCheckTokens = true
            )
            val config = OnDeviceConfig(
                mode = InferenceMode.PREFER_ON_DEVICE,
                modelOption = OnDeviceModelOption.PREVIEW
            )
            val model = firebaseAi.generativeModel(
                modelName = cloudModelNameProvider(),
                onDeviceConfig = config
            )
            extensionModel = model
            model
        } catch (t: Throwable) {
            Log.w(tag, "Failed to initialize extension model: ${t.message}")
            null
        }
    }

    suspend fun checkStatus(): String = withContext(Dispatchers.IO) {
        val model = getOrCreateExtensionModel()
        val ext = model?.onDeviceExtension
        if (ext == null) {
            _status.value = "UNAVAILABLE"
            return@withContext "UNAVAILABLE"
        }

        try {
            val s = ext.checkStatus()
            val resultStr = when (s) {
                OnDeviceModelStatus.AVAILABLE -> {
                    try {
                        ext.warmUp()
                        Log.i(tag, "Gemini Nano on-device model warmed up successfully.")
                    } catch (e: Exception) {
                        Log.w(tag, "warmUp non-fatal warning: ${e.message}")
                    }
                    "AVAILABLE"
                }
                OnDeviceModelStatus.DOWNLOADABLE -> "DOWNLOADABLE"
                OnDeviceModelStatus.DOWNLOADING -> "DOWNLOADING"
                OnDeviceModelStatus.UNAVAILABLE -> "UNAVAILABLE"
                else -> "UNAVAILABLE"
            }
            _status.value = resultStr
            resultStr
        } catch (t: Throwable) {
            Log.w(tag, "AICore checkStatus error: ${t.message}")
            _status.value = "UNAVAILABLE"
            "UNAVAILABLE"
        }
    }

    suspend fun downloadModel() = withContext(Dispatchers.IO) {
        val model = getOrCreateExtensionModel()
        val ext = model?.onDeviceExtension
        if (ext == null) {
            _downloadProgress.value = NanoDownloadProgress(error = "AICore on-device extension not supported on this phone")
            return@withContext
        }

        try {
            _downloadProgress.value = NanoDownloadProgress(isDownloading = true)
            _status.value = "DOWNLOADING"

            ext.download().collect { dStatus ->
                when (dStatus) {
                    is DownloadStatus.DownloadStarted -> {
                        _downloadProgress.value = NanoDownloadProgress(isDownloading = true)
                        _status.value = "DOWNLOADING"
                    }
                    is DownloadStatus.DownloadInProgress -> {
                        _downloadProgress.value = NanoDownloadProgress(
                            isDownloading = true,
                            bytesDownloaded = dStatus.totalBytesDownloaded
                        )
                        _status.value = "DOWNLOADING"
                    }
                    is DownloadStatus.DownloadCompleted -> {
                        _downloadProgress.value = NanoDownloadProgress(
                            isDownloading = false,
                            isCompleted = true
                        )
                        _status.value = "AVAILABLE"
                        try {
                            ext.warmUp()
                        } catch (e: Exception) {
                            Log.w(tag, "WarmUp after download warning: ${e.message}")
                        }
                    }
                    is DownloadStatus.DownloadFailed -> {
                        _downloadProgress.value = NanoDownloadProgress(
                            isDownloading = false,
                            error = dStatus.exception.message
                        )
                        _status.value = "DOWNLOADABLE"
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(tag, "downloadModel failed: ${t.message}", t)
            _downloadProgress.value = NanoDownloadProgress(
                isDownloading = false,
                error = t.message ?: "Download failed"
            )
            _status.value = "DOWNLOADABLE"
        }
    }

    suspend fun warmUp() = withContext(Dispatchers.IO) {
        val model = getOrCreateExtensionModel()
        try {
            model?.onDeviceExtension?.warmUp()
        } catch (e: Exception) {
            Log.w(tag, "warmUp error: ${e.message}")
        }
    }
}
