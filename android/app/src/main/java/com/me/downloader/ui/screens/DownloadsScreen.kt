package com.me.downloader.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.me.downloader.R
import com.me.downloader.domain.model.DownloadStatus
import com.me.downloader.domain.model.DownloadTask
import com.me.downloader.ui.util.Formatters

@Composable
fun DownloadsScreen(
    tasks: List<DownloadTask>,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onCancel: (String) -> Unit,
    onRetry: (String) -> Unit,
    onRemove: (String) -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf(
        stringResource(R.string.tab_active),
        stringResource(R.string.tab_paused),
        stringResource(R.string.tab_completed),
        stringResource(R.string.tab_failed)
    )

    val filtered = remember(tasks, selectedTab) {
        when (selectedTab) {
            0 -> tasks.filter {
                it.status in setOf(
                    DownloadStatus.QUEUED,
                    DownloadStatus.ANALYZING,
                    DownloadStatus.DOWNLOADING,
                    DownloadStatus.MERGING
                )
            }
            1 -> tasks.filter { it.status == DownloadStatus.PAUSED }
            2 -> tasks.filter { it.status == DownloadStatus.COMPLETED }
            else -> tasks.filter { it.status in setOf(DownloadStatus.FAILED, DownloadStatus.CANCELED) }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 16.dp) {
            tabs.forEachIndexed { index, title ->
                Tab(
                    selected = selectedTab == index,
                    onClick = { selectedTab = index },
                    text = { Text(title) }
                )
            }
        }

        if (filtered.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = stringResource(R.string.no_downloads_in_tab),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(filtered, key = { it.id }) { task ->
                    DownloadTaskCard(
                        task = task,
                        onPause = { onPause(task.id) },
                        onResume = { onResume(task.id) },
                        onCancel = { onCancel(task.id) },
                        onRetry = { onRetry(task.id) },
                        onRemove = { onRemove(task.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadTaskCard(
    task: DownloadTask,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit
) {
    Card(shape = RoundedCornerShape(14.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = task.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Text(
                text = "${task.platform.displayName} · ${task.qualityLabel} · ${task.container.extension.uppercase()} · ${task.activeConnections}x conn",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            LinearProgressIndicator(
                progress = { task.progressFraction },
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${Formatters.formatBytes(task.downloadedBytes)} / ${if (task.totalBytes > 0) Formatters.formatBytes(task.totalBytes) else "--"} (${task.progressPercent}%)",
                    style = MaterialTheme.typography.labelSmall
                )
                if (task.status == DownloadStatus.DOWNLOADING) {
                    Text(
                        text = "${Formatters.formatSpeed(task.speedBytesPerSec)} · ETA ${Formatters.formatEta(task.etaSeconds)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            if (task.errorMessage != null) {
                Text(
                    text = task.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (task.outputPath != null && task.status == DownloadStatus.COMPLETED) {
                Text(
                    text = task.outputPath,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (task.status) {
                    DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED, DownloadStatus.MERGING -> {
                        OutlinedButton(onClick = onPause) { Text(stringResource(R.string.pause)) }
                        TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
                    }
                    DownloadStatus.PAUSED -> {
                        OutlinedButton(onClick = onResume) { Text(stringResource(R.string.resume)) }
                        TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
                    }
                    DownloadStatus.FAILED, DownloadStatus.CANCELED -> {
                        OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
                        TextButton(onClick = onRemove) { Text(stringResource(R.string.remove)) }
                    }
                    DownloadStatus.COMPLETED -> {
                        TextButton(onClick = onRemove) { Text(stringResource(R.string.remove)) }
                    }
                    DownloadStatus.ANALYZING -> {
                        TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
                    }
                }
            }
        }
    }
}
