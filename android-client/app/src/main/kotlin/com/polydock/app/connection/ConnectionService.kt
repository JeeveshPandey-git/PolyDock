package com.polydock.app.connection

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import com.polydock.app.MainActivity
import com.polydock.app.PolyDockApplication
import com.polydock.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the process, and so the session, alive while a PC is connected. It owns no
 * connection itself: it follows [ConnectionManager] and stops when nothing is connected.
 */
class ConnectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observer: Job? = null
    private var latestStartId = 0
    private var shownTitle: String? = null

    // Without it the CPU sleeps with the screen off, pings stop and the PC ends the session.
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "polydock:session")
            .apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val connections = (application as PolyDockApplication).connections

        // Required soon after startForegroundService, whatever happens next.
        val title = title(connections.state.value)
        startForeground(NOTIFICATION_ID, notification(title), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        shownTitle = title

        if (intent?.action == ACTION_DISCONNECT) connections.disconnect()
        if (observer == null) {
            observer = scope.launch { connections.state.collect(::show) }
        } else {
            show(connections.state.value)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        // Without the service the process may be frozen, so do not leave retries waiting.
        val connections = (application as PolyDockApplication).connections
        if (connections.state.value is ConnectionState.Reconnecting) connections.disconnect()
        wakeLock.release()
        super.onDestroy()
    }

    private fun show(state: ConnectionState) {
        when (state) {
            is ConnectionState.Connecting, is ConnectionState.Connected, is ConnectionState.Reconnecting -> {
                // A sleeping CPU would also stop the retry timer.
                if (state !is ConnectionState.Connecting && !wakeLock.isHeld) wakeLock.acquire()
                val title = title(state)
                if (title != shownTitle) {
                    shownTitle = title
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(title))
                }
            }

            ConnectionState.Idle, is ConnectionState.Failed -> {
                if (wakeLock.isHeld) wakeLock.release()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(latestStartId)
            }
        }
    }

    private fun title(state: ConnectionState): String = when (state) {
        is ConnectionState.Connecting -> getString(R.string.notification_connecting, state.pcName)
        is ConnectionState.Connected -> getString(R.string.notification_connected, state.pcName)
        is ConnectionState.Reconnecting -> getString(R.string.notification_reconnecting, state.pcName)
        else -> getString(R.string.app_name)
    }

    private fun notification(title: String): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_connection), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val disconnect = PendingIntent.getService(
            this, 1,
            Intent(this, ConnectionService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.action_disconnect), disconnect).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "connection"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_DISCONNECT = "com.polydock.app.DISCONNECT"

        /** Call while the app is visible. */
        fun start(context: Context) {
            context.startForegroundService(Intent(context, ConnectionService::class.java))
        }
    }
}
