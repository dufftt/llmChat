package com.llmchat.app.models

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.llmchat.app.MainActivity
import com.llmchat.app.R
import com.llmchat.mcp.models.CuratedHuggingFaceModels
import com.llmchat.mcp.models.DownloadStatus
import com.llmchat.mcp.models.HuggingFaceModelSpec
import com.llmchat.mcp.models.ModelDownloadState
import com.llmchat.mcp.models.formatBytes
import com.llmchat.mcp.models.formatEta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Android Foreground Service (`dataSync`) backing multi-GB GGUF model downloads
 * so transfers continue reliably when the app is backgrounded, with live
 * progress notifications and Pause / Resume / Stop actions.
 */
class ModelDownloadService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null
    private var lastNotifyMs = 0L
    private var lastNotifiedStatus = mutableMapOf<String, DownloadStatus>()

    private val notificationManager by lazy {
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        val manager = sharedManager(applicationContext)
        observerJob = serviceScope.launch {
            manager.initialize()
            manager.states.collect { states ->
                onStatesChanged(states)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = sharedManager(applicationContext)
        when (intent?.action) {
            ACTION_START_OR_RESUME -> {
                val modelId = intent.getStringExtra(EXTRA_MODEL_ID)
                val spec = modelId?.let { resolveSpec(it) }
                if (spec != null) {
                    promoteToForeground(buildSummaryNotification(spec.name, null))
                    manager.startOrResume(spec)
                }
            }
            ACTION_PAUSE -> {
                val modelId = intent.getStringExtra(EXTRA_MODEL_ID)
                if (modelId != null) manager.pause(modelId)
            }
            ACTION_PAUSE_ALL -> {
                manager.pauseAll()
            }
            ACTION_CANCEL -> {
                val modelId = intent.getStringExtra(EXTRA_MODEL_ID)
                if (modelId != null) manager.cancelAndStop(modelId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        observerJob?.cancel()
        super.onDestroy()
    }

    private fun onStatesChanged(states: Map<String, ModelDownloadState>) {
        // Post completion notifications once per transition.
        states.values.forEach { st ->
            val prevStatus = lastNotifiedStatus[st.modelId]
            lastNotifiedStatus[st.modelId] = st.status
            if (prevStatus == DownloadStatus.DOWNLOADING && st.status == DownloadStatus.COMPLETED) {
                postCompletedNotification(st)
            }
        }

        val active = states.values.filter { it.status == DownloadStatus.DOWNLOADING }
        val paused = states.values.filter { it.status == DownloadStatus.PAUSED }

        if (active.isNotEmpty()) {
            val now = System.currentTimeMillis()
            if (now - lastNotifyMs >= 450L) {
                lastNotifyMs = now
                val primary = active.first()
                promoteToForeground(buildSummaryNotification(primary.fileName, primary, active.size))
            }
        } else if (paused.isNotEmpty()) {
            val primary = paused.first()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            notificationManager.notify(
                NOTIFICATION_ID_FOREGROUND,
                buildPausedNotification(primary),
            )
        } else {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            notificationManager.cancel(NOTIFICATION_ID_FOREGROUND)
            stopSelf()
        }
    }

    private fun promoteToForeground(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID_FOREGROUND, notification, type)
        }
    }

    private fun buildSummaryNotification(
        title: String,
        state: ModelDownloadState?,
        activeCount: Int = 1,
    ): Notification {
        val contentIntent = openAppPendingIntent()
        val pct = ((state?.progress ?: 0f) * 100f).toInt()
        val text = if (state != null) {
            buildString {
                if (state.totalBytes > 0L) {
                    append("${formatBytes(state.downloadedBytes)} / ${formatBytes(state.totalBytes)} ($pct%)")
                } else {
                    append(formatBytes(state.downloadedBytes))
                }
                if (state.speedBytesPerSec > 0L) {
                    append(" • ${formatBytes(state.speedBytesPerSec)}/s")
                }
                val eta = formatEta(state.etaSeconds)
                if (eta.isNotEmpty()) {
                    append(" • ETA $eta")
                }
            }
        } else {
            "Preparing download…"
        }

        val displayTitle = if (activeCount > 1) "$title (+${activeCount - 1} more)" else title
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(displayTitle)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent)
            .setProgress(100, pct, state == null || state.totalBytes <= 0L)

        if (state != null) {
            builder.addAction(
                R.drawable.ic_pause,
                "Pause",
                actionPendingIntent(ACTION_PAUSE, state.modelId, reqCode = 101),
            )
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop",
                actionPendingIntent(ACTION_CANCEL, state.modelId, reqCode = 102),
            )
        }
        return builder.build()
    }

    private fun buildPausedNotification(state: ModelDownloadState): Notification {
        val pct = (state.progress * 100f).toInt()
        val text = if (state.totalBytes > 0L) {
            "Paused at ${formatBytes(state.downloadedBytes)} / ${formatBytes(state.totalBytes)} ($pct%)"
        } else {
            "Paused at ${formatBytes(state.downloadedBytes)}"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pause)
            .setContentTitle(state.fileName)
            .setContentText(text)
            .setOngoing(false)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .setProgress(100, pct, false)
            .addAction(
                android.R.drawable.ic_media_play,
                "Resume",
                actionPendingIntent(ACTION_START_OR_RESUME, state.modelId, reqCode = 201),
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop",
                actionPendingIntent(ACTION_CANCEL, state.modelId, reqCode = 202),
            )
            .build()
    }

    private fun postCompletedNotification(state: ModelDownloadState) {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_models)
            .setContentTitle("Model downloaded")
            .setContentText("${state.fileName} (${formatBytes(state.totalBytes)}) is ready to use.")
            .setAutoCancel(true)
            .setContentIntent(openAppPendingIntent())
            .build()
        notificationManager.notify(state.modelId.hashCode(), notification)
    }

    private fun resolveSpec(modelId: String): HuggingFaceModelSpec? {
        return specRegistry[modelId]
            ?: CuratedHuggingFaceModels.catalog.firstOrNull { it.id == modelId }
    }

    private fun actionPendingIntent(action: String, modelId: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, ModelDownloadService::class.java).apply {
            this.action = action
            putExtra(EXTRA_MODEL_ID, modelId)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getService(this, reqCode + (modelId.hashCode() and 0xFF), intent, flags)
    }

    private fun openAppPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getActivity(this, 0, intent, flags)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Model Downloads",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Progress and controls for Hugging Face GGUF model downloads"
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    companion object {
        private const val CHANNEL_ID = "model_downloads"
        private const val NOTIFICATION_ID_FOREGROUND = 4100

        const val ACTION_START_OR_RESUME = "com.llmchat.app.action.DOWNLOAD_START"
        const val ACTION_PAUSE = "com.llmchat.app.action.DOWNLOAD_PAUSE"
        const val ACTION_PAUSE_ALL = "com.llmchat.app.action.DOWNLOAD_PAUSE_ALL"
        const val ACTION_CANCEL = "com.llmchat.app.action.DOWNLOAD_CANCEL"
        const val EXTRA_MODEL_ID = "extra_model_id"

        private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val specRegistry = mutableMapOf<String, HuggingFaceModelSpec>()

        @Volatile
        private var managerInstance: ModelDownloadManager? = null

        @Volatile
        private var storeInstance: AndroidModelStore? = null

        fun sharedStore(context: Context): AndroidModelStore {
            return storeInstance ?: synchronized(this) {
                storeInstance ?: AndroidModelStore(context.applicationContext).also {
                    storeInstance = it
                }
            }
        }

        fun sharedManager(context: Context): ModelDownloadManager {
            return managerInstance ?: synchronized(this) {
                managerInstance ?: ModelDownloadManager(
                    store = sharedStore(context),
                    scope = appScope,
                ).also { managerInstance = it }
            }
        }

        fun registerSpecs(specs: List<HuggingFaceModelSpec>) {
            synchronized(specRegistry) {
                specs.forEach { specRegistry[it.id] = it }
            }
        }

        fun startOrResume(context: Context, spec: HuggingFaceModelSpec) {
            synchronized(specRegistry) { specRegistry[spec.id] = spec }
            val intent = Intent(context, ModelDownloadService::class.java).apply {
                action = ACTION_START_OR_RESUME
                putExtra(EXTRA_MODEL_ID, spec.id)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun pause(context: Context, modelId: String) {
            sharedManager(context).pause(modelId)
        }

        fun pauseAll(context: Context) {
            sharedManager(context).pauseAll()
        }

        fun cancelAndStop(context: Context, modelId: String) {
            sharedManager(context).cancelAndStop(modelId)
        }

        fun deleteModel(context: Context, modelId: String) {
            sharedManager(context).deleteDownloadedModel(modelId)
        }
    }
}
