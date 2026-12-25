package com.example.notifications

import android.Manifest
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class AirMateMessagingService : FirebaseMessagingService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        serviceScope.launch {
            FcmTokenManager.persistRotatedToken(applicationContext, token)
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        NotificationChannels.ensureCreated(applicationContext)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                Log.i("AirMateFcm", "Notification skipped: POST_NOTIFICATIONS not granted")
                return
            }
        }

        val data = message.data
        val title = message.notification?.title
            ?: data["title"]
            ?: "AirMate"
        val body = message.notification?.body
            ?: data["body"]
            ?: "You have a new update."
        val type = data["type"]
        val channelId = message.notification?.channelId
            ?: NotificationLogic.channelIdForType(type)

        val tapPayload = NotificationLogic.payloadFromDataMap(data)
        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (tapPayload != null) {
                putExtra(NotificationLogic.EXTRA_TARGET_TYPE, tapPayload.targetType.name)
                putExtra(NotificationLogic.EXTRA_TARGET_ID, tapPayload.targetId)
                tapPayload.secondaryId?.let { putExtra(NotificationLogic.EXTRA_SECONDARY_ID, it) }
                tapPayload.notificationId?.let { putExtra(NotificationLogic.EXTRA_NOTIFICATION_ID, it) }
                tapPayload.titleHint?.let { putExtra(NotificationLogic.EXTRA_TITLE_HINT, it) }
            }
        }

        val dedupeKey = data["dedupeKey"] ?: data["notificationId"] ?: message.messageId ?: "$type:$title:$body"
        val notificationId = NotificationLogic.stableAndroidNotificationId(dedupeKey)

        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(R.drawable.ic_notification_airmate)
            .setContentTitle(title.take(100))
            .setContentText(body.take(240))
            .setStyle(NotificationCompat.BigTextStyle().bigText(body.take(240)))
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(
                if (channelId == NotificationChannels.MESSAGES || channelId == NotificationChannels.IMPORTANT_UPDATES) {
                    NotificationCompat.PRIORITY_HIGH
                } else {
                    NotificationCompat.PRIORITY_DEFAULT
                }
            )
            .build()

        try {
            NotificationManagerCompat.from(applicationContext).notify(notificationId, notification)
        } catch (se: SecurityException) {
            Log.w("AirMateFcm", "SecurityException posting notification", se)
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
