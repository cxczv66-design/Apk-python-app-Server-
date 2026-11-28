package com.example.services

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.text.TextUtils
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.local.AppDatabase
import com.example.data.local.IncomingMessage
import com.example.data.local.IncomingMessageDao
import com.example.utils.TelemetryBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class EntityNotificationListener : NotificationListenerService() {

    private val listenerScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val incomingMessageDao: IncomingMessageDao by lazy {
        AppDatabase.getInstance(applicationContext).incomingMessageDao()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        _isConnected.value = true
        TelemetryBus.logInfo("EAR", "EntityNotificationListener connected")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        _isConnected.value = false
        TelemetryBus.logWarn("EAR", "EntityNotificationListener disconnected")
    }

    override fun onDestroy() {
        super.onDestroy()
        _isConnected.value = false
        listenerScope.cancel()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return

        val notification = sbn.notification ?: return
        val packageName = sbn.packageName?.trim().orEmpty()
        if (!isSupportedMessagingPackage(packageName, applicationContext.packageName)) {
            return
        }

        // Ignore ongoing background service notifications and bundled summary headers
        val flags = notification.flags
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            (flags and Notification.FLAG_GROUP_SUMMARY) != 0
        ) {
            return
        }

        val extras = notification.extras ?: return
        val senderName = extras.getString(Notification.EXTRA_TITLE)?.trim().orEmpty()
        val messageText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val timestamp = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()

        if (senderName.isEmpty() || messageText.isEmpty()) return

        listenerScope.launch {
            val persisted = captureAndPersistNotification(
                packageName = packageName,
                senderName = senderName,
                messageText = messageText,
                timestamp = timestamp,
                dao = incomingMessageDao,
                ownPackageName = applicationContext.packageName
            )
            if (persisted != null) {
                postCapturedMessageNotification(applicationContext, persisted.sender)
                DigitalTwinCoordinator.getInstance(applicationContext)
                    .handleIncomingNotification(persisted)
            }
        }
    }

    companion object {
        private const val ENABLED_NOTIFICATION_LISTENERS_KEY = "enabled_notification_listeners"
        const val CAPTURE_CHANNEL_ID = "hive_mind_message_capture_channel"
        const val CAPTURE_NOTIFICATION_ID = 7702

        private val SYSTEM_IGNORED_PACKAGES = setOf(
            "android",
            "com.android.systemui",
            "com.android.phone",
            "com.android.providers.downloads",
            "com.android.settings"
        )

        val SUPPORTED_MESSAGING_PACKAGES: Map<String, String> = mapOf(
            "com.whatsapp" to "WhatsApp",
            "com.whatsapp.w4b" to "WhatsApp Business",
            "org.telegram.messenger" to "Telegram",
            "org.telegram.messenger.web" to "Telegram",
            "org.telegram.plus" to "Telegram Plus",
            "tw.nekomimi.nekogram" to "Nekogram",
            "com.facebook.orca" to "Messenger",
            "com.facebook.mlite" to "Messenger Lite",
            "com.instagram.android" to "Instagram"
        )

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _latestIncomingMessage = MutableStateFlow<IncomingMessage?>(null)
        val latestIncomingMessage: StateFlow<IncomingMessage?> = _latestIncomingMessage.asStateFlow()

        private val _incomingMessageFlow = MutableSharedFlow<IncomingMessage>(
            replay = 1,
            extraBufferCapacity = 32,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        val incomingMessageFlow: SharedFlow<IncomingMessage> = _incomingMessageFlow.asSharedFlow()

        fun isSupportedMessagingPackage(
            packageName: String,
            ownPackageName: String? = null
        ): Boolean {
            if (packageName.isBlank()) return false
            if (packageName == ownPackageName) return false
            if (packageName in SYSTEM_IGNORED_PACKAGES || packageName.startsWith("com.android.system")) {
                return false
            }
            return SUPPORTED_MESSAGING_PACKAGES.containsKey(packageName)
        }

        fun resolveAppDisplayName(packageName: String): String {
            return SUPPORTED_MESSAGING_PACKAGES[packageName] ?: packageName
        }

        suspend fun captureAndPersistNotification(
            packageName: String,
            senderName: String,
            messageText: String,
            timestamp: Long = System.currentTimeMillis(),
            dao: IncomingMessageDao,
            ownPackageName: String? = null
        ): IncomingMessage? {
            if (!isSupportedMessagingPackage(packageName, ownPackageName)) return null
            val cleanSender = senderName.trim()
            val cleanMessage = messageText.trim()
            if (cleanSender.isEmpty() || cleanMessage.isEmpty()) return null

            val draft = IncomingMessage(
                sender = cleanSender,
                appPackage = packageName,
                message = cleanMessage,
                timestamp = timestamp,
                isProcessed = false
            )

            val insertedId = dao.insertMessage(draft)
            val persisted = draft.copy(id = insertedId)

            _latestIncomingMessage.value = persisted
            _incomingMessageFlow.tryEmit(persisted)

            val appName = resolveAppDisplayName(packageName)
            TelemetryBus.logInfo(
                "EAR",
                "[EAR] Captured message from $cleanSender on $appName"
            )
            return persisted
        }

        fun postCapturedMessageNotification(context: Context, senderName: String): Boolean {
            val cleanSender = senderName.trim().ifEmpty { "Unknown" }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    TelemetryBus.logWarn(
                        "EAR",
                        "Cannot post background capture notification: POST_NOTIFICATIONS not granted"
                    )
                    return false
                }
            }

            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    if (mgr != null && mgr.getNotificationChannel(CAPTURE_CHANNEL_ID) == null) {
                        val channel = NotificationChannel(
                            CAPTURE_CHANNEL_ID,
                            "Hive Mind Background Capture",
                            NotificationManager.IMPORTANCE_LOW
                        ).apply {
                            description = "Silent alerts when The Hive Mind captures incoming messages"
                            setSound(null, null)
                            enableVibration(false)
                        }
                        mgr.createNotificationChannel(channel)
                    }
                }

                val openAppIntent = PendingIntent.getActivity(
                    context,
                    CAPTURE_NOTIFICATION_ID,
                    Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )

                val notification = NotificationCompat.Builder(context, CAPTURE_CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("The Hive Mind")
                    .setContentText("Hive Mind captured a message from $cleanSender")
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .setSilent(true)
                    .setAutoCancel(true)
                    .setContentIntent(openAppIntent)
                    .build()

                NotificationManagerCompat.from(context).notify(CAPTURE_NOTIFICATION_ID, notification)
                true
            } catch (e: SecurityException) {
                TelemetryBus.logWarn("EAR", "Notification permission rejected: ${e.message}")
                false
            } catch (e: Exception) {
                TelemetryBus.logWarn("EAR", "Failed to post capture notification: ${e.message}")
                false
            }
        }

        fun isNotificationListenerEnabled(context: Context): Boolean {
            val expectedComponent = ComponentName(context, EntityNotificationListener::class.java)
            val enabledListeners = Settings.Secure.getString(
                context.contentResolver,
                ENABLED_NOTIFICATION_LISTENERS_KEY
            )
            if (!enabledListeners.isNullOrBlank()) {
                val splitter = TextUtils.SimpleStringSplitter(':')
                splitter.setString(enabledListeners)
                while (splitter.hasNext()) {
                    val componentName = ComponentName.unflattenFromString(splitter.next())
                    if (componentName == expectedComponent) {
                        return true
                    }
                }
            }
            return try {
                NotificationManagerCompat.getEnabledListenerPackages(context)
                    .contains(context.packageName)
            } catch (_: Exception) {
                false
            }
        }
    }
}
