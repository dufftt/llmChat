package com.llmchat.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.llmchat.app.R
import com.llmchat.app.llm.ModelLoadStatus
import com.llmchat.mcp.models.DownloadStatus
import com.llmchat.mcp.models.HuggingFaceModelSpec
import com.llmchat.mcp.models.LocalModelEntry
import com.llmchat.mcp.models.ModelDownloadState
import com.llmchat.mcp.models.formatBytes
import com.llmchat.mcp.models.formatEta

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelManagerScreen(
    state: ChatUiState,
    onImportLocalGguf: (android.net.Uri) -> Unit,
    onSelectModel: (String) -> Unit,
    onOffloadModel: () -> Unit,
    onRemoveImportedModel: (String) -> Unit,
    onSearchChanged: (String) -> Unit,
    onCustomUrlChanged: (String) -> Unit,
    onAddCustomUrl: () -> Unit,
    onRemoveCustomSpec: (String) -> Unit,
    onStartOrResumeDownload: (HuggingFaceModelSpec) -> Unit,
    onPauseDownload: (String) -> Unit,
    onPauseAllDownloads: () -> Unit,
    onCancelDownload: (String) -> Unit,
    onDeleteDownloadedModel: (String) -> Unit,
    onClearBanners: () -> Unit,
) {
    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            onImportLocalGguf(uri)
        }
    }

    var showCustomUrlBox by remember { mutableStateOf(false) }

    val activeDownloads = remember(state.downloadStates, state.allCatalogSpecs) {
        state.downloadStates.values.filter {
            it.status == DownloadStatus.DOWNLOADING ||
                it.status == DownloadStatus.PAUSED ||
                it.status == DownloadStatus.FAILED
        }.sortedByDescending { it.status == DownloadStatus.DOWNLOADING }
    }

    val filteredCatalog = remember(state.allCatalogSpecs, state.modelSearchQuery) {
        val q = state.modelSearchQuery.trim().lowercase()
        if (q.isEmpty()) state.allCatalogSpecs
        else state.allCatalogSpecs.filter {
            it.name.lowercase().contains(q) ||
                it.repoId.lowercase().contains(q) ||
                it.quantization.lowercase().contains(q) ||
                it.parametersLabel.lowercase().contains(q)
        }
    }

    val customSpecIds = remember(state.customModelSpecs) {
        state.customModelSpecs.map { it.id }.toSet()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface,
            ),
            title = {
                Column {
                    Text(
                        text = "Model Manager",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${state.availableModels.size - 1} GGUF ready • ${state.activeDownloadCount} downloading",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            actions = {
                if (state.activeDownloadCount > 0) {
                    TextButton(onClick = onPauseAllDownloads) {
                        Icon(
                            painter = painterResource(R.drawable.ic_pause),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Pause All")
                    }
                }
            },
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Import local GGUF card
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_folder),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Import GGUF from Storage",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Pick an already-downloaded .gguf model via Android file picker.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(onClick = { filePicker.launch(arrayOf("*/*")) }) {
                            Text("Browse")
                        }
                    }
                }
            }

            // Status / error banners
            state.modelStatusMessage?.let { msg ->
                item {
                    ModelBanner(text = msg, isError = false, onDismiss = onClearBanners)
                }
            }
            state.modelErrorMessage?.let { err ->
                item {
                    ModelBanner(text = err, isError = true, onDismiss = onClearBanners)
                }
            }

            // Active / Paused / Failed Download Manager Queue
            if (activeDownloads.isNotEmpty()) {
                item {
                    Text(
                        text = "Downloads (${activeDownloads.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                items(activeDownloads, key = { "dl::${it.modelId}" }) { dl ->
                    val spec = state.allCatalogSpecs.firstOrNull { it.id == dl.modelId }
                    if (spec != null) {
                        ActiveDownloadCard(
                            spec = spec,
                            download = dl,
                            onPause = { onPauseDownload(spec.id) },
                            onResume = { onStartOrResumeDownload(spec) },
                            onCancel = { onCancelDownload(spec.id) },
                        )
                    }
                }
            }

            // Imported local storage files
            if (state.importedModels.isNotEmpty()) {
                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                    Text(
                        text = "Imported from Storage (${state.importedModels.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                items(state.importedModels, key = { "imp::${it.id}" }) { model ->
                    val isLoaded = (state.modelLoadStatus as? ModelLoadStatus.Ready)?.modelId == model.id
                    ImportedModelCard(
                        model = model,
                        isSelected = state.selectedModelId == model.id,
                        isLoaded = isLoaded,
                        onSelect = { onSelectModel(model.id) },
                        onOffload = onOffloadModel,
                        onRemove = { onRemoveImportedModel(model.id) },
                    )
                }
            }

            // Hugging Face Catalog header + search + custom URL toggle
            item {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Hugging Face GGUF Models",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    TextButton(onClick = { showCustomUrlBox = !showCustomUrlBox }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Custom URL")
                    }
                }
            }

            if (showCustomUrlBox) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = "Add Hugging Face / Direct GGUF URL",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Medium,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = state.customModelUrlInput,
                                    onValueChange = onCustomUrlChanged,
                                    modifier = Modifier.weight(1f),
                                    placeholder = { Text("https://huggingface.co/.../resolve/main/model.gguf") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Button(
                                    onClick = {
                                        onAddCustomUrl()
                                        showCustomUrlBox = false
                                    },
                                    enabled = state.customModelUrlInput.isNotBlank(),
                                ) {
                                    Text("Add")
                                }
                            }
                        }
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = state.modelSearchQuery,
                    onValueChange = onSearchChanged,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Search Qwen, Llama, Gemma, SmolLM, Phi...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (state.modelSearchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchChanged("") }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                )
            }

            items(filteredCatalog, key = { it.id }) { spec ->
                val dlState = state.downloadStates[spec.id]
                val isSelected = state.selectedModelId == spec.id
                val isLoaded = (state.modelLoadStatus as? ModelLoadStatus.Ready)?.modelId == spec.id
                val isCustom = spec.id in customSpecIds
                HuggingFaceModelCard(
                    spec = spec,
                    downloadState = dlState,
                    isSelected = isSelected,
                    isLoaded = isLoaded,
                    isCustom = isCustom,
                    onDownloadOrResume = { onStartOrResumeDownload(spec) },
                    onPause = { onPauseDownload(spec.id) },
                    onCancel = { onCancelDownload(spec.id) },
                    onSelect = { onSelectModel(spec.id) },
                    onOffload = onOffloadModel,
                    onDeleteFile = { onDeleteDownloadedModel(spec.id) },
                    onRemoveCustom = { onRemoveCustomSpec(spec.id) },
                )
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun ActiveDownloadCard(
    spec: HuggingFaceModelSpec,
    download: ModelDownloadState,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = spec.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val statusLabel = when (download.status) {
                        DownloadStatus.DOWNLOADING -> "Downloading"
                        DownloadStatus.PAUSED -> "Paused"
                        DownloadStatus.FAILED -> "Failed"
                        else -> download.status.name
                    }
                    val pct = (download.progress * 100f).toInt()
                    val sizeLine = if (download.totalBytes > 0L) {
                        "${formatBytes(download.downloadedBytes)} / ${formatBytes(download.totalBytes)} ($pct%)"
                    } else {
                        formatBytes(download.downloadedBytes)
                    }
                    Text(
                        text = "$statusLabel • $sizeLine",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (download.status == DownloadStatus.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                if (download.status == DownloadStatus.DOWNLOADING && download.speedBytesPerSec > 0L) {
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = "${formatBytes(download.speedBytesPerSec)}/s",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        val eta = formatEta(download.etaSeconds)
                        if (eta.isNotEmpty()) {
                            Text(
                                text = "ETA $eta",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            if (download.totalBytes > 0L) {
                LinearProgressIndicator(
                    progress = { download.progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (download.status == DownloadStatus.DOWNLOADING) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            download.errorMessage?.let { err ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = err,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (download.status) {
                    DownloadStatus.DOWNLOADING -> {
                        OutlinedButton(onClick = onPause) {
                            Icon(
                                painter = painterResource(R.drawable.ic_pause),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Pause")
                        }
                    }
                    DownloadStatus.PAUSED -> {
                        Button(onClick = onResume) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Resume")
                        }
                    }
                    DownloadStatus.FAILED -> {
                        Button(onClick = onResume) {
                            Text("Retry")
                        }
                    }
                    else -> Unit
                }
                TextButton(onClick = onCancel) {
                    Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Stop & Clear")
                }
            }
        }
    }
}

@Composable
private fun ImportedModelCard(
    model: LocalModelEntry,
    isSelected: Boolean,
    isLoaded: Boolean,
    onSelect: () -> Unit,
    onOffload: () -> Unit,
    onRemove: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
        ),
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = model.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildList {
                        add(model.quantization)
                        if (model.sizeBytes > 0L) add(formatBytes(model.sizeBytes))
                        add("Device storage")
                    }.joinToString(" • "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (isSelected && isLoaded) {
                TextButton(onClick = onOffload) {
                    Text("Offload")
                }
            } else if (isSelected) {
                TextButton(onClick = onSelect) {
                    Text("Load")
                }
            } else {
                TextButton(onClick = onSelect) {
                    Text("Use")
                }
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Default.Delete, contentDescription = "Remove reference")
            }
        }
    }
}

@Composable
private fun HuggingFaceModelCard(
    spec: HuggingFaceModelSpec,
    downloadState: ModelDownloadState?,
    isSelected: Boolean,
    isLoaded: Boolean,
    isCustom: Boolean,
    onDownloadOrResume: () -> Unit,
    onPause: () -> Unit,
    onCancel: () -> Unit,
    onSelect: () -> Unit,
    onOffload: () -> Unit,
    onDeleteFile: () -> Unit,
    onRemoveCustom: () -> Unit,
) {
    val status = downloadState?.status ?: DownloadStatus.NOT_STARTED

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = spec.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (isSelected && status == DownloadStatus.COMPLETED) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "Selected",
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Text(
                        text = spec.repoId,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = spec.quantization,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = spec.description,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(modifier = Modifier.height(6.dp))
            val specsRow = buildList {
                if (spec.parametersLabel.isNotBlank()) add(spec.parametersLabel)
                if (spec.approxSizeBytes > 0L) add("~${formatBytes(spec.approxSizeBytes)}")
                add("${spec.recommendedRamGb} GB+ RAM")
                add("${spec.contextLength / 1024}K ctx")
            }
            Text(
                text = specsRow.joinToString(" • "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )

            // Inline progress indicator for active/paused downloads
            if (downloadState != null &&
                (status == DownloadStatus.DOWNLOADING || status == DownloadStatus.PAUSED) &&
                downloadState.totalBytes > 0L
            ) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { downloadState.progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (status) {
                        DownloadStatus.NOT_STARTED,
                        DownloadStatus.CANCELLED,
                        -> {
                            Button(onClick = onDownloadOrResume) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_download),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Download")
                            }
                        }
                        DownloadStatus.DOWNLOADING -> {
                            OutlinedButton(onClick = onPause) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_pause),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Pause")
                            }
                            TextButton(onClick = onCancel) {
                                Text("Stop")
                            }
                        }
                        DownloadStatus.PAUSED -> {
                            Button(onClick = onDownloadOrResume) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Resume")
                            }
                            TextButton(onClick = onCancel) {
                                Text("Stop")
                            }
                        }
                        DownloadStatus.FAILED -> {
                            Button(onClick = onDownloadOrResume) {
                                Text("Retry")
                            }
                            TextButton(onClick = onCancel) {
                                Text("Clear")
                            }
                        }
                        DownloadStatus.COMPLETED -> {
                            if (isSelected && isLoaded) {
                                OutlinedButton(onClick = onOffload) {
                                    Text("Offload")
                                }
                            } else if (isSelected) {
                                Button(onClick = onSelect) {
                                    Text("Load")
                                }
                            } else {
                                Button(onClick = onSelect) {
                                    Text("Use Model")
                                }
                            }
                            TextButton(onClick = onDeleteFile) {
                                Text("Delete")
                            }
                        }
                    }
                }
                if (isCustom) {
                    IconButton(onClick = onRemoveCustom) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Remove custom model",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelBanner(
    text: String,
    isError: Boolean,
    onDismiss: () -> Unit,
) {
    Surface(
        color = if (isError) {
            MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
        } else {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
        },
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSecondaryContainer
                },
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
            }
        }
    }
}
