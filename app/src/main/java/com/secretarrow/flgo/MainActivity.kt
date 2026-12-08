package com.secretarrow.flgo

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.secretarrow.flgo.core.data.model.ThemeMode
import com.secretarrow.flgo.core.data.repo.SettingsRepository
import com.secretarrow.flgo.core.designsystem.FlTheme
import com.secretarrow.flgo.nav.FlRoot
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Single-activity app. Compose renders edge-to-edge; every screen is responsible for
 * consuming window insets (status bar on top, gesture nav bar at the bottom) so nothing
 * ever overlaps the system bars. Deep links (fl://airdrop etc.) are forwarded to the nav.
 * The persisted theme mode (System / Dark / Light) is collected here and applied to
 * [FlTheme] without restarting the activity.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val deepLinkState = androidx.compose.runtime.mutableStateOf<String?>(null)
    private val themeViewModel: MainActivityViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        deepLinkState.value = intent?.toDeepLinkRoute()
        setContent {
            val route by deepLinkState
            val themeMode by themeViewModel.themeMode.collectAsStateWithLifecycle()
            val darkTheme =
                when (themeMode) {
                    ThemeMode.System -> isSystemInDarkTheme()
                    ThemeMode.Dark -> true
                    ThemeMode.Light -> false
                }
            FlTheme(darkTheme = darkTheme) {
                FlRoot(deepLinkRoute = route, onDeepLinkConsumed = { deepLinkState.value = null })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        deepLinkState.value = intent.toDeepLinkRoute()
    }
}

/** Maps an intent to a deep-link route string like "airdrop", or null. */
private fun Intent.toDeepLinkRoute(): String? = data?.host

/**
 * Tiny settings collector for the activity theme: dark-first brand, light
 * scheme, system default. Fails closed to [ThemeMode.System].
 */
@HiltViewModel
class MainActivityViewModel
    @Inject
    constructor(
        settingsRepo: SettingsRepository,
    ) : ViewModel() {
        val themeMode: StateFlow<ThemeMode> =
            settingsRepo.settings
                .map { it.themeMode }
                .catch { emit(ThemeMode.System) }
                .stateIn(viewModelScope, SharingStarted.Eagerly, ThemeMode.System)
    }
