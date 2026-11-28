package com.tosin.earbridge

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.tosin.earbridge.ui.screens.engine.EngineScreen
import com.tosin.earbridge.ui.screens.history.HistoryScreen
import com.tosin.earbridge.ui.screens.history.SessionDetailScreen
import com.tosin.earbridge.ui.screens.home.HomeScreen
import com.tosin.earbridge.ui.screens.onboarding.OnboardingScreen
import com.tosin.earbridge.ui.screens.settings.SettingsScreen
import com.tosin.earbridge.ui.theme.EarBridgeTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as EarBridgeApp
        val container = app.container

        setContent {
            val settings by container.userPreferencesRepository.settingsFlow.collectAsState(
                initial = com.tosin.earbridge.data.local.UserSettings()
            )

            // Keep screen on during active use if enabled
            if (settings.keepScreenOn) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }

            EarBridgeTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    EarBridgeNavHost(
                        container = container,
                        onboardingCompleted = settings.onboardingCompleted
                    )
                }
            }
        }
    }
}

@Composable
fun EarBridgeNavHost(
    container: com.tosin.earbridge.di.AppContainer,
    onboardingCompleted: Boolean
) {
    val navController = rememberNavController()
    val startDestination = if (onboardingCompleted) "home" else "onboarding"

    NavHost(
        navController = navController,
        startDestination = startDestination
    ) {
        composable("onboarding") {
            OnboardingScreen(
                container = container,
                onFinishOnboarding = {
                    navController.navigate("home") {
                        popUpTo("onboarding") { inclusive = true }
                    }
                }
            )
        }

        composable("home") {
            HomeScreen(
                container = container,
                onNavigateToEngine = { navController.navigate("engine") },
                onNavigateToHistory = { navController.navigate("history") },
                onNavigateToSettings = { navController.navigate("settings") }
            )
        }

        composable("engine") {
            EngineScreen(
                container = container,
                onBack = { navController.popBackStack() }
            )
        }

        composable("history") {
            HistoryScreen(
                container = container,
                onBack = { navController.popBackStack() },
                onSelectSession = { sessionId ->
                    navController.navigate("session_detail/$sessionId")
                }
            )
        }

        composable(
            route = "session_detail/{sessionId}",
            arguments = listOf(navArgument("sessionId") { type = NavType.StringType })
        ) { backStackEntry ->
            val sessionId = backStackEntry.arguments?.getString("sessionId") ?: ""
            SessionDetailScreen(
                sessionId = sessionId,
                container = container,
                onBack = { navController.popBackStack() }
            )
        }

        composable("settings") {
            SettingsScreen(
                container = container,
                onBack = { navController.popBackStack() }
            )
        }
    }
}
