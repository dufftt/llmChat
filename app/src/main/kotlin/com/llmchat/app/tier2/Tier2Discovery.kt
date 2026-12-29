package com.llmchat.app.tier2

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.llmchat.mcp.McpExtensionConstants
import com.llmchat.mcp.registry.ExtensionManifest
import com.llmchat.mcp.registry.ExtensionTier

data class DiscoveredTier2Service(
    val componentName: ComponentName,
    val packageName: String,
    val appLabel: String,
    val versionName: String,
) {
    fun toManifest(): ExtensionManifest = ExtensionManifest(
        id = packageName,
        name = appLabel,
        version = versionName,
        tier = ExtensionTier.TIER_2_APK,
        packageName = packageName,
        permissions = setOf("storage:read", "native:compute"),
        description = "Discovered Tier 2 AIDL bound service ($packageName).",
    )
}

/**
 * Discovers installed Tier 2 companion APK extensions advertising
 * `com.llmchat.mcp.EXTENSION_SERVICE`.
 */
object Tier2Discovery {
    fun discoverInstalled(context: Context): List<DiscoveredTier2Service> {
        val pm = context.packageManager
        val intent = Intent(McpExtensionConstants.ACTION_EXTENSION_SERVICE)

        val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentServices(intent, 0)
        }

        return resolveInfos.mapNotNull { info ->
            val serviceInfo = info.serviceInfo ?: return@mapNotNull null
            val pkg = serviceInfo.packageName ?: return@mapNotNull null
            val cls = serviceInfo.name ?: return@mapNotNull null
            val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg)
            val version = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L)).versionName ?: "1.0.0"
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, 0).versionName ?: "1.0.0"
                }
            }.getOrDefault("1.0.0")
            DiscoveredTier2Service(
                componentName = ComponentName(pkg, cls),
                packageName = pkg,
                appLabel = label,
                versionName = version,
            )
        }
    }
}
