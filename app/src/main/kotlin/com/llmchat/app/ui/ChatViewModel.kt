package com.llmchat.app.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.llmchat.app.data.AndroidExtensionStore
import com.llmchat.app.data.AndroidPluginKeyValueStore
import com.llmchat.app.data.ChatHistoryDatabase
import com.llmchat.app.data.ChatSessionSummary
import com.llmchat.app.llm.LlamaCppEngine
import com.llmchat.app.llm.ModelLoadStatus
import com.llmchat.app.models.ModelDownloadService
import com.llmchat.app.tier2.AidlPluginHandler
import com.llmchat.app.tier2.Tier2ApkInstaller
import com.llmchat.app.tier2.Tier2Discovery
import com.llmchat.mcp.llm.AgentEvent
import com.llmchat.mcp.llm.AgentLoop
import com.llmchat.mcp.llm.ChatMessage
import com.llmchat.mcp.llm.ChatRole
import com.llmchat.mcp.llm.LlmEngine
import com.llmchat.mcp.llm.LlmTurnResult
import com.llmchat.mcp.llm.MockLocalLlmEngine
import com.llmchat.mcp.models.CuratedHuggingFaceModels
import com.llmchat.mcp.models.DownloadStatus
import com.llmchat.mcp.models.HuggingFaceModelSpec
import com.llmchat.mcp.models.LocalModelEntry
import com.llmchat.mcp.models.ModelDownloadState
import com.llmchat.mcp.models.ModelSource
import com.llmchat.mcp.plugins.MockWeatherPlugin
import com.llmchat.mcp.protocol.ToolSchema
import com.llmchat.mcp.registry.ExtensionManifest
import com.llmchat.mcp.registry.ExtensionTier
import com.llmchat.mcp.router.CachedPluginTools
import com.llmchat.mcp.router.RegisteredPlugin
import com.llmchat.mcp.router.ToolDispatchTrace
import com.llmchat.mcp.router.UnifiedMcpRouter
import com.llmchat.mcp.tier1.McpPermissions
import com.llmchat.mcp.tier1.QuickJsPluginHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface UiTranscriptItem {
    val id: String

    data class Message(
        override val id: String,
        val isUser: Boolean,
        val text: String,
    ) : UiTranscriptItem

    data class ToolTrace(
        override val id: String,
        val trace: ToolDispatchTrace,
    ) : UiTranscriptItem
}

data class ChatUiState(
    val items: List<UiTranscriptItem> = emptyList(),
    val streamingReplyText: String = "",
    val inputText: String = "",
    val isGenerating: Boolean = false,
    val plugins: List<RegisteredPlugin> = emptyList(),
    val cachedSchemas: Map<String, CachedPluginTools> = emptyMap(),
    val activeQuickJsPluginIds: Set<String> = emptySet(),
    val modelName: String = "",
    val modelLoadStatus: ModelLoadStatus = ModelLoadStatus.Idle,
    val routerError: String? = null,
    // Chat history state (SQLite)
    val currentSessionId: String = "",
    val chatSessions: List<ChatSessionSummary> = emptyList(),
    // Extension Store state
    val repoInput: String = "",
    val repositories: List<RepoCatalogState> = emptyList(),
    val installedExtensionIds: Set<String> = emptySet(),
    val discoveredTier2Packages: Set<String> = emptySet(),
    val busyExtensionIds: Set<String> = emptySet(),
    val isLoadingRepos: Boolean = false,
    val storeStatusMessage: String? = null,
    val storeErrorMessage: String? = null,
    // Model selection & manager state
    val selectedModelId: String = CuratedHuggingFaceModels.MOCK_MODEL_ID,
    val importedModels: List<LocalModelEntry> = emptyList(),
    val customModelSpecs: List<HuggingFaceModelSpec> = emptyList(),
    val downloadStates: Map<String, ModelDownloadState> = emptyMap(),
    val modelSearchQuery: String = "",
    val customModelUrlInput: String = "",
    val modelStatusMessage: String? = null,
    val modelErrorMessage: String? = null,
) {
    val allCatalogSpecs: List<HuggingFaceModelSpec>
        get() = customModelSpecs + CuratedHuggingFaceModels.catalog

    val downloadedModels: List<LocalModelEntry>
        get() = downloadStates.values
            .filter { it.status == DownloadStatus.COMPLETED && !it.localPath.isNullOrBlank() }
            .map { state ->
                val spec = allCatalogSpecs.firstOrNull { it.id == state.modelId }
                LocalModelEntry(
                    id = state.modelId,
                    name = spec?.name ?: state.fileName.removeSuffix(".gguf"),
                    source = ModelSource.HUGGING_FACE,
                    uriOrPath = state.localPath!!,
                    sizeBytes = if (state.totalBytes > 0L) state.totalBytes else state.downloadedBytes,
                    quantization = spec?.quantization ?: "GGUF",
                    parametersLabel = spec?.parametersLabel ?: "",
                    contextLength = spec?.contextLength ?: 8192,
                    supportsTools = spec?.supportsTools ?: true,
                )
            }

    val availableModels: List<LocalModelEntry>
        get() = listOf(CuratedHuggingFaceModels.builtInMockEntry) + importedModels + downloadedModels

    val activeModel: LocalModelEntry
        get() = availableModels.firstOrNull { it.id == selectedModelId }
            ?: CuratedHuggingFaceModels.builtInMockEntry

    val activeDownloadCount: Int
        get() = downloadStates.values.count { it.status == DownloadStatus.DOWNLOADING }

    val isChatReady: Boolean
        get() = activeModel.source == ModelSource.BUILTIN_MOCK ||
            modelLoadStatus is ModelLoadStatus.Ready
}

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val router = UnifiedMcpRouter()
    private val mockEngine = MockLocalLlmEngine()
    private val llamaEngine = LlamaCppEngine(
        contentResolver = application.contentResolver,
        onToken = { token ->
            _uiState.update { it.copy(streamingReplyText = it.streamingReplyText + token) }
        },
    )

    private val activeEngineDelegate = object : LlmEngine {
        override val modelName: String
            get() = _uiState.value.activeModel.name

        override suspend fun generate(
            messages: List<ChatMessage>,
            availableTools: List<ToolSchema>,
        ): LlmTurnResult {
            val active = _uiState.value.activeModel
            return if (active.source == ModelSource.BUILTIN_MOCK) {
                mockEngine.generate(messages, availableTools)
            } else {
                if (!llamaEngine.isReady) {
                    val loaded = llamaEngine.loadModel(active)
                    if (loaded.isFailure) {
                        return LlmTurnResult.FinalText(
                            "Could not load '${active.name}': ${loaded.exceptionOrNull()?.message ?: "unknown error"}"
                        )
                    }
                }
                llamaEngine.generate(messages, availableTools)
            }
        }
    }

    private val agentLoop = AgentLoop(llmEngine = activeEngineDelegate, router = router)
    private val kvStore = AndroidPluginKeyValueStore(application.applicationContext)
    private val extensionStore = AndroidExtensionStore(application.applicationContext)
    private val historyDb = ChatHistoryDatabase(application.applicationContext)
    private val modelStore = ModelDownloadService.sharedStore(application.applicationContext)
    private val downloadManager = ModelDownloadService.sharedManager(application.applicationContext)
    private val tier2Installer = Tier2ApkInstaller(application.applicationContext)

    private val quickJsHandlers = LinkedHashMap<String, QuickJsPluginHandler>()
    private val aidlHandlers = LinkedHashMap<String, AidlPluginHandler>()

    private var llmHistory: List<ChatMessage> = emptyList()
    private var activeGenerationJob: Job? = null
    private var itemCounter = 0L

    private val _uiState = MutableStateFlow(
        ChatUiState(
            modelName = mockEngine.modelName,
            selectedModelId = modelStore.getSelectedModelId(),
        )
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            downloadManager.states.collect { states ->
                _uiState.update { it.copy(downloadStates = states) }
            }
        }
        viewModelScope.launch {
            llamaEngine.loadStatus.collect { status ->
                _uiState.update { it.copy(modelLoadStatus = status) }
            }
        }
        viewModelScope.launch {
            runCatching {
                downloadManager.initialize()
                loadModelsState()
                ModelDownloadService.registerSpecs(_uiState.value.allCatalogSpecs)
                restoreOrCreateChatSession()
                router.registerPlugin(MockWeatherPlugin())
                restoreInstalledOrSeedDefault()
                scanAndRegisterTier2Services()
                refreshRegistryState()
                refreshRepositories()

                // Auto-load previously selected real GGUF model in background.
                val active = _uiState.value.activeModel
                if (active.source != ModelSource.BUILTIN_MOCK) {
                    llamaEngine.loadModel(active)
                }
            }.onFailure { err ->
                _uiState.update { it.copy(routerError = err.message ?: "Failed to initialize app state") }
            }
        }
    }

    // ---- Chat History (SQLite) ----

    private suspend fun restoreOrCreateChatSession() {
        val sessions = historyDb.listSessions()
        if (sessions.isEmpty()) {
            createNewChatSessionInternal()
            return
        }
        val latest = sessions.first()
        val items = historyDb.loadItems(latest.id)
        itemCounter = items.size.toLong() + 1L
        llmHistory = rebuildLlmHistory(items)
        _uiState.update {
            it.copy(
                currentSessionId = latest.id,
                chatSessions = sessions,
                items = items.ifEmpty { listOf(welcomeMessage()) },
            )
        }
    }

    private suspend fun createNewChatSessionInternal(): String {
        val sessionId = "sess-${System.currentTimeMillis()}"
        historyDb.createSession(
            id = sessionId,
            title = "New Chat",
            modelId = _uiState.value.activeModel.id,
        )
        val welcome = welcomeMessage()
        historyDb.saveItem(sessionId, welcome, orderIndex = 0)
        llmHistory = emptyList()
        val sessions = historyDb.listSessions()
        _uiState.update {
            it.copy(
                currentSessionId = sessionId,
                chatSessions = sessions,
                items = listOf(welcome),
                streamingReplyText = "",
                routerError = null,
            )
        }
        return sessionId
    }

    fun startNewChatSession() {
        stopGeneration()
        viewModelScope.launch {
            createNewChatSessionInternal()
        }
    }

    fun openChatSession(sessionId: String) {
        stopGeneration()
        viewModelScope.launch {
            val items = historyDb.loadItems(sessionId)
            llmHistory = rebuildLlmHistory(items)
            _uiState.update {
                it.copy(
                    currentSessionId = sessionId,
                    items = items,
                    streamingReplyText = "",
                    routerError = null,
                )
            }
        }
    }

    fun deleteChatSession(sessionId: String) {
        viewModelScope.launch {
            historyDb.deleteSession(sessionId)
            val remaining = historyDb.listSessions()
            if (sessionId == _uiState.value.currentSessionId) {
                if (remaining.isNotEmpty()) {
                    val next = remaining.first()
                    val items = historyDb.loadItems(next.id)
                    llmHistory = rebuildLlmHistory(items)
                    _uiState.update {
                        it.copy(
                            currentSessionId = next.id,
                            chatSessions = remaining,
                            items = items,
                        )
                    }
                } else {
                    createNewChatSessionInternal()
                }
            } else {
                _uiState.update { it.copy(chatSessions = remaining) }
            }
        }
    }

    private fun rebuildLlmHistory(items: List<UiTranscriptItem>): List<ChatMessage> =
        items.filterIsInstance<UiTranscriptItem.Message>()
            .drop(if (items.firstOrNull() is UiTranscriptItem.Message && !(items.first() as UiTranscriptItem.Message).isUser) 1 else 0)
            .map { msg ->
                ChatMessage(
                    role = if (msg.isUser) ChatRole.USER else ChatRole.ASSISTANT,
                    content = msg.text,
                )
            }

    private fun welcomeMessage(): UiTranscriptItem.Message = UiTranscriptItem.Message(
        id = nextId(),
        isUser = false,
        text = "Ready to chat with ${_uiState.value.activeModel.name}! Select or download a .gguf model in Models to run real llama.cpp inference, and manage MCP plugins in Store.",
    )

    // ---- Model Selection & llama.cpp Loading ----

    private suspend fun loadModelsState() {
        val imported = modelStore.loadImportedModels()
        val customSpecs = modelStore.loadCustomSpecs()
        val selected = modelStore.getSelectedModelId()
        _uiState.update {
            it.copy(
                importedModels = imported,
                customModelSpecs = customSpecs,
                selectedModelId = selected,
            )
        }
    }

    fun selectModel(modelId: String) {
        stopGeneration()
        modelStore.setSelectedModelId(modelId)
        val entry = _uiState.value.availableModels.firstOrNull { it.id == modelId }
        _uiState.update {
            it.copy(
                selectedModelId = modelId,
                modelName = entry?.name ?: it.modelName,
                modelStatusMessage = entry?.let { m ->
                    if (m.source == ModelSource.BUILTIN_MOCK) "Switched to '${m.name}'."
                    else "Switching to '${m.name}'…"
                },
                modelErrorMessage = null,
            )
        }

        if (entry == null) return
        viewModelScope.launch {
            if (_uiState.value.currentSessionId.isNotEmpty()) {
                historyDb.updateSessionTitleAndTime(_uiState.value.currentSessionId, title = null, modelId = entry.id)
            }
            if (entry.source == ModelSource.BUILTIN_MOCK) {
                llamaEngine.unload()
            } else {
                val res = llamaEngine.loadModel(entry)
                if (res.isFailure) {
                    _uiState.update {
                        it.copy(
                            modelErrorMessage = "Failed to load '${entry.name}': ${res.exceptionOrNull()?.message}"
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(modelStatusMessage = "Loaded '${entry.name}' into llama.cpp.")
                    }
                }
            }
        }
    }

    fun offloadActiveModel() {
        stopGeneration()
        val prevName = _uiState.value.activeModel.name
        llamaEngine.unload()
        _uiState.update {
            it.copy(
                modelStatusMessage = "Offloaded '$prevName' — RAM freed. Tap Load to resume chatting.",
                modelErrorMessage = null,
            )
        }
    }

    fun loadSelectedModel() {
        val active = _uiState.value.activeModel
        if (active.source == ModelSource.BUILTIN_MOCK) return
        viewModelScope.launch {
            val res = llamaEngine.loadModel(active)
            if (res.isFailure) {
                _uiState.update {
                    it.copy(
                        modelErrorMessage = "Failed to load '${active.name}': ${res.exceptionOrNull()?.message}"
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        modelStatusMessage = "Loaded '${active.name}' into llama.cpp.",
                        modelErrorMessage = null,
                    )
                }
            }
        }
    }

    fun onModelSearchChanged(query: String) {
        _uiState.update { it.copy(modelSearchQuery = query) }
    }

    fun onCustomModelUrlChanged(url: String) {
        _uiState.update { it.copy(customModelUrlInput = url, modelErrorMessage = null) }
    }

    fun addCustomModelUrl() {
        val raw = _uiState.value.customModelUrlInput.trim()
        if (raw.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                val spec = CuratedHuggingFaceModels.fromCustomUrl(raw)
                val updated = (listOf(spec) + modelStore.loadCustomSpecs()).distinctBy { it.id }
                modelStore.saveCustomSpecs(updated)
                ModelDownloadService.registerSpecs(updated)
                _uiState.update {
                    it.copy(
                        customModelSpecs = updated,
                        customModelUrlInput = "",
                        modelStatusMessage = "Added '${spec.name}' to catalog.",
                        modelErrorMessage = null,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(modelErrorMessage = err.message ?: "Invalid model URL")
                }
            }
        }
    }

    fun removeCustomModelSpec(specId: String) {
        viewModelScope.launch {
            val updated = modelStore.loadCustomSpecs().filterNot { it.id == specId }
            modelStore.saveCustomSpecs(updated)
            ModelDownloadService.deleteModel(getApplication(), specId)
            _uiState.update {
                it.copy(
                    customModelSpecs = updated,
                    modelStatusMessage = "Removed custom model entry.",
                )
            }
        }
    }

    fun importLocalGguf(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val resolver = getApplication<Application>().contentResolver
                runCatching {
                    resolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }

                var displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "local-model.gguf"
                var sizeBytes = 0L
                withContext(Dispatchers.IO) {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                        ?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                                    displayName = cursor.getString(nameIdx)
                                }
                                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                                    sizeBytes = cursor.getLong(sizeIdx)
                                }
                            }
                        }
                }

                val isGguf = displayName.endsWith(".gguf", ignoreCase = true)
                val quant = Regex("Q[0-9]_[A-Za-z0-9_]+|F16|F32|IQ[0-9]_[A-Za-z0-9_]+", RegexOption.IGNORE_CASE)
                    .find(displayName)?.value?.uppercase() ?: "GGUF"
                val entry = LocalModelEntry(
                    id = "local.${uri.toString().hashCode().toUInt()}",
                    name = displayName.removeSuffix(".gguf").removeSuffix(".GGUF"),
                    source = ModelSource.LOCAL_STORAGE,
                    uriOrPath = uri.toString(),
                    sizeBytes = sizeBytes,
                    quantization = quant,
                    parametersLabel = "Local",
                    contextLength = 8192,
                )

                val updated = modelStore.loadImportedModels().filterNot { it.id == entry.id } + entry
                modelStore.saveImportedModels(updated)
                _uiState.update {
                    it.copy(
                        importedModels = updated,
                        modelStatusMessage = if (isGguf) {
                            "Imported '${entry.name}'. Loading into llama.cpp…"
                        } else {
                            "Imported '$displayName' (note: file does not end in .gguf)."
                        },
                        modelErrorMessage = null,
                    )
                }
                selectModel(entry.id)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(modelErrorMessage = err.message ?: "Failed to import model file")
                }
            }
        }
    }

    fun removeImportedModel(modelId: String) {
        viewModelScope.launch {
            val updated = modelStore.loadImportedModels().filterNot { it.id == modelId }
            modelStore.saveImportedModels(updated)
            if (_uiState.value.selectedModelId == modelId) {
                selectModel(CuratedHuggingFaceModels.MOCK_MODEL_ID)
            }
            _uiState.update {
                it.copy(
                    importedModels = updated,
                    modelStatusMessage = "Removed imported model reference (file kept on device).",
                )
            }
        }
    }

    fun startOrResumeDownload(spec: HuggingFaceModelSpec) {
        _uiState.update { it.copy(modelErrorMessage = null, modelStatusMessage = null) }
        ModelDownloadService.startOrResume(getApplication(), spec)
    }

    fun pauseDownload(modelId: String) {
        ModelDownloadService.pause(getApplication(), modelId)
    }

    fun pauseAllDownloads() {
        ModelDownloadService.pauseAll(getApplication())
    }

    fun cancelDownload(modelId: String) {
        ModelDownloadService.cancelAndStop(getApplication(), modelId)
        _uiState.update { it.copy(modelStatusMessage = "Download stopped and partial file cleared.") }
    }

    fun deleteDownloadedModel(modelId: String) {
        ModelDownloadService.deleteModel(getApplication(), modelId)
        if (_uiState.value.selectedModelId == modelId) {
            selectModel(CuratedHuggingFaceModels.MOCK_MODEL_ID)
        }
        _uiState.update { it.copy(modelStatusMessage = "Deleted downloaded model file.") }
    }

    fun clearModelBanners() {
        _uiState.update { it.copy(modelStatusMessage = null, modelErrorMessage = null) }
    }

    // ---- MCP Plugins & Extension Store ----

    private suspend fun restoreInstalledOrSeedDefault() {
        val persisted = extensionStore.loadInstalledRecords()
        if (persisted.isEmpty()) {
            val ddgAsset = withContext(Dispatchers.IO) {
                getApplication<Application>().assets
                    .open("plugins/ddg-search-1.0.0.js")
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
            }
            val ddgManifest = ExtensionManifest(
                id = MockLocalLlmEngine.DDG_PLUGIN_ID,
                name = "DuckDuckGo Search",
                version = "1.0.0",
                tier = ExtensionTier.TIER_1_JS,
                downloadUrl = "asset://plugins/ddg-search-1.0.0.js",
                permissions = setOf(McpPermissions.NETWORK_HTTP),
                description = "HTML search scraper running inside the QuickJS sandbox.",
            )
            extensionStore.installTier1(
                manifest = ddgManifest,
                grantedPermissions = ddgManifest.permissions,
                sourceRepoUrl = AndroidExtensionStore.SAMPLE_REPO_URL,
            )
            registerTier1Handler(ddgManifest, ddgAsset, ddgManifest.permissions)
            return
        }

        for (record in persisted) {
            if (record.manifest.tier != ExtensionTier.TIER_1_JS) continue
            val jsSource = extensionStore.readBundle(record.manifest.id) ?: continue
            runCatching {
                registerTier1Handler(record.manifest, jsSource, record.grantedPermissions)
            }
        }
    }

    private suspend fun registerTier1Handler(
        manifest: ExtensionManifest,
        jsSource: String,
        grantedPermissions: Set<String>,
    ) {
        quickJsHandlers.remove(manifest.id)?.dispose()
        val handler = QuickJsPluginHandler(
            manifest = manifest,
            jsSource = jsSource,
            grantedPermissions = grantedPermissions,
            keyValueStore = kvStore,
        )
        quickJsHandlers[manifest.id] = handler
        router.registerPlugin(handler, grantedPermissions = grantedPermissions)
    }

    fun onInputChanged(value: String) {
        _uiState.update { it.copy(inputText = value) }
    }

    fun onRepoInputChanged(value: String) {
        _uiState.update { it.copy(repoInput = value, storeErrorMessage = null) }
    }

    fun addRepository() {
        val url = _uiState.value.repoInput.trim()
        if (url.isEmpty()) return

        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingRepos = true, storeErrorMessage = null, storeStatusMessage = null) }
            runCatching {
                val index = extensionStore.fetchRepository(url)
                val updatedUrls = (extensionStore.loadRepoUrls() + url).distinct()
                extensionStore.saveRepoUrls(updatedUrls)
                _uiState.update {
                    it.copy(
                        repoInput = "",
                        storeStatusMessage = "Added '${index.repoName}' (${index.extensions.size} extension(s)).",
                    )
                }
                refreshRepositoriesInternal()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(storeErrorMessage = err.message ?: "Failed to add repository")
                }
            }
            _uiState.update { it.copy(isLoadingRepos = false) }
        }
    }

    fun removeRepository(url: String) {
        viewModelScope.launch {
            val updated = extensionStore.loadRepoUrls().filterNot { it == url }
            extensionStore.saveRepoUrls(updated)
            refreshRepositoriesInternal()
            _uiState.update { it.copy(storeStatusMessage = "Removed repository.") }
        }
    }

    fun refreshRepositories() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingRepos = true, storeErrorMessage = null) }
            refreshRepositoriesInternal()
            _uiState.update { it.copy(isLoadingRepos = false) }
        }
    }

    private suspend fun refreshRepositoriesInternal() {
        val urls = extensionStore.loadRepoUrls()
        val results = urls.map { url ->
            runCatching {
                val idx = extensionStore.fetchRepository(url)
                RepoCatalogState(
                    url = url,
                    repoName = idx.repoName,
                    repoVersion = idx.repoVersion,
                    extensions = idx.extensions,
                )
            }.getOrElse { err ->
                RepoCatalogState(
                    url = url,
                    repoName = url.substringAfterLast('/').ifBlank { "Repository" },
                    error = err.message ?: "Failed to load index.json",
                )
            }
        }
        _uiState.update { it.copy(repositories = results) }
    }

    fun scanTier2Extensions() {
        viewModelScope.launch {
            _uiState.update { it.copy(storeErrorMessage = null, storeStatusMessage = null) }
            runCatching {
                val count = scanAndRegisterTier2Services()
                refreshRegistryState()
                _uiState.update {
                    it.copy(storeStatusMessage = "Found $count installed Tier 2 AIDL extension(s).")
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(storeErrorMessage = err.message ?: "Tier 2 scan failed")
                }
            }
        }
    }

    private suspend fun scanAndRegisterTier2Services(): Int {
        val discovered = Tier2Discovery.discoverInstalled(getApplication())
        val activePkgs = discovered.map { it.packageName }.toSet()

        val removedKeys = aidlHandlers.keys.filterNot { it in activePkgs }
        for (pkg in removedKeys) {
            aidlHandlers.remove(pkg)?.unbind()
            router.unregisterPlugin(pkg)
        }

        for (service in discovered) {
            if (service.packageName in aidlHandlers) continue
            val manifest = service.toManifest()
            val handler = AidlPluginHandler(
                context = getApplication(),
                componentName = service.componentName,
                manifest = manifest,
            )
            runCatching {
                router.registerPlugin(handler, grantedPermissions = manifest.permissions)
                aidlHandlers[service.packageName] = handler
            }.onFailure {
                handler.unbind()
            }
        }
        return aidlHandlers.size
    }

    fun installExtension(
        manifest: ExtensionManifest,
        grantedPermissions: Set<String>,
        sourceRepoUrl: String,
    ) {
        if (manifest.tier == ExtensionTier.TIER_2_APK) {
            viewModelScope.launch {
                _uiState.update {
                    it.copy(
                        busyExtensionIds = it.busyExtensionIds + manifest.id,
                        storeErrorMessage = null,
                        storeStatusMessage = null,
                    )
                }
                runCatching {
                    val sha = tier2Installer.downloadVerifyAndPromptInstall(manifest)
                    _uiState.update {
                        it.copy(
                            storeStatusMessage = "Verified ${manifest.name} APK (sha256: ${sha.take(12)}…). Complete installation in Android prompt, then tap Scan Tier 2.",
                        )
                    }
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(storeErrorMessage = err.message ?: "APK install failed for ${manifest.name}")
                    }
                }
                _uiState.update { it.copy(busyExtensionIds = it.busyExtensionIds - manifest.id) }
            }
            return
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    busyExtensionIds = it.busyExtensionIds + manifest.id,
                    storeErrorMessage = null,
                    storeStatusMessage = null,
                )
            }
            runCatching {
                val loaded = extensionStore.installTier1(
                    manifest = manifest,
                    grantedPermissions = grantedPermissions,
                    sourceRepoUrl = sourceRepoUrl,
                )
                registerTier1Handler(manifest, loaded.jsSource, grantedPermissions)
                refreshRegistryState()
                _uiState.update {
                    it.copy(
                        storeStatusMessage = "Installed ${manifest.name} (sha256: ${loaded.sha256.take(12)}…).",
                    )
                }
            }.onFailure { err ->
                runCatching {
                    extensionStore.uninstall(manifest.id)
                    quickJsHandlers.remove(manifest.id)?.dispose()
                    router.unregisterPlugin(manifest.id)
                    refreshRegistryState()
                }
                _uiState.update {
                    it.copy(storeErrorMessage = err.message ?: "Install failed for ${manifest.name}")
                }
            }
            _uiState.update { it.copy(busyExtensionIds = it.busyExtensionIds - manifest.id) }
        }
    }

    fun uninstallExtension(extensionId: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    busyExtensionIds = it.busyExtensionIds + extensionId,
                    storeErrorMessage = null,
                    storeStatusMessage = null,
                )
            }
            runCatching {
                quickJsHandlers.remove(extensionId)?.dispose()
                router.unregisterPlugin(extensionId)
                extensionStore.uninstall(extensionId)
                refreshRegistryState()
                _uiState.update {
                    it.copy(storeStatusMessage = "Uninstalled $extensionId.")
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(storeErrorMessage = err.message ?: "Failed to uninstall $extensionId")
                }
            }
            _uiState.update { it.copy(busyExtensionIds = it.busyExtensionIds - extensionId) }
        }
    }

    fun stopGeneration() {
        llamaEngine.stopGeneration()
        activeGenerationJob?.cancel()
        activeGenerationJob = null
        _uiState.update { it.copy(isGenerating = false, streamingReplyText = "") }
    }

    fun sendMessage(overrideText: String? = null) {
        val text = (overrideText ?: _uiState.value.inputText).trim()
        if (text.isEmpty() || _uiState.value.isGenerating || !_uiState.value.isChatReady) return

        val sessionId = _uiState.value.currentSessionId.ifEmpty { "sess-${System.currentTimeMillis()}" }
        val userItem = UiTranscriptItem.Message(id = nextId(), isUser = true, text = text)
        val shouldAutoTitle = _uiState.value.items.count { it is UiTranscriptItem.Message && it.isUser } == 0
        val orderIndexBase = _uiState.value.items.size

        _uiState.update {
            it.copy(
                currentSessionId = sessionId,
                inputText = "",
                isGenerating = true,
                streamingReplyText = "",
                routerError = null,
                items = it.items + userItem,
            )
        }

        activeGenerationJob = viewModelScope.launch {
            runCatching {
                historyDb.saveItem(sessionId, userItem, orderIndex = orderIndexBase)
                if (shouldAutoTitle) {
                    historyDb.updateSessionTitleAndTime(
                        sessionId = sessionId,
                        title = text.take(42),
                        modelId = _uiState.value.activeModel.id,
                    )
                }

                var nextOrder = orderIndexBase + 1
                val outcome = agentLoop.runTurn(
                    conversationHistory = llmHistory,
                    userInput = text,
                ) { event ->
                    when (event) {
                        is AgentEvent.ToolCallCompleted -> {
                            val traceItem = UiTranscriptItem.ToolTrace(
                                id = nextId(),
                                trace = event.trace,
                            )
                            val savedOrder = nextOrder++
                            _uiState.update { state ->
                                state.copy(
                                    streamingReplyText = "",
                                    items = state.items + traceItem,
                                )
                            }
                            viewModelScope.launch {
                                historyDb.saveItem(sessionId, traceItem, orderIndex = savedOrder)
                            }
                        }
                        is AgentEvent.FinalResponse -> {
                            val replyItem = UiTranscriptItem.Message(
                                id = nextId(),
                                isUser = false,
                                text = event.message.content,
                            )
                            val savedOrder = nextOrder++
                            _uiState.update { state ->
                                state.copy(
                                    streamingReplyText = "",
                                    items = state.items + replyItem,
                                )
                            }
                            viewModelScope.launch {
                                historyDb.saveItem(sessionId, replyItem, orderIndex = savedOrder)
                                val updatedSessions = historyDb.listSessions()
                                _uiState.update { it.copy(chatSessions = updatedSessions) }
                            }
                        }
                        is AgentEvent.AssistantThought,
                        is AgentEvent.ToolCallStarted,
                        -> Unit
                    }
                }
                llmHistory = outcome.updatedHistory.filter { it.role != ChatRole.SYSTEM }
                refreshRegistryState()
            }.onFailure { err ->
                if (err !is kotlinx.coroutines.CancellationException) {
                    _uiState.update {
                        it.copy(routerError = err.message ?: "Error running agent turn")
                    }
                }
            }
            _uiState.update { it.copy(isGenerating = false, streamingReplyText = "") }
        }
    }

    fun refreshToolSchemas() {
        viewModelScope.launch {
            runCatching {
                router.listAllTools(forceRefresh = true)
                refreshRegistryState()
            }.onFailure { err ->
                _uiState.update { it.copy(routerError = err.message ?: "Schema refresh failed") }
            }
        }
    }

    fun disposeIdleRuntimesNow() {
        viewModelScope.launch {
            quickJsHandlers.values.forEach { it.dispose() }
            refreshRegistryState()
        }
    }

    private suspend fun refreshRegistryState() {
        val plugins = router.listPlugins()
        val cache = router.cacheSnapshot()
        val activeIds = quickJsHandlers.values
            .filter { it.isRuntimeActive }
            .map { it.manifest.id }
            .toSet()
        val installedIds = extensionStore.loadInstalledRecords()
            .map { it.manifest.id }
            .toSet()
        val discoveredPkgs = aidlHandlers.keys.toSet()
        _uiState.update {
            it.copy(
                plugins = plugins,
                cachedSchemas = cache,
                activeQuickJsPluginIds = activeIds,
                installedExtensionIds = installedIds,
                discoveredTier2Packages = discoveredPkgs,
            )
        }
    }

    private fun nextId(): String {
        itemCounter += 1
        return "ui-${System.currentTimeMillis()}-$itemCounter"
    }

    override fun onCleared() {
        // NOTE: Do NOT pause foreground downloads here — ModelDownloadService owns them!
        llamaEngine.unload()
        val handlersSnapshot = quickJsHandlers.values.toList()
        kotlinx.coroutines.runBlocking {
            handlersSnapshot.forEach { runCatching { it.dispose() } }
        }
        aidlHandlers.values.forEach { runCatching { it.unbind() } }
        aidlHandlers.clear()
        super.onCleared()
    }
}
