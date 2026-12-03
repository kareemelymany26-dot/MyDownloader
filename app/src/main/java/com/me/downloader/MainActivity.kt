package com.me.downloader

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private val vm: DownloadViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            MaterialTheme { Surface(Modifier.fillMaxSize()) { Screen(vm) } }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) {
            val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val m = Regex("https?://\\S+").find(text)
            vm.url = m?.value ?: text
        }
    }
}

@Composable
private fun Screen(vm: DownloadViewModel) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("My Downloader", style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(
            value = vm.url,
            onValueChange = { vm.url = it },
            label = { Text("رابط الفيديو") },
            modifier = Modifier.fillMaxWidth()
        )
        Text("الجودة")
        listOf("360" to "360p", "720" to "720p", "1080" to "1080p", "audio" to "صوت فقط (MP3)").forEach { (k, label) ->
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = vm.quality == k, onClick = { vm.quality = k })
                Text(label)
            }
        }
        Button(onClick = { vm.download() }, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) {
            Text("تحميل")
        }
        OutlinedButton(onClick = { vm.updateEngine() }, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) {
            Text("تحديث محرك yt-dlp")
        }
        if (vm.busy) LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth())
        if (vm.status.isNotEmpty()) Text(vm.status)
    }
}
