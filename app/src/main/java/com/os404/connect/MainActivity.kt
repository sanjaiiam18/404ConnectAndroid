package com.os404.connect

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import com.os404.connect.continuity.ContinuityScreen
import com.os404.connect.core.common.sync.PendingShareRelay
import com.os404.connect.core.common.sync.SharedIntakePayload
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.os404.connect.core.common.theme.ConnectColors
import com.os404.connect.core.common.theme.ConnectTheme
import com.os404.connect.core.common.theme.ThemeMode
import com.os404.connect.core.database.AppPreferencesRepository
import com.os404.connect.feature.dashboard.DashboardScreen
import com.os404.connect.feature.dashboard.SyncWorkspaceScreen
import com.os404.connect.feature.discovery.DiscoveryScreen
import com.os404.connect.feature.onboarding.OnboardingScreen
import com.os404.connect.feature.pairing.PairingScreen
import com.os404.connect.feature.settings.SettingsScreen
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

sealed interface AppStartState {
    data object Loading : AppStartState
    data object Onboarding : AppStartState
    data object Ready : AppStartState
}

@HiltViewModel
class MainViewModel @Inject constructor(
    preferencesRepository: AppPreferencesRepository
) : ViewModel() {
    val startState: StateFlow<AppStartState> = preferencesRepository.preferences
        .map { prefs ->
            if (prefs.onboardingCompleted) AppStartState.Ready else AppStartState.Onboarding
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppStartState.Loading)

    val themeMode: StateFlow<ThemeMode> = preferencesRepository.preferences
        .map { prefs -> ThemeMode.fromWireName(prefs.themeMode) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThemeMode.SYSTEM)
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingShareIntent(intent)
        setContent {
            val mainViewModel: MainViewModel = hiltViewModel()
            val themeMode by mainViewModel.themeMode.collectAsStateWithLifecycle()
            ConnectTheme(themeMode = themeMode) {
                ConnectAppRoot(viewModel = mainViewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val streamUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                }
                if (streamUri != null) {
                    PendingShareRelay.publish(SharedIntakePayload.Files(listOf(streamUri.toString())))
                    return
                }
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
                if (!text.isNullOrEmpty()) {
                    val isUrl = text.startsWith("http://", ignoreCase = true) ||
                        text.startsWith("https://", ignoreCase = true)
                    PendingShareRelay.publish(
                        SharedIntakePayload.TextOrUrl(
                            text = text,
                            isUrl = isUrl,
                            subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
                        )
                    )
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                }
                if (!uris.isNullOrEmpty()) {
                    PendingShareRelay.publish(SharedIntakePayload.Files(uris.map { it.toString() }))
                }
            }
        }
    }
}

private enum class ConnectRoute(
    val route: String,
    val label: String,
    val icon: ImageVector
) {
    DASHBOARD("dashboard", "Dashboard", Icons.Outlined.Dashboard),
    SYNC("sync", "Sync", Icons.Outlined.Sync),
    DISCOVERY("discovery", "Discover", Icons.Outlined.Radar),
    PAIRING("pairing", "Pair", Icons.Outlined.QrCodeScanner),
    SETTINGS("settings", "Settings", Icons.Outlined.Settings)
}

@Composable
fun ConnectAppRoot(
    viewModel: MainViewModel = hiltViewModel()
) {
    val startState by viewModel.startState.collectAsStateWithLifecycle()

    when (startState) {
        AppStartState.Loading -> {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = ConnectColors.CyanAccent)
            }
        }
        AppStartState.Onboarding -> {
            OnboardingScreen(onFinished = { /* StateFlow switches automatically */ })
        }
        AppStartState.Ready -> {
            ConnectMainShell()
        }
    }
}

@Composable
fun ConnectMainShell() {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val pendingShare by PendingShareRelay.pending.collectAsStateWithLifecycle()

    fun navigateTo(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    LaunchedEffect(pendingShare) {
        if (pendingShare != null) {
            navigateTo(ConnectRoute.SYNC.route)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(ConnectColors.Background, ConnectColors.BackgroundBottom)
                )
            )
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                Column {
                    HorizontalDivider(thickness = 1.dp, color = ConnectColors.BorderSubtle)
                    NavigationBar(
                        containerColor = ConnectColors.Surface.copy(alpha = 0.96f),
                        contentColor = ConnectColors.TextPrimary
                    ) {
                        ConnectRoute.entries.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTo(dest.route) },
                                icon = { Icon(imageVector = dest.icon, contentDescription = dest.label) },
                                label = {
                                    Text(
                                        text = dest.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = ConnectColors.CyanAccent,
                                    selectedTextColor = ConnectColors.CyanAccent,
                                    indicatorColor = ConnectColors.CyanSoft,
                                    unselectedIconColor = ConnectColors.TextSecondary,
                                    unselectedTextColor = ConnectColors.TextSecondary
                                )
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            NavHost(
                navController = navController,
                startDestination = ConnectRoute.DASHBOARD.route,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                composable(ConnectRoute.DASHBOARD.route) {
                    DashboardScreen(
                        onOpenQrPairing = { navigateTo(ConnectRoute.PAIRING.route) },
                        onOpenDiscovery = { navigateTo(ConnectRoute.DISCOVERY.route) },
                        onOpenContinuity = { navigateTo("continuity") }
                    )
                }
                composable("continuity") {
                    ContinuityScreen(
                        onBack = { navigateTo(ConnectRoute.DASHBOARD.route) }
                    )
                }
                composable(ConnectRoute.SYNC.route) {
                    SyncWorkspaceScreen()
                }
                composable(ConnectRoute.DISCOVERY.route) {
                    DiscoveryScreen(
                        onOpenQrPairing = { navigateTo(ConnectRoute.PAIRING.route) },
                        onOpenPairingApproval = { navigateTo(ConnectRoute.PAIRING.route) },
                        onConnected = { navigateTo(ConnectRoute.DASHBOARD.route) }
                    )
                }
                composable(ConnectRoute.PAIRING.route) {
                    PairingScreen(
                        onPairingComplete = { navigateTo(ConnectRoute.DASHBOARD.route) }
                    )
                }
                composable(ConnectRoute.SETTINGS.route) {
                    SettingsScreen()
                }
            }
        }
    }
}
