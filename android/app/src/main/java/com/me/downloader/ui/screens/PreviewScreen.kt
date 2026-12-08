package com.me.downloader.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.me.downloader.BuildConfig
import com.me.downloader.R
import com.me.downloader.domain.model.MediaContainer
import com.me.downloader.domain.model.StreamOption
import com.me.downloader.domain.model.VideoMetadata
import com.me.downloader.ui.util.Formatters

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PreviewScreen(
    metadata: VideoMetadata,
    defaultQuality: String,
    onBack: () -> Unit,
    onStartDownload: (StreamOption) -> Unit
) {
    val availableContainers = remember(metadata) {
        metadata.streamOptions.map { it.container }.distinct()
    }
    var selectedContainer by remember(metadata) {
        mutableStateOf(availableContainers.firstOrNull() ?: MediaContainer.MP4)
    }

    val optionsForContainer = remember(metadata, selectedContainer) {
        metadata.streamOptions.filter { it.container == selectedContainer }
    }

    var selectedOption by remember(metadata, selectedContainer) {
        val preferred = optionsForContainer.firstOrNull { it.qualityLabel.equals(defaultQuality, ignoreCase = true) }
        mutableStateOf(preferred ?: optionsForContainer.firstOrNull())
    }

    val isLiteMp3Blocked = selectedContainer == MediaContainer.MP3 && !BuildConfig.IS_FULL_EDITION

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.preview_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                if (!metadata.thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = metadata.thumbnailUrl,
                        contentDescription = metadata.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(16.dp))
                    )
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = metadata.title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${metadata.platform.displayName} · ${Formatters.formatDuration(metadata.durationSeconds)}" +
                            if (metadata.uploader.isNotBlank()) " · ${metadata.uploader}" else "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.select_format),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            availableContainers.forEach { container ->
                                FilterChip(
                                    selected = selectedContainer == container,
                                    onClick = { selectedContainer = container },
                                    label = { Text(container.extension.uppercase()) }
                                )
                            }
                        }

                        Text(
                            text = stringResource(R.string.select_quality),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )

                        if (optionsForContainer.isEmpty()) {
                            Text(
                                text = stringResource(R.string.format_unavailable),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                optionsForContainer.forEach { opt ->
                                    FilterChip(
                                        selected = selectedOption?.id == opt.id,
                                        onClick = { selectedOption = opt },
                                        label = {
                                            val sizeTag = if (opt.estimatedBytes > 0) " (${Formatters.formatBytes(opt.estimatedBytes)})" else ""
                                            Text("${opt.qualityLabel}$sizeTag")
                                        }
                                    )
                                }
                            }
                        }

                        selectedOption?.let { current ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "${stringResource(R.string.estimated_size)}: ${if (current.estimatedBytes > 0) Formatters.formatBytes(current.estimatedBytes) else "--"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (current.requiresMux) {
                                    Text(
                                        text = stringResource(R.string.requires_mux),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                        }

                        if (isLiteMp3Blocked) {
                            Text(
                                text = stringResource(R.string.lite_mp3_notice),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            item {
                Button(
                    onClick = { selectedOption?.let(onStartDownload) },
                    enabled = selectedOption != null && !isLiteMp3Blocked,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.download_now))
                }
            }
        }
    }
}
