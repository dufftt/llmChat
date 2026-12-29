package com.llmchat.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.llmchat.app.R

enum class AppTab(val label: String) {
    HOME("Home"),
    CHAT("Chat"),
    MODELS("Models"),
    STORE("Store"),
}

@Composable
fun AppRoot(viewModel: ChatViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var currentTab by rememberSaveable { mutableStateOf(AppTab.HOME) }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = currentTab == AppTab.HOME,
                    onClick = { currentTab = AppTab.HOME },
                    icon = { Icon(Icons.Default.Home, contentDescription = "Home") },
                    label = { Text(AppTab.HOME.label) },
                )
                NavigationBarItem(
                    selected = currentTab == AppTab.CHAT,
                    enabled = state.isChatReady || currentTab == AppTab.CHAT,
                    onClick = { currentTab = AppTab.CHAT },
                    icon = { Icon(painterResource(R.drawable.ic_chat), contentDescription = "Chat") },
                    label = { Text(AppTab.CHAT.label) },
                )
                NavigationBarItem(
                    selected = currentTab == AppTab.MODELS,
                    onClick = { currentTab = AppTab.MODELS },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (state.activeDownloadCount > 0) {
                                    Badge { Text("${state.activeDownloadCount}") }
                                }
                            }
                        ) {
                            Icon(painterResource(R.drawable.ic_models), contentDescription = "Models")
                        }
                    },
                    label = { Text(AppTab.MODELS.label) },
                )
                NavigationBarItem(
                    selected = currentTab == AppTab.STORE,
                    onClick = { currentTab = AppTab.STORE },
                    icon = { Icon(Icons.Default.ShoppingCart, contentDescription = "Store") },
                    label = { Text(AppTab.STORE.label) },
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (currentTab) {
                AppTab.HOME -> HomeScreen(
                    state = state,
                    onSelectModel = viewModel::selectModel,
                    onOffloadModel = viewModel::offloadActiveModel,
                    onLoadModel = viewModel::loadSelectedModel,
                    onOpenChat = { currentTab = AppTab.CHAT },
                    onOpenModels = { currentTab = AppTab.MODELS },
                    onOpenStore = { currentTab = AppTab.STORE },
                )

                AppTab.CHAT -> ChatScreen(
                    viewModel = viewModel,
                    onSwitchModel = { currentTab = AppTab.HOME },
                )

                AppTab.MODELS -> ModelManagerScreen(
                    state = state,
                    onImportLocalGguf = viewModel::importLocalGguf,
                    onSelectModel = viewModel::selectModel,
                    onOffloadModel = viewModel::offloadActiveModel,
                    onRemoveImportedModel = viewModel::removeImportedModel,
                    onSearchChanged = viewModel::onModelSearchChanged,
                    onCustomUrlChanged = viewModel::onCustomModelUrlChanged,
                    onAddCustomUrl = viewModel::addCustomModelUrl,
                    onRemoveCustomSpec = viewModel::removeCustomModelSpec,
                    onStartOrResumeDownload = viewModel::startOrResumeDownload,
                    onPauseDownload = viewModel::pauseDownload,
                    onPauseAllDownloads = viewModel::pauseAllDownloads,
                    onCancelDownload = viewModel::cancelDownload,
                    onDeleteDownloadedModel = viewModel::deleteDownloadedModel,
                    onClearBanners = viewModel::clearModelBanners,
                )

                AppTab.STORE -> ExtensionStoreScreen(
                    repoInput = state.repoInput,
                    repositories = state.repositories,
                    installedIds = state.installedExtensionIds,
                    discoveredTier2Packages = state.discoveredTier2Packages,
                    busyExtensionIds = state.busyExtensionIds,
                    isLoadingRepos = state.isLoadingRepos,
                    statusMessage = state.storeStatusMessage,
                    errorMessage = state.storeErrorMessage,
                    onRepoInputChanged = viewModel::onRepoInputChanged,
                    onAddRepo = viewModel::addRepository,
                    onRemoveRepo = viewModel::removeRepository,
                    onRefreshRepos = viewModel::refreshRepositories,
                    onScanTier2 = viewModel::scanTier2Extensions,
                    onInstallExtension = viewModel::installExtension,
                    onUninstallExtension = viewModel::uninstallExtension,
                )
            }
        }
    }
}
