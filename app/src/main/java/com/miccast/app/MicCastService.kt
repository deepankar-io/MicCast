package com.miccast.app

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.DocumentsContract
import androidx.core.app.NotificationCompat

class MicCastService : Service() {

    companion object {
        const val CHANNEL_LIVE = "miccast_live_channel"
        const val CHANNEL_SAVED = "miccast_saved_channel"
        const val NOTIF_ID_LIVE = 1001
        const val ACTION_START = "com.miccast.app.ACTION_START"
        const val ACTION_STOP = "com.miccast.app.ACTION_STOP"
        const val EXTRA_ROUTE_TEXT = "extra_route_text"

        fun startLive(context: Context, routeText: String) {
            val intent = Intent(context, MicCastService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ROUTE_TEXT, routeText)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun updateLiveText(context: Context, routeText: String) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID_LIVE, buildLiveNotification(context, routeText))
        }

        fun stopLive(context: Context) {
            context.stopService(Intent(context, MicCastService::class.java))
        }

        private fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.getNotificationChannel(CHANNEL_LIVE) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(
                            CHANNEL_LIVE,
                            "Live Broadcast Status",
                            NotificationManager.IMPORTANCE_LOW
                        ).apply { description = "Keeps live mic routing active in background" }
                    )
                }
                if (nm.getNotificationChannel(CHANNEL_SAVED) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(
                            CHANNEL_SAVED,
                            "Saved Recordings",
                            NotificationManager.IMPORTANCE_DEFAULT
                        ).apply { description = "Alerts when a live session is saved" }
                    )
                }
            }
        }

        private fun buildLiveNotification(context: Context, routeText: String): Notification {
            ensureChannels(context)
            val openAppIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val stopIntent = PendingIntent.getService(
                context,
                1,
                Intent(context, MicCastService::class.java).apply { action = ACTION_STOP },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            return NotificationCompat.Builder(context, CHANNEL_LIVE)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("MicCast Live • Recording")
                .setContentText(routeText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openAppIntent)
                .addAction(android.R.drawable.ic_media_pause, "Stop", stopIntent)
                .build()
        }

        fun showSavedNotification(context: Context, fileName: String, folderLabel: String, folderUri: Uri?) {
            ensureChannels(context)
            val viewIntent = buildOpenFolderIntent(folderUri)
            val pendingIntent = PendingIntent.getActivity(
                context,
                System.currentTimeMillis().toInt(),
                viewIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notif = NotificationCompat.Builder(context, CHANNEL_SAVED)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Recording Saved")
                .setContentText("$fileName • $folderLabel (Tap to open)")
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(System.currentTimeMillis().toInt(), notif)
        }

        private fun buildOpenFolderIntent(folderUri: Uri?): Intent {
            if (folderUri != null) {
                val docUri = DocumentsContract.buildDocumentUriUsingTree(
                    folderUri,
                    DocumentsContract.getTreeDocumentId(folderUri)
                )
                return Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(docUri, DocumentsContract.Document.MIME_TYPE_DIR)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            val musicUri = Uri.parse(
                "content://com.android.externalstorage.documents/document/primary%3AMusic%2FMicCast"
            )
            return Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(musicUri, DocumentsContract.Document.MIME_TYPE_DIR)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            EngineHolder.engine?.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        val routeText = intent?.getStringExtra(EXTRA_ROUTE_TEXT) ?: "Streaming & recording audio"
        val notification = buildLiveNotification(this, routeText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID_LIVE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID_LIVE, notification)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

object EngineHolder {
    var engine: AudioRouterEngine? = null
}