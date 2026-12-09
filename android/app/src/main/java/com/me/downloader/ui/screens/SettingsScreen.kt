package com.me.downloader.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.content.Intent
import android.content.ComponentName
import android.os.Build
import android.widget.Toast
import com.me.downloader.ui.YouTubeLoginActivity
import com.me.downloader.service.QuickTileInstaller
import com.me.downloader.data.extractor.CookieVault
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import com.me.downloader.BuildConfig
import com.me.downloader.R
import com.me.downloader.domain.model.AppSettings
import com.me.downloader.domain.model.StorageLocation
import com.me.downloader.domain.model.ThemeMode
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    onSetQuality: (String) -> Unit,
    onSetMaxConcurrent: (Int) -> Unit,
    onSetStorageLocation: (StorageLocation) -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetLanguage: (String) -> Unit,
    onClearCache: () -> Unit
) {
    var cacheClearedBanner by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var cookiesPresent by remember { mutableStateOf(CookieVault.hasCookies(context)) }
    var cookieError by remember { mutableStateOf<String?>(null) }
    val auth = remember(BuildConfig.IS_FULL_EDITION) {
        if (BuildConfig.IS_FULL_EDITION) runCatching { FirebaseAuth.getInstance() }.getOrNull() else null
    }
    var signedInUser by remember(auth) { mutableStateOf(auth?.currentUser) }
    var authBusy by remember { mutableStateOf(false) }
    var authError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    DisposableEffect(auth) {
        val currentAuth = auth
        if (currentAuth == null) {
            onDispose { }
        } else {
            val listener = FirebaseAuth.AuthStateListener { signedInUser = it.currentUser }
            currentAuth.addAuthStateListener(listener)
            onDispose { currentAuth.removeAuthStateListener(listener) }
        }
    }
    val loginLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        cookiesPresent = CookieVault.hasCookies(context)
    }
    var selectedDownloadFolder by remember {
        mutableStateOf(context.getSharedPreferences("mydownloader_storage", android.content.Context.MODE_PRIVATE).getString("tree_uri", null))
    }
    val downloadFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                context.getSharedPreferences("mydownloader_storage", android.content.Context.MODE_PRIVATE)
                    .edit().putString("tree_uri", uri.toString()).apply()
                selectedDownloadFolder = uri.toString()
            }.onFailure {
                Toast.makeText(context, "Could not save folder access: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
    val cookiePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { CookieVault.importCookies(context, uri) }
                .onSuccess { count ->
                    cookiesPresent = true
                    Toast.makeText(context, "YouTube cookies imported ($count entries)", Toast.LENGTH_LONG).show()
                }
                .onFailure { cookieError = it.message ?: "Could not import cookies" }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
        }

        item {
            Card(shape = RoundedCornerShape(14.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.quick_download_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.quick_download_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                    Button(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                QuickTileInstaller.requestAdd(context) { result ->
                                    val message = when (result) {
                                        2 -> context.getString(R.string.quick_tile_added)
                                        1 -> context.getString(R.string.quick_tile_already_added)
                                        else -> context.getString(R.string.quick_tile_not_added)
                                    }
                                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                                }
                            } else {
                                Toast.makeText(context, R.string.quick_tile_manual_add, Toast.LENGTH_LONG).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.quick_tile_add_button))
                    }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(14.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.default_quality), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("360p", "480p", "720p", "1080p", "1440p", "2160p").forEach { q ->
                            FilterChip(
                                selected = settings.defaultQuality == q,
                                onClick = { onSetQuality(q) },
                                label = { Text(q) }
                            )
                        }
                    }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(14.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "${stringResource(R.string.max_concurrent)}: ${settings.maxConcurrentDownloads}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Slider(
                        value = settings.maxConcurrentDownloads.toFloat(),
                        onValueChange = { onSetMaxConcurrent(it.roundToInt()) },
                        valueRange = 1f..5f,
                        steps = 3
                    )
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(14.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.download_location), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = if (selectedDownloadFolder == null) stringResource(R.string.location_mediastore)
                        else "Custom folder selected: ${android.net.Uri.parse(selectedDownloadFolder).lastPathSegment ?: "Selected folder"}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Button(onClick = { downloadFolderPicker.launch(null) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Choose download folder")
                    }
                    if (selectedDownloadFolder != null) {
                        TextButton(onClick = {
                            context.getSharedPreferences("mydownloader_storage", android.content.Context.MODE_PRIVATE)
                                .edit().remove("tree_uri").apply()
                            selectedDownloadFolder = null
                        }) { Text("Use default folders") }
                    }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(14.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.theme_label), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = settings.themeMode == ThemeMode.SYSTEM, onClick = { onSetThemeMode(ThemeMode.SYSTEM) }, label = { Text(stringResource(R.string.theme_system)) })
                        FilterChip(selected = settings.themeMode == ThemeMode.LIGHT, onClick = { onSetThemeMode(ThemeMode.LIGHT) }, label = { Text(stringResource(R.string.theme_light)) })
                        FilterChip(selected = settings.themeMode == ThemeMode.DARK, onClick = { onSetThemeMode(ThemeMode.DARK) }, label = { Text(stringResource(R.string.theme_dark)) })
                    }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(14.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.language_label), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = settings.languageCode == "en", onClick = { onSetLanguage("en") }, label = { Text(stringResource(R.string.lang_english)) })
                        FilterChip(selected = settings.languageCode == "ar", onClick = { onSetLanguage("ar") }, label = { Text(stringResource(R.string.lang_arabic)) })
                    }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(14.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("App account", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (!BuildConfig.IS_FULL_EDITION) {
                        Text(
                            "Google sign-in is currently available in Full edition. Lite requires its own Firebase Android app registration.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    } else if (auth == null) {
                        Text(
                            "Firebase is not initialized. Verify the Full edition google-services.json configuration.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else if (signedInUser != null) {
                        Text("Signed in as ${signedInUser?.displayName ?: signedInUser?.email.orEmpty()}", style = MaterialTheme.typography.bodyMedium)
                        Text(signedInUser?.email.orEmpty(), style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(
                            enabled = !authBusy,
                            onClick = {
                                scope.launch {
                                    authBusy = true
                                    authError = null
                                    runCatching {
                                        auth?.signOut()
                                        CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
                                    }.onFailure { authError = it.localizedMessage ?: "Could not sign out" }
                                    authBusy = false
                                }
                            }, modifier = Modifier.fillMaxWidth()
                        ) { Text(if (authBusy) "Please wait..." else "Sign out") }
                    } else {
                        Text("Sign in with any Google account. This app login is separate from YouTube cookies.", style = MaterialTheme.typography.bodySmall)
                        Button(
                            enabled = !authBusy,
                            onClick = {
                                scope.launch {
                                    authBusy = true
                                    authError = null
                                    runCatching {
                                        val clientIdRes = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
                                        check(clientIdRes != 0) { "Firebase OAuth is not configured yet. Add SHA-1 in Firebase, enable Google provider, then download the updated google-services.json." }
                                        val serverClientId = context.getString(clientIdRes)
                                        val googleOption = GetGoogleIdOption.Builder()
                                            .setServerClientId(serverClientId)
                                            .setFilterByAuthorizedAccounts(false)
                                            .setAutoSelectEnabled(false)
                                            .build()
                                        val request = GetCredentialRequest.Builder()
                                            .addCredentialOption(googleOption)
                                            .build()
                                        val result = CredentialManager.create(context).getCredential(context, request)
                                        val credential = result.credential
                                        check(credential is CustomCredential && credential.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                                            "Google account credential was not returned"
                                        }
                                        val googleToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
                                        val firebaseCredential = GoogleAuthProvider.getCredential(googleToken, null)
                                        auth?.signInWithCredential(firebaseCredential)?.await()
                                            ?: error("Firebase Authentication is not initialized for this edition")
                                    }.onFailure { authError = it.localizedMessage ?: "Google sign-in failed" }
                                    authBusy = false
                                }
                            }, modifier = Modifier.fillMaxWidth()
                        ) { Text(if (authBusy) "Connecting..." else "Continue with Google") }
                    }
                    if (authError != null) Text(authError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(14.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp).padding(0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("YouTube account access", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (cookiesPresent) "Signed in. The session is stored encrypted on this device and yt-dlp uses it when needed."
                        else "Not signed in. Sign in once with your Google account inside the app (or import a cookies.txt file).",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Button(
                        onClick = { loginLauncher.launch(Intent(context, YouTubeLoginActivity::class.java)) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (cookiesPresent) "Sign in again (one time)" else "Sign in to YouTube (one time)")
                    }
                    OutlinedButton(onClick = { cookiePicker.launch(arrayOf("text/*", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Import cookies.txt file instead")
                    }
                    if (cookiesPresent) {
                        OutlinedButton(onClick = {
                            CookieVault.remove(context)
                            cookiesPresent = false
                            Toast.makeText(context, "YouTube cookies removed", Toast.LENGTH_SHORT).show()
                        }, modifier = Modifier.fillMaxWidth()) { Text("Remove account cookies") }
                    }
                    Text("Security: cookies are encrypted with an Android Keystore key and remain on this device. Never share your cookies.txt file.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                    if (cookieError != null) {
                        Text(cookieError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { cookieError = null }) { Text("Dismiss") }
                    }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(14.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${stringResource(R.string.edition_label)}: ${if (BuildConfig.IS_FULL_EDITION) "Full (FFmpeg)" else "Lite"} · v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedButton(
                        onClick = {
                            onClearCache()
                            cacheClearedBanner = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.clear_cache))
                    }
                    if (cacheClearedBanner) {
                        Text(
                            text = stringResource(R.string.cache_cleared),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }
        }
    }
}
