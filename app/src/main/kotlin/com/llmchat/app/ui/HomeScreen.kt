package com.llmchat.app.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.llmchat.app.R
import com.llmchat.app.llm.ModelLoadStatus
import com.llmchat.mcp.models.LocalModelEntry
import com.llmchat.mcp.models.ModelSource
import com.llmchat.mcp.models.formatBytes
import com.llmchat.mcp.protocol.McpSpec

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: ChatUiState,
    onSelectModel: (String) -> Unit,
    onOffloadModel: () -> Unit,
    onLoadModel: () -> Unit,
    onOpenChat: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenStore: () -> Unit,
) {
    val activeModel = state.activeModel
    val toolCount = state.cachedSchemas.values.sumOf { it.tools.size }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface,
            ),
            title = {
                Column {
                    Text(
                        text = "Local LLM Chat",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "On-device AI • Stateless MCP ${McpSpec.PROTOCOL_VERSION}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Active model hero card
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "ACTIVE MODEL",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f),
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = activeModel.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        val metaParts = buildList {
                            add(activeModel.source.label)
                            if (activeModel.quantization.isNotBlank()) add(activeModel.quantization)
                            if (activeModel.sizeBytes > 0L) add(formatBytes(activeModel.sizeBytes))
                        }
                        Text(
                            text = metaParts.joinToString(" • "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                        )
                        val engineStatus = when (val st = state.modelLoadStatus) {
                            is ModelLoadStatus.Unloading -> "Offloading '${st.modelName}' from RAM…"
                            is ModelLoadStatus.Loading -> "Loading '${st.modelName}' into llama.cpp…"
                            is ModelLoadStatus.Ready -> "Loaded in llama.cpp RAM — real local inference active."
                            is ModelLoadStatus.Error -> "llama.cpp load error: ${st.message}"
                            ModelLoadStatus.Idle -> if (activeModel.source == ModelSource.BUILTIN_MOCK) {
                                "Built-in MCP mock responder active."
                            } else {
                                "Offloaded from RAM. Tap Load to enable Chat."
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = engineStatus,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.modelLoadStatus is ModelLoadStatus.Error) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                            },
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onOpenChat,
                                enabled = state.isChatReady,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_chat),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Chat")
                            }
                            if (activeModel.source != ModelSource.BUILTIN_MOCK) {
                                if (state.modelLoadStatus is ModelLoadStatus.Ready) {
                                    OutlinedButton(onClick = onOffloadModel) {
                                        Text("Offload")
                                    }
                                } else if (state.modelLoadStatus is ModelLoadStatus.Idle ||
                                    state.modelLoadStatus is ModelLoadStatus.Error
                                ) {
                                    OutlinedButton(onClick = onLoadModel) {
                                        Text("Load")
                                    }
                                }
                            }
                            OutlinedButton(onClick = onOpenModels) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_models),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Models")
                            }
                        }
                    }
                }
            }

            // Quick stats row
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StatCard(
                        modifier = Modifier.weight(1f),
                        label = "Local Models",
                        value = "${state.availableModels.size}",
                        subtitle = if (state.activeDownloadCount > 0) {
                            "${state.activeDownloadCount} downloading"
                        } else {
                            "Ready to select"
                        },
                        onClick = onOpenModels,
                    )
                    StatCard(
                        modifier = Modifier.weight(1f),
                        label = "MCP Plugins",
                        value = "${state.plugins.size}",
                        subtitle = "$toolCount tool(s) active",
                        onClick = onOpenStore,
                    )
                }
            }

            // Select Model list header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Select LLM Model",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    TextButton(onClick = onOpenModels) {
                        Text("Import / Download")
                    }
                }
            }

            items(state.availableModels, key = { it.id }) { model ->
                SelectableModelCard(
                    model = model,
                    selected = model.id == activeModel.id,
                    onSelect = { onSelectModel(model.id) },
                )
            }

            if (state.availableModels.size <= 1) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        ),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "Add your first GGUF model",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Open the Models tab to import a .gguf file from phone storage or download Qwen 2.5, Llama 3.2, Gemma 2, or SmolLM2 from Hugging Face with pause & resume support.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(onClick = onOpenModels) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_download),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Open Model Manager")
                            }
                        }
                    }
                }
            }

            // MCP hint footer
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenStore() },
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Build,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Zero-setup MCP Tools",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Tap to browse QuickJS & AIDL plugins in Store",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun StatCard(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Card(
        modifier = modifier.clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SelectableModelCard(
    model: LocalModelEntry,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            },
        ),
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = onSelect)
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = model.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (selected) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "Active",
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                val details = buildList {
                    add(model.source.label)
                    if (model.parametersLabel.isNotBlank() && model.parametersLabel != "0B") add(model.parametersLabel)
                    if (model.quantization.isNotBlank()) add(model.quantization)
                    if (model.sizeBytes > 0L) add(formatBytes(model.sizeBytes))
                }
                Text(
                    text = details.joinToString(" • "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
