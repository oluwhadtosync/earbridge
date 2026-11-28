package com.tosin.earbridge.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log
import com.tosin.earbridge.data.model.AudioOutputRoute
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AudioRouteMonitor(private val context: Context) {
    private val tag = "AudioRouteMonitor"
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val _currentRoute = MutableStateFlow<AudioOutputRoute>(AudioOutputRoute.BuiltinSpeaker)
    val currentRoute: StateFlow<AudioOutputRoute> = _currentRoute.asStateFlow()

    private var callback: AudioDeviceCallback? = null

    init {
        detectCurrentRoute()
        registerDeviceCallback()
    }

    private fun detectCurrentRoute() {
        if (audioManager == null) {
            _currentRoute.value = AudioOutputRoute.BuiltinSpeaker
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            var detected: AudioOutputRoute = AudioOutputRoute.BuiltinSpeaker

            for (device in devices) {
                when (device.type) {
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_BLE_HEADSET,
                    AudioDeviceInfo.TYPE_HEARING_AID -> {
                        val name = device.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth Earbuds"
                        detected = AudioOutputRoute.Earbuds(name)
                        break
                    }
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_USB_HEADSET -> {
                        detected = AudioOutputRoute.WiredHeadset
                        // Keep checking in case a bluetooth headset is also paired
                    }
                }
            }
            _currentRoute.value = detected
            Log.d(tag, "Audio route detected: ${detected.displayLabel()}")
        } else {
            _currentRoute.value = AudioOutputRoute.BuiltinSpeaker
        }
    }

    private fun registerDeviceCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && audioManager != null) {
            callback = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    detectCurrentRoute()
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    detectCurrentRoute()
                }
            }
            audioManager.registerAudioDeviceCallback(callback, null)
        }
    }

    fun isEarbudsConnected(): Boolean {
        return _currentRoute.value is AudioOutputRoute.Earbuds || _currentRoute.value is AudioOutputRoute.WiredHeadset
    }

    fun destroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && callback != null && audioManager != null) {
            try {
                audioManager.unregisterAudioDeviceCallback(callback)
            } catch (e: Exception) {
                Log.w(tag, "Error unregistering AudioDeviceCallback: ${e.message}")
            }
        }
    }
}
