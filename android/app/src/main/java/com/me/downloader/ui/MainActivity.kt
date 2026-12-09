package com.me.downloader.ui

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.me.downloader.MyDownloaderApp
import com.me.downloader.R
import com.me.downloader.ui.screens.DownloadsScreen
import com.me.downloader.ui.screens.HomeScreen
import com.me.downloader.ui.screens.PreviewScreen
import com.me.downloader.ui.screens.SettingsScreen
import com.me.downloader.ui.theme.MyDownloaderTheme
import com.me.downloader.ui.viewmodel.MainViewModel

class MainActivity : AppCompatActivity() {

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.Factory((application as MyDownloaderApp).container)
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Notification delivery proceeds if granted */ }

    private val legacyStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* On Android 9 and older, public Downloads storage needs this permission. */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestNotificationPermissionIfNeeded()
        requestLegacyStoragePermissionIfNeeded()
        handleIncomingShareIntent(intent)

        setContent {
            val settings by viewModel.settings.collectAsState()
            val layoutDirection = if (settings.languageCode == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr

            LaunchedEffect(settings.languageCode) {
                val targetLocales = LocaleListCompat.forLanguageTags(settings.languageCode)
                if (AppCompatDelegate.getApplicationLocales() != targetLocales) {
                    AppCompatDelegate.setApplicationLocales(targetLocales)
                }
            }

            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                MyDownloaderTheme(themeMode = settings.themeMode) {
                    MyDownloaderRoot(viewModel = viewModel)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShareIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        checkClipboardOnForeground()
    }

    // Android 10+ only lets the focused app read the clipboard, and onResume often runs
    // before the window has focus, so check again once focus arrives.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) checkClipboardOnForeground()
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank()) {
                viewModel.analyzeUrl(sharedText)
            }
        }
    }

    private fun checkClipboardOnForeground() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = clipboard.primaryClip ?: return
        if (clip.itemCount == 0) return
        val clipText = clip.getItemAt(0)?.coerceToText(this)?.toString()
        val timestamp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            clipboard.primaryClipDescription?.timestamp ?: 0L
        } else {
            0L
        }
        viewModel.onClipboardTextChecked(clipText, timestamp)
    }

    private fun requestLegacyStoragePermissionIfNeeded() {
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.M..Build.VERSION_CODES.P) {
            val permission = Manifest.permission.WRITE_EXTERNAL_STORAGE
            if (ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED) {
                legacyStoragePermissionLauncher.launch(permission)
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@Composable
private fun MyDownloaderRoot(viewModel: MainViewModel) {
    val navController = rememberNavController()
    val uiState by viewModel.uiState.collectAsState()
    val recentDownloads by viewModel.recentDownloads.collectAsState()
    val allDownloads by viewModel.allDownloads.collectAsState()
    val settings by viewModel.settings.collectAsState()

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    LaunchedEffect(uiState.analyzedMetadata) {
        if (uiState.analyzedMetadata != null && currentRoute != "preview") {
            navController.navigate("preview")
        }
    }

    Scaffold(
        bottomBar = {
            if (currentRoute != "preview") {
                NavigationBar {
                    NavigationBarItem(
                        selected = currentRoute == "home",
                        onClick = { navController.navigate("home") { launchSingleTop = true } },
                        icon = { Icon(Icons.Default.Home, contentDescription = null) },
                        label = { Text(stringResource(R.string.nav_home)) }
                    )
                    NavigationBarItem(
                        selected = currentRoute == "downloads",
                        onClick = { navController.navigate("downloads") { launchSingleTop = true } },
                        icon = { Icon(Icons.Default.Download, contentDescription = null) },
                        label = { Text(stringResource(R.string.nav_downloads)) }
                    )
                    NavigationBarItem(
                        selected = currentRoute == "settings",
                        onClick = { navController.navigate("settings") { launchSingleTop = true } },
                        icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                        label = { Text(stringResource(R.string.nav_settings)) }
                    )
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = "home",
            modifier = Modifier.padding(innerPadding)
        ) {
            composable("home") {
                HomeScreen(
                    uiState = uiState,
                    recentDownloads = recentDownloads,
                    onUrlChange = viewModel::onUrlInputChanged,
                    onAnalyzeClick = viewModel::analyzeCurrentUrl,
                    onAcceptClipboard = viewModel::acceptClipboardUrl,
                    onDismissClipboard = viewModel::dismissClipboardBanner,
                    onOpenDownloads = { navController.navigate("downloads") }
                )
            }
            composable("preview") {
                val meta = uiState.analyzedMetadata
                if (meta != null) {
                    PreviewScreen(
                        metadata = meta,
                        defaultQuality = settings.defaultQuality,
                        onBack = {
                            viewModel.clearAnalyzedPreview()
                            navController.popBackStack()
                        },
                        onStartDownload = { option ->
                            viewModel.enqueueDownload(meta, option) {
                                viewModel.clearAnalyzedPreview()
                                navController.navigate("downloads") {
                                    popUpTo("home")
                                }
                            }
                        }
                    )
                }
            }
            composable("downloads") {
                DownloadsScreen(
                    tasks = allDownloads,
                    onPause = viewModel::pauseDownload,
                    onResume = viewModel::resumeDownload,
                    onCancel = viewModel::cancelDownload,
                    onRetry = viewModel::retryDownload,
                    onRemove = viewModel::removeDownload
                )
            }
            composable("settings") {
                SettingsScreen(
                    settings = settings,
                    onSetQuality = viewModel::setDefaultQuality,
                    onSetMaxConcurrent = viewModel::setMaxConcurrent,
                    onSetStorageLocation = viewModel::setStorageLocation,
                    onSetThemeMode = viewModel::setThemeMode,
                    onSetLanguage = viewModel::setLanguage,
                    onClearCache = viewModel::clearCache
                )
            }
        }
    }
}
