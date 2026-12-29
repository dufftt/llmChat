package com.llmchat.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import com.llmchat.app.data.ChatSessionSummary
import com.llmchat.app.llm.ModelLoadStatus
import com.llmchat.mcp.models.ModelSource
import com.llmchat.mcp.protocol.DefaultJson
import com.llmchat.mcp.protocol.McpSpec
import com.llmchat.mcp.router.CachedPluginTools
import com.llmchat.mcp.router.RegisteredPlugin
import com.llmchat.mcp.router.ToolDispatchTrace
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

private val PrettyJson = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    onSwitchModel: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    var showToolsSheet by remember { mutableStateOf(false) }
    var showHistorySheet by remember { mutableStateOf(false) }
    var userPinnedToBottom by remember { mutableStateOf(true) }

    val toolCount = state.cachedSchemas.values.sumOf { it.tools.size }
    val activeModel = state.activeModel
    val hasStreamingBubble = state.streamingReplyText.isNotEmpty()
    val totalListItems = state.items.size + if (hasStreamingBubble) 1 else 0

    // Consider user "near bottom" when the last item is visible or within 1 item of bottom.
    val isNearBottom by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val total = layout.totalItemsCount
            if (total == 0) true
            else {
                val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= total - 2
            }
        }
    }

    // Track manual scrolling so auto-scroll pauses if user scrolls up to read older messages.
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) {
            userPinnedToBottom = isNearBottom
        }
    }

    // Force-pin to bottom whenever a new user message is appended.
    val lastMessageIsUser = (state.items.lastOrNull() as? UiTranscriptItem.Message)?.isUser == true
    LaunchedEffect(state.items.size) {
        if (lastMessageIsUser) {
            userPinnedToBottom = true
        }
        if (userPinnedToBottom && totalListItems > 0) {
            listState.scrollToItem(totalListItems - 1, scrollOffset = Int.MAX_VALUE)
        }
    }

    // Instant, jitter-free auto-scroll while tokens stream in (only when pinned to bottom).
    LaunchedEffect(state.streamingReplyText.length) {
        if (userPinnedToBottom && hasStreamingBubble && totalListItems > 0) {
            listState.scrollToItem(totalListItems - 1, scrollOffset = Int.MAX_VALUE)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
    ) {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface,
            ),
            title = {
                Column(modifier = Modifier.clickable(onClick = onSwitchModel)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = activeModel.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Switch model",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    val loadHint = when (val st = state.modelLoadStatus) {
                        is ModelLoadStatus.Unloading -> "Offloading…"
                        is ModelLoadStatus.Loading -> "Loading…"
                        is ModelLoadStatus.Ready -> "llama.cpp ready"
                        is ModelLoadStatus.Error -> "Load error"
                        ModelLoadStatus.Idle -> if (activeModel.source == ModelSource.BUILTIN_MOCK) {
                            activeModel.source.label
                        } else {
                            "Offloaded (tap Load)"
                        }
                    }
                    Text(
                        text = "$loadHint • MCP ${McpSpec.PROTOCOL_VERSION} • $toolCount tool(s)",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.modelLoadStatus is ModelLoadStatus.Error) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            navigationIcon = {
                IconButton(onClick = { showHistorySheet = true }) {
                    Icon(
                        imageVector = Icons.Default.Menu,
                        contentDescription = "Chat history",
                    )
                }
            },
            actions = {
                if (activeModel.source != ModelSource.BUILTIN_MOCK) {
                    when (state.modelLoadStatus) {
                        is ModelLoadStatus.Ready -> {
                            TextButton(onClick = viewModel::offloadActiveModel) {
                                Text("Offload")
                            }
                        }
                        ModelLoadStatus.Idle,
                        is ModelLoadStatus.Error,
                        -> {
                            TextButton(onClick = viewModel::loadSelectedModel) {
                                Text("Load")
                            }
                        }
                        else -> Unit
                    }
                }
                IconButton(onClick = viewModel::startNewChatSession) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "New chat",
                    )
                }
                TextButton(onClick = { showToolsSheet = true }) {
                    Icon(
                        imageVector = Icons.Default.Build,
                        contentDescription = "MCP Tools",
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("$toolCount")
                }
            },
        )

        state.routerError?.let { err ->
            Surface(
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(
                    text = err,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(state.items, key = { it.id }) { item ->
                    when (item) {
                        is UiTranscriptItem.Message -> ChatBubble(item = item)
                        is UiTranscriptItem.ToolTrace -> ToolTraceCard(trace = item.trace)
                    }
                }
                if (state.streamingReplyText.isNotEmpty()) {
                    item(key = "streaming-reply") {
                        ChatBubble(
                            item = UiTranscriptItem.Message(
                                id = "streaming-reply",
                                isUser = false,
                                text = state.streamingReplyText,
                            )
                        )
                    }
                }
            }

            if (!isNearBottom && totalListItems > 0) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    tonalElevation = 4.dp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp)
                        .clickable {
                            userPinnedToBottom = true
                            coroutineScope.launch {
                                listState.animateScrollToItem(totalListItems - 1)
                            }
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Jump to latest",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (state.isGenerating) "Follow generation" else "Jump to latest",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface),
        ) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
            if (!state.isChatReady) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val message = when (val st = state.modelLoadStatus) {
                            is ModelLoadStatus.Unloading -> "Offloading '${st.modelName}'…"
                            is ModelLoadStatus.Loading -> "Loading '${st.modelName}' into llama.cpp…"
                            is ModelLoadStatus.Error -> "Load failed: ${st.message}"
                            else -> "Model is offloaded. Load it to enable chat."
                        }
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.modelLoadStatus is ModelLoadStatus.Error) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.weight(1f),
                        )
                        if (state.modelLoadStatus is ModelLoadStatus.Idle ||
                            state.modelLoadStatus is ModelLoadStatus.Error
                        ) {
                            TextButton(onClick = viewModel::loadSelectedModel) {
                                Text("Load")
                            }
                        }
                    }
                }
            }
            QuickPromptRow(
                enabled = !state.isGenerating && state.isChatReady,
                onSelectPrompt = { viewModel.sendMessage(it) },
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = state.inputText,
                    onValueChange = viewModel::onInputChanged,
                    enabled = state.isChatReady,
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            if (state.isChatReady) "Message ${activeModel.name}..."
                            else "Load model to start chatting..."
                        )
                    },
                    singleLine = false,
                    maxLines = 4,
                    shape = RoundedCornerShape(24.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = when {
                        state.isGenerating -> MaterialTheme.colorScheme.errorContainer
                        state.inputText.isNotBlank() && state.isChatReady -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                ) {
                    IconButton(
                        onClick = {
                            if (state.isGenerating) viewModel.stopGeneration() else viewModel.sendMessage()
                        },
                        enabled = state.isGenerating || (state.inputText.isNotBlank() && state.isChatReady),
                    ) {
                        if (state.isGenerating) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Stop generation",
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Send",
                                tint = if (state.inputText.isNotBlank() && state.isChatReady) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showToolsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showToolsSheet = false },
            sheetState = sheetState,
        ) {
            ToolsRegistrySheet(
                plugins = state.plugins,
                cachedSchemas = state.cachedSchemas,
                activeQuickJsPluginIds = state.activeQuickJsPluginIds,
                onRefresh = viewModel::refreshToolSchemas,
                onDisposeRuntimes = viewModel::disposeIdleRuntimesNow,
            )
        }
    }

    if (showHistorySheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showHistorySheet = false },
            sheetState = sheetState,
        ) {
            ChatHistorySheet(
                sessions = state.chatSessions,
                currentSessionId = state.currentSessionId,
                onNewChat = {
                    showHistorySheet = false
                    viewModel.startNewChatSession()
                },
                onSelectSession = { id ->
                    showHistorySheet = false
                    viewModel.openChatSession(id)
                },
                onDeleteSession = viewModel::deleteChatSession,
            )
        }
    }
}

@Composable
private fun ChatHistorySheet(
    sessions: List<ChatSessionSummary>,
    currentSessionId: String,
    onNewChat: () -> Unit,
    onSelectSession: (String) -> Unit,
    onDeleteSession: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    text = "Chat History (SQLite)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "${sessions.size} saved conversation(s)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onNewChat) {
                Text("+ New Chat")
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        sessions.forEach { session ->
            val selected = session.id == currentSessionId
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clickable { onSelectSession(session.id) },
                colors = CardDefaults.cardColors(
                    containerColor = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = session.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${session.messageCount} message(s)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { onDeleteSession(session.id) }) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Delete conversation",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickPromptRow(
    enabled: Boolean,
    onSelectPrompt: (String) -> Unit,
) {
    val suggestions = listOf(
        "Search Kotlin Multiplatform",
        "Wiki Kotlin",
        "Weather in Tokyo?",
        "What tools do you have?",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        suggestions.forEach { prompt ->
            AssistChip(
                onClick = { onSelectPrompt(prompt) },
                enabled = enabled,
                label = { Text(prompt, maxLines = 1) },
            )
        }
    }
}

@Composable
private fun ChatBubble(item: UiTranscriptItem.Message) {
    val alignment = if (item.isUser) Alignment.CenterEnd else Alignment.CenterStart
    val containerColor = if (item.isUser) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val contentColor = if (item.isUser) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val shape = if (item.isUser) {
        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 4.dp)
    } else {
        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 4.dp, bottomEnd = 18.dp)
    }

    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = alignment) {
        Surface(
            color = containerColor,
            shape = shape,
            tonalElevation = if (item.isUser) 0.dp else 1.dp,
            modifier = Modifier.widthIn(max = 310.dp),
        ) {
            Text(
                text = item.text,
                color = contentColor,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun ToolTraceCard(trace: ToolDispatchTrace) {
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = if (trace.isError) Icons.Default.Warning else Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = if (trace.isError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.secondary
                    },
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "MCP Tool: ${trace.pluginId}/${trace.toolName}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "JSON-RPC 2.0 • ${trace.durationMs}ms • Tap to ${if (expanded) "hide" else "inspect"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = if (expanded) {
                        Icons.Default.KeyboardArrowUp
                    } else {
                        Icons.Default.KeyboardArrowDown
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 10.dp)) {
                    JsonCodeBlock(title = "Request", rawJson = trace.requestJson)
                    Spacer(modifier = Modifier.height(8.dp))
                    JsonCodeBlock(title = "Response", rawJson = trace.responseJson)
                }
            }
        }
    }
}

@Composable
private fun JsonCodeBlock(title: String, rawJson: String) {
    val formatted = remember(rawJson) { prettyPrintJson(rawJson) }
    Text(
        text = title,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
    )
    Spacer(modifier = Modifier.height(4.dp))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .horizontalScroll(rememberScrollState())
            .padding(10.dp),
    ) {
        Text(
            text = formatted,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun ToolsRegistrySheet(
    plugins: List<RegisteredPlugin>,
    cachedSchemas: Map<String, CachedPluginTools>,
    activeQuickJsPluginIds: Set<String>,
    onRefresh: () -> Unit,
    onDisposeRuntimes: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Unified MCP Tool Registry",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Stateless protocol ${McpSpec.PROTOCOL_VERSION}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (activeQuickJsPluginIds.isNotEmpty()) {
                TextButton(onClick = onDisposeRuntimes) {
                    Text("Free JS RAM")
                }
            }
            IconButton(onClick = onRefresh) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh tool schemas")
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (plugins.isEmpty()) {
            Text(
                text = "No plugins registered yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            plugins.forEach { plugin ->
                val cached = cachedSchemas[plugin.manifest.id]
                val isQuickJsActive = plugin.manifest.id in activeQuickJsPluginIds
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "${plugin.manifest.name} (${plugin.manifest.version})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "ID: ${plugin.manifest.id} • Tier: ${plugin.manifest.tier.wireValue}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (plugin.manifest.tier.wireValue == "TIER_1_JS") {
                            Text(
                                text = "QuickJS VM: ${if (isQuickJsActive) "Active (auto-disposes idle)" else "Idle / Disposed (0 RAM)"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isQuickJsActive) {
                                    MaterialTheme.colorScheme.tertiary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        if (plugin.grantedPermissions.isNotEmpty()) {
                            Text(
                                text = "Permissions: ${plugin.grantedPermissions.sorted().joinToString()}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (cached != null) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Schema Cache: ttlMs=${cached.cachePolicy.ttlMs}, scope=${cached.cachePolicy.cacheScope.wireValue}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                            cached.tools.forEach { tool ->
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "• ${tool.qualifiedName}: ${tool.description}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun prettyPrintJson(raw: String): String {
    return runCatching {
        val obj = DefaultJson.parseToJsonElement(raw) as JsonObject
        PrettyJson.encodeToString(JsonObject.serializer(), obj)
    }.getOrDefault(raw)
}
