package com.example.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build

object NotificationChannels {
    const val MESSAGES = "airmate_messages"
    const val SOCIAL_ACTIVITY = "airmate_social"
    const val EVENTS_MEETUPS = "airmate_events_meetups"
    const val IMPORTANT_UPDATES = "airmate_important"

    fun ensureCreated(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val channels = listOf(
            NotificationChannel(
                MESSAGES,
                "Messages",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Direct one-to-one messages from AirMate members."
                enableVibration(true)
            },
            NotificationChannel(
                EVENTS_MEETUPS,
                "Events and Meetups",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Event joins, RSVP decisions, meetup requests, updates, and reminders."
                enableVibration(true)
            },
            NotificationChannel(
                SOCIAL_ACTIVITY,
                "Social Activity",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "New verified friendships, likes, and comments on your posts."
                enableVibration(false)
            },
            NotificationChannel(
                IMPORTANT_UPDATES,
                "Important Updates",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Account security alerts and critical safety updates."
                enableVibration(true)
            }
        )

        manager.createNotificationChannels(channels)
    }
}
