package com.llmchat.app.ui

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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.llmchat.app.data.AndroidExtensionStore
import com.llmchat.mcp.registry.ExtensionManifest
import com.llmchat.mcp.registry.ExtensionTier

data class RepoCatalogState(
    val url: String,
    val repoName: String,
    val repoVersion: Int = 1,
    val extensions: List<ExtensionManifest> = emptyList(),
    val error: String? = null,
)

private data class PendingInstallRequest(
    val manifest: ExtensionManifest,
    val sourceRepoUrl: String,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtensionStoreScreen(
    repoInput: String,
    repositories: List<RepoCatalogState>,
    installedIds: Set<String>,
    discoveredTier2Packages: Set<String>,
    busyExtensionIds: Set<String>,
    isLoadingRepos: Boolean,
    statusMessage: String?,
    errorMessage: String?,
    onRepoInputChanged: (String) -> Unit,
    onAddRepo: () -> Unit,
    onRemoveRepo: (String) -> Unit,
    onRefreshRepos: () -> Unit,
    onScanTier2: () -> Unit,
    onInstallExtension: (ExtensionManifest, Set<String>, String) -> Unit,
    onUninstallExtension: (String) -> Unit,
) {
    var pendingInstall by remember { mutableStateOf<PendingInstallRequest?>(null) }

    val catalogEntries = remember(repositories) {
        repositories.flatMap { repo ->
            repo.extensions.map { ext -> ext to repo.url }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text(
                        text = "Extension Store",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${repositories.size} repo(s) • ${installedIds.size} installed",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            actions = {
                IconButton(
                    onClick = onRefreshRepos,
                    enabled = !isLoadingRepos,
                ) {
                    if (isLoadingRepos) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh repositories")
                    }
                }
            },
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                AddRepositoryCard(
                    value = repoInput,
                    isLoading = isLoadingRepos,
                    onValueChange = onRepoInputChanged,
                    onAdd = onAddRepo,
                )
            }

            if (statusMessage != null) {
                item {
                    StatusBanner(
                        text = statusMessage,
                        isError = false,
                    )
                }
            }

            if (errorMessage != null) {
                item {
                    StatusBanner(
                        text = errorMessage,
                        isError = true,
                    )
                }
            }

            item {
                Text(
                    text = "Repositories",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            items(repositories, key = { it.url }) { repo ->
                RepositoryCard(
                    repo = repo,
                    canRemove = repo.url != AndroidExtensionStore.SAMPLE_REPO_URL,
                    onRemove = { onRemoveRepo(repo.url) },
                )
            }

            item {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Available Extensions",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    TextButton(onClick = onScanTier2) {
                        Text("Scan Tier 2 (${discoveredTier2Packages.size})")
                    }
                }
            }

            if (catalogEntries.isEmpty()) {
                item {
                    Text(
                        text = "No extensions found. Add a repository index.json URL above.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
            } else {
                items(
                    items = catalogEntries,
                    key = { (manifest, repoUrl) -> "$repoUrl::${manifest.id}" },
                ) { (manifest, repoUrl) ->
                    val isInstalled = manifest.id in installedIds ||
                        (manifest.tier == ExtensionTier.TIER_2_APK &&
                            manifest.packageName != null &&
                            manifest.packageName in discoveredTier2Packages)
                    val isBusy = manifest.id in busyExtensionIds
                    ExtensionCatalogCard(
                        manifest = manifest,
                        isInstalled = isInstalled,
                        isBusy = isBusy,
                        onInstallClick = {
                            pendingInstall = PendingInstallRequest(manifest, repoUrl)
                        },
                        onUninstallClick = { onUninstallExtension(manifest.id) },
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }

    pendingInstall?.let { req ->
        PermissionInstallDialog(
            manifest = req.manifest,
            onDismiss = { pendingInstall = null },
            onConfirm = {
                pendingInstall = null
                onInstallExtension(req.manifest, req.manifest.permissions, req.sourceRepoUrl)
            },
        )
    }
}

@Composable
private fun AddRepositoryCard(
    value: String,
    isLoading: Boolean,
    onValueChange: (String) -> Unit,
    onAdd: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = "Add Repository URL",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Paste a GitHub raw or HTTPS URL pointing to an MCP index.json catalog.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("https://raw.githubusercontent.com/.../index.json") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = onAdd,
                    enabled = value.isNotBlank() && !isLoading,
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Add")
                }
            }
        }
    }
}

@Composable
private fun RepositoryCard(
    repo: RepoCatalogState,
    canRemove: Boolean,
    onRemove: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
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
                    text = repo.repoName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = repo.url,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (repo.error != null) {
                    Text(
                        text = repo.error,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    Text(
                        text = "v${repo.repoVersion} • ${repo.extensions.size} extension(s)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            }
            if (canRemove) {
                IconButton(onClick = onRemove) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Remove repository",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExtensionCatalogCard(
    manifest: ExtensionManifest,
    isInstalled: Boolean,
    isBusy: Boolean,
    onInstallClick: () -> Unit,
    onUninstallClick: () -> Unit,
) {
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
                            text = manifest.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (isInstalled) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "Installed",
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Text(
                        text = "${manifest.id} • v${manifest.version}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    color = if (manifest.tier == ExtensionTier.TIER_1_JS) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = manifest.tier.wireValue,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (manifest.tier == ExtensionTier.TIER_1_JS) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            if (manifest.description.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = manifest.description,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    if (manifest.permissions.isNotEmpty()) {
                        Text(
                            text = "Permissions: ${manifest.permissions.sorted().joinToString()}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (manifest.sha256.isNotBlank() && manifest.sha256 != "...") {
                        Text(
                            text = "sha256: ${manifest.sha256.take(16)}…",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                when {
                    isBusy -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                    manifest.tier == ExtensionTier.TIER_2_APK && isInstalled -> {
                        OutlinedButton(onClick = {}, enabled = false) {
                            Text("Active (AIDL)")
                        }
                    }
                    manifest.tier == ExtensionTier.TIER_2_APK -> {
                        Button(onClick = onInstallClick) {
                            Text("Install APK")
                        }
                    }
                    isInstalled -> {
                        OutlinedButton(onClick = onUninstallClick) {
                            Text("Uninstall")
                        }
                    }
                    else -> {
                        Button(onClick = onInstallClick) {
                            Text("Install")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionInstallDialog(
    manifest: ExtensionManifest,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Install ${manifest.name}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Version ${manifest.version} • ${manifest.tier.wireValue}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (manifest.permissions.isEmpty()) {
                    Text(
                        text = "This extension requests no special host permissions.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    Text(
                        text = "Requested capabilities:\n• " + manifest.permissions.sorted().joinToString("\n• "),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (manifest.sha256.isNotBlank() && manifest.sha256 != "...") {
                    Text(
                        text = "Bundle integrity will be verified against SHA-256:\n${manifest.sha256}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text("Grant & Install")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun StatusBanner(
    text: String,
    isError: Boolean,
) {
    Surface(
        color = if (isError) {
            MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
        } else {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
        },
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSecondaryContainer
            },
            modifier = Modifier.padding(12.dp),
        )
    }
}
