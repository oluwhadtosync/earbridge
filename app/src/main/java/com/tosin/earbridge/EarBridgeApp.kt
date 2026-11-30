package com.tosin.earbridge

import android.app.Application
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.appcheck.appCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import com.google.firebase.initialize
import com.tosin.earbridge.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class EarBridgeApp : Application() {
    private val tag = "EarBridgeApp"
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()

        try {
            // 1. Initialize Firebase core
            Firebase.initialize(context = this)

            // 2. Install App Check provider factory
            // Debug provider for debug builds, Play Integrity for production releases
            Firebase.appCheck.installAppCheckProviderFactory(
                if (BuildConfig.DEBUG) DebugAppCheckProviderFactory.getInstance()
                else PlayIntegrityAppCheckProviderFactory.getInstance()
            )
            Log.i(tag, "App Check initialized (Debug=${BuildConfig.DEBUG})")
        } catch (t: Throwable) {
            Log.w(tag, "Firebase/AppCheck init warning: ${t.message}")
        }

        // 3. Initialize dependency container
        container = AppContainer(this)

        // 4. Background early setup: Anonymous Auth, Remote Config fetch, and AICore status check in parallel
        val scope = CoroutineScope(Dispatchers.IO)
        scope.launch {
            try {
                container.historyRepository.ensureAnonymousAuth()
            } catch (e: Exception) {
                Log.w(tag, "Anonymous auth warmup notice: ${e.message}")
            }
        }

        scope.launch {
            try {
                container.remoteConfigManager.fetchAndActivate()
            } catch (e: Exception) {
                Log.w(tag, "Remote config warmup notice: ${e.message}")
            }
        }

        scope.launch {
            try {
                val status = kotlinx.coroutines.withTimeoutOrNull(4000L) {
                    container.onDeviceManager.checkStatus()
                }
                if (status == null) {
                    Log.i(tag, "OnDevice checkStatus timed out after 4000ms → UNAVAILABLE")
                    container.onDeviceManager.setStatusDirectly("UNAVAILABLE")
                }
            } catch (e: Exception) {
                Log.w(tag, "OnDevice checkStatus notice: ${e.message}")
                container.onDeviceManager.setStatusDirectly("UNAVAILABLE")
            }
        }
    }
}
