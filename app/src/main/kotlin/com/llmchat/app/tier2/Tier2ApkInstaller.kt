package com.llmchat.app.tier2

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.llmchat.mcp.registry.ExtensionManifest
import com.llmchat.mcp.registry.ExtensionTier
import com.llmchat.mcp.registry.sha256Hex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/**
 * Tier 2 APK install flow matching AGENTS.md:
 * Download APK to cache -> verify `sha256` -> launch `Intent.ACTION_VIEW` with
 * `application/vnd.android.package-archive` via FileProvider.
 */
class Tier2ApkInstaller(
    private val context: Context,
) {
    private val apksDir: File by lazy {
        File(context.cacheDir, "apks").apply { mkdirs() }
    }

    suspend fun downloadVerifyAndPromptInstall(manifest: ExtensionManifest): String {
        require(manifest.tier == ExtensionTier.TIER_2_APK) {
            "Tier2ApkInstaller only supports TIER_2_APK entries"
        }
        val url = manifest.downloadUrl.trim()
        require(url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) {
            "APK download URL must start with http:// or https://"
        }

        val apkFile = withContext(Dispatchers.IO) {
            val safeName = manifest.id.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val target = File(apksDir, "$safeName-${manifest.version}.apk")
            val tmp = File(apksDir, "${target.name}.tmp")

            val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 60_000
                instanceFollowRedirects = true
            }
            try {
                val status = conn.responseCode
                if (status !in 200..299) {
                    throw IllegalStateException("APK download failed with HTTP $status")
                }
                conn.inputStream.use { input ->
                    tmp.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            } catch (t: Throwable) {
                if (tmp.exists()) tmp.delete()
                throw t
            } finally {
                conn.disconnect()
            }
            target
        }

        val actualSha = withContext(Dispatchers.IO) {
            sha256Hex(apkFile.readBytes())
        }
        val expectedSha = manifest.sha256.trim().lowercase()
        if (expectedSha.isNotEmpty() && expectedSha != "..." && actualSha != expectedSha) {
            apkFile.delete()
            throw SecurityException(
                "APK SHA-256 mismatch for '${manifest.id}': expected $expectedSha, got $actualSha"
            )
        }

        launchPackageInstaller(apkFile)
        return actualSha
    }

    private fun launchPackageInstaller(apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
    }
}
