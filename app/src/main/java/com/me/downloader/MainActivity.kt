package com.me.downloader

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat

class MainActivity : ComponentActivity() {
    private val vm: DownloadViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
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
            vm.qualities = emptyList(); vm.selected = null
        }
    }
}

@Composable
private fun Screen(vm: DownloadViewModel) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("My Downloader", style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(
            value = vm.url,
            onValueChange = { vm.url = it },
            label = { Text("رابط الفيديو") },
            modifier = Modifier.fillMaxWidth()
        )
        Button(
            onClick = { vm.fetchInfo() },
            enabled = !vm.busy && !vm.fetching && vm.url.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (vm.fetching) "جاري الجلب..." else "جلب الجودات المتاحة") }

        if (vm.title.isNotEmpty()) Text(vm.title, style = MaterialTheme.typography.titleMedium)

        vm.qualities.forEach { q ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = vm.selected == q.key, onClick = { vm.selected = q.key }, enabled = !vm.busy)
                Text(q.label + "  —  " + fmtSize(q.size))
            }
        }

        if (vm.qualities.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = vm.fast, onCheckedChange = { vm.fast = it }, enabled = !vm.busy)
                Spacer(Modifier.width(10.dp))
                Text("تحميل سريع (اتصالات متعددة)")
            }
            Button(
                onClick = { vm.download() },
                enabled = !vm.busy && vm.selected != null,
                modifier = Modifier.fillMaxWidth()
            ) { Text("تحميل") }
        }
        if (vm.busy) {
            LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth())
            if (vm.live.isNotEmpty()) Text(vm.live)
            OutlinedButton(onClick = { vm.cancel() }, modifier = Modifier.fillMaxWidth()) { Text("إلغاء") }
        }
        if (vm.status.isNotEmpty()) Text(vm.status)
        OutlinedButton(
            onClick = { vm.updateEngine() },
            enabled = !vm.busy && !vm.fetching,
            modifier = Modifier.fillMaxWidth()
        ) { Text("تحديث محرك yt-dlp") }
    }
}
